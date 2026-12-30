package com.example.call.handlers

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.call.AuthRepository
import com.example.call.models.User
import com.example.call.Constants
import com.example.call.utils.RandomPoolUtil
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PairingExecutor(
    private val context: Context,
    private val repository: AuthRepository,
    private val onLog: (String) -> Unit
) {
    // Shared reservation set
    val reservedPhones = ConcurrentHashMap.newKeySet<String>()

    // Test mode simulation handlers
    private val simulationHandlers = ConcurrentHashMap<String, Handler>()
    private val simulationRunnables = ConcurrentHashMap<String, Runnable>()
    
    var isTestModeActive: Boolean = false

    /** PairHealthMonitor - dùng cho Case 1 trong test mode: kiểm tra trước recall */
    var healthMonitor: PairHealthMonitor? = null

    fun cleanupStalePairs(users: List<User>) {
        val now = System.currentTimeMillis()
        val staleThreshold = 300000L // 5 minutes to avoid cutting off waiting_recall delays
        val byPhone = users.associateBy { it.phone }

        // Immediate cleanup for inconsistent/orphan pairs so we do not get stuck with only 1 available user.
        val orphanUsers = users.filter { user ->
            val partnerPhone = user.currentPartner
            if (partnerPhone.isEmpty()) return@filter false
            // EXCEPTIONS: Do not treat waiting_recall as inconsistent orphans if they are between legs
            if (user.status == "waiting_recall" || user.status == "calling") return@filter false
            
            val partner = byPhone[partnerPhone]
            partner == null || partner.currentPartner != user.phone
        }

        if (orphanUsers.isNotEmpty()) {
            orphanUsers.forEach { user ->
                repository.clearAutoPairingState(user.phone)
            }
            Log.w("PairingExecutor", "Cleaned orphan users: ${orphanUsers.map { it.phone }}")
        }

        val staleUsers = users.filter {
            // Respect waiting_recall: Don't mark as stale if it's waiting for a future event
            it.currentPartner.isNotEmpty() && 
            it.status != "waiting_recall" && 
            it.status != "calling" &&
            it.pairTimestamp > 0 && (now - it.pairTimestamp) > staleThreshold
        }

        if (staleUsers.isNotEmpty()) {
            staleUsers.forEach { user ->
                repository.clearAutoPairingState(user.phone)
            }
            Log.w("PairingExecutor", "Cleaned up stale users: ${staleUsers.map { it.phone }}")
            // onLog("Dọn trạng thái cũ cho: ${staleUsers.joinToString { it.phone }}")
        }

        // Also clean reservedPhones for users that are no longer paired (safety cleanup)
        val phoneSet = users.map { it.phone }.toSet()
        // Keep only phones that still exist in DB
        // retainAll logic: remove items NOT in collection
        val notInDb = reservedPhones.filter { !phoneSet.contains(it) }
        reservedPhones.removeAll(notInDb.toSet())
        
        // Remove reservations for phones that are currently idle (not paired)
        val stillPaired = users.filter { it.currentPartner.isNotEmpty() }.map { it.phone }.toSet()
        // We only want to retain reserved phones that are actually paired. 
        // BUT logic in service says: retainAll(stillPaired). 
        // Wait, 'reservedPhones' are temporary blocked during processing?
        // In original code: reservedPhones.retainAll(stillPaired).
        // This seems to imply reservedPhones should primarily track paired users?
        // Let's stick to original logic strictly.
        reservedPhones.retainAll(stillPaired)
    }

    fun executePairing(
        u1: User, 
        u2: User, 
        isGlobal: Boolean, 
        groupId: String? = null,
        isGlobalEnabledLocally: () -> Boolean,
        isGroupEnabledLocally: (String) -> Boolean
    ) {
        val (initiator, receiver) = determineCallRoles(u1, u2)
        val pairKey = getPairKey(u1, u2)

        // Quick synchronous check using last-known flags to avoid race windows
        if (isGlobal) {
            if (!isGlobalEnabledLocally()) {
                Log.i("PairingExecutor", "Skipping pairing $pairKey because global auto-pairing is disabled (local state)")
                try { repository.clearReservationByPairKey(pairKey) } catch (_: Exception) {}
                reservedPhones.remove(initiator.phone)
                reservedPhones.remove(receiver.phone)
                return
            }
        } else if (groupId != null) {
            if (!isGroupEnabledLocally(groupId)) {
                Log.i("PairingExecutor", "Skipping pairing $pairKey because group $groupId auto-pairing is disabled (local state)")
                try { repository.clearReservationByPairKey(pairKey) } catch (_: Exception) {}
                reservedPhones.remove(initiator.phone)
                reservedPhones.remove(receiver.phone)
                return
            }
        }

        // Before committing the pairing, double-check that auto-pairing is still enabled
        // AND ensure both devices are still healthy (online & balance verified) in the DB
        val checkScope = if (isGlobal) "global" else "group"
        repository.getUser(initiator.phone) { freshInitiator ->
            repository.getUser(receiver.phone) { freshReceiver ->
                if (freshInitiator == null || freshReceiver == null) {
                    cleanupFailedPair(initiator.phone, receiver.phone, pairKey)
                    return@getUser
                }

                val initiatorOk = freshInitiator.status_paring && !freshInitiator.disconnected && 
                                 (freshInitiator.accountBalance != 0L || freshInitiator.alwaysPairZeroBalance)
                val receiverOk = freshReceiver.status_paring && !freshReceiver.disconnected && 
                                (freshReceiver.accountBalance != 0L || freshReceiver.alwaysPairZeroBalance)

                if (!initiatorOk || !receiverOk) {
                    val failedReason = if (!initiatorOk) "initiator_unhealthy" else "receiver_unhealthy"
                    Log.i("PairingExecutor", "Skipping pairing $pairKey because one device is unhealthy ($failedReason)")
                    
                    // Disconnect invalid candidates immediately to prevent them from being picked again in the current cycle
                    if (!initiatorOk) repository.updateDisconnected(initiator.phone, true)
                    if (!receiverOk) repository.updateDisconnected(receiver.phone, true)
                    
                    cleanupFailedPair(initiator.phone, receiver.phone, pairKey)
                    return@getUser
                }

                // Final guard for enabled flag
                if (isGlobal) {
                    repository.getGlobalAutoPairingEnabled { enabled ->
                        if (!enabled) {
                            Log.i("PairingExecutor", "Skipping pairing $pairKey because global auto-pairing is disabled")
                            cleanupFailedPair(initiator.phone, receiver.phone, pairKey)
                            return@getGlobalAutoPairingEnabled
                        }
                        commitPairing(initiator, receiver, pairKey, isGlobal, groupId, isGlobalEnabledLocally, isGroupEnabledLocally)
                    }
                } else if (groupId != null) {
                    repository.getGroupAutoPairingEnabled(groupId) { enabled ->
                        if (!enabled) {
                            Log.i("PairingExecutor", "Skipping pairing $pairKey because group $groupId auto-pairing is disabled")
                            cleanupFailedPair(initiator.phone, receiver.phone, pairKey)
                            return@getGroupAutoPairingEnabled
                        }
                        commitPairing(initiator, receiver, pairKey, isGlobal, groupId, isGlobalEnabledLocally, isGroupEnabledLocally)
                    }
                } else {
                    cleanupFailedPair(initiator.phone, receiver.phone, pairKey)
                }
            }
        }
    }

    private fun cleanupFailedPair(p1: String, p2: String, pairKey: String) {
        try { repository.clearReservationByPairKey(pairKey) } catch (_: Exception) {}
        reservedPhones.remove(p1)
        reservedPhones.remove(p2)
    }

    private fun commitPairing(
        initiator: User, 
        receiver: User, 
        pairKey: String, 
        isGlobal: Boolean, 
        groupId: String?,
        isGlobalEnabledLocally: () -> Boolean,
        isGroupEnabledLocally: (String) -> Boolean
    ) {
        repository.updateUserPair(initiator.phone, receiver.phone, "initiator")
        repository.updateUserPair(receiver.phone, initiator.phone, "receiver")


        if (isGlobal) {
            repository.addToGlobalHistory(pairKey)
            repository.clearReservationByPairKey(pairKey)
        } else if (groupId != null) {
            repository.addToGroupHistory(groupId, pairKey)
            repository.clearReservationByPairKey(pairKey)
        }

        if (isTestModeActive) {
            // Cancel any existing runnable for this pair
            simulationHandlers[pairKey]?.let { h -> simulationRunnables[pairKey]?.let { h.removeCallbacks(it) } }

            val handler = Handler(Looper.getMainLooper())

            // Start simulated call: set statuses
            try {
                repository.updateUserStatus(initiator.phone, "calling")
                repository.updateUserStatus(receiver.phone, "receiving")
            } catch (e: Exception) {
                Log.e("PairingExecutor", "Failed to set initial test statuses for $pairKey", e)
            }

            val initialDuration = getEffectiveHangupMs(initiator)

            // Stateful runnable acting as a small state machine
            val stateful = object : Runnable {
                var stage = 0
                var recallTs: Long = 0L

                override fun run() {
                    try {
                        when (stage) {
                            0 -> { // Initial call ended
                                repository.updateUserStatus(initiator.phone, "idle")

                                try {
                                    val endInitial = System.currentTimeMillis()
                                    val startInitial = endInitial - initialDuration
                                    repository.logCallStat(initiator.phone, receiver.phone, startInitial, endInitial)
                                } catch (e: Exception) {
                                    Log.e("PairingExecutor", "Failed to log initial test call for $pairKey", e)
                                }

                                val receiverCanCall = receiver.callMode != Constants.CALL_MODE_RECEIVE_ONLY
                                val initiatorCanReceive = initiator.callMode != Constants.CALL_MODE_CALL_ONLY

                                val recallSec = getRecallDelayWithPool(receiver)

                                if (receiverCanCall && initiatorCanReceive && recallSec > 0) {
                                    // â•â•â• CASE 1 (Test Mode): Health check trÆ°á»›c recall â•â•â•
                                    val monitor = healthMonitor
                                    if (monitor != null) {
                                                                Log.d("PairingExecutor", "CASE 1 (test): Bắt đầu health check cho $pairKey trước recall")
                                                                repository.updateUserStatus(receiver.phone, "idle") // Receiver về idle trước khi check
                                        monitor.checkPairBeforeRecall(initiator.phone, receiver.phone) { passed ->
                                            if (passed) {
                                                Log.d("PairingExecutor", "CASE 1 (test): Health check ĐẠT → lên lịch recall")
                                                val recallMs = recallSec * 1000L
                                                recallTs = System.currentTimeMillis() + recallMs
                                                repository.updateUserStatus(receiver.phone, "waiting_recall", recallTs)
                                                stage = 1
                                                handler.postDelayed(this, recallMs)
                                            } else {
                                                Log.d("PairingExecutor", "CASE 1 (test): Health check KHÔNG ĐẠT → giải tán")
                                                repository.updateUserStatus(receiver.phone, "idle")
                                                repository.clearAutoPairingState(initiator.phone)
                                                repository.clearAutoPairingState(receiver.phone)
                                                simulationRunnables.remove(pairKey)
                                                simulationHandlers.remove(pairKey)
                                            }
                                        }
                                    } else {
                                        // Fallback: Không có monitor → chạy như cũ
                                        val recallMs = recallSec * 1000L
                                        recallTs = System.currentTimeMillis() + recallMs
                                        repository.updateUserStatus(receiver.phone, "waiting_recall", recallTs)
                                        stage = 1
                                        handler.postDelayed(this, recallMs)
                                    }
                                } else {
                                    repository.updateUserStatus(receiver.phone, "idle")
                                    repository.clearAutoPairingState(initiator.phone)
                                    repository.clearAutoPairingState(receiver.phone)
                                    simulationRunnables.remove(pairKey)
                                    simulationHandlers.remove(pairKey)
                                }
                            }
                            1 -> { // Before starting recall
                                repository.getUser(receiver.phone) { user ->
                                    if (user == null || user.status != "waiting_recall" || user.recallTimestamp != recallTs) {
                                        repository.clearAutoPairingState(initiator.phone)
                                        repository.clearAutoPairingState(receiver.phone)
                                        simulationRunnables.remove(pairKey)
                                        simulationHandlers.remove(pairKey)
                                        return@getUser
                                    }

                                    // Local check first
                                    if (isGlobal) {
                                        if(!isGlobalEnabledLocally()) {
                                            repository.clearAutoPairingState(initiator.phone)
                                            repository.clearAutoPairingState(receiver.phone)
                                            simulationRunnables.remove(pairKey)
                                            simulationHandlers.remove(pairKey)
                                            return@getUser
                                        }
                                    } else if (groupId != null) {
                                        if(!isGroupEnabledLocally(groupId)) {
                                            repository.clearAutoPairingState(initiator.phone)
                                            repository.clearAutoPairingState(receiver.phone)
                                            simulationRunnables.remove(pairKey)
                                            simulationHandlers.remove(pairKey)
                                            return@getUser
                                        }
                                    }

                                    // Double check DB flags
                                    if (isGlobal) {
                                        repository.getGlobalAutoPairingEnabled { globalEnabled ->
                                            if (globalEnabled) {
                                                proceedRecall()
                                            } else {
                                                abortRecall()
                                            }
                                        }
                                    } else if (groupId != null) {
                                        repository.getGroupAutoPairingEnabled(groupId) { groupEnabled ->
                                            if (groupEnabled) {
                                                proceedRecall()
                                            } else {
                                                abortRecall()
                                            }
                                        }
                                    } else {
                                         abortRecall()
                                    }
                                }
                            }
                            2 -> { // End of recall call
                                try {
                                    val recallDuration = getEffectiveHangupMs(receiver)
                                    val endRecall = System.currentTimeMillis()
                                    val startRecall = endRecall - recallDuration
                                    repository.logCallStat(receiver.phone, initiator.phone, startRecall, endRecall)
                                } catch (e: Exception) {
                                    Log.e("PairingExecutor", "Failed to log recall test call for $pairKey", e)
                                }

                                repository.updateUserStatus(receiver.phone, "idle")
                                repository.updateUserStatus(initiator.phone, "idle")
                                repository.clearAutoPairingState(initiator.phone)
                                repository.clearAutoPairingState(receiver.phone)
                                simulationRunnables.remove(pairKey)
                                simulationHandlers.remove(pairKey)
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("PairingExecutor", "Error in test-mode simulation for $pairKey", e)
                        simulationRunnables.remove(pairKey)
                        simulationHandlers.remove(pairKey)
                    }
                }
                
                fun proceedRecall() {
                    repository.updateUserStatus(receiver.phone, "calling")
                    repository.updateUserStatus(initiator.phone, "receiving")
                    val recallDuration = getEffectiveHangupMs(receiver)
                    stage = 2
                    handler.postDelayed(this, recallDuration)
                }

                fun abortRecall() {
                   repository.clearAutoPairingState(initiator.phone)
                   repository.clearAutoPairingState(receiver.phone)
                   simulationRunnables.remove(pairKey)
                   simulationHandlers.remove(pairKey)
                }
            }

            simulationHandlers[pairKey] = handler
            simulationRunnables[pairKey] = stateful
            handler.postDelayed(stateful, initialDuration)
        } else {
            // Move the pair into a fresh transitional state immediately so Admin UI
            // and PairHealthMonitor do not interpret an old stale "idle" timestamp
            // as a broken pair right after reservation succeeds.
            repository.updateUserStatus(initiator.phone, "calling")
            repository.updateUserStatus(receiver.phone, "idle")

            // Send actual call command
            repository.sendCallCommand(initiator.phone, receiver.phone)

            try {
                repository.getUser(initiator.phone) { user ->
                    val initiatorIp = user?.ip ?: ""
                    repository.sendCallSignal(receiver.phone, initiator.phone, initiatorIp)
                }
            } catch (e: Exception) {
                Log.e("PairingExecutor", "Could not send call-signal to receiver", e)
            }
        }

        Log.i("PairingExecutor", "Pairing executed: ${initiator.phone} -> ${receiver.phone}")
        try {
            onLog("Ghép cặp mới: ${initiator.phone} -> ${receiver.phone}")
        } catch (e: Exception) {
            Log.e("PairingExecutor", "Failed to send pairing broadcast", e)
        }
    }

    fun stopAllSimulations() {
        simulationHandlers.forEach { (key, handler) ->
            simulationRunnables[key]?.let { handler.removeCallbacks(it) }
        }
        simulationHandlers.clear()
        simulationRunnables.clear()
    }

    // --- Helpers ---
    fun getPairKey(u1: User, u2: User): String {
        return if (u1.phone < u2.phone) "${u1.phone}_${u2.phone}" else "${u2.phone}_${u1.phone}"
    }

    fun determineCallRoles(u1: User, u2: User): Pair<User, User> {
        val m1 = u1.callMode
        val m2 = u2.callMode
        
        return when {
            // u1 là máy gọi, u2 có thể nhận
            m1 == Constants.CALL_MODE_CALL_ONLY && m2 != Constants.CALL_MODE_CALL_ONLY -> u1 to u2
            // u2 là máy gọi, u1 có thể nhận
            m2 == Constants.CALL_MODE_CALL_ONLY && m1 != Constants.CALL_MODE_CALL_ONLY -> u2 to u1
            // u1 chỉ nhận, u2 phải gọi
            m1 == Constants.CALL_MODE_RECEIVE_ONLY && m2 != Constants.CALL_MODE_RECEIVE_ONLY -> u2 to u1
            // u2 chỉ nhận, u1 phải gọi
            m2 == Constants.CALL_MODE_RECEIVE_ONLY && m1 != Constants.CALL_MODE_RECEIVE_ONLY -> u1 to u2
            // Cả 2 bidirectional hoặc trường hợp không xác định → u1 gọi trước
            else -> {
                if (m1 == m2 && (m1 == Constants.CALL_MODE_CALL_ONLY || m1 == Constants.CALL_MODE_RECEIVE_ONLY)) {
                    Log.w("PairingExecutor", "Lưu ý: cả 2 user cùng mode $m1 - areUsersCompatible phải đã loại!")
                }
                u1 to u2
            }
        }
    }

    private fun getEffectiveHangupMs(user: User): Long {
        val base = user.hangupDelay.takeIf { it > 0 } ?: Constants.DEFAULT_HANGUP_DELAY_SEC
        val max = user.maxHangupDelay.takeIf { it > 0 } ?: base
        // Local pool fallback (test-mode sync path; production dùng computeEffectiveHangupSecAsync)
        val chosen = RandomPoolUtil.getNextDelay(context, "hangup_sim", base, max)
        return chosen * 1000L
    }

    /**
     * Suspend version: dùng shared DB pool khi có room_code (cho test-mode coroutine callers).
     */
    internal suspend fun getEffectiveHangupMsSuspend(user: User): Long {
        val base = user.hangupDelay.takeIf { it > 0 } ?: Constants.DEFAULT_HANGUP_DELAY_SEC
        val max  = user.maxHangupDelay.takeIf { it > 0 } ?: base
        if (max <= base) return base * 1000L
        val roomCode = user.roomCode.takeIf { it.isNotEmpty() } ?: ""
        val chosen = if (roomCode.isNotEmpty()) {
            RandomPoolUtil.getSharedHangupDelaySuspend(roomCode, base, max)
        } else {
            RandomPoolUtil.getNextDelay(context, "hangup_sim", base, max)
        }
        return chosen * 1000L
    }

    private fun getRecallDelayWithPool(user: User): Int {
        val baseDelay = user.recallDelay.takeIf { it > 0 } ?: Constants.DEFAULT_RECALL_DELAY_SEC
        val maxDelay  = user.maxRecallDelay.takeIf { it > 0 } ?: 0
        if (maxDelay <= baseDelay) return baseDelay
        // Local pool fallback (test-mode sync path)
        return RandomPoolUtil.getNextDelay(context, "recall_sim", baseDelay, maxDelay)
    }

    /**
     * Suspend version: dùng shared DB pool khi có room_code (cho test-mode coroutine callers).
     */
    internal suspend fun getRecallDelayWithPoolSuspend(user: User): Int {
        val baseDelay = user.recallDelay.takeIf { it > 0 } ?: Constants.DEFAULT_RECALL_DELAY_SEC
        val maxDelay  = user.maxRecallDelay.takeIf { it > 0 } ?: 0
        if (maxDelay <= baseDelay) return baseDelay
        val roomCode = user.roomCode.takeIf { it.isNotEmpty() } ?: ""
        return if (roomCode.isNotEmpty()) {
            RandomPoolUtil.getSharedRecallDelaySuspend(roomCode, baseDelay, maxDelay)
        } else {
            RandomPoolUtil.getNextDelay(context, "recall_sim", baseDelay, maxDelay)
        }
    }

    /**
     * Xác định nhà mạng Việt Nam dựa theo đầu số điện thoại.
     * Hỗ trợ cả định dạng 10 số (09x) và 11 số (09xxxxxxxx).
     * Trả về chuỗi tên nhà mạng, hoặc null nếu không xác định được.
     */
    fun getCarrier(phone: String): String? {
        // Chuẩn hóa: bỏ dấu +84 hoặc gọn về dạng 0xxxxxxxxx
        val normalized = when {
            phone.startsWith("+84") -> "0" + phone.substring(3)
            phone.startsWith("84") && phone.length == 11 -> "0" + phone.substring(2)
            else -> phone
        }
        if (normalized.length < 10) return null
        val prefix3 = normalized.take(3) // 3 chữ số đầu (ví dụ: 032, 096)
        val prefix4 = normalized.take(4) // 4 chữ số đầu (ví dụ: 0169 cũ)

        return when (prefix3) {
            // Viettel
            "032", "033", "034", "035", "036", "037", "038", "039",
            "086", "096", "097", "098" -> "Viettel"
            // Mobifone
            "070", "079", "077", "076", "078", "089", "090", "093" -> "Mobifone"
            // Vinaphone
            "081", "082", "083", "084", "085", "088", "091", "094" -> "Vinaphone"
            // Vietnamobile
            "052", "056", "058", "092" -> "Vietnamobile"
            // Gmobile
            "059", "099" -> "Gmobile"
            // Reddi (Indochina Telecom)
            "055" -> "Reddi"
            // Itelecom / Wintel
            "087" -> "Itelecom"
            else -> null // Không xác định được nhà mạng
        }
    }

    fun areUsersModeCompatible(u1: User, u2: User): Boolean {
        val u1Mode = u1.callMode
        val u2Mode = u2.callMode
        if (u1Mode == Constants.CALL_MODE_CALL_ONLY && u2Mode == Constants.CALL_MODE_CALL_ONLY) return false
        if (u1Mode == Constants.CALL_MODE_RECEIVE_ONLY && u2Mode == Constants.CALL_MODE_RECEIVE_ONLY) return false
        return true
    }

    fun isSameCarrierPair(u1: User, u2: User): Boolean {
        val c1 = getCarrier(u1.phone)
        val c2 = getCarrier(u2.phone)
        return c1 != null && c1 == c2
    }

    fun areUsersCompatible(u1: User, u2: User): Boolean {
        return areUsersModeCompatible(u1, u2)
    }
    fun countCompatiblePairs(users: List<User>): Int {
        var count = 0
        for (i in 0 until users.size) {
            for (j in i + 1 until users.size) {
                if (areUsersCompatible(users[i], users[j])) {
                    count++
                }
            }
        }
        return count
    }
}

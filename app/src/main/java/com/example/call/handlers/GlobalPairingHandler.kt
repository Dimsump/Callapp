package com.example.call.handlers

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.call.AuthRepository
import com.example.call.Constants
import com.example.call.models.User

class GlobalPairingHandler(
    private val repository: AuthRepository,
    private val executor: PairingExecutor,
    private val onLog: (String) -> Unit
) {
    private var globalPairingHandler: Handler? = null
    private var globalPairingRunnable: Runnable? = null

    var isEnabled: Boolean = false
        private set

    /** PairHealthMonitor - used for Case 2 checks before starting a new cycle. */
    var healthMonitor: PairHealthMonitor? = null

    /** Last Case 2 trigger time, used as a cooldown to avoid repeated firing. */
    private var lastCase2CheckTime = 0L
    private val CASE2_COOLDOWN_MS = 20_000L

    private fun buildCandidatePairs(
        availableUsers: List<User>,
        history: Set<String>,
        historyPartners: Map<String, Set<String>>,
        compatibilityCache: MutableMap<String, Boolean>
    ): List<Pair<User, User>> {
        val preferredCandidates = mutableListOf<Pair<User, User>>()
        val fallbackSameCarrierCandidates = mutableListOf<Pair<User, User>>()
        for (i in 0 until availableUsers.size) {
            for (j in i + 1 until availableUsers.size) {
                val u1 = availableUsers[i]
                val u2 = availableUsers[j]
                val pairKey = executor.getPairKey(u1, u2)
                if (pairKey in history) continue
                if (u2.phone in (historyPartners[u1.phone] ?: emptySet())) continue
                if (u1.phone in (historyPartners[u2.phone] ?: emptySet())) continue
                val compatible = compatibilityCache.getOrPut(pairKey) {
                    executor.areUsersModeCompatible(u1, u2)
                }
                if (!compatible) continue
                val sameCarrier = executor.isSameCarrierPair(u1, u2)
                if (Constants.BLOCK_SAME_CARRIER && sameCarrier) {
                    fallbackSameCarrierCandidates.add(u1 to u2)
                } else {
                    preferredCandidates.add(u1 to u2)
                }
            }
        }
        preferredCandidates.shuffle()
        fallbackSameCarrierCandidates.shuffle()
        return preferredCandidates + fallbackSameCarrierCandidates
    }

    private fun selectUniquePairs(
        candidates: List<Pair<User, User>>,
        maxPairs: Int
    ): List<Pair<User, User>> {
        val selected = mutableListOf<Pair<User, User>>()
        val usedPhones = mutableSetOf<String>()
        for ((u1, u2) in candidates) {
            if (u1.phone in usedPhones || u2.phone in usedPhones) continue
            selected.add(u1 to u2)
            usedPhones.add(u1.phone)
            usedPhones.add(u2.phone)
            if (selected.size >= maxPairs) break
        }
        return selected
    }

    private fun countRemainingUnseenPairs(
        availableUsers: List<User>,
        history: Set<String>,
        historyPartners: Map<String, Set<String>>,
        compatibilityCache: MutableMap<String, Boolean>
    ): Int {
        var count = 0
        for (i in 0 until availableUsers.size) {
            for (j in i + 1 until availableUsers.size) {
                val u1 = availableUsers[i]
                val u2 = availableUsers[j]
                val pairKey = executor.getPairKey(u1, u2)
                if (pairKey in history) continue
                if (u2.phone in (historyPartners[u1.phone] ?: emptySet())) continue
                if (u1.phone in (historyPartners[u2.phone] ?: emptySet())) continue
                val compatible = compatibilityCache.getOrPut(pairKey) {
                    executor.areUsersModeCompatible(u1, u2)
                }
                if (!compatible) continue
                count++
            }
        }
        return count
    }

    private fun buildHistoryPartnerMap(history: Set<String>): Map<String, Set<String>> {
        val partners = mutableMapOf<String, MutableSet<String>>()
        history.forEach { pairKey ->
            val phones = pairKey.split("_", limit = 2)
            if (phones.size != 2) return@forEach
            partners.getOrPut(phones[0]) { mutableSetOf() }.add(phones[1])
            partners.getOrPut(phones[1]) { mutableSetOf() }.add(phones[0])
        }
        return partners
    }

    private fun ensureUniqueUsersInBatch(
        candidates: List<Pair<User, User>>,
        maxPairs: Int,
        scopeLabel: String
    ): List<Pair<User, User>> {
        val filtered = mutableListOf<Pair<User, User>>()
        val usedPhones = mutableSetOf<String>()
        candidates.forEach { (u1, u2) ->
            if (u1.phone in usedPhones || u2.phone in usedPhones) {
                Log.w(
                    "GlobalPairingHandler",
                    "Skipping duplicate-user pair in $scopeLabel batch and trying next candidate: ${u1.phone}_${u2.phone}"
                )
                return@forEach
            }
            filtered.add(u1 to u2)
            usedPhones.add(u1.phone)
            usedPhones.add(u2.phone)
            if (filtered.size >= maxPairs) return@forEach
        }
        return filtered
    }

    fun startGlobalAutoPairingWatcher(isControllerProvider: () -> Boolean) {
        if (globalPairingHandler != null) return
        Log.d("GlobalPairingHandler", "Starting Global Watcher")
        onLog("Bắt đầu ghép cặp toàn cục")

        isEnabled = true

        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            override fun run() {
                repository.getGlobalAutoPairingEnabled { enabled ->
                    if (enabled) {
                        if (isControllerProvider()) {
                            val nextCheck = System.currentTimeMillis() + 60000
                            repository.setGlobalNextPairingCheckTs(nextCheck)
                            runGlobalAutoPairing(isControllerProvider)
                        } else {
                            Log.d("GlobalPairingHandler", "Skipping global pairing - not controller")
                        }
                        handler.postDelayed(this, 60000)
                    } else {
                        stopGlobalAutoPairingWatcher()
                    }
                }
            }
        }
        globalPairingHandler = handler
        globalPairingRunnable = runnable
        handler.postDelayed(runnable, 5000)
    }

    fun stopGlobalAutoPairingWatcher() {
        globalPairingRunnable?.let { globalPairingHandler?.removeCallbacks(it) }
        globalPairingHandler = null
        globalPairingRunnable = null
        isEnabled = false

        if (executor.reservedPhones.isNotEmpty()) {
            executor.reservedPhones.clear()
            Log.d("GlobalPairingHandler", "Cleared all local reserved phones due to global watcher stop")
        }
        Log.d("GlobalPairingHandler", "Stopped Global Watcher")
        onLog("Đã dừng ghép cặp toàn cục")
    }

    fun runGlobalAutoPairing(isControllerProvider: () -> Boolean) {
        repository.getAllUsers { users ->
            processGlobalPairing(users, isControllerProvider)
        }
    }

    private fun processGlobalPairing(allUsers: List<User>, isControllerProvider: () -> Boolean, isRetry: Boolean = false) {
        executor.cleanupStalePairs(allUsers)

        try {
            Log.d("GlobalPairingHandler", "processGlobalPairing: total_users=${allUsers.size}")
        } catch (_: Exception) {}

        val usersOnly = allUsers.filter { it.role == "user" }
        Log.d("GlobalPairingHandler", "usersOnly=${usersOnly.size}")

        // --- NEW: Wait for all current pairs to dissolve before starting a new batch check ---
        val pairedUsers = usersOnly.filter { it.currentPartner.isNotEmpty() }
        if (pairedUsers.isNotEmpty()) {
            val count = pairedUsers.size
            Log.d("GlobalPairingHandler", "Waiting for $count users to dissolve before starting new global batch check")
            onLog("Hệ thống đang chờ $count máy giải tán...")
            return
        }
        // ------------------------------------------------------------------------------------

        if (usersOnly.size < 2) return

        val totalActiveUsers = usersOnly.count { !it.disconnected && (it.status_paring || it.currentPartner.isNotEmpty()) }
        Log.d("GlobalPairingHandler", "totalActiveUsers=$totalActiveUsers")
        if (isEnabled && totalActiveUsers <= 1) {
            if (isRetry) {
                Log.w("GlobalPairingHandler", "Already retried pairing check, but still not enough active users. Aborting.")
                return
            }
            repository.getReadyUsersDirect { freshReady ->
                val freshReadyPhones = freshReady.map { it.phone }.toSet()
                val extraPairedCount = usersOnly.count {
                    it.currentPartner.isNotEmpty() && !it.disconnected && it.phone !in freshReadyPhones
                }
                val totalFreshActive = freshReady.size + extraPairedCount
                if (totalFreshActive <= 1) {
                    Log.w("GlobalPairingHandler", "Fresh check confirms not enough active users ($totalFreshActive), disabling global pairing")
                    onLog("AUTO_DISABLE_NOT_ENOUGH_USERS")
                    repository.performToggleGlobalAutoPairing(false)
                } else {
                    Log.i("GlobalPairingHandler", "Fresh check found $totalFreshActive active users (${freshReady.size} ready + $extraPairedCount paired) - proceeding with pairing")
                    val freshMap = freshReady.associateBy { it.phone }
                    val updatedUsers = allUsers.map { old -> freshMap[old.phone] ?: old }
                    processGlobalPairing(updatedUsers, isControllerProvider, isRetry = true)
                }
            }
            return
        }

        val excludedReasons = mutableMapOf<String, MutableList<String>>()
        val available = usersOnly.filter { u ->
            val reasons = mutableListOf<String>()
            if (u.currentPartner.isNotEmpty()) reasons.add("paired")
            if (u.phone in executor.reservedPhones) reasons.add("reserved")
            if (!u.status_paring) reasons.add("not_ready")
            if (u.disconnected) reasons.add("disconnected")
            if (u.insufficientBalance && !u.alwaysPairZeroBalance) reasons.add("insufficient_balance")
            if (u.accountBalance < Constants.MIN_BALANCE_THRESHOLD && !u.alwaysPairZeroBalance) reasons.add("low_balance")
            if (reasons.isNotEmpty()) {
                excludedReasons[u.phone] = reasons
                false
            } else {
                // Final safety check: must be online and have balance
                !u.disconnected && (u.accountBalance >= Constants.MIN_BALANCE_THRESHOLD || u.alwaysPairZeroBalance)
            }
        }.toMutableList()
        Log.d("GlobalPairingHandler", "available_for_pairing=${available.size} reserved=${executor.reservedPhones.size}")

        val maxPairs = Constants.MAX_CONCURRENT_PAIRS

        repository.getGlobalHistory { history ->
            val continuePairing: (MutableList<User>) -> Unit = { finalAvailable ->
                val historySet = history.toSet()
                val historyPartners = buildHistoryPartnerMap(historySet)
                val compatibilityCache = mutableMapOf<String, Boolean>()
                val remainingUnseenPairs = countRemainingUnseenPairs(finalAvailable, historySet, historyPartners, compatibilityCache)
                
                val candidates = buildCandidatePairs(finalAvailable.shuffled(), historySet, historyPartners, compatibilityCache)
                val pairsToProcess = ensureUniqueUsersInBatch(
                    selectUniquePairs(candidates, candidates.size),
                    maxPairs,
                    "global"
                )

                pairsToProcess.forEach { (u1, u2) ->
                    executor.reservedPhones.add(u1.phone)
                    executor.reservedPhones.add(u2.phone)
                }

                Log.d("GlobalPairingHandler", "pairsToProcess=${pairsToProcess.size}/${maxPairs} (batch limit) history_size=${history.size}, remainingUnseenPairs=$remainingUnseenPairs")
                onLog("Ghép cap: ${pairsToProcess.size}/${maxPairs} trong history=${history.size}, con $remainingUnseenPairs cap chua thu")
                
                if (pairsToProcess.isEmpty()) {
                    val anyActivePairing = usersOnly.any { it.currentPartner.isNotEmpty() }
                    Log.d("GlobalPairingHandler", "No more pairs to try (remainingUnseen=$remainingUnseenPairs, anyActive=$anyActivePairing)")
                    onLog("Khong con cap nao de thu: remaining=$remainingUnseenPairs, anyActive=$anyActivePairing")

                    if (remainingUnseenPairs == 0 && !anyActivePairing) {
                        repository.resetGlobalHistory()
                        Log.i("GlobalPairingHandler", "Completed one global pairing cycle. Starting a new cycle")
                        onLog("Hoan thanh 1 vong ghep cap. Dang khoi dong lai...")

                        val monitor = healthMonitor
                        val case2CooldownOk = System.currentTimeMillis() - lastCase2CheckTime > CASE2_COOLDOWN_MS
                        if (monitor != null && case2CooldownOk) {
                            lastCase2CheckTime = System.currentTimeMillis()
                            Log.d("GlobalPairingHandler", "CASE 2: End of cycle, running health check before re-pair")
                            onLog("CASE 2: Kiem tra sau khi hoan thanh 1 vong (history=${history.size})")
                            repository.performToggleGlobalAutoPairing(false)
                            monitor.checkUsersBeforeNewPairing("global", "", historyEmpty = false) { validUsers ->
                                if (validUsers.size >= 2) {
                                    normalizeCase2QualifiedUsers(validUsers)
                                    Log.d("GlobalPairingHandler", "CASE 2: ${validUsers.size} users passed, enabling global pairing again")
                                    repository.performToggleGlobalAutoPairing(true)
                                } else {
                                    Log.d("GlobalPairingHandler", "CASE 2: not enough qualified users (${validUsers.size}), stopping")
                                    onLog("Khong du thiet bi dat yeu cau de ghep cap moi")
                                }
                            }
                        } else {
                            Log.d("GlobalPairingHandler", "CASE 2: skipping health check (cooldown/no monitor), triggering directly")
                            repository.performToggleGlobalAutoPairing(false)
                            val intent = android.content.Intent("com.example.call.admin.ACTION_PAIRING_CYCLE_COMPLETE")
                            intent.putExtra("cycle_scope", "system")
                            intent.setPackage(repository.context.packageName)
                            repository.context.sendBroadcast(intent)
                        }
                    } else if (!anyActivePairing) {
                        Log.d("GlobalPairingHandler", "No batch selected, remainingUnseenPairs=$remainingUnseenPairs so history is kept")
                    }
                } else {
                    Log.d("GlobalPairingHandler", "Pairing ${pairsToProcess.size} pairs in batch (history=${history.size}) - serialize mode")
                    val serialHandler = Handler(Looper.getMainLooper())
                    pairsToProcess.forEachIndexed { index, (u1, u2) ->
                        val pairKey = executor.getPairKey(u1, u2)
                        val delayMs = index * 1500L
                        serialHandler.postDelayed({
                            Log.d("GlobalPairingHandler", "Attempting centralized reservation for pair=$pairKey phones=${u1.phone},${u2.phone} (delay=${delayMs}ms)")
                            repository.tryReserveUsersCentralized(listOf(u1.phone, u2.phone), pairKey) { reserved, err ->
                                if (reserved) {
                                    executor.reservedPhones.add(u1.phone)
                                    executor.reservedPhones.add(u2.phone)
                                    Log.d("GlobalPairingHandler", "Reservation SUCCESS for $pairKey")
                                    executor.executePairing(
                                        u1, u2,
                                        isGlobal = true,
                                        isGlobalEnabledLocally = { isEnabled },
                                        isGroupEnabledLocally = { false }
                                    )
                                } else {
                                    Log.w("GlobalPairingHandler", "Reservation FAILED for $pairKey err=$err")
                                }
                            }
                        }, delayMs)
                    }
                }
            }

            // Logic "Chỉ check khi History chưa trống và vẫn còn tổ hợp" (Verify physically before pairing mid-cycle)
            val historySet = history.toSet()
            val historyPartners = buildHistoryPartnerMap(historySet)
            val compatibilityCache = mutableMapOf<String, Boolean>()
            val currentRemainingUnseen = countRemainingUnseenPairs(available, historySet, historyPartners, compatibilityCache)

            val monitor = healthMonitor
            if (history.isNotEmpty() && currentRemainingUnseen > 0 && monitor != null) {
                Log.d("GlobalPairingHandler", "Mid-cycle check: history not empty and combos left ($currentRemainingUnseen). Running physical ping...")
                onLog("Đang kiểm tra online/số dư trước khi ghép (mid-cycle)...")
                monitor.checkUsersBeforeNewPairing("global", "", historyEmpty = false) { validUsers ->
                    val validPhones = validUsers.map { it.phone }.toSet()
                    val physicallyAvailable = available.filter { it.phone in validPhones }.toMutableList()
                    if (physicallyAvailable.size < 2) {
                        Log.w("GlobalPairingHandler", "Mid-cycle check passed only ${physicallyAvailable.size} users. Skipping tick.")
                        onLog("Kiểm tra xác thực: không đủ máy khả dụng mạng thực tế")
                        return@checkUsersBeforeNewPairing
                    }
                    continuePairing(physicallyAvailable)
                }
            } else {
                // First batch (history empty) or End of cycle (0 remaining), we trust the ready list and proceed directly
                continuePairing(available)
            }
        }
    }

    private fun normalizeCase2QualifiedUsers(validUsers: List<User>) {
        validUsers.forEach { u ->
            try {
                repository.updateDisconnected(u.phone, false)
                repository.updateUserStatusParing(u.phone, true)
            } catch (_: Exception) {}
        }
        Log.d("GlobalPairingHandler", "CASE 2: normalized readiness for ${validUsers.size} qualified users")
    }
}

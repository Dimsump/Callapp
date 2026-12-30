package com.example.call.handlers

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.call.AuthRepository
import com.example.call.Constants
import com.example.call.models.User
import java.util.concurrent.ConcurrentHashMap

class PairHealthMonitor(
    private val repository: AuthRepository,
    private val onLog: (String) -> Unit
) {
    companion object {
        private const val TAG = "PairHealthMonitor"
        // STATUS_CHECK on clients also performs a USSD balance check that can
        // legitimately take close to 25s. Keep admin-side evaluation above that.
        const val PING_CHECK_DURATION_MS = 26500L
        private const val CASE5_PING_CHECK_DURATION_MS = 26000L
        private const val RECEIVER_IDLE_TIMEOUT_MS = 23000L
        private const val RECEIVER_RECEIVING_TIMEOUT_MS = 23000L
        // ⚠️ Must be >= PING_CHECK_DURATION_MS to allow Case 1 pre-recall check to complete before flagging as stuck
        // Case 1 pre-recall check takes 26.5s, so waiting_recall timeout must be longer to avoid false dissolution
        private const val RECEIVER_WAITING_RECALL_TIMEOUT_MS = 45000L
        private const val BOTH_IDLE_TIMEOUT_MS = 25000L
        private const val MONITOR_INTERVAL_MS = 10000L
    }

    private val activeChecks = ConcurrentHashMap.newKeySet<String>()
    private val case3RetryCount = ConcurrentHashMap<String, Int>()

    private var monitorHandler: Handler? = null
    private var monitorRunnable: Runnable? = null
    private var isMonitoring = false

    private val checkHandler = Handler(Looper.getMainLooper())

    var onDissolvePair: ((phone1: String, phone2: String, reason: String) -> Unit)? = null
    var onRetryPairing: ((phone1: String, phone2: String) -> Unit)? = null
    var isSystemActiveProvider: () -> Boolean = { false }
    var onPostDissolutionVerificationComplete: ((scope: String, groupId: String) -> Unit)? = null

    fun checkPairBeforeRecall(phone1: String, phone2: String, onResult: (Boolean) -> Unit) {
        val pairKey = getPairKey(phone1, phone2)
        Log.d(TAG, "CASE 1: start pre-recall check for $phone1 <-> $phone2")
        onLog("Kiem tra online/so du truoc khi goi lai: $phone1 <-> $phone2")

        if (activeChecks.contains(pairKey)) {
            Log.d(TAG, "CASE 1: pair $pairKey is already being checked - ignoring duplicate trigger")
            return
        }

        activeChecks.add(pairKey)
        executePairCheck(phone1, phone2, "pre_recall") { passed ->
            // Add to active set to prevent Case 6 (idle check) from dissolving the pair while the check is in progress.
            // Fix: Increase delay to 60s to ensure it covers the ping duration (~26.5s) and the subsequent recall-transition window.
            checkHandler.postDelayed({ activeChecks.remove(pairKey) }, 35000L)
            
            if (passed) {
                Log.d(TAG, "CASE 1: pair $phone1 <-> $phone2 passed")
                onLog("Cap $phone1 <-> $phone2 dat kiem tra -> goi lai")
            } else {
                Log.d(TAG, "CASE 1: pair $phone1 <-> $phone2 failed, dissolving")
                onLog("Cap $phone1 <-> $phone2 khong dat kiem tra -> giai tan")
                onDissolvePair?.invoke(phone1, phone2, "pre_recall_failed")
            }
            onResult(passed)
        }
    }

    fun checkUsersBeforeNewPairing(
        scope: String,
        groupId: String = "",
        historyEmpty: Boolean,
        onResult: (validUsers: List<User>) -> Unit
    ) {
        if (historyEmpty) {
            Log.d(TAG, "CASE 2: skipped because history is empty")
            onResult(emptyList())
            return
        }

        Log.d(TAG, "CASE 2: start post-cycle check for scope=$scope, groupId=$groupId")
        onLog("Kiem tra online/so du truoc khi ghep cap moi ($scope)")

        repository.getAllUsers { allUsers ->
            val eligibleUsers = when (scope) {
                "group" -> allUsers.filter { it.role == "user" && it.groupId == groupId && !it.disconnected }
                else -> allUsers.filter { it.role == "user" && !it.disconnected }
            }

            val eligiblePhones = eligibleUsers.map { it.phone }
            if (eligiblePhones.size < 2) {
                Log.d(TAG, "CASE 2: not enough users to check (${eligiblePhones.size})")
                onResult(emptyList())
                return@getAllUsers
            }

            // Exclude users in "waiting_recall" or already paired from the ping sweep.
            // These users are mid-way through their own Case 1 health check — resetting their
            // status_paring here would corrupt that check and cause premature pair dissolution.
            val phonesToPing = eligibleUsers
                .filter { u -> u.status != "waiting_recall" && u.currentPartner.isEmpty() }
                .map { it.phone }

            if (phonesToPing.size < 2) {
                Log.d(TAG, "CASE 2: after excluding waiting_recall/paired, only ${phonesToPing.size} pingable users, skipping reset")
                // Still return the full eligible set from DB after delay so pairing can proceed
                checkHandler.postDelayed({
                    repository.getReadyUsersDirect { readyUsers ->
                        val readyWaiters = when (scope) {
                            "group" -> readyUsers.filter { it.groupId == groupId }
                            else -> readyUsers
                        }
                        val readyPhones = readyWaiters.map { it.phone }.toSet()
                        eligibleUsers.filter { it.phone !in readyPhones }.forEach { repository.updateDisconnected(it.phone, true) }
                        val validUsers = readyWaiters.filter { user ->
                            val hasBalance = user.accountBalance >= Constants.MIN_BALANCE_THRESHOLD || user.alwaysPairZeroBalance
                            if (!hasBalance) {
                                repository.updateInsufficientBalance(user.phone, true)
                                repository.updateUserStatusParing(user.phone, false)
                            }
                            hasBalance
                        }
                        Log.d(TAG, "CASE 2: result ${validUsers.size}/${eligiblePhones.size} (online=${readyWaiters.size}) [no-reset path]")
                        onResult(validUsers)
                    }
                }, PING_CHECK_DURATION_MS)
                return@getAllUsers
            }

            Log.d(TAG, "CASE 2: pinging ${phonesToPing.size}/${eligiblePhones.size} users (excluded ${eligiblePhones.size - phonesToPing.size} waiting_recall/paired)")
            repository.batchResetStatusParing(phonesToPing) {
                repository.sendStatusCheckToUsers(phonesToPing)
            }

            val startIntent = android.content.Intent(Constants.ACTION_OFFLINE_CHECK_STARTED)
            startIntent.putExtra(Constants.EXTRA_CHECK_SCOPE, scope)
            startIntent.putExtra(Constants.EXTRA_CHECK_GROUP_ID, groupId)
            repository.context.sendBroadcast(startIntent)

            checkHandler.postDelayed({
                repository.getReadyUsersDirect { readyUsers ->
                    // 1. Get ready users for specified scope (only those with status_paring = 1)
                    val readyWaiters = when (scope) {
                        "group" -> readyUsers.filter { it.groupId == groupId }
                        else -> readyUsers
                    }

                    // 2. Identify and sink disconnected users (only among those we actually pinged)
                    val readyPhones = readyWaiters.map { it.phone }.toSet()
                    eligibleUsers
                        .filter { it.phone in phonesToPing && it.phone !in readyPhones }
                        .forEach { repository.updateDisconnected(it.phone, true) }

                    // 3. Final filter for balance logic
                    val validUsers = readyWaiters.filter { user ->
                        val hasBalance = user.accountBalance >= Constants.MIN_BALANCE_THRESHOLD || user.alwaysPairZeroBalance
                        if (!hasBalance) {
                            Log.d(TAG, "User ${user.phone} has no balance (<${Constants.MIN_BALANCE_THRESHOLD}), removing from pairing queue")
                            repository.updateInsufficientBalance(user.phone, true)
                            repository.updateUserStatusParing(user.phone, false)
                            false
                        } else {
                            true
                        }
                    }

                    Log.d(TAG, "CASE 2: result ${validUsers.size}/${eligiblePhones.size} (online=${readyWaiters.size})")
                    onLog("Kiem tra online (${readyWaiters.size}) - So du hop le (${validUsers.size})")
                    onResult(validUsers)
                }
            }, PING_CHECK_DURATION_MS)
        }
    }

    fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true
        Log.d(TAG, "▶ Bắt đầu giám sát sức khỏe cặp ghép (interval=${MONITOR_INTERVAL_MS}ms)")

        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            override fun run() {
                Log.d(TAG, "✓ Monitor loop tick (isMonitoring=$isMonitoring, isSystemActive=${isSystemActiveProvider()})")
                if (!isMonitoring) {
                    Log.d(TAG, "  Monitoring stopped, exiting loop")
                    return
                }
                if (isSystemActiveProvider()) {
                    Log.d(TAG, "  System is ACTIVE, scanning pairs...")
                    scanActivePairs()
                } else {
                    Log.d(TAG, "  System is INACTIVE, skipping scan")
                }
                handler.postDelayed(this, MONITOR_INTERVAL_MS)
            }
        }
        monitorHandler = handler
        monitorRunnable = runnable
        handler.postDelayed(runnable, MONITOR_INTERVAL_MS)
        Log.d(TAG, "  Monitor loop scheduled with ${MONITOR_INTERVAL_MS}ms delay")
    }

    fun stopMonitoring() {
        isMonitoring = false
        monitorRunnable?.let { monitorHandler?.removeCallbacks(it) }
        monitorHandler = null
        monitorRunnable = null
        activeChecks.clear()
        Log.d(TAG, "Stop pair health monitoring")
    }

    private fun scanActivePairs() {
        repository.getAllUsers { allUsers ->
            val users = allUsers.filter { it.role == "user" }
            val paired = users.filter { it.currentPartner.isNotEmpty() }
            
            Log.d(TAG, "▶ scanActivePairs: total_users=${users.size}, paired=${paired.size}, isSystemActive=${isSystemActiveProvider()}")
            
            if (paired.isEmpty()) {
                Log.d(TAG, "  No paired users found, skipping case checks")
                return@getAllUsers
            }

            val now = System.currentTimeMillis()
            val userMap = users.associateBy { it.phone }
            val processed = mutableSetOf<String>()

            for (user in paired) {
                val partner = userMap[user.currentPartner]
                if (partner == null) {
                    Log.d(TAG, "  Partner not found for ${user.phone} -> ${user.currentPartner}, skipping")
                    continue
                }
                val pairKey = getPairKey(user.phone, partner.phone)
                if (pairKey in processed) {
                    continue
                }
                if (pairKey in activeChecks) {
                    Log.d(TAG, "  Pair $pairKey already in active checks, skipping")
                    continue
                }
                processed.add(pairKey)

                Log.d(TAG, "  Checking pair: ${user.phone} (${user.status}) <-> ${partner.phone} (${partner.status})")
                checkCase3(user, partner, now)
                checkCase3(partner, user, now)

                checkCase4(user, partner, now)
                checkCase4(partner, user, now)

                checkCase5(user, partner, now)
                checkCase5(partner, user, now)

                checkCase6(user, partner, now)
            }
        }
    }

    private fun checkCase3(caller: User, receiver: User, now: Long) {
        if (caller.status != "calling" || receiver.status != "idle") {
            Log.d(TAG, "CASE 3 (skip): ${caller.phone} status=${caller.status} != 'calling' OR ${receiver.phone} status=${receiver.status} != 'idle'")
            return
        }
        if (caller.currentPartner != receiver.phone) return

        val callerStatusAge = now - caller.statusTimestamp
        if (callerStatusAge < RECEIVER_IDLE_TIMEOUT_MS) {
            Log.d(TAG, "CASE 3 (not yet): ${caller.phone} calling for ${callerStatusAge / 1000}s (threshold=${RECEIVER_IDLE_TIMEOUT_MS / 1000}s)")
            return
        }

        val pairKey = getPairKey(caller.phone, receiver.phone)
        if (activeChecks.contains(pairKey)) return

        Log.d(TAG, "CASE 3: ${caller.phone} calling while ${receiver.phone} idle for ${callerStatusAge / 1000}s")
        onLog("Phat hien anomaly: ${caller.phone} calling nhung ${receiver.phone} idle ${callerStatusAge / 1000}s")

        activeChecks.add(pairKey)
        executePairCheck(caller.phone, receiver.phone, "idle_timeout") { passed ->
            activeChecks.remove(pairKey)
            if (passed) {
                val retryCount = case3RetryCount.getOrDefault(pairKey, 0)
                if (retryCount == 0) {
                    // ⚠️ DO NOT RETRY if receiver is already in waiting_recall status
                    // User is already waiting for a recall, don't start new call sequence
                    repository.getUser(receiver.phone) { user ->
                        if (user?.status == "waiting_recall") {
                            Log.d(TAG, "CASE 3: Receiver ${receiver.phone} is in waiting_recall, NOT retrying, dissolving instead")
                            onLog("Case 3: ${receiver.phone} dang cho goi lai, khong the retry -> giai tan")
                            case3RetryCount.remove(pairKey)
                            onDissolvePair?.invoke(caller.phone, receiver.phone, "idle_timeout_receiver_waiting_recall")
                        } else {
                            Log.d(TAG, "CASE 3: pair passed, retrying call once")
                            onLog("Case 3: ${caller.phone} <-> ${receiver.phone} dat -> retry lan 1")
                            case3RetryCount[pairKey] = 1
                            onRetryPairing?.invoke(caller.phone, receiver.phone)
                        }
                    }
                } else {
                    Log.d(TAG, "CASE 3: already retried once, dissolving")
                    onLog("Case 3: ${caller.phone} <-> ${receiver.phone} da retry, van loi -> giai tan")
                    case3RetryCount.remove(pairKey)
                    onDissolvePair?.invoke(caller.phone, receiver.phone, "idle_timeout_retry_failed")
                }
            } else {
                Log.d(TAG, "CASE 3: pair failed check, dissolving")
                onLog("Case 3: giai tan ${caller.phone} <-> ${receiver.phone}")
                case3RetryCount.remove(pairKey)
                onDissolvePair?.invoke(caller.phone, receiver.phone, "idle_timeout_failed")
            }
        }
    }

    fun clearCase3RetryCount(phone1: String, phone2: String) {
        case3RetryCount.remove(getPairKey(phone1, phone2))
    }

    private fun checkCase4(user: User, partner: User, now: Long) {
        if (user.status != "receiving") return
        if (user.currentPartner != partner.phone) return

        val statusAge = now - user.statusTimestamp
        if (statusAge < RECEIVER_RECEIVING_TIMEOUT_MS) return

        val pairKey = getPairKey(user.phone, partner.phone)
        if (activeChecks.contains(pairKey)) return

        Log.d(TAG, "CASE 4: ${user.phone} stuck in receiving for ${statusAge / 1000}s")
        onLog("Phat hien: ${user.phone} ket receiving ${statusAge / 1000}s")

        activeChecks.add(pairKey)
        executeSingleUserCheck(user.phone, "receiving_stuck") { passed ->
            activeChecks.remove(pairKey)
            if (!passed) {
                Log.d(TAG, "CASE 4: user failed check, dissolving")
                onLog("Case 4: ${user.phone} khong dat -> giai tan")
                onDissolvePair?.invoke(user.phone, partner.phone, "receiving_stuck_failed")
            } else {
                Log.d(TAG, "CASE 4: user passed but still stuck, dissolving")
                onLog("Case 4: ${user.phone} dat nhung ket -> giai tan")
                onDissolvePair?.invoke(user.phone, partner.phone, "receiving_stuck_timeout")
            }
        }
    }

    private fun checkCase5(user: User, partner: User, now: Long) {
        if (user.status != "waiting_recall") return
        if (user.currentPartner != partner.phone) return

        // If the user's scheduled recall timestamp is still in the future, the recall
        // pipeline is on-track — do NOT dissolve regardless of how long they've been waiting.
        if (user.recallTimestamp > now) {
            Log.d(TAG, "CASE 5 (skip): ${user.phone} recallTimestamp still in future (${(user.recallTimestamp - now) / 1000}s left)")
            return
        }

        val statusAge = now - user.statusTimestamp
        if (statusAge < RECEIVER_WAITING_RECALL_TIMEOUT_MS) return

        val pairKey = getPairKey(user.phone, partner.phone)
        if (activeChecks.contains(pairKey)) return

        Log.d(TAG, "CASE 5: ${user.phone} stuck in waiting_recall for ${statusAge / 1000}s")
        onLog("Phat hien: ${user.phone} ket waiting_recall ${statusAge / 1000}s")

        activeChecks.add(pairKey)
        executePairCheck(user.phone, partner.phone, "waiting_recall_stuck", CASE5_PING_CHECK_DURATION_MS) { passed ->
            activeChecks.remove(pairKey)
            if (!passed) {
                Log.d(TAG, "CASE 5: pair failed check, dissolving")
                onLog("Case 5: giai tan ${user.phone} <-> ${partner.phone}")
                onDissolvePair?.invoke(user.phone, partner.phone, "waiting_recall_stuck_failed")
            } else {
                Log.d(TAG, "CASE 5: pair passed but still stuck, dissolving")
                onLog("Case 5: ${user.phone} dat nhung ket -> giai tan")
                onDissolvePair?.invoke(user.phone, partner.phone, "waiting_recall_stuck_timeout")
            }
        }
    }

    private fun checkCase6(user: User, partner: User, now: Long) {
        if (user.currentPartner != partner.phone || partner.currentPartner != user.phone) return
        // If either side is waiting for a recall or has a future recall timestamp,
        // do not dissolve the pair while the recall pipeline is still active.
        if (user.status == "waiting_recall" || partner.status == "waiting_recall") return
        if (user.recallTimestamp > now || partner.recallTimestamp > now) return
        // Skip if either user has passed a recent health check (status_paring = true)
        // or is currently in the 'vulnerable' window between health check and waiting_recall.
        if (user.status != "idle" || partner.status != "idle" || user.status_paring || partner.status_paring) return

        val userIdleAge = now - user.statusTimestamp
        val partnerIdleAge = now - partner.statusTimestamp
        if (userIdleAge <= BOTH_IDLE_TIMEOUT_MS || partnerIdleAge <= BOTH_IDLE_TIMEOUT_MS) return

        val pairKey = getPairKey(user.phone, partner.phone)
        if (activeChecks.contains(pairKey)) return

        Log.d(
            TAG,
            "CASE 6: ${user.phone} <-> ${partner.phone} both idle too long " +
                "(u1=${userIdleAge / 1000}s, u2=${partnerIdleAge / 1000}s), dissolving"
        )
        onLog("Case 6: ${user.phone} <-> ${partner.phone} cung idle qua 25s -> giai tan")
        onDissolvePair?.invoke(user.phone, partner.phone, "both_idle_timeout")
    }

    private fun executePairCheck(
        phone1: String,
        phone2: String,
        checkType: String,
        pingDurationMs: Long = PING_CHECK_DURATION_MS,
        onResult: (Boolean) -> Unit
    ) {
        val phones = listOf(phone1, phone2)
        Log.d(TAG, "[$checkType] sending health-check ping to $phone1 and $phone2, timeout=${pingDurationMs}ms")

        repository.batchResetStatusParing(phones) {
            repository.sendStatusCheckToUsers(phones)
        }

        checkHandler.postDelayed({
            repository.getUser(phone1, forceRefresh = true) { user1 ->
                repository.getUser(phone2, forceRefresh = true) { user2 ->
                    val result1 = evaluateUser(user1, phone1, checkType)
                    val result2 = evaluateUser(user2, phone2, checkType)
                    val bothPassed = result1 && result2
                    Log.d(TAG, "[$checkType] result: $phone1=$result1, $phone2=$result2 -> both=$bothPassed")
                    onResult(bothPassed)
                }
            }
        }, pingDurationMs)
    }

    private fun executeSingleUserCheck(
        phone: String,
        checkType: String,
        onResult: (Boolean) -> Unit
    ) {
        Log.d(TAG, "[$checkType] sending health-check ping to $phone")

        repository.batchResetStatusParing(listOf(phone)) {
            repository.sendStatusCheckToUsers(listOf(phone))
        }

        checkHandler.postDelayed({
            repository.getUser(phone, forceRefresh = true) { user ->
                val passed = evaluateUser(user, phone, checkType)
                Log.d(TAG, "[$checkType] result for $phone -> $passed")
                onResult(passed)
            }
        }, PING_CHECK_DURATION_MS)
    }

    private fun evaluateUser(user: User?, phone: String, checkType: String): Boolean {
        if (user == null) {
            Log.d(TAG, "[$checkType] $phone: user is null")
            return false
        }

        if (!user.status_paring) {
            Log.d(TAG, "[$checkType] $phone: status_paring=false, marking disconnected")
            repository.updateDisconnected(phone, true)
            return false
        }

        if (user.disconnected) {
            Log.d(TAG, "[$checkType] $phone: user replied, clearing stale disconnected flag")
            repository.updateDisconnected(phone, false)
        }

        if (user.accountBalance < Constants.MIN_BALANCE_THRESHOLD && !user.alwaysPairZeroBalance) {
            Log.d(TAG, "[$checkType] $phone: balance < ${Constants.MIN_BALANCE_THRESHOLD} and alwaysPairZeroBalance=false")
            repository.updateInsufficientBalance(phone, true)
            repository.updateUserStatusParing(phone, false)
            return false
        }

        Log.d(TAG, "[$checkType] $phone: passed")
        return true
    }

    private fun getPairKey(phone1: String, phone2: String): String {
        return if (phone1 < phone2) "${phone1}_${phone2}" else "${phone2}_${phone1}"
    }

    /**
     * CASE 2 (Post-Dissolution): Verify dissolved users are still online & have balance
     * This is called after a pair is dissolved to ensure they're eligible for re-pairing
     */
    fun verifyDissolvedUsersForRepairing(
        phone1: String,
        phone2: String,
        scope: String = "global",
        groupId: String = "",
        onResult: (verified: Boolean, validPhones: List<String>) -> Unit
    ) {
        Log.d(TAG, "CASE 2 (Post-Dissolution): Verifying $phone1 and $phone2 for re-pairing eligibility (scope=$scope, groupId=$groupId)")
        onLog("Xac thuc lai $phone1 va $phone2 sau khi giai tan")

        checkHandler.postDelayed({
            repository.getReadyUsersDirect { readyUsers ->
                val readyPhones = readyUsers.map { it.phone }.toSet()
                val phone1Ready = phone1 in readyPhones
                val phone2Ready = phone2 in readyPhones
                
                val validPhones = listOfNotNull(
                    if (phone1Ready) phone1 else null,
                    if (phone2Ready) phone2 else null
                )

                // Filter for balance
                val finalValidPhones = validPhones.filter { phone ->
                    readyUsers.find { it.phone == phone }?.let { user ->
                        val hasBalance = user.accountBalance >= Constants.MIN_BALANCE_THRESHOLD || user.alwaysPairZeroBalance
                        if (!hasBalance) {
                            Log.d(TAG, "User $phone has low balance after re-check, marking as insufficient")
                            repository.updateInsufficientBalance(phone, true)
                            repository.updateUserStatusParing(phone, false)
                        }
                        hasBalance
                    } ?: false
                }

                val bothValid = finalValidPhones.size == 2
                Log.d(TAG, "CASE 2 (Post-Dissolution): Result - $phone1=${phone1Ready && (finalValidPhones.contains(phone1))}, $phone2=${phone2Ready && (finalValidPhones.contains(phone2))}")
                onLog("Xac thuc: $phone1=${phone1Ready}, $phone2=${phone2Ready}, hop le=$bothValid")
                
                // ✅ ALWAYS trigger callback after verification completes (both valid or not)
                // This ensures Case 2 logic runs to attempt re-pairing or mark users as unavailable
                Log.d(TAG, "CASE 2 (Post-Dissolution): Verification complete, triggering callback for $scope/$groupId (bothValid=$bothValid)")
                onPostDissolutionVerificationComplete?.invoke(scope, groupId)
                
                onResult(bothValid, finalValidPhones)
            }
        }, PING_CHECK_DURATION_MS)
    }

    fun cancelAllChecks() {
        checkHandler.removeCallbacksAndMessages(null)
        activeChecks.clear()
        case3RetryCount.clear()
        Log.d(TAG, "Cancelled all running health checks")
    }

    fun destroy() {
        stopMonitoring()
        cancelAllChecks()
    }
}

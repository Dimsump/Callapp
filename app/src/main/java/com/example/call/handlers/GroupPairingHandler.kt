package com.example.call.handlers

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.call.AuthRepository
import com.example.call.Constants
import com.example.call.models.User

class GroupPairingHandler(
    private val repository: AuthRepository,
    private val executor: PairingExecutor,
    private val onLog: (String) -> Unit
) {
    private val pairingHandlers = mutableMapOf<String, Handler>()
    private val pairingRunnables = mutableMapOf<String, Runnable>()
    private val groupNames = mutableMapOf<String, String>()

    /** PairHealthMonitor - used for Case 2 checks before starting a new cycle. */
    var healthMonitor: PairHealthMonitor? = null

    /** Per-group cooldown to avoid firing Case 2 repeatedly in callbacks. */
    private val lastCase2CheckTime = mutableMapOf<String, Long>()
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
                    "GroupPairingHandler",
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

    fun isEnabled(groupId: String): Boolean = pairingHandlers.containsKey(groupId)

    fun startAutoPairingWatcher(groupId: String, groupName: String, isControllerProvider: () -> Boolean) {
        if (pairingHandlers.containsKey(groupId)) return
        groupNames[groupId] = groupName
        Log.d("GroupPairingHandler", "Starting watcher for group $groupName ($groupId)")
        onLog("Bat dau ghep cap cho nhom $groupName")

        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            override fun run() {
                repository.getGroupAutoPairingEnabled(groupId) { enabled ->
                    Log.d("GroupPairingHandler", "Watcher tick: group=$groupId, enabled=$enabled, isController=${isControllerProvider()}")
                    if (enabled) {
                        if (isControllerProvider()) {
                            val nextCheck = System.currentTimeMillis() + 60000
                            repository.setGroupNextPairingCheckTs(groupId, nextCheck)
                            runGroupAutoPairing(groupId, isControllerProvider)
                        } else {
                            Log.d("GroupPairingHandler", "Skipping group $groupId pairing - not controller")
                        }
                        handler.postDelayed(this, 60000)
                    } else {
                        stopAutoPairingWatcher(groupId)
                    }
                }
            }
        }
        pairingHandlers[groupId] = handler
        pairingRunnables[groupId] = runnable
        handler.postDelayed(runnable, 5000)
    }

    fun stopAutoPairingWatcher(groupId: String) {
        pairingHandlers[groupId]?.removeCallbacks(pairingRunnables[groupId]!!)
        pairingHandlers.remove(groupId)
        pairingRunnables.remove(groupId)
        Log.d("GroupPairingHandler", "Stopped watcher for group $groupId")

        // CASE CLEANUP: Khi dừng watcher group, chỉ xóa reservation của chính group đó
        repository.getAllUsers { users ->
            val groupPhones = users.filter { it.groupId == groupId }.map { it.phone }.toSet()
            val toRemove = executor.reservedPhones.filter { it in groupPhones }
            executor.reservedPhones.removeAll(toRemove.toSet())
            Log.d("GroupPairingHandler", "Cleaned reserved phones for group $groupId: $toRemove")
        }
        val groupName = groupNames.remove(groupId) ?: groupId
        onLog("Dung ghep cap cho nhom $groupName")
    }

    fun stopAllWatchers() {
        pairingHandlers.forEach { (groupId, handler) ->
            pairingRunnables[groupId]?.let { handler.removeCallbacks(it) }
        }
        pairingHandlers.clear()
        pairingRunnables.clear()
        groupNames.clear()
    }

    fun runGroupAutoPairing(groupId: String, isControllerProvider: () -> Boolean) {
        repository.getAllUsers { users ->
            Log.d("GroupPairingHandler", "runGroupAutoPairing($groupId): fetched ${users.size} users from DB")
            processGroupPairing(groupId, users, isControllerProvider)
        }
    }

    private fun processGroupPairing(
        groupId: String,
        allUsers: List<User>,
        isControllerProvider: () -> Boolean,
        isRetry: Boolean = false
    ) {
        Log.d("GroupPairingHandler", "processGroupPairing START: groupId=$groupId, allUsers=${allUsers.size}")
        executor.cleanupStalePairs(allUsers)

        val groupMembers = allUsers.filter { it.groupId == groupId && it.role == "user" }
        Log.d("GroupPairingHandler", "processGroupPairing: groupMembers=${groupMembers.size}")

        // --- NEW: Wait for all group pairs to dissolve before starting a new batch check ---
        val pairedInGroup = groupMembers.filter { it.currentPartner.isNotEmpty() }
        if (pairedInGroup.isNotEmpty()) {
            val name = groupNames[groupId] ?: groupId
            val count = pairedInGroup.size
            Log.d("GroupPairingHandler", "Group $name: Waiting for $count users to dissolve before starting new batch check")
            onLog("Nhóm $name: Chờ $count máy giải tán...")
            return
        }
        // ----------------------------------------------------------------------------------

        if (groupMembers.size < 2) {
            Log.w("GroupPairingHandler", "processGroupPairing: RETURN - groupMembers.size < 2")
            return
        }

        val totalActiveMembers = groupMembers.count { !it.disconnected && (it.status_paring || it.currentPartner.isNotEmpty()) }
        Log.d("GroupPairingHandler", "processGroupPairing: totalActiveMembers=$totalActiveMembers")
        val name = groupNames[groupId] ?: groupId
        if (pairingHandlers.containsKey(groupId) && totalActiveMembers <= 1) {
            if (isRetry) {
                Log.w("GroupPairingHandler", "Already retried pairing check for group, but still not enough active users. Aborting.")
                return
            }
            repository.getReadyUsersDirect { freshReady ->
                val freshReadyInGroup = freshReady.count { it.groupId == groupId }
                val freshReadyPhones = freshReady.map { it.phone }.toSet()
                val extraPairedInGroup = groupMembers.count {
                    it.currentPartner.isNotEmpty() && !it.disconnected && it.phone !in freshReadyPhones
                }
                val totalFreshActive = freshReadyInGroup + extraPairedInGroup
                if (totalFreshActive <= 1) {
                    Log.w("GroupPairingHandler", "Fresh check confirms not enough active users in group $name ($totalFreshActive), disabling")
                    onLog("AUTO_DISABLE_GROUP_${name}_NOT_ENOUGH_USERS")
                    repository.performToggleGroupAutoPairing(groupId, false)
                } else {
                    Log.i("GroupPairingHandler", "Fresh check found $totalFreshActive active members in group $name - proceeding")
                    val freshMap = freshReady.associateBy { it.phone }
                    val updatedUsers = allUsers.map { old -> freshMap[old.phone] ?: old }
                    processGroupPairing(groupId, updatedUsers, isControllerProvider, isRetry = true)
                }
            }
            return
        }

        val excludedReasons = mutableMapOf<String, MutableList<String>>()
        
        val available = groupMembers.filter { it ->
            val reasons = mutableListOf<String>()
            if (it.currentPartner.isNotEmpty()) reasons.add("paired")
            if (it.phone in executor.reservedPhones) reasons.add("reserved")
            if (!it.status_paring) reasons.add("not_ready")
            if (it.disconnected) reasons.add("disconnected")
            if (it.insufficientBalance && !it.alwaysPairZeroBalance) reasons.add("insufficient_balance")
            if (it.accountBalance < Constants.MIN_BALANCE_THRESHOLD && !it.alwaysPairZeroBalance) reasons.add("low_balance")
            
            if (reasons.isNotEmpty()) {
                excludedReasons[it.phone] = reasons
                false
            } else {
                true
            }
        }.toMutableList()

        if (excludedReasons.isNotEmpty()) {
            val summary = excludedReasons.entries.joinToString(", ") { "${it.key}:${it.value.joinToString("|")}" }
            Log.d("GroupPairingHandler", "Group $name - excluded users: $summary")
        }

        Log.d("GroupPairingHandler", "processGroupPairing: available=${available.size}")
        if (available.size < 2) {
            Log.w("GroupPairingHandler", "processGroupPairing: RETURN - available.size < 2")
            return
        }

        repository.getGroupHistory(groupId) { history ->
            val maxPairs = Constants.MAX_CONCURRENT_PAIRS

            val continuePairing: (MutableList<User>) -> Unit = { finalAvailable ->
                val historySet = history.toSet()
                val historyPartners = buildHistoryPartnerMap(historySet)
                val compatibilityCache = mutableMapOf<String, Boolean>()
                val remainingUnseenPairs = countRemainingUnseenPairs(finalAvailable, historySet, historyPartners, compatibilityCache)
                
                val candidates = buildCandidatePairs(finalAvailable.shuffled(), historySet, historyPartners, compatibilityCache)
                val pairsToProcess = ensureUniqueUsersInBatch(
                    selectUniquePairs(candidates, candidates.size),
                    maxPairs,
                    "group:$groupId"
                )

                pairsToProcess.forEach { (u1, u2) ->
                    executor.reservedPhones.add(u1.phone)
                    executor.reservedPhones.add(u2.phone)
                }

                Log.d("GroupPairingHandler", "processGroupPairing: pairsToProcess=${pairsToProcess.size}/${maxPairs} history=${history.size}, remainingUnseenPairs=$remainingUnseenPairs")

                if (pairsToProcess.isEmpty()) {
                    val anyActivePairing = groupMembers.any { it.currentPartner.isNotEmpty() }
                    if (remainingUnseenPairs == 0 && !anyActivePairing) {
                        repository.resetGroupHistory(groupId)
                        val name = groupNames[groupId] ?: groupId
                        Log.i("GroupPairingHandler", "Completed one pairing cycle for group $name. Starting a new cycle")
                        onLog("Nhom $name: hoan thanh 1 vong ghep cap. Dang khoi dong lai...")

                        // ═══ CASE 2: Recall & Health Check (Online/Balance/Cooldown) ═══
                        val monitor = healthMonitor
                        val case2CooldownOk = System.currentTimeMillis() - (lastCase2CheckTime[groupId] ?: 0L) > CASE2_COOLDOWN_MS
                        if (monitor != null && case2CooldownOk) {
                            lastCase2CheckTime[groupId] = System.currentTimeMillis()
                            Log.d("GroupPairingHandler", "CASE 2 (Recall): group $name - running health check")
                            repository.performToggleGroupAutoPairing(groupId, false)
                            
                            monitor.checkUsersBeforeNewPairing("group", groupId, historyEmpty = false) { validUsers ->
                                if (validUsers.size >= 2) {
                                    normalizeCase2QualifiedUsers(validUsers)
                                    Log.d("GroupPairingHandler", "CASE 2 (Recall): group $name - ${validUsers.size} users passed, re-enabling")
                                    onLog("Nhom $name: kíp kiem tra ok, ghep cap lai...")
                                    repository.performToggleGroupAutoPairing(groupId, true)
                                } else {
                                    Log.w("GroupPairingHandler", "CASE 2 (Recall): group $name - health check FAILED (${validUsers.size}), stopping")
                                    onLog("Nhom $name: khong du thiet bi online de tiep tuc")
                                    // Keep it disabled
                                }
                            }
                        } else {
                            Log.d("GroupPairingHandler", "CASE 2 (Recall): group $name - triggering via broadcast")
                            repository.performToggleGroupAutoPairing(groupId, false)
                            val intent = android.content.Intent("com.example.call.admin.ACTION_PAIRING_CYCLE_COMPLETE")
                            intent.putExtra("cycle_scope", "group")
                            intent.putExtra("cycle_group_id", groupId)
                            intent.setPackage(repository.context.packageName)
                            repository.context.sendBroadcast(intent)
                        }
                    } else if (!anyActivePairing) {
                        Log.d("GroupPairingHandler", "No batch selected, remainingUnseenPairs=$remainingUnseenPairs")
                    }
                } else {
                    val groupName = groupNames[groupId] ?: groupId
                    Log.d("GroupPairingHandler", "Group $groupName: pairing ${pairsToProcess.size} pairs - serialize mode")
                    val serialHandler = Handler(Looper.getMainLooper())
                    pairsToProcess.forEachIndexed { index, (u1, u2) ->
                        val pairKey = executor.getPairKey(u1, u2)
                        val delayMs = index * 1500L
                        serialHandler.postDelayed({
                            repository.tryReserveUsersCentralized(listOf(u1.phone, u2.phone), pairKey) { reserved, _ ->
                                if (reserved) {
                                    executor.reservedPhones.add(u1.phone)
                                    executor.reservedPhones.add(u2.phone)
                                    Log.d("GroupPairingHandler", "Group $groupName: Reservation SUCCESS for $pairKey")
                                    executor.executePairing(
                                        u1, u2,
                                        isGlobal = false,
                                        groupId = groupId,
                                        isGlobalEnabledLocally = { false },
                                        isGroupEnabledLocally = { id -> pairingHandlers.containsKey(id) }
                                    )
                                } else {
                                    Log.w("GroupPairingHandler", "Group $groupName: Reservation FAILED for $pairKey")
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
            val name = groupNames[groupId] ?: groupId
            if (history.isNotEmpty() && currentRemainingUnseen > 0 && monitor != null) {
                Log.d("GroupPairingHandler", "Mid-cycle check for group $name: history not empty and combos left ($currentRemainingUnseen). Running physical ping...")
                onLog("Nhóm $name: Đang kiểm tra online/số dư trước khi ghép (mid-cycle)...")
                monitor.checkUsersBeforeNewPairing("group", groupId, historyEmpty = false) { validUsers ->
                    val validPhones = validUsers.map { it.phone }.toSet()
                    val physicallyAvailable = available.filter { it.phone in validPhones }.toMutableList()
                    if (physicallyAvailable.size < 2) {
                        Log.w("GroupPairingHandler", "Mid-cycle check passed only ${physicallyAvailable.size} users. Skipping tick for group $name.")
                        onLog("Nhóm $name: Kiểm tra xác thực không đủ máy khả dụng mạng thực tế")
                        return@checkUsersBeforeNewPairing
                    }
                    continuePairing(physicallyAvailable)
                }
            } else {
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
        Log.d("GroupPairingHandler", "CASE 2: normalized readiness for ${validUsers.size} qualified users")
    }
}

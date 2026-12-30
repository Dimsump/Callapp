package com.example.call

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.call.utils.RandomPoolUtil
import com.example.call.utils.SessionManager
import com.example.call.repository.*
import com.example.call.utils.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

// Type definition aliases for compatibility (Must be top-level)
typealias User = com.example.call.models.User
typealias Group = com.example.call.models.Group
typealias AutoCallSchedule = com.example.call.models.AutoCallSchedule
typealias CallStat = com.example.call.models.CallStat

class AuthRepository private constructor(val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(Constants.PREFS_AUTH, Context.MODE_PRIVATE)

    // Session & Cache management
    val sessionManager = SessionManager(context)
    private val cachedUserRepo = CachedUserRepository(context)

    // Turso repos
    private val userRepo = TursoUserRepository()
    private val groupRepo = TursoGroupRepository()
    private val settingsRepo = TursoSettingsRepository()
    private val signalRepo = TursoSignalRepository()
    private val statsRepo = TursoStatsRepository()

    init {
        syncRoomCodeToRepos()
        
        // Setup TursoClient listener
        TursoClient.setListener(object : TursoClient.ConnectionErrorListener {
            override fun onConnectionError(e: Throwable) {
                // Khi DB call lỗi, ngay lập tức kiểm tra internet
                val monitor = NetworkMonitor(context)
                if (!monitor.isNetworkAvailable()) {
                    Log.d("AuthRepository", "DB error and internet is down. Entering offline mode.")
                    setOfflineMode(true)
                    
                    // Gửi thông báo cho UI (thông qua BaseActivity)
                    val intent = android.content.Intent(Constants.ACTION_NETWORK_LOST_IMMEDIATE)
                    context.sendBroadcast(intent)
                }
            }
        })

        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            TursoSchema.initialize()
        }
    }

    // SharedPreferences Properties (Session)
    var isLoggedIn: Boolean
        get() = prefs.getBoolean(Constants.KEY_LOGGED_IN, false)
        set(value) = prefs.edit().putBoolean(Constants.KEY_LOGGED_IN, value).apply()

    var phone: String?
        get() = prefs.getString(Constants.KEY_PHONE, null)
        set(value) = prefs.edit().putString(Constants.KEY_PHONE, value).apply()

    var role: String?
        get() = prefs.getString(Constants.KEY_ROLE, "user")
        set(value) = prefs.edit().putString(Constants.KEY_ROLE, value).apply()

    var sessionKey: String
        get() = prefs.getString(Constants.KEY_SESSION_KEY, "") ?: ""
        set(value) = prefs.edit().putString(Constants.KEY_SESSION_KEY, value).apply()

    var isOutgoingCall: Boolean
        get() = prefs.getBoolean(Constants.KEY_IS_OUTGOING_CALL, false)
        set(value) = prefs.edit().putBoolean(Constants.KEY_IS_OUTGOING_CALL, value).apply()

    var hangupDelaySec: Int
        get() = prefs.getInt(Constants.KEY_HANGUP_DELAY_SEC, Constants.DEFAULT_HANGUP_DELAY_SEC)
        set(value) = prefs.edit().putInt(Constants.KEY_HANGUP_DELAY_SEC, value).apply()

    var recallDelaySec: Int
        get() = prefs.getInt(Constants.KEY_RECALL_DELAY_SEC, Constants.DEFAULT_RECALL_DELAY_SEC)
        set(value) = prefs.edit().putInt(Constants.KEY_RECALL_DELAY_SEC, value).apply()

    var maxHangupDelaySec: Int
        get() = prefs.getInt(Constants.KEY_MAX_HANGUP_DELAY_SEC, 0)
        set(value) = prefs.edit().putInt(Constants.KEY_MAX_HANGUP_DELAY_SEC, value).apply()

    var maxRecallDelaySec: Int
        get() = prefs.getInt(Constants.KEY_MAX_RECALL_DELAY_SEC, 0)
        set(value) = prefs.edit().putInt(Constants.KEY_MAX_RECALL_DELAY_SEC, value).apply()

    var detectedPhone: String?
        get() = prefs.getString(Constants.KEY_DETECTED_PHONE, null)
        set(value) = prefs.edit().putString(Constants.KEY_DETECTED_PHONE, value).apply()

    var callMode: String
        get() = prefs.getString(Constants.KEY_CALL_MODE, Constants.CALL_MODE_BIDIRECTIONAL) ?: Constants.CALL_MODE_BIDIRECTIONAL
        set(value) = prefs.edit().putString(Constants.KEY_CALL_MODE, value).apply()

    var roomCode: String
        get() = prefs.getString(Constants.KEY_ROOM_CODE, "") ?: ""
        set(value) {
            prefs.edit().putString(Constants.KEY_ROOM_CODE, value).apply()
            syncRoomCodeToRepos()
        }

    fun syncRoomCodeToRepos() {
        val code = roomCode
        userRepo.roomCode = code
        groupRepo.roomCode = code
        settingsRepo.roomCode = code
        signalRepo.roomCode = code
        statsRepo.roomCode = code
    }

    // Pending Call Logic (Local Prefs)
    fun getPendingCallFrom(): String? = prefs.getString(Constants.KEY_PENDING_CALL_FROM, null)
    fun getPendingCallTs(): Long = prefs.getLong(Constants.KEY_PENDING_CALL_TS, 0L)
    fun setPendingCall(phone: String, ts: Long) {
        prefs.edit().putString(Constants.KEY_PENDING_CALL_FROM, phone).putLong(Constants.KEY_PENDING_CALL_TS, ts).apply()
    }
    fun clearPendingCall() {
        prefs.edit().remove(Constants.KEY_PENDING_CALL_FROM).remove(Constants.KEY_PENDING_CALL_TS).apply()
    }

    fun setAutoHangupTs(ts: Long) = prefs.edit().putLong(Constants.KEY_AUTO_HANGUP_TS, ts).apply()
    fun clearAutoHangupTs() = prefs.edit().remove(Constants.KEY_AUTO_HANGUP_TS).apply()

    fun logout(clearRemoteSession: Boolean = true) {
        val currentPhone = phone
        val currentSessionKey = sessionKey

        if (clearRemoteSession && !currentPhone.isNullOrEmpty() && currentSessionKey.isNotEmpty()) {
            userRepo.clearSessionKeyIfMatch(currentPhone, currentSessionKey) { success ->
                if (!success) {
                    Log.w("AuthRepository", "Failed to clear remote session key for $currentPhone")
                }
            }
        }

        sessionManager.clearSession()
        cachedUserRepo.clearAllCache()
        prefs.edit().apply {
            putBoolean(Constants.KEY_LOGGED_IN, false)
            remove(Constants.KEY_PHONE)
            remove(Constants.KEY_ROLE)
            remove(Constants.KEY_SESSION_KEY)
            apply()
        }
        stopListeningForSignals()
    }

    /**
     * Khởi tạo session mới khi user đăng nhập thành công
     */
    fun startSession() {
        sessionManager.initializeSession()
        prefs.edit().putBoolean(Constants.KEY_LOGGED_IN, true).apply()
    }

    fun generateSessionKey(): String {
        return try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            val ipInt = wifi?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                ((ipInt and 0xff).toString() + "." + ((ipInt shr 8) and 0xff) + "." + ((ipInt shr 16) and 0xff) + "." + ((ipInt shr 24) and 0xff))
            } else {
                UUID.randomUUID().toString().replace("-", "")
            }
        } catch (_: Exception) {
            UUID.randomUUID().toString().replace("-", "")
        }
    }

    fun bindSessionKeyForCurrentUser(callback: (Boolean) -> Unit) {
        val myPhone = phone
        if (myPhone.isNullOrEmpty()) {
            callback(false)
            return
        }

        val key = generateSessionKey()
        sessionKey = key
        userRepo.updateSessionKey(myPhone, key) { ok ->
            if (!ok) {
                sessionKey = ""
            }
            callback(ok)
        }
    }

    fun isSessionConflict(remoteUser: User?): Boolean {
        val localKey = sessionKey.trim()
        val remoteKey = remoteUser?.ip?.trim().orEmpty()
        if (localKey.isEmpty() || remoteKey.isEmpty()) return false
        return localKey != remoteKey
    }

    /**
     * Kiểm tra session còn hợp lệ không
     */
    fun isSessionValid(): Boolean = sessionManager.isSessionValid()

    /**
     * Gia hạn session (gọi khi user active)
     */
    fun extendSession() {
        sessionManager.extendSession()
    }

    /**
     * Đặt chế độ offline khi mất mạng
     */
    fun setOfflineMode(offline: Boolean) {
        TursoClient.isOfflineMode = offline
        if (offline) {
            Log.d("AuthRepository", ">>> Closing database collection & session for devices. Setting Offline Mode.")
            sessionManager.enterOfflineMode()
        } else {
            Log.d("AuthRepository", "<<< Restoring database collection & session. Online Mode.")
            sessionManager.exitOfflineMode()
        }
    }

    /**
     * Kiểm tra đang ở chế độ offline không
     */
    fun isOfflineMode(): Boolean = sessionManager.isInOfflineMode()

    /**
     * Kiểm tra offline grace period còn hợp lệ không
     */
    fun isOfflineGracePeriodValid(): Boolean = sessionManager.isOfflineGracePeriodValid()

    // --- User Operations ---
    fun registerUser(phone: String, role: String, roomCode: String = "", callback: (Boolean, String?) -> Unit) {
        getDefaultSettings { h, r, m, mr ->
            userRepo.registerUser(phone, role, Triple(h, r, m) to mr, roomCode, callback)
        }
    }
    fun createUser(phone: String, role: String, hangupDelay: Int, recallDelay: Int, maxHangup: Int, maxRecall: Int, callMode: String, roomCode: String = "", callback: (Boolean, String?) -> Unit) =
        userRepo.createUser(phone, role, hangupDelay, recallDelay, maxHangup, maxRecall, callMode, roomCode, callback)
    fun updateDisconnected(phone: String, disconnected: Boolean) = userRepo.updateDisconnected(phone, disconnected)
    fun updateAccountBalance(phone: String, balance: Long) = userRepo.updateAccountBalance(phone, balance)
    fun updateInsufficientBalance(phone: String, value: Boolean) = userRepo.updateInsufficientBalance(phone, value)
    fun updateUserStatusParing(phone: String, status: Boolean) = userRepo.updateStatusParing(phone, status)
    fun loginUser(phone: String, callback: (Boolean, String?, Int, Int, Int, Int, String?) -> Unit) = userRepo.loginUser(phone, callback)
    fun checkUserExists(phone: String, callback: (Boolean) -> Unit) = userRepo.checkUserExists(phone, callback)
    fun getUser(phone: String, forceRefresh: Boolean = false, callback: (User?) -> Unit) = userRepo.getUser(phone, forceRefresh, callback)
    fun listenUser(phone: String, onUpdate: (User?) -> Unit) = userRepo.listenUser(phone, onUpdate)
    fun getAllUsers(callback: (List<User>) -> Unit) =
        if (roomCode.isNotEmpty()) userRepo.getUsersByRoomCode(roomCode, callback) else userRepo.getAllUsers(callback)
    fun getConnectedUsersDirect(callback: (List<User>) -> Unit) = userRepo.getConnectedUsersDirect(callback)
    fun getReadyUsersDirect(callback: (List<User>) -> Unit) = userRepo.getReadyUsersDirect(callback)
    fun batchResetStatusParing(phones: List<String>, onComplete: (() -> Unit)? = null) = userRepo.batchResetStatusParing(phones, onComplete)

    fun sendStatusCheckToUsers(phones: List<String>) { phones.forEach { sendCustomSignal(it, "ADMIN_CHECK", Constants.TYPE_STATUS_CHECK) } }
    fun sendCancelCheckToUsers(phones: List<String>) { phones.forEach { sendCustomSignal(it, "ADMIN_CHECK", Constants.TYPE_CANCEL_CHECK) } }
    fun sendBalanceCheckToUsers(phones: List<String>) { phones.forEach { sendCustomSignal(it, "ADMIN_CHECK", Constants.TYPE_BALANCE_CHECK) } }
    fun refreshAllUsers(callback: (List<User>) -> Unit) = getAllUsers(callback)
    fun listenAllUsers(onUpdate: (List<User>) -> Unit) =
        if (roomCode.isNotEmpty()) userRepo.listenUsersByRoomCode(roomCode, onUpdate) else userRepo.listenAllUsers(onUpdate)
    fun getUsersByGroup(groupId: String, role: String = "user", callback: (List<User>) -> Unit) = userRepo.getUsersByGroup(groupId, role, callback)
    fun getUsersByRoomCode(roomCode: String, callback: (List<User>) -> Unit) = userRepo.getUsersByRoomCode(roomCode, callback)
    fun listenUsersByRoomCode(roomCode: String, onUpdate: (List<User>) -> Unit) = userRepo.listenUsersByRoomCode(roomCode, onUpdate)
    fun validateRoomCode(roomCode: String, callback: (Boolean) -> Unit) = userRepo.validateRoomCode(roomCode, callback)
    fun generateUniqueRoomCode(callback: (String) -> Unit) {
        fun tryGenerate() {
            val code = (1000..9999).random().toString()
            userRepo.validateRoomCode(code) { exists -> if (exists) tryGenerate() else callback(code) }
        }
        tryGenerate()
    }
    fun getActivePairedUsers(callback: (List<User>) -> Unit) = userRepo.getActivePairedUsers(callback)
    fun getUsersByStatus(status: String, callback: (List<User>) -> Unit) = userRepo.getUsersByStatus(status, callback)
    fun getUsersByRole(role: String, callback: (List<User>) -> Unit) = userRepo.getUsersByRole(role, callback)

    fun updateUserRole(phone: String, newRole: String, callback: (Boolean) -> Unit) = userRepo.updateUserRole(phone, newRole, callback)
    fun updateUserHangupDelay(phone: String, delay: Int, callback: (Boolean) -> Unit) = userRepo.updateUserHangupDelay(phone, delay, callback)
    fun updateUserMaxHangupDelay(phone: String, max: Int, callback: (Boolean) -> Unit) = userRepo.updateUserMaxHangupDelay(phone, max, callback)
    fun updateUserRecallDelay(phone: String, delay: Int, callback: (Boolean) -> Unit) = userRepo.updateUserRecallDelay(phone, delay, callback)
    fun updateUserMaxRecallDelay(phone: String, max: Int, callback: (Boolean) -> Unit) = userRepo.updateUserMaxRecallDelay(phone, max, callback)
    fun updateUserCallMode(phone: String, mode: String, callback: (Boolean) -> Unit) = userRepo.updateUserCallMode(phone, mode, callback)
    fun updateUserAlwaysPairZeroBalance(phone: String, enabled: Boolean, callback: (Boolean) -> Unit) = userRepo.updateUserAlwaysPairZeroBalance(phone, enabled, callback)
    fun updateUserSettings(phone: String, hDelay: Int, rDelay: Int, maxHangup: Int, maxRecall: Int, alwaysPair: Boolean, callback: (Boolean) -> Unit) = userRepo.updateUserSettings(phone, hDelay, rDelay, maxHangup, maxRecall, alwaysPair, callback)
    fun updateStatus(ip: String) = phone?.let { userRepo.updateStatus(it, ip) }
    fun updateSessionKey(phone: String, sessionKey: String, callback: (Boolean) -> Unit) = userRepo.updateSessionKey(phone, sessionKey, callback)
    fun clearSessionKeyIfMatch(phone: String, expectedSessionKey: String, callback: (Boolean) -> Unit) = userRepo.clearSessionKeyIfMatch(phone, expectedSessionKey, callback)
    fun updateUserStatus(phone: String, status: String, recallTimestamp: Long = 0L) = userRepo.updateUserStatus(phone, status, recallTimestamp)
    fun deleteUser(phone: String, callback: (Boolean) -> Unit) {
        userRepo.getUser(phone) { user ->
            val groupId = user?.groupId ?: ""
            userRepo.deleteUser(phone) { success ->
                if (success && groupId.isNotEmpty()) {
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            groupRepo.removeUserFromGroupDirect(phone, groupId)
                        } catch (e: Exception) {
                            Log.e("AuthRepository", "Failed to cleanup group membership for $phone", e)
                        }
                    }
                }
                callback(success)
            }
        }
    }
    fun markBidirectionalCompleted(phone: String) = userRepo.markBidirectionalCompleted(phone)
    fun resetBidirectionalCompleted(phone: String) = userRepo.resetBidirectionalCompleted(phone)
    fun updateUserPair(phone: String, partner: String, role: String) = userRepo.updateUserPair(phone, partner, role)
    fun tryReserveUsers(phones: List<String>, pairKey: String, callback: (Boolean, String?) -> Unit) = userRepo.tryReserveUsers(phones, pairKey, callback)
    fun tryReserveUsersCentralized(phones: List<String>, pairKey: String, callback: (Boolean, String?) -> Unit) = userRepo.tryReserveUsersCentralized(phones, pairKey, callback)
    fun clearReservation(phone: String) = userRepo.clearReservation(phone)
    fun clearReservationByPairKey(pairKey: String) = userRepo.clearReservationByPairKey(pairKey)
    fun clearAutoPairingState(phone: String) = userRepo.clearAutoPairingState(phone)
    fun batchHangupAndClear(phones: List<String>) = userRepo.batchHangupAndClear(phones)
    fun resetAllPairingData(roomCode: String) = userRepo.resetAllPairingData(roomCode)
    fun resetGroupPairingData(groupId: String) = userRepo.resetGroupPairingData(groupId, roomCode)

    fun checkSystemIdle(callback: (Boolean) -> Unit) {
        getMasterAutoCallEnabled { masterEnabled ->
            if (masterEnabled) {
                callback(false)
                return@getMasterAutoCallEnabled
            }
            getGlobalAutoPairingEnabled { globalEnabled ->
                if (globalEnabled) {
                    callback(false)
                    return@getGlobalAutoPairingEnabled
                }
                getAllGroups { groups ->
                    if (groups.any { it.autoPairingEnabled }) {
                        callback(false)
                        return@getAllGroups
                    }
                    settingsRepo.isHistoryEmpty(roomCode) { historyEmpty ->
                        callback(historyEmpty)
                    }
                }
            }
        }
    }

    // --- Group Operations ---
    fun createGroup(name: String, callback: (Boolean, String?) -> Unit) = groupRepo.createGroup(name, roomCode, callback)
    fun getAllGroups(callback: (List<Group>) -> Unit) = groupRepo.getAllGroups(roomCode, callback)
    fun listenAllGroups(onUpdate: (List<Group>) -> Unit) = groupRepo.listenAllGroups(roomCode, onUpdate)
    fun deleteGroup(groupId: String, callback: (Boolean) -> Unit) = groupRepo.deleteGroup(groupId, callback)
    fun addUserToGroup(phone: String, groupId: String, callback: (Boolean, String?) -> Unit) = groupRepo.addUserToGroup(phone, groupId, callback)
    fun removeUserFromGroup(phone: String, groupId: String, callback: (Boolean) -> Unit) = groupRepo.removeUserFromGroup(phone, groupId, callback)
    fun setGroupAutoPairingEnabled(groupId: String, enabled: Boolean) = groupRepo.setGroupAutoPairingEnabled(groupId, enabled)
    fun getGroupAutoPairingEnabled(groupId: String, callback: (Boolean) -> Unit) = groupRepo.getGroupAutoPairingEnabled(groupId, callback)
    fun listenGroupAutoPairingEnabled(groupId: String, onUpdate: (Boolean) -> Unit) = groupRepo.listenGroupAutoPairingEnabled(groupId, onUpdate)
    fun setGroupNextPairingCheckTs(groupId: String, ts: Long) = groupRepo.setGroupNextPairingCheckTs(groupId, ts)
    fun listenGroupNextPairingCheckTs(groupId: String, onUpdate: (Long) -> Unit) = groupRepo.listenGroupNextPairingCheckTs(groupId, onUpdate)
    fun getGroupHistory(groupId: String, callback: (List<String>) -> Unit) = groupRepo.getGroupHistory(groupId, callback)
    fun addToGroupHistory(groupId: String, pairKey: String) = groupRepo.addToGroupHistory(groupId, pairKey)
    fun resetGroupHistory(groupId: String) = groupRepo.resetGroupHistory(groupId)

    // --- Settings / Config Operations ---
    fun getDefaultSettings(callback: (Int, Int, Int, Int) -> Unit) = settingsRepo.getDefaultSettings(callback)
    fun setDefaultSettings(h: Int, r: Int, m: Int, mr: Int, cb: (Boolean) -> Unit) = settingsRepo.setDefaultSettings(h, r, m, mr, cb)
    fun setMasterAutoCallEnabled(enabled: Boolean) = settingsRepo.setMasterAutoCallEnabled(enabled)
    fun getMasterAutoCallEnabled(callback: (Boolean) -> Unit) = settingsRepo.getMasterAutoCallEnabled(callback)
    fun listenMasterAutoCallEnabled(onUpdate: (Boolean) -> Unit) = settingsRepo.listenMasterAutoCallEnabled(onUpdate)
    fun setGlobalAutoPairingEnabled(enabled: Boolean) = settingsRepo.setGlobalAutoPairingEnabled(enabled)
    fun getGlobalAutoPairingEnabled(callback: (Boolean) -> Unit) = settingsRepo.getGlobalAutoPairingEnabled(callback)
    fun listenGlobalAutoPairingEnabled(onUpdate: (Boolean) -> Unit) = settingsRepo.listenGlobalAutoPairingEnabled(onUpdate)
    fun setGlobalNextPairingCheckTs(ts: Long) = settingsRepo.setGlobalNextPairingCheckTs(ts)
    fun listenGlobalNextPairingCheckTs(onUpdate: (Long) -> Unit) = settingsRepo.listenGlobalNextPairingCheckTs(onUpdate)
    fun getGlobalHistory(callback: (List<String>) -> Unit) = settingsRepo.getGlobalHistory(callback)
    fun addToGlobalHistory(pairKey: String) = settingsRepo.addToGlobalHistory(pairKey)
    fun resetGlobalHistory() = settingsRepo.resetGlobalHistory()
    fun setTestModeEnabled(enabled: Boolean) = settingsRepo.setTestModeEnabled(enabled)
    fun getTestModeEnabled(callback: (Boolean) -> Unit) = settingsRepo.getTestModeEnabled(callback)
    fun listenTestModeEnabled(onUpdate: (Boolean) -> Unit) = settingsRepo.listenTestModeEnabled(onUpdate)

    fun upsertAutoCallSchedule(schedule: AutoCallSchedule, callback: (Boolean) -> Unit) = settingsRepo.upsertAutoCallSchedule(schedule, callback)
    fun updateAutoCallScheduleToggle(scheduleId: String, scheduleEnabled: Boolean, callback: (Boolean) -> Unit) = settingsRepo.updateAutoCallScheduleToggle(scheduleId, scheduleEnabled, callback)
    fun updateAutoCallScheduleRuntimeEnabled(scheduleId: String, enabled: Boolean, callback: (Boolean) -> Unit) = settingsRepo.updateAutoCallScheduleRuntimeEnabled(scheduleId, enabled, callback)
    fun getAutoCallSchedules(callback: (List<AutoCallSchedule>) -> Unit) = settingsRepo.getAutoCallSchedules(callback)
    fun listenAutoCallSchedules(callback: (List<AutoCallSchedule>) -> Unit) = settingsRepo.listenAutoCallSchedules(callback)
    fun deleteAutoCallSchedule(scheduleId: String, callback: (Boolean) -> Unit) = settingsRepo.deleteAutoCallSchedule(scheduleId, callback)

    // Legacy compatibility
    fun setAutoCallSchedule(schedule: AutoCallSchedule, callback: (Boolean) -> Unit) = upsertAutoCallSchedule(schedule, callback)
    fun updateScheduleEnabledStatus(enabled: Boolean, callback: (Boolean) -> Unit) =
        getAutoCallSchedules { schedules ->
            val first = schedules.firstOrNull()
            if (first == null) callback(false) else updateAutoCallScheduleRuntimeEnabled(first.id, enabled, callback)
        }
    fun getAutoCallSchedule(callback: (AutoCallSchedule?) -> Unit) = getAutoCallSchedules { callback(it.firstOrNull()) }
    fun listenAutoCallSchedule(callback: (AutoCallSchedule?) -> Unit) = listenAutoCallSchedules { callback(it.firstOrNull()) }
    fun clearAutoCallSchedule(callback: (Boolean) -> Unit) =
        getAutoCallSchedules { schedules ->
            if (schedules.isEmpty()) { callback(true); return@getAutoCallSchedules }
            var remaining = schedules.size; var allSuccess = true
            schedules.forEach { s -> deleteAutoCallSchedule(s.id) { ok -> allSuccess = allSuccess && ok; remaining--; if (remaining == 0) callback(allSuccess) } }
        }

    // --- Signal / Notifications ---
    fun sendCallSignal(to: String, from: String, ip: String) = signalRepo.sendCallSignal(to, from, ip)
    fun sendCustomSignal(to: String, from: String, type: String, ip: String? = null, target: String? = null) = signalRepo.sendCustomSignal(to, from, type, ip, target)
    fun listenForSignals(myPhone: String, onSignal: (String, String, String?, String?) -> Unit) = signalRepo.listenForSignals(myPhone, onSignal)
    fun stopListeningForSignals() = signalRepo.stopListening()
    fun checkExistingLogin(phone: String, callback: (Boolean) -> Unit) = signalRepo.checkExistingLogin(phone, callback)
    fun sendCallCommand(to: String, target: String) = signalRepo.sendCallCommand(to, target)
    fun sendHangupCommand(to: String) = signalRepo.sendHangupCommand(to)
    fun sendCallTimeoutNotification(from: String, to: String, msg: String) = signalRepo.sendCallTimeoutNotification(from, to, msg)
    fun listenForCallTimeoutNotifications(onNotify: (String, String, String, Long, String) -> Unit) = signalRepo.listenForCallTimeoutNotifications(onNotify)
    fun deleteNotification(id: String) = signalRepo.deleteNotification(id)

    // --- Stats ---
    fun logCallStat(from: String, to: String, start: Long, end: Long) = statsRepo.logCallStat(from, to, start, end)
    fun getCallStats(callback: (List<CallStat>) -> Unit) = statsRepo.getCallStats(callback)
    fun getCallStatsRange(fromTs: Long, toTs: Long, callback: (List<CallStat>) -> Unit) = statsRepo.getCallStatsRange(fromTs, toTs, callback)
    fun listenCallStats(onUpdate: (List<CallStat>) -> Unit) = statsRepo.listenCallStats(onUpdate)
    fun listenCallStatsRange(f: Long, t: Long, onUpdate: (List<CallStat>) -> Unit) = statsRepo.listenCallStatsRange(f, t, onUpdate)
    fun cleanOldCallStats(threshold: Long) = statsRepo.cleanOldCallStats(threshold)

    // --- Coordinator Logic ---
    private var currentCheckScope: String? = null
    private var currentCheckGroupId: String? = null
    private var currentCheckStartTime: Long = 0L

    fun getActiveCheckInfo(): Triple<String, String, Long>? {
        val now = System.currentTimeMillis()
        if (currentCheckStartTime > 0 && now - currentCheckStartTime < Constants.OFFLINE_CHECK_DURATION_MS + 1000L) {
            return Triple(currentCheckScope ?: "global", currentCheckGroupId ?: "", currentCheckStartTime)
        }
        return null
    }

    private var pingCheckHandler: android.os.Handler? = null
    private var pingCheckRunnable: Runnable? = null
    private var currentCheckingPhones: List<String> = emptyList()

    fun cancelPingCheck() {
        pingCheckHandler?.let { it.removeCallbacksAndMessages(null); pingCheckRunnable?.let { r -> it.removeCallbacks(r) } }
        pingCheckHandler = null; pingCheckRunnable = null
        currentCheckScope = null; currentCheckGroupId = null; currentCheckStartTime = 0L
        if (currentCheckingPhones.isNotEmpty()) {
            val phones = currentCheckingPhones
            currentCheckingPhones = emptyList()
            batchResetStatusParing(phones) {
                sendCancelCheckToUsers(phones)
            }
        }
    }

    private fun getEligibleAllGroupIds(users: List<User>): Set<String> =
        users.asSequence().filter { it.role == "user" }
            .mapNotNull { it.groupId.trim().ifEmpty { null } }
            .groupingBy { it }.eachCount().filterValues { it >= 2 }.keys

    fun startAutoCallWithPingCheck(scope: String, groupId: String = "", onLog: (String) -> Unit) {
        val normalizedScope = when (scope) { "system" -> "global"; "specific_group" -> "group"; else -> scope }
        cancelPingCheck()
        
        // Reset pairing data before starting ping check to ensure clean slate
        if (normalizedScope == "group") {
            resetGroupPairingData(groupId)
        } else {
            resetAllPairingData(roomCode)
        }

        currentCheckScope = normalizedScope; currentCheckGroupId = groupId.trim(); currentCheckStartTime = System.currentTimeMillis()

        val startIntent = android.content.Intent(Constants.ACTION_OFFLINE_CHECK_STARTED)
        startIntent.putExtra(Constants.EXTRA_CHECK_SCOPE, normalizedScope)
        startIntent.putExtra(Constants.EXTRA_CHECK_GROUP_ID, groupId.trim())
        context.sendBroadcast(startIntent)

        onLog("Đang khởi động quy trình kiểm tra online & số dư...")
        getAllUsers { allUsers ->
            val eligiblePhones = when (normalizedScope) {
                "group" -> allUsers.filter { it.role == "user" && it.groupId == groupId && !it.disconnected }
                else -> allUsers.filter { it.role == "user" && !it.disconnected }
            }.map { it.phone }
            if (eligiblePhones.isEmpty()) { onLog("Không có thiết bị khả dụng để ghép cặp"); return@getAllUsers }

            currentCheckingPhones = eligiblePhones
            batchResetStatusParing(eligiblePhones) {
                sendStatusCheckToUsers(eligiblePhones)
            }

            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            pingCheckHandler = handler
            val runnable = Runnable {
                currentCheckingPhones = emptyList()
                getReadyUsersDirect { readyUsers ->
                    val qualified = when (normalizedScope) {
                        "group" -> readyUsers.filter { it.groupId == groupId }
                        else -> readyUsers
                    }

                    // Strict validation: Only count those who actually pass the health monitor criteria
                    val validUsers = qualified.filter { user ->
                        if (user.accountBalance == 0L && !user.alwaysPairZeroBalance) {
                            updateInsufficientBalance(user.phone, true)
                            updateUserStatusParing(user.phone, false)
                            false
                        } else {
                            true
                        }
                    }

                    if (validUsers.size >= 2) {
                        onLog("Xác nhận ${validUsers.size} thiết bị sẵn sàng. Bắt đầu ghép cặp...")
                        when (normalizedScope) {
                            "global" -> performToggleGlobalAutoPairing(true)
                            "all_groups" -> {
                                val eligibleAllGroupIds = getEligibleAllGroupIds(validUsers)
                                if (eligibleAllGroupIds.isNotEmpty()) performToggleAllGroupsAutoPairing(true)
                                else onLog("Không có nhóm nào đủ 2 thành viên hợp lệ")
                            }
                            "group" -> performToggleGroupAutoPairing(groupId, true)
                        }
                    } else {
                        onLog("Không đủ thiết bị hợp lệ (online & có số dư) để bắt đầu. Cần ít nhất 2, có ${validUsers.size}")
                        // Ensure it's off if check fails
                        when (normalizedScope) {
                            "global" -> performToggleGlobalAutoPairing(false)
                            "all_groups" -> performToggleAllGroupsAutoPairing(false)
                            "group" -> performToggleGroupAutoPairing(groupId, false)
                        }
                    }

                    // Update disconnected status for those who didn't respond
                    val qualifiedPhones = qualified.map { it.phone }.toSet()
                    allUsers.filter { it.role == "user" && (normalizedScope != "group" || it.groupId == groupId) }
                        .filter { it.phone !in qualifiedPhones }
                        .forEach { updateDisconnected(it.phone, true) }
                }
            }
            pingCheckRunnable = runnable
            handler.postDelayed(runnable, Constants.OFFLINE_CHECK_DURATION_MS)
        }
    }

    private var controllerId: String? = null
    fun getControllerId(): String {
        if (controllerId == null) {
            controllerId = prefs.getString("device_controller_id", null)
            if (controllerId == null) { controllerId = UUID.randomUUID().toString(); prefs.edit().putString("device_controller_id", controllerId).apply() }
        }
        return controllerId!!
    }

    fun setAsController(callback: ((Boolean) -> Unit)? = null) = settingsRepo.setAsController(getControllerId(), callback)
    fun refreshControllerTimestamp() = settingsRepo.refreshControllerTimestamp(getControllerId())
    fun isCurrentController(callback: (Boolean) -> Unit) = settingsRepo.isCurrentController(getControllerId(), callback)
    fun listenControllerStatus(onUpdate: (Boolean) -> Unit) = settingsRepo.listenControllerStatus(getControllerId(), onUpdate)
    fun clearController() = settingsRepo.clearController(getControllerId())

    fun performToggleGlobalAutoPairing(enabled: Boolean, onCleanup: (() -> Unit)? = null) {
        setAsController()
        if (enabled) {
            setMasterAutoCallEnabled(true)
            getAllGroups { groups -> groups.forEach { setGroupAutoPairingEnabled(it.id, false) } }
        }
        setGlobalAutoPairingEnabled(enabled)
        if (!enabled) {
            setMasterAutoCallEnabled(false)
            resetGlobalHistory()
            resetAllPairingData(roomCode)
            clearController(); RandomPoolUtil.clearAllPools(context); RandomPoolUtil.clearSharedPool(roomCode); onCleanup?.invoke()
        }
        if (enabled) {
            getAllGroups { groups -> groups.forEach { resetGroupHistory(it.id) } }
            userRepo.getAllUsers { all -> 
                all.filter { it.role == "user" && (it.currentPartner.isNotEmpty() || it.status != "idle") }
                    .forEach { clearAutoPairingState(it.phone) } 
                onCleanup?.invoke()
            }
        }
    }

    fun performToggleAllGroupsAutoPairing(enabled: Boolean, onCleanup: (() -> Unit)? = null) {
        if (enabled) {
            getAllGroups { groups ->
                userRepo.getAllUsers { allUsers ->
                    val eligibleGroupIds = getEligibleAllGroupIds(allUsers.filter { it.role == "user" && it.status_paring && !it.disconnected && (it.accountBalance != 0L || it.alwaysPairZeroBalance) })
                    if (eligibleGroupIds.isEmpty()) {
                        setMasterAutoCallEnabled(false); setGlobalAutoPairingEnabled(false)
                        groups.forEach { setGroupAutoPairingEnabled(it.id, false) }
                        clearController(); onCleanup?.invoke(); return@getAllUsers
                    }
                    setAsController(); setMasterAutoCallEnabled(true); setGlobalAutoPairingEnabled(false)
                    groups.forEach { group ->
                        val shouldEnable = group.id in eligibleGroupIds
                        setGroupAutoPairingEnabled(group.id, shouldEnable)
                        if (shouldEnable) getGroupHistory(group.id) { history -> if (history.isNotEmpty()) resetGroupHistory(group.id) }
                        else resetGroupHistory(group.id)
                    }
                    resetGlobalHistory()
                    allUsers.filter { it.currentPartner.isNotEmpty() || (it.status.isNotEmpty() && it.status != "idle") }.forEach { clearAutoPairingState(it.phone) }
                    onCleanup?.invoke()
                }
            }
        } else {
            setAsController(); setMasterAutoCallEnabled(false)
            getAllGroups { groups -> groups.forEach { setGroupAutoPairingEnabled(it.id, false); resetGroupHistory(it.id) } }
            resetAllPairingData(roomCode)
            clearController(); RandomPoolUtil.clearAllPools(context); RandomPoolUtil.clearSharedPool(roomCode); onCleanup?.invoke()
        }
    }

    fun performToggleGroupAutoPairing(groupId: String, enabled: Boolean, onCleanup: (() -> Unit)? = null) {
        setAsController()
        if (enabled) {
            setMasterAutoCallEnabled(true)
            setGroupAutoPairingEnabled(groupId, true)
            
            // Clean up states for group members immediately
            userRepo.getUsersByGroup(groupId, "user") { members ->
                members.forEach { m ->
                    if (m.currentPartner.isNotEmpty() || (m.status.isNotEmpty() && m.status != "idle")) {
                        clearAutoPairingState(m.phone)
                    }
                }
                getGroupHistory(groupId) { history -> 
                    if (history.isNotEmpty()) resetGroupHistory(groupId)
                    onCleanup?.invoke()
                }
            }
        } else {
            setGroupAutoPairingEnabled(groupId, false)
            resetGroupHistory(groupId)
            resetGroupPairingData(groupId)
            RandomPoolUtil.clearAllPools(context); RandomPoolUtil.clearSharedPool(roomCode)
            getMasterAutoCallEnabled { masterEnabled ->
                if (masterEnabled) {
                    getAllGroups { allGroups -> 
                        if (allGroups.none { it.id != groupId && it.autoPairingEnabled }) {
                            setMasterAutoCallEnabled(false)
                        }
                    }
                }
            }
            onCleanup?.invoke()
        }
    }

    fun fetchMySettings(callback: (Int, Int, Int, Int, String) -> Unit) {
        val myPhone = phone ?: return
        userRepo.getUser(myPhone) { doc ->
            if (doc != null) {
                hangupDelaySec = doc.hangupDelay; recallDelaySec = doc.recallDelay
                maxHangupDelaySec = doc.maxHangupDelay; maxRecallDelaySec = doc.maxRecallDelay; callMode = doc.callMode
                callback(doc.hangupDelay, doc.recallDelay, doc.maxHangupDelay, doc.maxRecallDelay, doc.callMode)
            } else {
                callback(hangupDelaySec, recallDelaySec, maxHangupDelaySec, maxRecallDelaySec, callMode)
            }
        }
    }

    // --- Cache Operations (Offline Support) ---
    fun cacheCurrentUserData() {
        val myPhone = phone ?: return
        cachedUserRepo.cacheUserSettings(myPhone, hangupDelaySec, recallDelaySec, maxHangupDelaySec, maxRecallDelaySec, callMode)
    }

    fun getCachedUserData(phone: String): CachedUserData? {
        val settings = cachedUserRepo.getCachedSettings(phone) ?: return null
        return CachedUserData(
            phone = phone,
            hangupDelay = (settings["hangupDelay"] as? Number)?.toInt() ?: Constants.DEFAULT_HANGUP_DELAY_SEC,
            recallDelay = (settings["recallDelay"] as? Number)?.toInt() ?: Constants.DEFAULT_RECALL_DELAY_SEC,
            maxHangup = (settings["maxHangup"] as? Number)?.toInt() ?: 0,
            maxRecall = (settings["maxRecall"] as? Number)?.toInt() ?: 0,
            callMode = settings["callMode"] as? String ?: Constants.CALL_MODE_BIDIRECTIONAL
        )
    }

    fun clearUserCache() {
        cachedUserRepo.clearAllCache()
    }

    companion object {
        @Volatile private var instance: AuthRepository? = null
        fun getInstance(context: Context): AuthRepository {
            return instance ?: synchronized(this) { instance ?: AuthRepository(context.applicationContext).also { instance = it } }
        }
    }
}

data class CachedUserData(
    val phone: String,
    val hangupDelay: Int,
    val recallDelay: Int,
    val maxHangup: Int,
    val maxRecall: Int,
    val callMode: String
)

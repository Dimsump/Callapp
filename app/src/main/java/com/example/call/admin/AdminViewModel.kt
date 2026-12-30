package com.example.call.admin

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.example.call.AuthRepository
import com.example.call.models.User
import com.example.call.models.Group
import com.example.call.Constants
import com.example.call.repository.DataListenerRegistration
import com.example.call.models.AutoCallSchedule

/** State broadcast during the ping-check pre-check before enabling auto-pairing. */
data class OfflineCheckState(val countdown: Int, val scope: String, val groupId: String = "")

class AdminViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = AuthRepository.getInstance(application)

    init {
        // Only reset pairing data if the system is completely idle (switches OFF and history EMPTY)
        // as requested to prevent clearing active data unnecessarily.
        val rc = repository.roomCode
        if (rc.isNotEmpty()) {
            repository.checkSystemIdle { isIdle ->
                if (isIdle) {
                    repository.resetAllPairingData(rc)
                }
            }
        }
    }

    private val _offlineCheckState = MutableLiveData<OfflineCheckState?>()
    val offlineCheckState: LiveData<OfflineCheckState?> = _offlineCheckState

    // Shared list for AdminStats
    var currentStatsList: List<com.example.call.models.CallStat> = emptyList()

    private var offlineCheckHandler: android.os.Handler? = null
    private var offlineCheckTickRunnable: Runnable? = null
    
    fun getAllGroups(callback: (List<Group>) -> Unit) {
        repository.getAllGroups(callback)
    }

    private val _users = MutableLiveData<List<User>>()
    val users: LiveData<List<User>> = _users

    private val _operationStatus = MutableLiveData<String?>()
    val operationStatus: LiveData<String?> = _operationStatus

    // Notifications for call timeouts (fromPhone, targetPhone)
    private val _callTimeoutNotification = MutableLiveData<Pair<String, String>?>()
    val callTimeoutNotification: LiveData<Pair<String, String>?> = _callTimeoutNotification
    
    // Notifications for auto-pairing disabled due to low user count
    private val _autoDisableNotification = MutableLiveData<String?>()
    val autoDisableNotification: LiveData<String?> = _autoDisableNotification

    private var userListener: DataListenerRegistration? = null
    private val offlineCheckDurationSeconds: Int
        get() = kotlin.math.ceil(Constants.OFFLINE_CHECK_DURATION_MS / 1000.0).toInt()

    fun startUserListener() {
        if (userListener != null) return
        val adminRoomCode = repository.roomCode
        if (adminRoomCode.isNotEmpty()) {
            // Scoped to admin's room_code — only see users in this admin's room
            userListener = repository.listenUsersByRoomCode(adminRoomCode) { list ->
                _users.postValue(list)
            }
        } else {
            // Fallback: no room_code yet (legacy data) — show all
            userListener = repository.listenAllUsers { list ->
                _users.postValue(list)
            }
        }
    }

    fun updateRole(phone: String, newRole: String) {
        repository.updateUserRole(phone, newRole) { success ->
            if (success) {
                _operationStatus.postValue("Đã cập nhật quyền cho $phone")
            } else {
                _operationStatus.postValue("Lỗi cập nhật quyền")
            }
        }
    }

    fun deleteUser(phone: String) {
        repository.deleteUser(phone) { success ->
            if (success) {
                _operationStatus.postValue("Đã xóa người dùng $phone")
            } else {
                _operationStatus.postValue("Lỗi xóa người dùng")
            }
        }
    }

    fun registerUser(phone: String, role: String) {
        // Users created by admin automatically inherit the admin's room_code
        val adminRoomCode = repository.roomCode
        
        // Validate room code first
        if (adminRoomCode.isEmpty()) {
            _operationStatus.postValue("Lỗi: Admin chưa có mã phòng")
            return
        }
        
        // Check if user already exists
        repository.checkUserExists(phone) { exists ->
            if (exists) {
                _operationStatus.postValue("Lỗi: Tài khoản $phone đã tồn tại")
                return@checkUserExists
            }
            
            // Proceed with registration
            try {
                repository.registerUser(phone, role, adminRoomCode) { success, error ->
                    if (success) {
                        _operationStatus.postValue("Đã thêm tài khoản $phone ($role) | mã phòng: $adminRoomCode")
                    } else {
                        val errorMsg = error ?: "Lỗi thêm tài khoản"
                        Log.e("AdminViewModel", "registerUser failed: $errorMsg")
                        _operationStatus.postValue("Lỗi: $errorMsg")
                    }
                }
            } catch (e: Exception) {
                Log.e("AdminViewModel", "registerUser exception", e)
                _operationStatus.postValue("Lỗi: ${e.message ?: "Không thể kết nối đến database"}")
            }
        }
    }

    fun updateUserSettings(phone: String, hDelay: Int, rDelay: Int, maxHangup: Int = 0, maxRecall: Int = 0, alwaysPair: Boolean = false) {
        repository.updateUserSettings(phone, hDelay, rDelay, maxHangup, maxRecall, alwaysPair) { success ->
            if (success) {
                _operationStatus.postValue("Đã cập nhật cài đặt cho $phone")
            } else {
                _operationStatus.postValue("Lỗi cập nhật cài đặt")
            }
        }
    }

    fun updateCallMode(phone: String, callMode: String) {
        repository.updateUserCallMode(phone, callMode) { success ->
            if (success) {
                val modeName = when (callMode) {
                    "call_only" -> "Chỉ gọi"
                    "receive_only" -> "Chỉ nhận"
                    else -> "Liên lạc 2 chiều"
                }
                _operationStatus.postValue("Đã cập nhật chế độ: $modeName cho $phone")
            } else {
                _operationStatus.postValue("Lỗi cập nhật chế độ liên lạc")
            }
        }
    }

    fun loadDefaultSettings(callback: (Int, Int, Int, Int) -> Unit) {
        repository.getDefaultSettings(callback)
    }

    fun saveDefaultSettings(hangupDelay: Int, recallDelay: Int, maxHangupDelay: Int, maxRecallDelay: Int, applyToAll: Boolean = false) {
        repository.getDefaultSettings { currentHangup, currentRecall, currentMax, currentMaxR ->
            // Save the new defaults first
            repository.setDefaultSettings(hangupDelay, recallDelay, maxHangupDelay, maxRecallDelay) { success ->
                if (success) {
                    // OPTIMIZED: Only update users if values actually changed
                    if (hangupDelay == currentHangup && recallDelay == currentRecall && maxHangupDelay == currentMax && maxRecallDelay == currentMaxR && !applyToAll) {
                        _operationStatus.postValue("Cài đặt mặc định không thay đổi")
                        return@setDefaultSettings
                    }
                    
                    repository.getAllUsers { users ->
                        val usersToUpdate = if (applyToAll) {
                            users.filter { it.role == "user" }
                        } else {
                            users.filter { it.hangupDelay == currentHangup && it.recallDelay == currentRecall && it.maxHangupDelay == currentMax && it.maxRecallDelay == currentMaxR }
                        }
                        
                        // OPTIMIZED: Only update users that need changes
                        var updatedCount = 0
                        usersToUpdate.forEach { user ->
                            val needsHangupUpdate = user.hangupDelay != hangupDelay
                            val needsRecallUpdate = user.recallDelay != recallDelay
                            val needsMaxHoldUpdate = user.maxHangupDelay != maxHangupDelay
                            val needsMaxRecallUpdate = user.maxRecallDelay != maxRecallDelay
                            
                            if (needsHangupUpdate || needsRecallUpdate || needsMaxHoldUpdate || needsMaxRecallUpdate) {
                                repository.updateUserSettings(
                                    user.phone, 
                                    hangupDelay, 
                                    recallDelay, 
                                    maxHangupDelay, 
                                    maxRecallDelay, 
                                    user.alwaysPairZeroBalance
                                ) { }
                                updatedCount++
                            }
                        }
                        
                        if (applyToAll) {
                            _operationStatus.postValue("Đã lưu cài đặt và áp dụng cho $updatedCount người dùng")
                        } else {
                            _operationStatus.postValue("Đã lưu cài đặt mặc định (cập nhật $updatedCount người)")
                        }
                    }
                } else {
                    _operationStatus.postValue("Lỗi lưu cài đặt mặc định")
                }
            }
        }
    }

    // Schedule Watcher
    private var scheduleHandler: android.os.Handler? = null
    private var scheduleRunnable: Runnable? = null
    // Broadcast Receiver for Service Logs
    private val logReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == AutoPairingService.ACTION_AUTO_PAIRING_LOG) {
                val message = intent.getStringExtra(AutoPairingService.EXTRA_LOG_MESSAGE)
                if (!message.isNullOrEmpty()) {
                    if (message.startsWith("AUTO_DISABLE_")) {
                        _autoDisableNotification.postValue(message)
                    } else {
                        _operationStatus.postValue(message)
                    }
                }
            }
        }
    }
    
    // Broadcast Receiver for auto-restart pairing loop (hiển thẻ card đếm ngược trên UI)
    private val restartPairingReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            when (intent?.action) {
                AutoPairingService.ACTION_RESTART_GROUP_PAIRING -> {
                    val scope = intent.getStringExtra(AutoPairingService.EXTRA_RESTART_SCOPE) ?: return
                    val groupId = intent.getStringExtra(AutoPairingService.EXTRA_RESTART_GROUP_ID) ?: ""

                    Log.i("AdminViewModel", "Nhận yêu cầu restart vòng lặp: scope=$scope, groupId=$groupId")
                    _operationStatus.postValue("Hết vòng lặp. Đang kiểm tra lại online/số dư...")

                    val viewModelScope = when (scope) {
                        "system" -> "global"
                        "specific_group" -> "group"
                        else -> scope
                    }
                    repository.startAutoCallWithPingCheck(viewModelScope, groupId) { /* logs via broadcast */ }
                }
                AutoPairingService.ACTION_PAIRING_CYCLE_COMPLETE -> {
                    // Hết chu kỳ ghép cặp → hiện thẻ card kiểm tra online + số dư trên UI
                    val cycleScope = intent.getStringExtra("cycle_scope") ?: return
                    val groupId = intent.getStringExtra("cycle_group_id") ?: ""

                    Log.i("AdminViewModel", "Chu kỳ ghép cặp hoàn tất: scope=$cycleScope, groupId=$groupId")
                    _operationStatus.postValue("Hoàn tất chu kỳ. Đang kiểm tra lại online/số dư...")

                    val viewModelScope = when (cycleScope) {
                        "system" -> "global"
                        "specific_group" -> "group"
                        else -> cycleScope // "all_groups" giữ nguyên
                    }
                    repository.startAutoCallWithPingCheck(viewModelScope, groupId) { /* logs via broadcast */ }
                }
                Constants.ACTION_OFFLINE_CHECK_STARTED -> {
                    val scope = intent.getStringExtra(Constants.EXTRA_CHECK_SCOPE) ?: "global"
                    val receivedGroupId = intent.getStringExtra(Constants.EXTRA_CHECK_GROUP_ID) ?: ""
                    Log.i("AdminViewModel", "Nhận broadcast bắt đầu kiểm tra: scope=$scope, groupId=$receivedGroupId")
                    _operationStatus.postValue("Đang kiểm tra online & số dư...")
                    showOfflineCheckCountdownOnly(scope, receivedGroupId)
                }
            }
        }
    }

    init {
        // Start the AutoPairingService to handle background tasks
        val intent = android.content.Intent(application, AutoPairingService::class.java)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            try {
                application.startForegroundService(intent)
            } catch (e: Exception) {
                Log.e("AdminViewModel", "Lỗi khởi động AutoPairingService: ${e.message}")
            }
        } else {
            application.startService(intent)
        }
        
        // Register receiver for Service Logs
        val logFilter = android.content.IntentFilter(AutoPairingService.ACTION_AUTO_PAIRING_LOG)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            application.registerReceiver(logReceiver, logFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            application.registerReceiver(logReceiver, logFilter)
        }
        
        // Register receiver for restart pairing loop + cycle complete (để hiện card đếm ngược trên UI Admin)
        val restartFilter = android.content.IntentFilter().apply {
            addAction(AutoPairingService.ACTION_RESTART_GROUP_PAIRING)
            addAction(AutoPairingService.ACTION_PAIRING_CYCLE_COMPLETE)
            addAction(Constants.ACTION_OFFLINE_CHECK_STARTED)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            application.registerReceiver(restartPairingReceiver, restartFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            application.registerReceiver(restartPairingReceiver, restartFilter)
        }
        
        // Sync UI state if a check is already running (e.g., when opening GroupDetailActivity mid-check)
        repository.getActiveCheckInfo()?.let { (scope, gid, startTs) ->
            val elapsed = (System.currentTimeMillis() - startTs) / 1000
            val remaining = (offlineCheckDurationSeconds - elapsed).toInt()
            if (remaining > 0) {
                Log.i("AdminViewModel", "Phát hiện kiểm tra đang chạy. Khôi phục đếm ngược: $remaining giây (scope=$scope, gid=$gid)")
                showOfflineCheckCountdownOnly(scope, gid, remaining)
            }
        }
    }

    fun loadAutoCallSchedules(callback: (List<AutoCallSchedule>) -> Unit) {
        repository.getAutoCallSchedules(callback)
    }

    fun listenAutoCallSchedules(callback: (List<AutoCallSchedule>) -> Unit): DataListenerRegistration {
        return repository.listenAutoCallSchedules(callback)
    }

    fun saveAutoCallSchedule(schedule: AutoCallSchedule) {
        // Set this device as controller when saving schedule
        repository.setAsController()
        
        repository.upsertAutoCallSchedule(schedule) { success ->
            if (success) {
                _operationStatus.postValue("Đã lưu lịch tự động gọi")

                // Apply schedule immediately if it should be active now to speed up pairing
                try {
                    val now = java.util.Calendar.getInstance()
                    val currentHour = now.get(java.util.Calendar.HOUR_OF_DAY)
                    val currentMinute = now.get(java.util.Calendar.MINUTE)
                    val currentVal = currentHour * 60 + currentMinute

                    fun parseTimeVal(timeStr: String): Int {
                        return try {
                            val parts = timeStr.split(":")
                            val h = parts.getOrNull(0)?.trim()?.toInt() ?: 0
                            val m = parts.getOrNull(1)?.trim()?.toInt() ?: 0
                            h * 60 + m
                        } catch (e: Exception) { 0 }
                    }

                    val startVal = parseTimeVal(schedule.startTime)
                    val endVal = parseTimeVal(schedule.endTime)
                    val isActive = if (startVal <= endVal) {
                        currentVal >= startVal && currentVal < endVal
                    } else if (startVal > endVal) {
                        // overnight
                        currentVal >= startVal || currentVal < endVal
                    } else {
                        false
                    }

                    val todayMatches = when {
                        schedule.runOnDate.isNotEmpty() -> true
                        schedule.daysOfWeek.isNotEmpty() -> schedule.daysOfWeek.contains(now.get(java.util.Calendar.DAY_OF_WEEK))
                        else -> false
                    }

                    if (isActive && todayMatches && schedule.scheduleEnabled) {
                        // Bật tự động gọi: "Mô phỏng" user ấn bật
                        when (schedule.scope) {
                            "system" -> toggleGlobalAutoPairing(true)
                            "all_groups" -> startMasterAutoCallWithCheck()
                            "specific_group" -> if (schedule.targetGroupId.isNotEmpty()) {
                                toggleGroupAutoPairing(schedule.targetGroupId, true)
                            }
                        }
                    } else if (false) {
                        // "Mô phỏng" user ấn tắt
                        when (schedule.scope) {
                            "system" -> toggleGlobalAutoPairing(false)
                            "all_groups" -> {
                                setMasterAutoCall(false)
                                toggleAllGroupsAutoPairing(false)
                            }
                            "specific_group" -> if (schedule.targetGroupId.isNotEmpty()) {
                                toggleGroupAutoPairing(schedule.targetGroupId, false)
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Log but don't fail save
                    android.util.Log.e("AdminViewModel", "Failed to apply schedule immediately: ${e.message}")
                }

            } else {
                _operationStatus.postValue("Lỗi lưu lịch tự động gọi")
            }
        }
    }

    fun setAutoCallScheduleEnabled(scheduleId: String, scheduleEnabled: Boolean) {
        repository.updateAutoCallScheduleToggle(scheduleId, scheduleEnabled) { success ->
            if (success) {
                _operationStatus.postValue(if (scheduleEnabled) "Da bat lich" else "Da tat lich")
            } else {
                _operationStatus.postValue("Loi cap nhat lich")
            }
        }
    }

    fun deleteAutoCallSchedule(scheduleId: String) {
        repository.deleteAutoCallSchedule(scheduleId) { success ->
            if (success) {
                _operationStatus.postValue("Da xoa lich tu dong goi")
            } else {
                _operationStatus.postValue("Loi xoa lich tu dong goi")
            }
        }
    }

    fun disableAutoCallSchedule() {
        com.example.call.TursoClient.pollingIntervalMs = com.example.call.TursoClient.ACTIVE_POLLING_INTERVAL_MS
        repository.clearAutoCallSchedule { success ->
            if (success) {
                _operationStatus.postValue("Đã tắt cấu hình tự động gọi")
                // Note: callers should invoke the toggle methods explicitly if they want to immediately
                // turn off all pairing. This avoids duplicate calls when UI already handles it.
            } else {
                _operationStatus.postValue("Lỗi khi tắt cấu hình")
            }
        }
    }



    fun setMasterAutoCall(enabled: Boolean) {
        com.example.call.TursoClient.pollingIntervalMs = com.example.call.TursoClient.ACTIVE_POLLING_INTERVAL_MS
        repository.setMasterAutoCallEnabled(enabled)
    }

    fun startCallTimeoutListener() {
        val myPhone = repository.phone ?: return
        repository.listenForSignals(myPhone) { from, _, type, target ->
            if (type == Constants.TYPE_CALL_TIMEOUT_NOTIFICATION) {
                // payload: from = caller, target = other party
                _callTimeoutNotification.postValue(Pair(from, target ?: ""))
            }
        }
    }

    fun listenMasterAutoCall(onUpdate: (Boolean) -> Unit) = repository.listenMasterAutoCallEnabled(onUpdate)

    fun toggleAllGroupsAutoPairing(enabled: Boolean) {
        com.example.call.TursoClient.pollingIntervalMs = com.example.call.TursoClient.ACTIVE_POLLING_INTERVAL_MS
        if (!enabled) {
            setMasterAutoCall(false) // Tắt master switch
            repository.performToggleAllGroupsAutoPairing(false)
            hangupAllGlobalCalls()
            _operationStatus.postValue("Đã tắt tự động gọi cho tất cả nhóm và ngắt các cuộc gọi đang diễn ra")
            return
        }
        // Enable path: delegate to central ping-check
        repository.startAutoCallWithPingCheck("all_groups") { log -> _operationStatus.postValue(log) }
    }

    /** Called by AdminGroupFragment when enabling master auto-call; runs 5s pre-check first. */
    fun startMasterAutoCallWithCheck() {
        com.example.call.TursoClient.pollingIntervalMs = com.example.call.TursoClient.ACTIVE_POLLING_INTERVAL_MS
        repository.startAutoCallWithPingCheck("all_groups") { log -> _operationStatus.postValue(log) }
    }

    fun toggleGroupAutoPairing(groupId: String, enabled: Boolean) {
        com.example.call.TursoClient.pollingIntervalMs = com.example.call.TursoClient.ACTIVE_POLLING_INTERVAL_MS
        if (!enabled) {
            repository.performToggleGroupAutoPairing(groupId, false)
            hangupAllGroupCalls(groupId)
            return
        }
        // Enable path: 5s pre-check
        repository.startAutoCallWithPingCheck("group", groupId) { log -> _operationStatus.postValue(log) }
    }

    fun toggleGlobalAutoPairing(enabled: Boolean) {
        com.example.call.TursoClient.pollingIntervalMs = com.example.call.TursoClient.ACTIVE_POLLING_INTERVAL_MS
        if (!enabled) {
            repository.performToggleGlobalAutoPairing(false)
            hangupAllGlobalCalls()
            return
        }
        // Enable path: 5s pre-check
        repository.startAutoCallWithPingCheck("global") { log -> _operationStatus.postValue(log) }
    }

    /** Clears all auto-call states and disables the schedule. Simplifies "Turn Off Configuration" action. */
    fun disableAutoCallScheduleAndAllModes() {
        setMasterAutoCall(false)
        toggleAllGroupsAutoPairing(false)
        toggleGlobalAutoPairing(false)
        disableAutoCallSchedule()
    }

    fun cancelOfflineCheck() {
        // Lấy scope trước khi xóa state
        val currentState = _offlineCheckState.value
        val checkInfo = repository.getActiveCheckInfo()
        val scope = currentState?.scope ?: checkInfo?.first ?: "global"
        val groupId = currentState?.groupId ?: checkInfo?.second ?: ""

        // Dừng countdown UI ticker
        offlineCheckTickRunnable?.let { offlineCheckHandler?.removeCallbacks(it) }
        offlineCheckHandler?.removeCallbacksAndMessages(null)

        // Hủy ping check phía Repository (gửi TYPE_CANCEL_CHECK tới user devices)
        repository.cancelPingCheck()

        // Broadcast tới AutoPairingService: dừng PairHealthMonitor checks + tắt auto-call
        val cancelIntent = android.content.Intent(AutoPairingService.ACTION_CANCEL_HEALTH_CHECK)
        cancelIntent.putExtra(AutoPairingService.EXTRA_CANCEL_SCOPE, scope)
        cancelIntent.putExtra(AutoPairingService.EXTRA_CANCEL_GROUP_ID, groupId)
        cancelIntent.setPackage(getApplication<android.app.Application>().packageName)
        getApplication<android.app.Application>().sendBroadcast(cancelIntent)

        _offlineCheckState.postValue(null)
        _operationStatus.postValue("Đã hủy kiểm tra kết nối")
    }

    /**
     * Chỉ hiện card đếm ngược trên UI MÀ KHÔNG gửi ping.
     * Dùng khi Service (lịch tự động) đã gửi ping rồi, ViewModel chỉ cần sync UI.
     */
    private fun showOfflineCheckCountdownOnly(
        scope: String,
        groupId: String,
        initialCountdown: Int? = null
    ) {
        offlineCheckTickRunnable?.let { offlineCheckHandler?.removeCallbacks(it) }
        offlineCheckHandler?.removeCallbacksAndMessages(null)
        _offlineCheckState.postValue(null)

        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        offlineCheckHandler = handler
        var countdown = initialCountdown ?: offlineCheckDurationSeconds
        _offlineCheckState.postValue(OfflineCheckState(countdown, scope, groupId))

        val tickRunnable = object : Runnable {
            override fun run() {
                countdown--
                if (countdown > 0) {
                    _offlineCheckState.postValue(OfflineCheckState(countdown, scope, groupId))
                    handler.postDelayed(this, 1000)
                } else {
                    _offlineCheckState.postValue(null)
                }
            }
        }
        offlineCheckTickRunnable = tickRunnable
        handler.postDelayed(tickRunnable, 1000)
    }


    fun listenGlobalAutoPairing(onUpdate: (Boolean) -> Unit) = repository.listenGlobalAutoPairingEnabled(onUpdate)

    fun startGlobalAutoPairingWatcher() {
        // Logic moved to Service (managed by DB property)
        // This function is kept empty to avoid breaking callers if any
    }

    fun stopGlobalAutoPairingWatcher() {
        // Logic moved to Service
    }

    override fun onCleared() {
        super.onCleared()
        userListener?.remove()
        offlineCheckTickRunnable?.let { offlineCheckHandler?.removeCallbacks(it) }
        offlineCheckHandler?.removeCallbacksAndMessages(null)
        try {
            getApplication<Application>().unregisterReceiver(logReceiver)
        } catch (e: Exception) {
            // Ignore if not registered
        }
        try {
            getApplication<Application>().unregisterReceiver(restartPairingReceiver)
        } catch (e: Exception) {
            // Ignore if not registered
        }
    }



    fun hangupAllGroupCalls(groupId: String) {
        repository.getAllUsers { users ->
            val pairedMembers = users.filter { it.groupId == groupId && it.currentPartner.isNotEmpty() }
            if (pairedMembers.isEmpty()) {
                _operationStatus.postValue("Không có cuộc gọi nào đang diễn ra trong nhóm")
            } else {
                repository.batchHangupAndClear(pairedMembers.map { it.phone })
                _operationStatus.postValue("Đã gửi lệnh ngắt máy tới ${pairedMembers.size} thành viên")
            }
        }
    }

    fun hangupAllGlobalCalls() {
        repository.getAllUsers { users ->
            val pairedUsers = users.filter { it.currentPartner.isNotEmpty() }
            if (pairedUsers.isEmpty()) {
                _operationStatus.postValue("Không có cuộc gọi nào đang diễn ra")
            } else {
                repository.batchHangupAndClear(pairedUsers.map { it.phone })
                _operationStatus.postValue("Đã gửi lệnh ngắt máy tới ${pairedUsers.size} người dùng")
            }
        }
    }
}




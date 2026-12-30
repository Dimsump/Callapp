package com.example.call.admin

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.call.AuthRepository
import com.example.call.Constants
import com.example.call.MainActivity
import com.example.call.models.User
import com.example.call.models.Group
import com.example.call.R
import com.example.call.handlers.GlobalPairingHandler
import com.example.call.handlers.GroupPairingHandler
import com.example.call.handlers.PairingExecutor
import com.example.call.handlers.PairHealthMonitor
import com.example.call.handlers.ScheduleHandler
import com.example.call.repository.DataListenerRegistration
import com.example.call.TursoClient

class AutoPairingService : Service() {

    private lateinit var repository: AuthRepository
    private val channelId = "AutoPairingChannel"
    private val notificationId = 101

    // Handlers
    private lateinit var pairingExecutor: PairingExecutor
    private lateinit var scheduleHandler: ScheduleHandler
    private lateinit var groupPairingHandler: GroupPairingHandler
    private lateinit var globalPairingHandler: GlobalPairingHandler
    private lateinit var pairHealthMonitor: PairHealthMonitor

    // State trackers to minimize DB writes & UI Notifications
    private var lastMasterEnabled: Boolean? = null
    private val lastGroupEnabled = mutableMapOf<String, Boolean>()
    private var lastGlobalEnabled: Boolean? = null

    // Testing mode flag
    private var isTestModeActive: Boolean = false
    private var testModeListener: DataListenerRegistration? = null
    private var masterListener: DataListenerRegistration? = null
    private var globalListener: DataListenerRegistration? = null
    private var groupsListener: DataListenerRegistration? = null
    private var usersListener: DataListenerRegistration? = null
    
    // Track if any auto-call feature is currently active
    private var isAnyAutoCallActive: Boolean = false
    private var lastTestModeLogged: Boolean? = null
    private var lastInsufficientCount: Int = -1
    
    // Controller status
    private var isController: Boolean = false
    private var controllerListener: DataListenerRegistration? = null
    private var controllerRefreshHandler: Handler? = null
    private var controllerRefreshRunnable: Runnable? = null
    // Receiver xử lý hủy health check khi admin bấm X trên card đếm ngược
    private val cancelHealthCheckReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_CANCEL_HEALTH_CHECK) return
            val scope = intent.getStringExtra(EXTRA_CANCEL_SCOPE) ?: "global"
            val groupId = intent.getStringExtra(EXTRA_CANCEL_GROUP_ID) ?: ""
            Log.i("AutoPairingService", "Hủy health check theo yêu cầu admin: scope=$scope, groupId=$groupId")

            // 1. Dừng tất cả pending health checks trong PairHealthMonitor
            pairHealthMonitor.cancelAllChecks()
            // 2. Hủy ping check phía Repository
            repository.cancelPingCheck()
            // 3. Tắt auto-call theo scope đang kiểm tra
            when (scope) {
                "global" -> {
                    if (lastGlobalEnabled == true) {
                        repository.performToggleGlobalAutoPairing(false)
                        sendLog("Đã hủy kiểm tra và tắt tự động gọi toàn cục")
                    }
                }
                "all_groups" -> {
                    repository.performToggleAllGroupsAutoPairing(false)
                    sendLog("Đã hủy kiểm tra và tắt tự động gọi tất cả nhóm")
                }
                "group" -> {
                    if (groupId.isNotEmpty() && lastGroupEnabled[groupId] == true) {
                        repository.performToggleGroupAutoPairing(groupId, false) {}
                        sendLog("Đã hủy kiểm tra và tắt tự động gọi nhóm $groupId")
                    }
                }
            }
        }
    }

    // Receiver xử lý restart ghép cặp sau khi lịch sử kết hợp bị reset
    private val restartPairingReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_RESTART_GROUP_PAIRING) return
            val scope = intent.getStringExtra("restart_scope") ?: return
            val groupId = intent.getStringExtra("restart_group_id") ?: ""
            Log.i("AutoPairingService", "Nhận lệnh restart ghép cặp: scope=$scope, groupId=$groupId")
            when (scope) {
                "specific_group" -> {
                    if (groupId.isNotEmpty() && lastGroupEnabled[groupId] == true) {
                        groupPairingHandler.runGroupAutoPairing(groupId) { isController }
                    }
                }
                "system" -> {
                    if (lastGlobalEnabled == true) {
                        globalPairingHandler.runGlobalAutoPairing { isController }
                    }
                }
                "all_groups" -> {
                    repository.getAllGroups { groups ->
                        groups.forEach { g ->
                            if (lastGroupEnabled[g.id] == true) {
                                groupPairingHandler.runGroupAutoPairing(g.id) { isController }
                            }
                        }
                    }
                }
            }
        }
    }

    // Receiver for admin handling zero-balance dialog completion
    private val zeroBalanceDoneReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == Constants.ACTION_ZERO_BALANCE_USERS_DONE) {
                // Admin finished handling zero-balance list; trigger immediate pairing checks for enabled groups
                repository.getAllGroups { groups ->
                    groups.forEach { g ->
                        val enabled = lastGroupEnabled[g.id] ?: false
                        if (enabled) {
                            try {
                                groupPairingHandler.runGroupAutoPairing(g.id) { isController }
                            } catch (e: Exception) {
                                Log.e("AutoPairingService", "Error triggering immediate pairing for group ${g.id}", e)
                            }
                        }
                    }
                    // Also trigger global pairing if enabled
                    if (lastGlobalEnabled == true) {
                        try {
                            globalPairingHandler.runGlobalAutoPairing { isController }
                        } catch (e: Exception) {
                            Log.e("AutoPairingService", "Error triggering immediate global pairing", e)
                        }
                    }
                }
            }
        }
    }
    
    companion object {
        const val ACTION_AUTO_PAIRING_LOG = "com.example.call.admin.ACTION_AUTO_PAIRING_LOG"
        const val EXTRA_LOG_MESSAGE = "log_message"
        const val ACTION_RESTART_GROUP_PAIRING = "com.example.call.admin.ACTION_RESTART_GROUP_PAIRING"
        const val EXTRA_RESTART_SCOPE = "extra_restart_scope"
        const val EXTRA_RESTART_GROUP_ID = "extra_restart_group_id"
        /** Phát khi một vòng ghép cặp hoàn thành: tất cả tổ hợp đã được ghép (lịch sử cạn kiệt).
         * Service sẽ nhận broadcast này và khởi động lại vòng mới qua ping-check. */
        const val ACTION_PAIRING_CYCLE_COMPLETE = "com.example.call.admin.ACTION_PAIRING_CYCLE_COMPLETE"
        /** Phát khi Service bắt đầu quy trình ping-check (lịch hoặc cycle restart).
         * AdminViewModel lắng nghe để hiện card đếm ngược 15s trên UI mà không gửi ping lại. */
        const val ACTION_OFFLINE_CHECK_STARTED = "com.example.call.admin.ACTION_OFFLINE_CHECK_STARTED"
        const val EXTRA_CHECK_SCOPE = "extra_check_scope"
        const val EXTRA_CHECK_GROUP_ID = "extra_check_group_id"
        /** Phát khi admin bấm X hủy card đếm ngược → Service dừng health check + tắt auto-call */
        const val ACTION_CANCEL_HEALTH_CHECK = "com.example.call.admin.ACTION_CANCEL_HEALTH_CHECK"
        const val EXTRA_CANCEL_SCOPE = "extra_cancel_scope"
        const val EXTRA_CANCEL_GROUP_ID = "extra_cancel_group_id"
    }
    
    // Exposed for Handlers
    fun sendLog(message: String) {
        val intent = Intent(ACTION_AUTO_PAIRING_LOG)
        intent.putExtra(EXTRA_LOG_MESSAGE, message)
        intent.setPackage(packageName)
        sendBroadcast(intent)
    }

    @SuppressLint("ForegroundServiceType")
    override fun onCreate() {
        super.onCreate()
        repository = AuthRepository.getInstance(applicationContext)
        createNotificationChannel()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(notificationId, createNotification("Hệ thống tự động gọi đang khởi động..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(notificationId, createNotification("Hệ thống tự động gọi đang khởi động..."))
        }
        
        // Initialize Handlers
        pairingExecutor = PairingExecutor(applicationContext, repository, ::sendLog)
        
        groupPairingHandler = GroupPairingHandler(repository, pairingExecutor, ::sendLog)
        globalPairingHandler = GlobalPairingHandler(repository, pairingExecutor, ::sendLog)
        
        // Initialize PairHealthMonitor
        pairHealthMonitor = PairHealthMonitor(repository, ::sendLog)
        pairHealthMonitor.isSystemActiveProvider = { isAnyAutoCallActive }
        pairHealthMonitor.onDissolvePair = { phone1, phone2, reason ->
            Log.d("AutoPairingService", "PairHealthMonitor: giải tán cặp $phone1 và $phone2 (lý do: $reason)")
            repository.clearAutoPairingState(phone1)
            repository.clearAutoPairingState(phone2)
            pairingExecutor.reservedPhones.remove(phone1)
            pairingExecutor.reservedPhones.remove(phone2)
            sendLog("Giải tán cặp $phone1 và $phone2 ($reason)")
            
            // CASE 2 (Post-Dissolution): Determine scope and verify users for re-pairing
            repository.getUser(phone1) { user1 ->
                val scope = if (user1?.groupId?.isNotEmpty() == true) "group" else "global"
                val groupId = user1?.groupId ?: ""
                
                repository.batchResetStatusParing(listOf(phone1, phone2)) {
                    repository.sendStatusCheckToUsers(listOf(phone1, phone2))
                    Log.d("AutoPairingService", "CASE 2 (Post-Dissolution): Checking $phone1 and $phone2 after dissolution (scope=$scope, groupId=$groupId)")
                    
                    // Wait for status_check responses and verify
                    pairHealthMonitor?.verifyDissolvedUsersForRepairing(phone1, phone2, scope, groupId) { bothValid, validPhones ->
                        if (bothValid) {
                            Log.d("AutoPairingService", "CASE 2 (Post-Dissolution): Both users verified, re-enabling pairing")
                            sendLog("Cả $phone1 và $phone2 dat xac thuc, san sang ghep cap lap")
                            // Re-mark both as ready for pairing
                            repository.updateUserStatusParing(phone1, true)
                            repository.updateUserStatusParing(phone2, true)
                        } else if (validPhones.isNotEmpty()) {
                            Log.d("AutoPairingService", "CASE 2 (Post-Dissolution): Only ${validPhones.size} user(s) valid")
                            sendLog("Chi ${validPhones.size} thiet bi hop le, khong the ghep cap")
                            validPhones.forEach { repository.updateUserStatusParing(it, true) }
                        } else {
                            Log.d("AutoPairingService", "CASE 2 (Post-Dissolution): Neither user qualified after re-check")
                            sendLog("Khong co thiet bi nao con dat ieu kien ghep cap")
                        }
                    }
                }
            }
        }
        pairHealthMonitor.onRetryPairing = { callerPhone, receiverPhone ->
            Log.d("AutoPairingService", "PairHealthMonitor: retry gọi lại $callerPhone → $receiverPhone")
            // Đưa caller về idle rồi ra lệnh gọi lại
            repository.updateUserStatus(callerPhone, "idle")
            repository.sendCallCommand(callerPhone, receiverPhone)
            repository.getUser(callerPhone) { user ->
                val ip = user?.ip ?: ""
                repository.sendCallSignal(receiverPhone, callerPhone, ip)
            }
            repository.updateUserStatus(callerPhone, "calling")
            sendLog("Retry gọi: $callerPhone → $receiverPhone")
        }
        
        // CASE 2 (Post-Dissolution): When dissolution verification completes, trigger Case 2 logic
        pairHealthMonitor.onPostDissolutionVerificationComplete = { scope, groupId ->
            Log.d("AutoPairingService", "CASE 2 (Post-Dissolution): Verification complete, triggering Case 2 logic for scope=$scope, groupId=$groupId")
            
            // Determine if we have enough eligible users for re-pairing
            repository.getAllUsers { allUsers ->
                val eligibleUsers = when (scope) {
                    "group" -> allUsers.filter { it.role == "user" && it.groupId == groupId && !it.disconnected }
                    else -> allUsers.filter { it.role == "user" && !it.disconnected }
                }
                
                if (eligibleUsers.size >= 2) {
                    Log.d("AutoPairingService", "CASE 2: ${eligibleUsers.size} users available, running immediate pairing attempt")
                    // Trigger immediate pairing attempt for verified users
                    when (scope) {
                        "group" -> if (groupId.isNotEmpty()) {
                            groupPairingHandler.runGroupAutoPairing(groupId) { isController }
                        }
                        else -> globalPairingHandler.runGlobalAutoPairing { isController }
                    }
                } else {
                    Log.d("AutoPairingService", "CASE 2: Not enough users (${eligibleUsers.size}) for re-pairing after dissolution")
                    sendLog("Khong du thiet bi de ghep cap sau khi giai tan")
                }
            }
        }
        
        // Wire PairHealthMonitor to pairing handlers
        globalPairingHandler.healthMonitor = pairHealthMonitor
        groupPairingHandler.healthMonitor = pairHealthMonitor
        pairingExecutor.healthMonitor = pairHealthMonitor
        
        scheduleHandler = ScheduleHandler(
            repository, 
            ::sendLog,
            actionApplier = { scope, targetGroupId, shouldEnable ->
                applyScheduleAction(scope, targetGroupId, shouldEnable)
            }
        )

        // Listen for controller status
        startControllerListener()
        
        // Start monitoring automatically
        scheduleHandler.startScheduleWatcher()
        observeMasterSwitch()
        observeGlobalSwitch()
        observeGroups()
        observeInsufficientBalanceUsers()

        Log.i("AutoPairingService", "Service created and watchers started")
        // sendLog("Dịch vụ AutoPairing khởi động. Bắt đầu theo dõi lịch và cấu hình.")

        // Listen for test mode toggle
        testModeListener?.remove()
        testModeListener = repository.listenTestModeEnabled { enabled ->
            isTestModeActive = enabled
            pairingExecutor.isTestModeActive = enabled // Sync with executor
            if (lastTestModeLogged != enabled) {
                Log.i("AutoPairingService", "Test mode = $enabled")
                lastTestModeLogged = enabled
            }
        }
        // Register receiver to resume pairing when admin finishes zero-balance actions
        try {
            val filter = android.content.IntentFilter(Constants.ACTION_ZERO_BALANCE_USERS_DONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(zeroBalanceDoneReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(zeroBalanceDoneReceiver, filter)
            }
        } catch (e: Exception) {
            Log.w("AutoPairingService", "Failed to register zero-balance done receiver", e)
        }
        // Register receiver để xử lý restart vòng lặp ghép cặp sau khi lịch sử bị reset
        try {
            val restartFilter = android.content.IntentFilter(ACTION_RESTART_GROUP_PAIRING)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(restartPairingReceiver, restartFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(restartPairingReceiver, restartFilter)
            }
        } catch (e: Exception) {
            Log.w("AutoPairingService", "Failed to register restart pairing receiver", e)
        }
        // Register receiver để xử lý hủy health check khi admin bấm X
        try {
            val cancelFilter = android.content.IntentFilter(ACTION_CANCEL_HEALTH_CHECK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(cancelHealthCheckReceiver, cancelFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(cancelHealthCheckReceiver, cancelFilter)
            }
        } catch (e: Exception) {
            Log.w("AutoPairingService", "Failed to register cancel health check receiver", e)
        }
    }
    

    private fun startControllerListener() {
        controllerListener?.remove()
        controllerListener = repository.listenControllerStatus { amController ->
            val wasController = isController
            isController = amController
            if (wasController != amController) {
                if (amController) {
                    Log.i("AutoPairingService", "This device is now the CONTROLLER")
                    startControllerRefresh()
                } else {
                    Log.i("AutoPairingService", "This device is NO LONGER the controller")
                    stopControllerRefresh()
                }
            }
        }
    }
    
    private fun checkAndUpdateAutoCallStatus() {
        val wasMasterActive = lastMasterEnabled ?: false
        val wasGlobalActive = lastGlobalEnabled ?: false
        val anyGroupActive = lastGroupEnabled.values.any { it }
        
        val newStatus = wasMasterActive && (wasGlobalActive || anyGroupActive)
        if (newStatus != isAnyAutoCallActive) {
            isAnyAutoCallActive = newStatus
            Log.i("AutoPairingService", "Auto-call status changed to: ${if (newStatus) "ACTIVE" else "INACTIVE"}")

            // Start/stop PairHealthMonitor based on auto-call status
            if (newStatus) {
                pairHealthMonitor.startMonitoring()
                Log.d("AutoPairingService", "PairHealthMonitor started (auto-call ACTIVE)")
            } else {
                pairHealthMonitor.stopMonitoring()
                Log.d("AutoPairingService", "PairHealthMonitor stopped (auto-call INACTIVE)")
            }
        }
        // Luôn cập nhật thông báo để đảm bảo text khớp với trạng thái thực tế (chạy vs chờ)
        refreshNotificationStatus()
    }
    
    private fun startControllerRefresh() {
        stopControllerRefresh()
        controllerRefreshHandler = Handler(Looper.getMainLooper())
        controllerRefreshRunnable = object : Runnable {
            override fun run() {
                if (isController) {
                    repository.refreshControllerTimestamp()
                    controllerRefreshHandler?.postDelayed(this, 120000)
                }
            }
        }
        controllerRefreshHandler?.post(controllerRefreshRunnable!!)
    }
    
    private fun stopControllerRefresh() {
        controllerRefreshRunnable?.let { controllerRefreshHandler?.removeCallbacks(it) }
        controllerRefreshHandler = null
        controllerRefreshRunnable = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        try { testModeListener?.remove() } catch (_: Exception) {}
        try { masterListener?.remove() } catch (_: Exception) {}
        try { globalListener?.remove() } catch (_: Exception) {}
        try { groupsListener?.remove() } catch (_: Exception) {}
        try { usersListener?.remove() } catch (_: Exception) {}
        try { controllerListener?.remove() } catch (_: Exception) {}
        try { unregisterReceiver(zeroBalanceDoneReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(restartPairingReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(cancelHealthCheckReceiver) } catch (_: Exception) {}        
        stopControllerRefresh()
        repository.cancelPingCheck()
        pairHealthMonitor.destroy()
        scheduleHandler.stopScheduleWatcher()
        groupPairingHandler.stopAllWatchers()
        globalPairingHandler.stopGlobalAutoPairingWatcher()
        pairingExecutor.stopAllSimulations()
    }
    
    // --- Notification Helpers ---

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                channelId,
                "Auto Pairing Service Channel",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(contentText: String): Notification {
        val notificationIntent = Intent(this, AdminActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Hệ thống Gọi Tự Động")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_call)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }
    
    private fun updateNotification(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(notificationId, createNotification(text))
    }

    private fun refreshNotificationStatus() {
        val wasMasterActive = lastMasterEnabled ?: false

        // Update Global Polling Interval based on activity to save data/egress
        // Skip if UI polling mode is active (AdminActivity is in foreground)
        if (TursoClient.isUIPollingMode) {
            return
        }

        // "miễn hệ thống Đang Bật Tự Động Gọi dù bằng tay hay tự động thì đều áp dụng pooling tần số cao"
        if (isAnyAutoCallActive) {
            TursoClient.pollingIntervalMs = TursoClient.ACTIVE_POLLING_INTERVAL_MS
            Log.d("AutoPairingService", "System ACTIVE (Auto-call running): Using high-frequency polling (${TursoClient.ACTIVE_POLLING_INTERVAL_MS}ms)")
        } else {
            TursoClient.pollingIntervalMs = TursoClient.IDLE_POLLING_INTERVAL_MS
            Log.d("AutoPairingService", "System IDLE: Throttling polling to ${TursoClient.IDLE_POLLING_INTERVAL_MS}ms")
        }

        val content = when {
            lastInsufficientCount > 0 -> "Cảnh báo: $lastInsufficientCount user không đủ số dư"
            isAnyAutoCallActive -> "Dịch vụ tự động gọi đang chạy..."
            else -> "Hệ thống tự động gọi đang chờ lệnh..."
        }
        updateNotification(content)
    }

    // --- State Observers ---

    private fun observeMasterSwitch() {
        masterListener?.remove()
        masterListener = repository.listenMasterAutoCallEnabled { enabled ->
            if (lastMasterEnabled != enabled) {
                lastMasterEnabled = enabled
                Log.d("AutoPairingService", "Master Switch Changed: $enabled")
                checkAndUpdateAutoCallStatus()
            }
        }
    }

    private fun observeGlobalSwitch() {
        globalListener?.remove()
        globalListener = repository.listenGlobalAutoPairingEnabled { enabled ->
            if (lastGlobalEnabled != enabled) {
                lastGlobalEnabled = enabled
                Log.d("AutoPairingService", "Global Switch Changed: $enabled")
                checkAndUpdateAutoCallStatus()
                if (enabled) {
                    globalPairingHandler.startGlobalAutoPairingWatcher { isController }
                } else {
                    globalPairingHandler.stopGlobalAutoPairingWatcher()
                }
            }
        }
    }

    private fun observeInsufficientBalanceUsers() {
        usersListener?.remove()
        usersListener = repository.listenAllUsers { users ->
            val insufficientCount = users.count { it.insufficientBalance && !it.alwaysPairZeroBalance }
            if (insufficientCount == lastInsufficientCount) return@listenAllUsers
            lastInsufficientCount = insufficientCount
            
            // Cập nhật text thông báo thông qua hàm tập trung
            refreshNotificationStatus()
        }
    }

    private fun observeGroups() {
        groupsListener?.remove()
        groupsListener = repository.listenAllGroups { groups ->
            val currentGroupIds = groups.map { it.id }.toSet()
            
            // Stop watchers for deleted groups
            val deletedGroupIds = lastGroupEnabled.keys.filter { !currentGroupIds.contains(it) }
            deletedGroupIds.forEach { id ->
                groupPairingHandler.stopAutoPairingWatcher(id)
                lastGroupEnabled.remove(id)
            }

            groups.forEach { group ->
                val enabled = group.autoPairingEnabled
                val wasEnabled = lastGroupEnabled[group.id] ?: false
                
                if (enabled && !wasEnabled) {
                    groupPairingHandler.startAutoPairingWatcher(group.id, group.name) { isController }
                } else if (!enabled && wasEnabled) {
                    groupPairingHandler.stopAutoPairingWatcher(group.id)
                }
                lastGroupEnabled[group.id] = enabled
            }
            
            checkAndUpdateAutoCallStatus()
        }
    }

    private fun applyScheduleAction(scope: String, targetGroupId: String, shouldEnable: Boolean) {
        Log.i("AutoPairingService", "Thực thi hành động từ lịch: scope=$scope, groupId=$targetGroupId, enable=$shouldEnable")
        if (shouldEnable) {
            wakeUpAndOpenAppForSchedule()
            // "Mô phỏng" user ấn bật: chạy quy trình ping-check trung tâm
            val repoScope = when (scope) {
                "system" -> "global"
                "specific_group" -> "group"
                else -> scope // "all_groups"
            }
            repository.startAutoCallWithPingCheck(repoScope, targetGroupId) { logMsg ->
                sendLog("Lịch: $logMsg")
            }
            return
        }

        // Tắt: Hủy ping nếu đang chạy và thực hiện ngắt các trạng thái
        Log.i("AutoPairingService", "Lịch: Đang tắt tự động gọi cho phạm vi $scope")
        repository.cancelPingCheck()
        when (scope) {
            "system" -> toggleGlobalAutoPairing(false)
            "all_groups" -> toggleAllGroupsAutoPairing(false)
            "specific_group" -> if (targetGroupId.isNotEmpty()) {
                toggleGroupAutoPairing(targetGroupId, false)
            }
        }
        sendLog("Lịch: Đã tắt tự động gọi (hết khung giờ)")
    }

    private fun wakeUpAndOpenAppForSchedule() {
        try {
            // Admin devices should not be forced to open the app by schedule events
            if (repository.role == "admin") {
                Log.d("AutoPairingService", "Admin device: Skipping automated wakeUpAndOpenAppForSchedule")
                return
            }

            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            val wakeLock = pm.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    android.os.PowerManager.ON_AFTER_RELEASE,
                "CallApp:AdminScheduleWake"
            )
            wakeLock.acquire(5000)

            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e("AutoPairingService", "Failed to wake/open app for schedule", e)
        }
    }
    
    private fun toggleGlobalAutoPairing(enabled: Boolean) {
        repository.performToggleGlobalAutoPairing(enabled) {
            hangupAllGlobalCalls()
        }
        checkAndUpdateAutoCallStatus()
    }

    private fun toggleAllGroupsAutoPairing(enabled: Boolean) {
        repository.performToggleAllGroupsAutoPairing(enabled) {
            hangupAllGlobalCalls()
        }
        checkAndUpdateAutoCallStatus()
    }

    private fun toggleGroupAutoPairing(groupId: String, enabled: Boolean) {
        repository.performToggleGroupAutoPairing(groupId, enabled) {
            hangupAllGroupCalls(groupId)
        }
        checkAndUpdateAutoCallStatus()
    }
    
    private fun hangupAllGlobalCalls() {
        repository.getAllUsers { allUsers ->
            val pairedUsers = allUsers.filter { it.currentPartner.isNotEmpty() }
            if (pairedUsers.isEmpty()) {
                Log.d("AutoPairingService", "No paired users to hangup")
                return@getAllUsers
            }
            Log.d("AutoPairingService", "Hanging up ${pairedUsers.size} paired users")
            pairedUsers.forEach { member ->
                repository.sendHangupCommand(member.phone)
                repository.clearAutoPairingState(member.phone)
            }
        }
    }

    private fun hangupAllGroupCalls(groupId: String) {
        repository.getAllUsers { allUsers ->
            val paired = allUsers.filter { it.groupId == groupId && it.currentPartner.isNotEmpty() }
            if (paired.isEmpty()) {
                Log.d("AutoPairingService", "No paired users to hangup for group $groupId")
                return@getAllUsers
            }
            Log.d("AutoPairingService", "Hanging up ${paired.size} paired users in group $groupId")
            val phones = paired.map { it.phone }
            paired.forEach { member ->
                repository.sendHangupCommand(member.phone)
                repository.clearAutoPairingState(member.phone)
            }
            pairingExecutor.reservedPhones.removeAll(phones.toSet())
        }
    }
}

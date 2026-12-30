package com.example.call

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SubscriptionManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.ActivityCompat
import android.Manifest
import android.content.pm.PackageManager
import com.example.call.handlers.*
import com.example.call.models.User
import com.example.call.repository.DataListenerRegistration
import com.example.call.utils.RandomPoolUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CallAutoAnswerService : AccessibilityService() {
    private val TAG = "CallAutoAnswerSvc"
    private val handler = Handler(Looper.getMainLooper())
    private var authRepository: AuthRepository? = null

    companion object {
        // Heartbeat: cập nhật mỗi 3s khi service thật đang sống
        @Volatile var lastHeartbeatMs: Long = 0L
        @Volatile var isServiceRunning: Boolean = false

        /**
         * Service thật sự alive = đang chạy VÀ heartbeat cập nhật trong vòng 8s.
         * Heartbeat = 0 + isServiceRunning = false → chưa bao giờ khởi động (fresh start).
         * Heartbeat cũ (> 8s) + isServiceRunning = true → phantom (process còn nhưng bị treo).
         */
        fun isServiceTrulyAlive(): Boolean {
            if (!isServiceRunning) return false
            if (lastHeartbeatMs == 0L) return false
            return System.currentTimeMillis() - lastHeartbeatMs < 8_000L
        }
    }

    // Heartbeat handler: cập nhật lastHeartbeatMs mỗi 3s
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            lastHeartbeatMs = System.currentTimeMillis()
            heartbeatHandler.postDelayed(this, 3_000L)
        }
    }

    
    // State Variables
    private var processingPendingPhone: String? = null
    private var currentActiveCallPhone: String? = null
    private var currentCallStartTime: Long = 0L
    private var isOutgoingCallConnected: Boolean = false
    private var isHangupFinalizing: Boolean = false
    private var isHangupTimerStarted: Boolean = false
    private var isBalanceCheckPending: Boolean = false
    private var lastBalanceCheckTime: Long = 0L
    
    // System Status Flags
    private var isGlobalAutoPairingActive = false
    private var isMasterAutoCallActive = false
    private var isGroupAutoPairingActive = false
    private var isSessionKeyConsistent = true
    
    // Listeners
    private var globalListener: DataListenerRegistration? = null
    private var masterListener: DataListenerRegistration? = null
    private var groupListener: DataListenerRegistration? = null
    private var myUserListener: DataListenerRegistration? = null
    
    // Handlers
    private lateinit var autoAnswerHandler: AutoAnswerHandler
    private lateinit var autoHangupHandler: AutoHangupHandler
    private lateinit var recallHandler: RecallHandler
    private lateinit var ringingTimeoutHandler: RingingTimeoutHandler
    private lateinit var localHangupMonitor: LocalHangupMonitor
    private var pairHealthMonitor: PairHealthMonitor? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        authRepository = AuthRepository.getInstance(this)

        // Bắt đầu heartbeat: cập nhật lastHeartbeatMs mỗi 3s
        isServiceRunning = true
        lastHeartbeatMs = System.currentTimeMillis()
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        heartbeatHandler.postDelayed(heartbeatRunnable, 3_000L)
        
        setupAccessibilityInfo()
        initializeHandlers()
        
        Log.i(TAG, "Dịch vụ Accessibility đã kết nối (Refactored)")

        startSignalListenerWatchdog()
        ringingTimeoutHandler.start()
        startAutoHangupChecker()
        
        authRepository?.clearAutoHangupTs()
        authRepository?.isOutgoingCall = false
        authRepository?.fetchMySettings { hDelay, rDelay, maxH, maxR, mode ->
            Log.d(TAG, "Cấu hình cá nhân: delay ngắt máy = $hDelay s, delay gọi lại = $rDelay s, max recall = $maxR s, mode = $mode")
        }
        
        // Mark as connected when service starts
        authRepository?.phone?.let { authRepository?.updateDisconnected(it, false) }

        setupAutoPairingListeners()
        registerCallEndedReceiver()
    }
    
    private fun setupAccessibilityInfo() {
        val info = AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or 
                         AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                         AccessibilityEvent.TYPE_WINDOWS_CHANGED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.notificationTimeout = 100
        info.packageNames = null
        info.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or 
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        serviceInfo = info
    }

    private fun initializeHandlers() {
        val repo = authRepository!!
        
        autoAnswerHandler = AutoAnswerHandler(this)
        autoHangupHandler = AutoHangupHandler(this)
        recallHandler = RecallHandler(this, repo)
        ringingTimeoutHandler = RingingTimeoutHandler(this, repo)
        
        // Initialize LocalHangupMonitor
        localHangupMonitor = LocalHangupMonitor(this, repo, autoHangupHandler)
        localHangupMonitor.onEmergencyHangupRequest = {
            // Emergency hangup: Try to find and click hangup button
            performEmergencyHangup()
        }

        // Initialize PairHealthMonitor cho RecallHandler (Case 1: pre-recall check)
        val monitor = PairHealthMonitor(repo, { msg ->
            Log.d(TAG, "HealthMonitor: $msg")
        })
        monitor.isSystemActiveProvider = { isSystemAllowsAuto() }
        monitor.onDissolvePair = { phone1, phone2, reason ->
            Log.d(TAG, "HealthMonitor: giải tán $phone1 và $phone2 ($reason)")
            repo.clearAutoPairingState(phone1)
            repo.clearAutoPairingState(phone2)
        }
        pairHealthMonitor = monitor
        recallHandler.healthMonitor = monitor

        // Wire real-time system active check vào RecallHandler
        // (tránh stale boolean race condition khi gọi lại)
        recallHandler.isSystemActiveProvider = { isSystemAllowsAuto() }

        // Configuration
        recallHandler.onCallStarted = { phone ->
            currentCallStartTime = System.currentTimeMillis()
            isOutgoingCallConnected = false
            isHangupFinalizing = false
            currentActiveCallPhone = phone
            
            // Start local hangup monitoring
            val myPhone = repo.phone
            if (myPhone != null) {
                repo.getUser(myPhone) { user ->
                    if (user != null) {
                        localHangupMonitor.startMonitoring(
                            phone, 
                            user.hangupDelay, 
                            user.maxHangupDelay
                        )
                    }
                }
            }
        }
        
        recallHandler.onWakeUpNeeded = {
            wakeUpAndOpenApp()
        }
        
        ringingTimeoutHandler.outgoingCallStartTimeProvider = { currentCallStartTime }
        ringingTimeoutHandler.isOutgoingCallConnectedProvider = { isOutgoingCallConnected }
        ringingTimeoutHandler.currentActiveCallPhoneProvider = { currentActiveCallPhone }
        ringingTimeoutHandler.rootNodeProvider = { rootInActiveWindow }
        ringingTimeoutHandler.onConnectedDetected = { isOutgoingCallConnected = true }
        ringingTimeoutHandler.onTimeoutAction = { handleRingingTimeout() }
        
        // AutoHangup Retry Callback
        autoHangupHandler.setRetryCallback { skipRecall, retryCount ->
             performAutoHangup(skipRecall, retryCount)
        }
    }

    private fun registerCallEndedReceiver() {
        val filter = android.content.IntentFilter()
        filter.addAction("com.example.call.ACTION_CALL_ENDED")
        filter.addAction("com.example.call.ACTION_CALL_STARTED")
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(callEndedReceiver, filter, Context.RECEIVER_EXPORTED) 
        } else {
            registerReceiver(callEndedReceiver, filter)
        }
    }

    private fun setupAutoPairingListeners() {
        val repo = authRepository ?: return
        
        var isGlobalInitial = true
        globalListener = repo.listenGlobalAutoPairingEnabled { enabled ->
            val prev = isGlobalAutoPairingActive
            isGlobalAutoPairingActive = enabled
            updateClientPollingInterval()
            if (prev && !enabled) checkAndHangupIfSystemDisabled()
            if (enabled && !prev && !isGlobalInitial) {
                Log.i(TAG, "Hệ thống BẬT gọi toàn cục. Bật máy.")
                wakeUpAndOpenApp()
            }
            isGlobalInitial = false
        }
        
        var isMasterInitial = true
        masterListener = repo.listenMasterAutoCallEnabled { enabled ->
            val prev = isMasterAutoCallActive
            isMasterAutoCallActive = enabled
            updateClientPollingInterval()
            if (prev && !enabled) checkAndHangupIfSystemDisabled()
            if (enabled && !prev && !isMasterInitial) {
                Log.i(TAG, "Hệ thống BẬT gọi theo nhóm. Bật máy.")
                wakeUpAndOpenApp()
            }
            isMasterInitial = false
        }
        
        val myPhone = repo.phone ?: ""
        if (myPhone.isNotEmpty()) {
            myUserListener?.remove()
            var isUserInitial = true
            myUserListener = repo.listenUser(myPhone) { me ->
                if (me != null) {
                    if (repo.isSessionConflict(me)) {
                        isSessionKeyConsistent = false
                        Log.w(TAG, "Session key conflict detected. Logging out stale local session")
                        try { repo.logout(clearRemoteSession = false) } catch (_: Exception) {}
                        try { stopService(Intent(this, AudioStreamService::class.java)) } catch (_: Exception) {}
                        try { stopSelf() } catch (_: Exception) {}
                        return@listenUser
                    }

                    isSessionKeyConsistent = true
                    val partner = me.currentPartner
                    val pairRole = me.pairRole
                    myStatus = me.status
                    myHasPartner = partner.isNotEmpty()
                    updateClientPollingInterval()
                    
                    // Logic: If system is active and I am not paired, ensure status_paring is true
                    if (isSystemAllowsAuto() && partner.isEmpty() && !me.status_paring) {
                        val canBeReady = me.accountBalance != 0L || me.alwaysPairZeroBalance
                        if (canBeReady) {
                            Log.d(TAG, "System active and eligible, marking myself as READY (status_paring = true)")
                            repo.updateUserStatusParing(myPhone, true)
                        }
                    }
                    
                    // Logic: If disconnected is true but I am here, reset it
                    if (me.disconnected) {
                        Log.i(TAG, "I was marked disconnected by admin, resetting to false")
                        repo.updateDisconnected(myPhone, false)
                    }

                    if (partner.isNotEmpty() && pairRole == "receiver" &&
                        currentActiveCallPhone == null &&
                        me.status != "calling" &&
                        me.status != "waiting_recall" &&
                        !isUserInitial) {
                        Log.i(TAG, "Phát hiện được ghép cặp làm RECEIVER với: $partner. Bật máy.")
                        // Fix stuck Outgoing flag: If we are receiver, we cannot be outgoing.
                        if (repo.isOutgoingCall) {
                            Log.w(TAG, "Phát hiện trạng thái isOutgoingCall=true không hợp lệ khi là Receiver. Reset về false.")
                            repo.isOutgoingCall = false
                        }
                        wakeUpAndOpenApp()
                    }
                    
                    // Feature 2: Auto-hangup when IDLE + no partner (orphaned call protection)
                    if (me.status == "idle" && partner.isEmpty() && currentActiveCallPhone != null) {
                        Log.w(TAG, "ORPHANED CALL DETECTED: User is IDLE with no partner but still in call ($currentActiveCallPhone). Auto-hanging up...")
                        handler.post {
                            performAutoHangup(skipRecall = true, retryCount = 0)
                        }
                    }
                    
                    if (me.groupId.isNotEmpty()) {
                        groupListener?.remove()
                        var isGroupInitial = true
                        groupListener = repo.listenGroupAutoPairingEnabled(me.groupId) { enabled ->
                            val prev = isGroupAutoPairingActive
                            isGroupAutoPairingActive = enabled
                            updateClientPollingInterval()
                            if (prev && !enabled) checkAndHangupIfSystemDisabled()
                            if (enabled && !prev && !isGroupInitial) {
                                Log.i(TAG, "Nhóm ${me.groupId} BẬT gọi tự động. Bật máy.")
                                wakeUpAndOpenApp()
                            }
                            isGroupInitial = false
                        }
                    }
                    isUserInitial = false
                } else {
                    handleAccountDeleted(repo)
                }
            }
        }
    }

    private var myStatus: String = "idle"
    private var myHasPartner: Boolean = false

    private fun updateClientPollingInterval() {
        if (TursoClient.isUIPollingMode) return // Respect UI polling speed if Admin is watching

        val repo = authRepository ?: return
        val amIActive = myStatus != "idle" || myHasPartner || repo.isOutgoingCall
        val isSystemActive = isSystemAllowsAuto()
        
        if (amIActive || isSystemActive) {
            TursoClient.pollingIntervalMs = TursoClient.ACTIVE_POLLING_INTERVAL_MS
        } else {
            TursoClient.pollingIntervalMs = TursoClient.IDLE_POLLING_INTERVAL_MS
        }
    }

    private fun handleAccountDeleted(repo: AuthRepository) {
        // Listener returned null - could be network error or real deletion
        // Only logout if network is available AND session is valid
        val isNetworkAvailable = !repo.sessionManager.isInOfflineMode() && 
            repo.sessionManager.canOperateWithSession()
        
        if (isNetworkAvailable) {
            // Network working, but account not found → real deletion
            Log.i(TAG, "Tài khoản đã bị xóa. Logout và dọn dẹp.")
            try { repo.logout() } catch (e: Exception) {}
            try { stopService(Intent(this, AudioStreamService::class.java)) } catch (e: Exception) {}
            try { stopSelf() } catch (_: Exception) {}
        } else {
            // Network error or offline mode - ignore null and use cache
            Log.w(TAG, "Listener returned null but offline - using cache, staying online")
        }
    }

    private fun wakeUpAndOpenApp() {
        try {
            // Admin devices should not be forced to open the app by background events
            // as they are likely already monitoring the UI.
            if (authRepository?.role == "admin") {
                Log.d(TAG, "Admin device: Skipping automated wakeUpAndOpenApp")
                return
            }

            // Kiểm tra trạng thái cuộc gọi thực tế của hệ thống
            val telecomManager = getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
            if (telecomManager?.isInCall == true) {
                Log.d(TAG, "Thiết bị đang trong cuộc gọi -> Bỏ qua Open App để tránh che khuất giao diện Dialer")
                return
            }

            Log.i(TAG, "WakeUp & Open App: Đánh thức màn hình và đưa app lên foreground.")
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            
            // Sử dụng FULL_WAKE_LOCK (mạnh mẽ nhất để ép bật màn hình)
            @Suppress("DEPRECATION")
            val wakeLock = pm.newWakeLock(
                android.os.PowerManager.FULL_WAKE_LOCK or 
                android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or 
                android.os.PowerManager.ON_AFTER_RELEASE, "CallApp:WakeUp"
            )
            
            // Acquire wake lock trong 10 giây để đảm bảo Activity kịp render
            wakeLock.acquire(10000)
            
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or 
                         Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or 
                         Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        } catch (e: Exception) { Log.e(TAG, "Lỗi wakeUpAndOpenApp", e) }
    }

    private fun checkAndHangupIfSystemDisabled() {
        val repo = authRepository ?: return
        if (currentActiveCallPhone != null || repo.isOutgoingCall) {
            Log.i(TAG, "Hệ thống tắt -> Cúp máy khẩn cấp.")
            performAutoHangup(skipRecall = true)
        }
    }

    private var isSignalListenerActive = false
    private fun startSignalListenerWatchdog() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                val repo = authRepository
                if (repo != null && !isSignalListenerActive) {
                    val myPhone = repo.phone
                    if (myPhone != null && myPhone.isNotEmpty()) {
                        startFirestoreSignalListener()
                    }
                }
                handler.postDelayed(this, 5000)
            }
        }, 1000)
    }

    private fun startFirestoreSignalListener() {
        val myPhone = authRepository?.phone ?: return
        isSignalListenerActive = true
        authRepository?.listenForSignals(myPhone) { from, ip, type, target ->
            when (type) {
                Constants.TYPE_HANGUP_COMMAND -> {
                    Log.i(TAG, "Lệnh admin: NGẮT CUỘC GỌI")
                    handler.removeCallbacksAndMessages("HANGUP_TASK")
                    handler.removeCallbacksAndMessages("RECALL_TASK")
                    performAutoHangup(skipRecall = true)
                }
                Constants.TYPE_CALL_COMMAND -> {
                    if (target != null) {
                        Log.i(TAG, "Lệnh admin: GỌI ĐI BAN ĐẦU ĐẾN $target")
                        wakeUpAndOpenApp()
                        // Dùng triggerInitialCall (không set bidirectionalCompleted hoặc hoán đổi role)
                        // để đảm bảo logic recall 2 chiều hoạt động đúng sau đó
                        // Explicit admin command should bypass system active check - pass true
                        recallHandler.triggerInitialCall(target, true)
                    }
                }
                Constants.TYPE_LOGIN_CHECK -> {
                    val repo = authRepository
                    if (repo?.isLoggedIn == true && repo.sessionKey.isNotEmpty() && isSessionKeyConsistent) {
                        repo.sendCustomSignal(myPhone + "_login_res", myPhone, Constants.TYPE_LOGIN_RESPONSE)
                    } else {
                        Log.w(TAG, "Ignore LOGIN_CHECK because local session is stale or missing")
                    }
                }
                Constants.TYPE_STATUS_CHECK -> {
                    // Admin yêu cầu xác nhận online: set status_paring=true đồng thời tự động kiểm tra số dư luôn
                    Log.i(TAG, "Nhận lệnh kiểm tra trạng thái → Đánh dấu online và tự động kiểm tra số dư")
                    authRepository?.updateUserStatusParing(myPhone, true)
                    // Wake up device to ensure USSD dialog/intent can show up
                    wakeUpAndOpenApp()
                    dialUssdBalanceCheck()
                }
                Constants.TYPE_CANCEL_CHECK -> {
                    Log.i(TAG, "Nhận lệnh HỦY kiểm tra từ admin")
                    isBalanceCheckPending = false
                    handler.removeCallbacks(balanceTimeoutRunnable)
                    authRepository?.updateUserStatusParing(myPhone, false)
                    // Thử đóng dialog USSD nếu đang hiện diện
                    rootInActiveWindow?.let { autoDismissUssdDialog(it) }
                }
                Constants.TYPE_BALANCE_CHECK -> {
                    // Admin yêu cầu kiểm tra số dư: gọi *101# và parse kết quả
                    Log.i(TAG, "Nhận lệnh kiểm tra số dư tài khoản từ admin")
                    // Wake up device to ensure USSD dialog/intent can show up
                    wakeUpAndOpenApp()
                    dialUssdBalanceCheck()
                }
                "call" -> {
                    Log.i(TAG, "Nhận tín hiệu gọi từ DB: $from ($ip)")
                    wakeUpAndOpenApp()
                    processingPendingPhone = null
                    handler.removeCallbacksAndMessages("HANGUP_TASK")
                    handler.removeCallbacksAndMessages("RECALL_TASK")
                    authRepository?.clearAutoHangupTs()
                    authRepository?.isOutgoingCall = false
                    isHangupFinalizing = false
                    
                    authRepository?.setPendingCall(from, System.currentTimeMillis() + 30000)
                    authRepository?.fetchMySettings { _, _, _, _, _ -> }
                    
                    try {
                        val intent = Intent(this, AudioStreamService::class.java)
                        intent.putExtra("peer_ip", ip)
                        intent.putExtra("listen_only", true)
                        startService(intent)
                    } catch (e: Exception) {}
                }
                else -> {
                    if (type != null && type.isNotEmpty()) {
                        Log.d(TAG, "Bỏ qua tín hiệu không xác định: $type từ $from")
                    }
                }
            }
        }
    }
    
    private fun isSystemAllowsAuto(): Boolean {
        // "miễn hệ thống Đang Bật Tự Động Gọi dù bằng tay hay tự động thì đều áp dụng pooling tần số cao"
        // Chỉ cần Master Switch (tự động gọi) đang được BẬT, sẽ dùng polling nhanh 
        // Admin Master Switch chính là cờ kiểm soát tổng.
        return isMasterAutoCallActive && (isGlobalAutoPairingActive || isGroupAutoPairingActive)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            val pkg = event.packageName?.toString() ?: ""
            
            // Log chi tiết khi đang tìm số dư
            if (isBalanceCheckPending) {
                // Truy lùng số dư trên tất cả các cửa sổ (bao gồm cả Overlay/Dialog hệ thống)
                val allWindows = windows
                if (!allWindows.isNullOrEmpty()) {
                    for (window in allWindows) {
                        window.root?.let { detectBalanceInUssdDialog(it) }
                        if (!isBalanceCheckPending) break
                    }
                }
                // Dự phòng quét cửa sổ active hiện tại
                if (isBalanceCheckPending) {
                    rootInActiveWindow?.let { detectBalanceInUssdDialog(it) }
                }
            }

            // Removed direct USSD detection here. It will now be handled via processNode.
            // val source = event.source
            // if (source != null) {
            //     detectPhoneNumberInUssdDialog(source)
            // }

            val allWindows = windows
            if (allWindows.isNullOrEmpty()) {
                val root = rootInActiveWindow
                if (root != null) processNode(root, pkg)
            } else {
                for (window in allWindows) {
                    val root = window.root ?: continue
                    processNode(root, root.packageName?.toString() ?: "")
                }
            }
        } catch (e: Exception) { Log.e(TAG, "Error in onAccessibilityEvent", e) }
    }
    
    private fun processNode(root: AccessibilityNodeInfo, pkg: String) {
        val repo = authRepository ?: return
        
        // Auto Answer
        autoAnswerHandler.process(root, pkg, repo, processingPendingPhone) { phone, _ ->
            // Chỉ xử lý nếu chưa từng start timer cho cuộc gọi này (tránh reset)
            if (currentActiveCallPhone == phone && isHangupTimerStarted) {
                return@process
            }

            processingPendingPhone = phone
            currentActiveCallPhone = phone
            currentCallStartTime = System.currentTimeMillis()
            isOutgoingCallConnected = true // If from outgoing
            isHangupFinalizing = false
            isHangupTimerStarted = true // Đánh dấu đã bắt đầu tính giờ
            
            Log.i(TAG, "Cuộc gọi đã được chấp nhận (Active Phone: $phone). Bắt đầu tính toán thời gian ngắt...")

            // Force refresh user settings to ensure we have the latest Max/Min Delay configuration
            repo.getUser(repo.phone ?: "", forceRefresh = true) { me ->
                // computeEffectiveHangupSecAsync: có thể async nếu cần query DB shared pool
                computeEffectiveHangupSecAsync(me) { delaySec ->
                    val targetTs = System.currentTimeMillis() + (delaySec * 1000L)
                    Log.i(TAG, "Kết quả tính toán: Delay = $delaySec s. Dự kiến ngắt lúc: ${java.text.SimpleDateFormat("HH:mm:ss.SSS").format(java.util.Date(targetTs))}")
                    handler.post {
                        autoHangupHandler.startHangupTimer(repo, handler, delaySec) {
                            performAutoHangup()
                        }
                    }
                }
            }
        }
        
        // Auto Hangup Check
        autoHangupHandler.checkAndAutoHangup(root, repo, currentActiveCallPhone) { lastCaller, skipRecall ->
            finalizeHangup(lastCaller, skipRecall)
        }
        
        // Detect USSD/Phone (Chỉ chạy trên các gói bên ngoài, không quét chính app mình)
        if (pkg != packageName && pkg.isNotEmpty()) {
            if (repo.isLoggedIn == false) {
                detectPhoneNumberInUssdDialog(root)
            }
            
            if (isBalanceCheckPending) {
                detectBalanceInUssdDialog(root)
            }

            // Tự động đóng popup spam Vinaphone (quảng cáo / làm phiền)
            detectAndDismissVinaphoneSpamDialog(root)
            
            // Tự động đóng popup lỗi MMI (mã MMI không hợp lệ)
            detectAndDismissMMIErrorDialog(root)
        }
    }

    private val callEndedReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "com.example.call.ACTION_CALL_ENDED" -> {
                    Log.i(TAG, "CALL_ENDED signal. Cleanup.")
                    handler.removeCallbacksAndMessages("HANGUP_TASK")
                    
                    // Notify local hangup monitor that call ended
                    localHangupMonitor.notifyCallEnded()
                    
                    val lastNumber = intent.getStringExtra("LAST_NUMBER")
                    finalizeHangup(lastNumber, false)
                }
                "com.example.call.ACTION_CALL_STARTED" -> {
                    Log.i(TAG, "CALL_STARTED signal. Resetting finalize flag.")
                    isHangupFinalizing = false
                }
            }
        }
    }
    
    private fun performAutoHangup(skipRecall: Boolean = false, retryCount: Int = 0) {
        val repo = authRepository ?: return
        val root = rootInActiveWindow
        
        // Calling Handler
        autoHangupHandler.performAutoHangup(
            repo, handler, windows, root, skipRecall, retryCount, currentActiveCallPhone
        ) { lastCaller, skip ->
            finalizeHangup(lastCaller, skip)
        }
    }
    
    /**
     * Emergency hangup: Được gọi từ LocalHangupMonitor khi phát hiện cuộc gọi kéo dài quá lâu
     */
    private fun performEmergencyHangup() {
        Log.e(TAG, "!!! EMERGENCY HANGUP TRIGGERED !!!")
        val repo = authRepository ?: return
        val root = rootInActiveWindow
        
        // Try TelecomManager first
        try {
            val tcm = getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                ActivityCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS)
                    == PackageManager.PERMISSION_GRANTED) {
                if (tcm.endCall()) {
                    Log.i(TAG, "Emergency: Ngắt máy thành công qua TelecomManager")
                    localHangupMonitor.notifyCallEnded()
                    return
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Emergency: TelecomManager failed", e)
        }
        
        // Try to find hangup button in UI
        val hangupTexts = listOf(
            "hang up", "end call", "reject", "decline",
            "ngắt cuộc gọi", "kết thúc cuộc gọi", "cúp máy", "từ chối"
        )
        val hangupResources = listOf(
            "hangup", "end_call", "call_end", "btn_hangup", "bt_end",
            "reject_call", "decline_call", "disconnect", "incall_end"
        )
        
        // Search in all windows
        var hangupButton: AccessibilityNodeInfo? = null
        if (windows.isNotEmpty()) {
            for (window in windows) {
                val windowRoot = window.root
                if (windowRoot != null) {
                    hangupButton = AccessibilityScanner.findButtonByTextOrResource(
                        windowRoot, hangupTexts, hangupResources
                    )
                    if (hangupButton != null) break
                }
            }
        }
        
        // Try active window root
        if (hangupButton == null && root != null) {
            hangupButton = AccessibilityScanner.findButtonByTextOrResource(
                root, hangupTexts, hangupResources
            )
        }
        
        if (hangupButton != null) {
            Log.i(TAG, "Emergency: Tìm thấy nút gác máy, đang nhấn...")
            hangupButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            
            // Check if call ended after a short delay
            handler.postDelayed({
                try {
                    val tcm = getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                    if (!tcm.isInCall) {
                        Log.i(TAG, "Emergency: Cuộc gọi đã kết thúc")
                        localHangupMonitor.notifyCallEnded()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Emergency: Cannot check call state", e)
                }
            }, 1000L)
        } else {
            Log.w(TAG, "Emergency: Không tìm thấy nút gác máy")
            // Try to bring call UI to foreground
            try {
                val tcm = getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tcm.showInCallScreen(false)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Emergency: Cannot bring call to foreground", e)
            }
        }
    }

    private fun finalizeHangup(lastCaller: String?, skipRecall: Boolean) {
        val repo = authRepository ?: return
        if (currentActiveCallPhone == null && !repo.isOutgoingCall && lastCaller == null) return
        
        if (isHangupFinalizing) {
            Log.d(TAG, "finalizeHangup: Already finalizing, skipping redundant call.")
            return
        }
        isHangupFinalizing = true
        
        // KHÔNG set "idle" ngay lập tức ở đây để tránh:
        // 1. Admin thấy "idle" flash trước khi "waiting_recall" xuất hiện
        // 2. Ghi đè lên trạng thái "waiting_recall" sau 5 giây delay
        // RecallHandler sẽ tự quyết định status đúng (waiting_recall / idle)
        // thông qua scheduleRecall() hoặc dissolvePair()
        
        try { stopService(Intent(this, AudioStreamService::class.java)) } catch (_: Exception) {}

        val callDuration = if (currentCallStartTime > 0L) System.currentTimeMillis() - currentCallStartTime else 0L
        val wasOutgoing = repo.isOutgoingCall // Capture before reset
        
        // Capture phone before reset
        val processedPhone = currentActiveCallPhone
        val processedPendingPhone = processingPendingPhone

        // Reset flags
        repo.isOutgoingCall = false
        currentCallStartTime = 0L
        isOutgoingCallConnected = false
        currentActiveCallPhone = null
        processingPendingPhone = null
        repo.clearAutoHangupTs()
        repo.clearPendingCall() // Added: Logic moved from PhoneCallReceiver
        isHangupTimerStarted = false

        // Kiểm tra hậu ngắt máy: chờ 5s rồi xác nhận thiết bị thực sự đã rảnh.
        // Nếu vẫn đang trong cuộc gọi → thử endCall() lại + retry tối đa 3 lần (mỗi 5s).
        schedulePostHangupCheck(lastCaller, processedPhone, wasOutgoing, callDuration, skipRecall)
    }

    /**
     * Sau mỗi 5s kiểm tra thiết bị đã rảnh chưa (tối đa [maxAttempts] lần).
     * - Đã rảnh  → tiến hành recall/dissolve.
     * - Vẫn gọi  → thử endCall() + lên lịch lần tiếp theo.
     * - Hết lượt → reset isHangupFinalizing, bỏ qua recall tránh xung đột.
     */
    private fun schedulePostHangupCheck(
        lastCaller: String?,
        processedPhone: String?,
        wasOutgoing: Boolean,
        callDuration: Long,
        skipRecall: Boolean,
        attempt: Int = 1,
        maxAttempts: Int = 3
    ) {
        handler.postDelayed({
            var stillInCall = false
            try {
                val tcm = getSystemService(android.content.Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                stillInCall = tcm.isInCall
            } catch (e: Exception) {
                Log.w(TAG, "Post-hangup check (attempt $attempt): Không kiểm tra được TelecomManager → tiếp tục recall.", e)
            }

            if (stillInCall) {
                if (attempt < maxAttempts) {
                    Log.w(TAG, "Post-hangup check (lần $attempt/$maxAttempts): Vẫn đang trong cuộc gọi → thử ngắt lại + retry sau 5s")
                    // Cố thử force end-call trước khi chờ lần sau
                    try {
                        val tcm = getSystemService(android.content.Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ANSWER_PHONE_CALLS)
                                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            tcm.endCall()
                        }
                    } catch (_: Exception) {}
                    schedulePostHangupCheck(lastCaller, processedPhone, wasOutgoing, callDuration, skipRecall, attempt + 1, maxAttempts)
                } else {
                    Log.w(TAG, "Post-hangup check: Đã thử $maxAttempts lần, vẫn đang trong cuộc gọi → hủy recall để tránh xung đột.")
                    isHangupFinalizing = false
                }
                return@postDelayed
            }

            Log.i(TAG, "Post-hangup check (lần $attempt): Thiết bị đã rảnh → tiếp tục xử lý recall.")
            Log.d(
                TAG,
                "Finalize auto-state: master=$isMasterAutoCallActive, global=$isGlobalAutoPairingActive, " +
                    "group=$isGroupAutoPairingActive, allowed=${isSystemAllowsAuto()}"
            )
            recallHandler.handleCallEnded(
                lastCaller, processedPhone, wasOutgoing, callDuration, skipRecall, isSystemAllowsAuto(), handler
            )
        }, 5000L)
    }
    
    private fun handleRingingTimeout() {
        val target = currentActiveCallPhone
        
        // Try End Call
        autoHangupHandler.performAutoHangup(
            authRepository!!, handler, windows, rootInActiveWindow, true, 0, target
        ) { _, _ -> }
        
        // Send Notification
        val repo = authRepository
        if (repo != null && target != null) {
             repo.sendCallTimeoutNotification(repo.phone ?: "", target, "Timeout ${Constants.RINGING_TIMEOUT_SEC}s")
        }
        
        ringingTimeoutHandler.finalizeRingingTimeout(target)
        
        // Reset Local State
        currentCallStartTime = 0L
        isOutgoingCallConnected = false
        currentActiveCallPhone = null
        processingPendingPhone = null
        isHangupFinalizing = false
    }
    
    private fun startAutoHangupChecker() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                // If not outgoing call, check hangup
                if (authRepository?.isOutgoingCall == false) {
                    val root = rootInActiveWindow
                    if (root != null) {
                         autoHangupHandler.checkAndAutoHangup(root, authRepository!!, currentActiveCallPhone) { last, skip -> 
                             finalizeHangup(last, skip) 
                         }
                    } else {
                         // Fallback prefs check checkAndAutoHangup handles logic with prefs too?
                         // checkAndAutoHangup in handler requires node.
                         // But if screen is off code in service logic handles prefs check.
                         // We should let AutoHangupHandler have a method for this.
                         // For now let's replicate small logic:
                         val ts = getSharedPreferences(Constants.PREFS_AUTH, Context.MODE_PRIVATE).getLong(Constants.KEY_AUTO_HANGUP_TS, 0L)
                         if (ts > 0 && System.currentTimeMillis() >= ts) {
                             // Try blind hangup via telecom
                              autoHangupHandler.performAutoHangup(authRepository!!, handler, emptyList(), null, false, 0, currentActiveCallPhone) { last, skip ->
                                   finalizeHangup(last, skip)
                              }
                         }
                    }
                }
                handler.postDelayed(this, 1000)
            }
        }, 1000)
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * Tính hangup delay hiệu quả bằng cách dùng shared_random_pool trên DB.
     * Kết quả được trả về async qua [onResult] trên main thread.
     * - Nếu max <= base: dùng base ngay (không cần DB)
     * - Nếu có room_code: lấy giá trị chung từ DB (shared pool)
     * - Fallback: local SharedPreferences pool
     */
    private fun computeEffectiveHangupSecAsync(me: User?, onResult: (Int) -> Unit) {
        val base = me?.hangupDelay?.takeIf { it > 0 }
            ?: authRepository?.hangupDelaySec?.takeIf { it > 0 }
            ?: 30

        val max = me?.maxHangupDelay?.takeIf { it > 0 }
            ?: authRepository?.maxHangupDelaySec?.takeIf { it > 0 }
            ?: 0

        if (max <= base) {
            Log.i(TAG, "Computed Hangup Delay (fixed): base=$base s")
            onResult(base)
            return
        }

        val roomCode = me?.roomCode?.takeIf { it.isNotEmpty() }
            ?: authRepository?.roomCode?.takeIf { it.isNotEmpty() }
            ?: ""

        if (roomCode.isNotEmpty()) {
            // Dùng shared DB pool: async để không block main thread
            serviceScope.launch {
                val chosen = RandomPoolUtil.getSharedHangupDelaySuspend(roomCode, base, max)
                Log.i(TAG, "Computed Hangup Delay (shared-pool): base=$base, max=$max, chosen=$chosen s, room=$roomCode")
                withContext(Dispatchers.Main) { onResult(chosen) }
            }
        } else {
            // Fallback: local pool (không có room_code)
            val chosen = RandomPoolUtil.getNextDelay(this, "hangup", base, max)
            Log.i(TAG, "Computed Hangup Delay (local-pool): base=$base, max=$max, chosen=$chosen s")
            onResult(chosen)
        }
    }

    // --- Private Detection Helpers (Simplified/Kept Local) ---
    private fun findPhoneInText(text: String): String? {
        if (text.isEmpty()) return null
        val matcher = java.util.regex.Pattern.compile("(\\d{2,4})[\\s.-]?(\\d{3})[\\s.-]?(\\d{3,4})").matcher(text)
        while (matcher.find()) {
            val raw = matcher.group().replace(Regex("[^0-9]"), "")
            val normalized = if (raw.startsWith("84") && raw.length > 10) "0" + raw.substring(2) else raw
            if (normalized.matches(Regex("^(03|05|07|08|09)\\d{8}$"))) return normalized
        }
        return null
    }
    
    private fun detectPhoneNumberInUssdDialog(node: AccessibilityNodeInfo) {
        // Chỉ chạy nếu chưa login (để auto-fill phone)
        if (authRepository?.isLoggedIn == true) return
        
        // Chỉ quét các gói hệ thống liên quan đến USSD/Phone
        val pkg = node.packageName?.toString() ?: ""
        if (pkg == packageName) return
        if (pkg != "com.android.phone" && pkg != "com.android.stk" && pkg != "com.android.server.telecom" && !pkg.contains("telephony")) return

        val text = node.text?.toString() ?: ""
        val found = findPhoneInText(text)
        if (found != null) {
             if (authRepository?.isLoggedIn == false) authRepository?.detectedPhone = found
             autoDismissUssdDialog(node)
             return
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) detectPhoneNumberInUssdDialog(child)
            // Nếu đã triggered dismiss thì dừng loop
            if (isDismissingUssd) break
        }
    }
    
    private var isDismissingVinaphoneSpam = false
    private var isDismissingMMIError = false

    /**
     * Phát hiện popup Vinaphone cảnh báo gọi quảng cáo / làm phiền
     * VD: "Cuoc goi tu so ... co phai vua quang cao, lam phien Quy khach khong?
     *       Hay chon(MIEN PHI) 1. Co  0. Khong"
     * → tự động ấn "Thoát" sau 3 giây.
     */
    private fun detectAndDismissVinaphoneSpamDialog(root: AccessibilityNodeInfo) {
        if (isDismissingVinaphoneSpam) return

        val fullText = buildString { collectAllText(root, this) }.lowercase()
        val isSpamDialog = (fullText.contains("quang cao") || fullText.contains("quảng cáo")) &&
                (fullText.contains("lam phien") || fullText.contains("làm phiền") ||
                 fullText.contains("mien phi") || fullText.contains("miễn phí"))

        if (!isSpamDialog) return

        isDismissingVinaphoneSpam = true
        Log.i(TAG, "Phát hiện popup Vinaphone spam → tự động ấn Thoát sau 3s")

        handler.postDelayed({
            try {
                val currentRoot = rootInActiveWindow ?: root
                val dismissTexts = listOf("Thoát", "Thoat", "Hủy", "Cancel", "Đóng", "Close")
                val btn = AccessibilityScanner.findButtonByTextOrResource(currentRoot, dismissTexts, emptyList())
                if (btn != null) {
                    btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Log.i(TAG, "Vinaphone spam: đã ấn [${btn.text}]")
                } else {
                    Log.w(TAG, "Vinaphone spam: không tìm thấy nút Thoát")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi khi đóng popup Vinaphone spam", e)
            } finally {
                isDismissingVinaphoneSpam = false
            }
        }, 3000L)
    }

    /**
     * Phát hiện popup lỗi MMI (Mã MMI không hợp lệ)
     * VD: "Mã MMI không hợp lệ. Vui lòng thử lại."
     * → tự động ấn "OK" sau 2 giây.
     */
    private fun detectAndDismissMMIErrorDialog(root: AccessibilityNodeInfo) {
        if (isDismissingMMIError) return

        val fullText = buildString { collectAllText(root, this) }.lowercase()
        val isMMIErrorDialog = fullText.contains("mã mmi") && fullText.contains("không hợp lệ") ||
                fullText.contains("ma mmi") && fullText.contains("khong hop le")

        if (!isMMIErrorDialog) return

        isDismissingMMIError = true
        Log.i(TAG, "Phát hiện popup lỗi MMI → tự động ấn OK sau 2s")

        handler.postDelayed({
            try {
                val currentRoot = rootInActiveWindow ?: root
                val okTexts = listOf("OK", "Ok", "Đồng ý", "Xác nhận", "Confirm")
                val btn = AccessibilityScanner.findButtonByTextOrResource(currentRoot, okTexts, emptyList())
                if (btn != null) {
                    btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Log.i(TAG, "MMI Error: đã ấn [${btn.text}]")
                } else {
                    Log.w(TAG, "MMI Error: không tìm thấy nút OK")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi khi đóng popup MMI Error", e)
            } finally {
                isDismissingMMIError = false
            }
        }, 2000L)
    }

    /** Đệ quét toàn bộ text trong cây accessibility node vào StringBuilder */
    private fun collectAllText(node: AccessibilityNodeInfo, sb: StringBuilder) {
        val t = node.text?.toString()
        if (!t.isNullOrEmpty()) sb.append(t).append(' ')
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectAllText(child, sb)
        }
    }

    private var isDismissingUssd = false
    private fun autoDismissUssdDialog(root: AccessibilityNodeInfo) {
        val nodePkg = root.packageName?.toString() ?: ""
        // Tuyệt đối không đóng chính app của mình
        if (nodePkg == packageName) return
        
        if (isDismissingUssd) return
        isDismissingUssd = true

        // Delay 3s trước khi đóng để người dùng kịp nhìn và hệ thống ổn định
        handler.postDelayed({
            try {
                // Ưu tiên các nút đóng để tắt popup USSD
                val texts = listOf("Hủy", "Cancel", "OK", "Đóng", "Thoát", "Exit", "Dismiss", "Bỏ qua", "Chấp nhận")
                
                // Tìm lại nút đóng từ cửa sổ hiện tại
                val currentRoot = rootInActiveWindow ?: root
                val btn = AccessibilityScanner.findButtonByTextOrResource(currentRoot, texts, emptyList())
                
                if (btn != null) {
                    btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Log.d(TAG, "Đã tự động nhấn nút [${btn.text}] để đóng dialog USSD. (Pkg: $nodePkg)")
                } else {
                    Log.d(TAG, "Không tìm thấy nút để đóng dialog USSD. (Pkg: $nodePkg)")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi khi delay đóng dialog USSD", e)
            } finally {
                isDismissingUssd = false
            }
        }, 3000)
    }

    private fun isAppInForeground(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return am.runningAppProcesses?.any { 
            it.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND && it.processName == packageName 
        } ?: false
    }

    // --- Balance Check (USSD *101#) ---

    private val balanceTimeoutRunnable = Runnable {
        if (isBalanceCheckPending) {
            Log.w(TAG, "Balance Check Timeout - Hết thời gian chờ phản hồi USSD")
            isBalanceCheckPending = false
        }
    }

    private fun dialUssdBalanceCheck() {
        val now = System.currentTimeMillis()
        if (now - lastBalanceCheckTime < 30000) { // Chống lặp trong 30s
            Log.d(TAG, "Bỏ qua kiểm tra số dư vì vừa thực hiện cách đây ${(now - lastBalanceCheckTime)/1000}s")
            return
        }
        
        lastBalanceCheckTime = now
        isBalanceCheckPending = true
        val myPhone = authRepository?.phone ?: return
        
        // Watchdog timeout
        handler.removeCallbacks(balanceTimeoutRunnable)
        handler.postDelayed(balanceTimeoutRunnable, 25000)

        // Kiểm tra quyền CALL_PHONE
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "Thiếu quyền CALL_PHONE để gọi USSD")
            isBalanceCheckPending = false
            return
        }

        // Bỏ qua bước kiểm tra API SIM để tránh mất thời gian chờ (đặc biệt khi API hỏng trên Android 9)
        // Chạy thẳng vào phương thức Intent Fallback
        Log.i(TAG, "Chạy thẳng vào bước gọi USSD qua Intent (Bỏ qua API check)")
        dialUssdViaIntent()
    }

    private fun dialUssdViaIntent() {
        // Delay 1.5 giây để đảm bảo MainActivity đã kịp hiển thị (wake up) trước khi USSD popup đè lên
        handler.postDelayed({
            try {
                if (!isBalanceCheckPending) return@postDelayed

                Log.i(TAG, "Đang gọi USSD *101# qua Intent Fallback (SIM Extras)...")
                val intent = Intent(Intent.ACTION_CALL)
                // Sử dụng Uri.parse với mã hóa %23 là cách tương thích nhất cho Android 9
                intent.data = Uri.parse("tel:*101" + Uri.encode("#"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                
                // Gán đầy đủ các extra SIM để hỗ trợ các dòng máy Oppo, Samsung, Xiaomi 2 SIM
                try {
                    val sm = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                    val activeSubs = sm.activeSubscriptionInfoList
                    if (!activeSubs.isNullOrEmpty()) {
                        val slot = activeSubs[0].simSlotIndex
                        intent.putExtra("com.android.phone.extra.slot", slot)
                        intent.putExtra("com.android.phone.force.slot", true)
                        intent.putExtra("phone", slot)
                        intent.putExtra("simSlot", slot)
                        intent.putExtra("slotId", slot)
                        intent.putExtra("simId", slot)
                        intent.putExtra("subscription", activeSubs[0].subscriptionId)
                        Log.d(TAG, "Đã gán SIM Slot: $slot cho USSD Intent")
                    }
                } catch (e: Exception) {}

                startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi gọi USSD qua Intent", e)
                isBalanceCheckPending = false
            }
        }, 500)
    }

    /**
     * Parse số dư từ USSD response text.
     * Hỗ trợ các format phổ biến:
     * - "TKG: 50,000d" / "TKG:50000d"
     * - "TK chinh: 50.000 d" / "TK chinh:50,000d"
     * - "Tai khoan chinh: 50000 dong"
     * - Hoặc chỉ tìm số tiền lớn nhất trong text
     */
    private fun parseBalanceFromUssd(text: String): Long? {
        if (text.isEmpty()) return null
        
        // Patterns cực kỳ linh hoạt hỗ trợ tốt cho Viettel TKG: 0d
        val patterns = listOf(
            Regex("(?:TKG|TK|Tai\\s*khoan|TKC)\\s*(?:goc|chinh|C)*\\s*[:= ]*([\\d.,]+)", RegexOption.IGNORE_CASE),
            Regex("So\\s*du\\s*[:= ]+([\\d.,]+)", RegexOption.IGNORE_CASE),
            Regex("([\\d.,]+)\\s*(?:d|dong|VND)", RegexOption.IGNORE_CASE)
        )
        
        for (pattern in patterns) {
            val match = pattern.find(text)
            if (match != null) {
                val rawValue = match.groupValues[1].replace(",", "").replace(".", "")
                val balance = rawValue.toLongOrNull()
                if (balance != null) {
                    Log.i(TAG, "[ParseSuccess] Tách được số dư: $balance (Từ: \"${match.groupValues[0]}\")")
                    return balance
                }
            }
        }
        return null
    }

    /**
     * Detect balance text từ USSD dialog qua Accessibility event.
     * Được gọi khi isBalanceCheckPending = true.
     */
    private fun detectBalanceInUssdDialog(node: AccessibilityNodeInfo) {
        val pkgNode = node.packageName?.toString() ?: ""
        val texts = mutableListOf<String>()
        node.text?.let { texts.add(it.toString()) }
        node.contentDescription?.let { texts.add(it.toString()) }
        
        for (rawText in texts) {
            if (rawText.isEmpty()) continue
            
            val balance = parseBalanceFromUssd(rawText)
            if (balance != null) {
                val myPhone = authRepository?.phone ?: return
                Log.i(TAG, "=> Đã bắt được số dư: $balance đ")
                
                authRepository?.getUser(myPhone) { me ->
                    authRepository?.updateAccountBalance(myPhone, balance)
                    
                    // Nếu số dư thấp và KHÔNG bật Always Pair -> Dừng ghép cặp và đánh dấu lỗi
                    if (balance < Constants.MIN_BALANCE_THRESHOLD && me?.alwaysPairZeroBalance != true) {
                        Log.w(TAG, "Tài khoản số dư thấp (<${Constants.MIN_BALANCE_THRESHOLD}đ) và không ưu tiên ghép cặp -> Dừng sẵn sàng.")
                        authRepository?.updateInsufficientBalance(myPhone, true)
                        authRepository?.updateUserStatusParing(myPhone, false)
                    } else {
                        // Nếu có đủ tiền HOẶC có Always Pair -> Xóa trạng thái lỗi
                        authRepository?.updateInsufficientBalance(myPhone, false)
                    }
                }
                
                isBalanceCheckPending = false
                handler.removeCallbacks(balanceTimeoutRunnable)
                autoDismissUssdDialog(node)
                return
            } else if (rawText.contains("không hợp lệ", ignoreCase = true) || 
                       rawText.contains("lỗi", ignoreCase = true) ||
                       rawText.contains("MMI", ignoreCase = true) ||
                       rawText.contains("failed", ignoreCase = true)) {
                Log.w(TAG, "Phát hiện lỗi USSD từ màn hình ($pkgNode): $rawText")
                isBalanceCheckPending = false
                handler.removeCallbacks(balanceTimeoutRunnable)
                autoDismissUssdDialog(node)
                return
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            detectBalanceInUssdDialog(child)
            if (!isBalanceCheckPending) return
        }
    }

    override fun onInterrupt() {
        // Service bị interrupt (gián đoạn tạm thời) - dừng heartbeat
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        isServiceRunning = false
        Log.w(TAG, "onInterrupt: heartbeat stopped")
    }
    
    override fun onDestroy() {
        // Dừng heartbeat trước - để MainActivity detect ngay
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        isServiceRunning = false
        lastHeartbeatMs = 0L
        Log.i(TAG, "onDestroy: service stopped, heartbeat cleared")

        authRepository?.stopListeningForSignals()
        globalListener?.remove()
        masterListener?.remove()
        groupListener?.remove()
        myUserListener?.remove()
        try { unregisterReceiver(callEndedReceiver) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        ringingTimeoutHandler.stop()
        super.onDestroy()
    }
}

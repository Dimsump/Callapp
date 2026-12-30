package com.example.call

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import com.example.call.update.UpdateDialogHelper
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.lifecycle.ViewModelProvider
import com.example.call.admin.AdminActivity
import com.example.call.repository.DataListenerRegistration
import com.example.call.repository.TursoSignalRepository

class MainActivity : BaseActivity() {

    private lateinit var viewModel: MainViewModel
    private lateinit var telecomManager: TelecomManager
    private lateinit var telephonyManager: TelephonyManager
    
    // Update dialog helper
    private var updateDialogHelper: UpdateDialogHelper? = null

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
            if (perms[Manifest.permission.CALL_PHONE] == true) {
                pendingPhoneToCall?.let { phone ->
                    try {
                        placePhoneCall(phone)
                    } catch (se: SecurityException) {
                        Log.w("MainActivity", "Failed to place call", se)
                    }
                }
            }
            pendingPhoneToCall = null
        }
    private var pendingPhoneToCall: String? = null

    // Listener for own user document deletion
    private var myUserListener: DataListenerRegistration? = null
    private var accountDeletedReceiver: BroadcastReceiver? = null

    // Handler và Runnable để kiểm tra quyền định kỳ
    private val permissionCheckHandler = Handler(Looper.getMainLooper())
    private var isWaitingForPermission = false
    private val permissionCheckRunnable = object : Runnable {
        override fun run() {
            if (isWaitingForPermission && areAllCriticalPermissionsGranted()) {
                isWaitingForPermission = false
                // Tự động quay về app
                bringAppToFront()
                Toast.makeText(this@MainActivity, "Tất cả quyền đã được cấp!", Toast.LENGTH_SHORT).show()
            } else if (isWaitingForPermission) {
                // Tiếp tục kiểm tra sau 1 giây
                permissionCheckHandler.postDelayed(this, 1000)
            }
        }
    }

    // Handler để gia hạn session định kỳ
    private val sessionExtensionHandler = Handler(Looper.getMainLooper())
    private val sessionExtensionRunnable = object : Runnable {
        override fun run() {
            try {
                val repo = AuthRepository.getInstance(this@MainActivity)
                // Gia hạn session khi user active
                repo.extendSession()
                // Cache user data định kỳ để sử dụng khi offline
                repo.cacheCurrentUserData()
            } catch (e: Exception) {
                Log.e("MainActivity", "Error extending session", e)
            }
            // Chạy lại sau 5 phút
            sessionExtensionHandler.postDelayed(this, 5 * 60 * 1000L)
        }
    }

    // ─── PHANTOM ACCESSIBILITY DETECTION ────────────────────────────────────────
    // Phát hiện service bật ảo và tự khởi động lại
    private val phantomCheckHandler = Handler(Looper.getMainLooper())
    private val phantomCheckRunnable = object : Runnable {
        override fun run() {
            checkPhantomAndRestart()
            phantomCheckHandler.postDelayed(this, 15_000L)
        }
    }

    // Fallback signal repo: chỉ nhận STATUS_CHECK khi service phantom
    private var fallbackSignalRepo: TursoSignalRepository? = null
    private var isFallbackActive = false

    // Keepalive: reset disconnected=false mỗi 30s khi phantom
    private val keepaliveHandler = Handler(Looper.getMainLooper())
    private val keepaliveRunnable = object : Runnable {
        override fun run() {
            if (isFallbackActive) {
                val repo = AuthRepository.getInstance(this@MainActivity)
                repo.phone?.let { phone ->
                    Log.d("MainActivity", "[PHANTOM-KA] keepalive reset disconnected=false")
                    repo.updateDisconnected(phone, false)
                }
                keepaliveHandler.postDelayed(this, 30_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        viewModel = ViewModelProvider(this).get(MainViewModel::class.java)

        val repo = AuthRepository.getInstance(this)
        if (!repo.isLoggedIn) {
             startActivity(Intent(this, LoginActivity::class.java))
             finish()
             return
        } else if (repo.role == "admin") {
             val intent = Intent(this, AdminActivity::class.java).apply {
                 addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
             }
             startActivity(intent)
             finish()
             return
        }

        setContentView(R.layout.activity_main)

        telecomManager = getSystemService(TELECOM_SERVICE) as TelecomManager
        telephonyManager = getSystemService(TELEPHONY_SERVICE) as TelephonyManager

        val logoutBtn = findViewById<ImageButton>(R.id.btn_logout)
        logoutBtn.setOnClickListener {
            viewModel.logout()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }

        val adminBtn = findViewById<Button>(R.id.btn_admin_panel)
        if (repo.role == "admin") {
            adminBtn.visibility = View.VISIBLE
            adminBtn.setOnClickListener {
                startActivity(Intent(this, AdminActivity::class.java))
            }
        } else {
            adminBtn.visibility = View.GONE
        }

        val userInfoTv = findViewById<TextView>(R.id.user_info)
        userInfoTv.text = "ID: ${repo.phone}"

        // Listen to own user doc: if it disappears (deleted), force logout and notify user
        val myPhone = repo.phone ?: ""
        if (myPhone.isNotEmpty()) {
            myUserListener?.remove()
            myUserListener = AuthRepository.getInstance(this).listenUser(myPhone) { me ->
                if (me != null) {
                    if (repo.isSessionConflict(me)) {
                        runOnUiThread {
                            Toast.makeText(this, "Tài khoản đã đăng nhập trên thiết bị khác. Đăng xuất...", Toast.LENGTH_LONG).show()
                        }
                        try { stopService(Intent(this, AudioStreamService::class.java)) } catch (_: Exception) {}
                        repo.logout(clearRemoteSession = false)
                        val intent = Intent(this, LoginActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        }
                        startActivity(intent)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ try { finishAffinity() } catch (_: Exception) {} }, 250)
                        return@listenUser
                    }
                    return@listenUser
                }

                if (me == null) {
                    // Check if we have network - if not, it's just offline, not deletion
                    if (isNetworkAvailable()) {
                        // Network available but user is null = user was deleted
                        runOnUiThread {
                            Toast.makeText(this, "Tài khoản của bạn đã bị xóa. Đăng xuất...", Toast.LENGTH_LONG).show()
                        }
                        // Stop audio streaming if active
                        try { stopService(Intent(this, AudioStreamService::class.java)) } catch (_: Exception) {}
                        AuthRepository.getInstance(this).logout()
                        val intent = Intent(this, LoginActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        }
                        startActivity(intent)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ try { finishAffinity() } catch (_: Exception) {} }, 250)
                    } else {
                        // No network = just offline, show message but don't logout
                        runOnUiThread {
                            Toast.makeText(this, "Mất kết nối mạng - vẫn có thể hoạt động với dữ liệu cache", Toast.LENGTH_SHORT).show()
                        }
                        repo.setOfflineMode(true)
                    }
                }
            }
        }

        // Also register a broadcast receiver so background services can notify UI about account deletion
        accountDeletedReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                // Broadcast từ service: chỉ logout nếu có mạng (broadcast đã verify user thực sự bị xóa)
                if (isNetworkAvailable()) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Tài khoản của bạn đã bị xóa. Đăng xuất...", Toast.LENGTH_LONG).show()
                    }
                    try { stopService(Intent(this@MainActivity, AudioStreamService::class.java)) } catch (_: Exception) {}
                    AuthRepository.getInstance(this@MainActivity).logout()
                    val i = Intent(this@MainActivity, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    startActivity(i)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ try { finishAffinity() } catch (_: Exception) {} }, 250)
                } else {
                    // No network: không logout, chỉ báo offline
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Mất kết nối mạng - vẫn có thể hoạt động với dữ liệu cache", Toast.LENGTH_SHORT).show()
                    }
                    AuthRepository.getInstance(this@MainActivity).setOfflineMode(true)
                }
            }
        }
        registerReceiver(accountDeletedReceiver, IntentFilter("com.example.call.ACTION_ACCOUNT_DELETED"))

        // Observers for incomingCallEvent, autoCallCommand, and autoHangupCommand 
        // have been removed. Signals are now handled exclusively by CallAutoAnswerService.
        
        ensurePermissions()
        
        setupBottomNavigation()

        // Hỗ trợ hiển thị trên màn hình khóa và tự động bật màn hình mạnh mẽ hơn
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        }
        
        // Luôn add flags cho cả bản cũ và mới để đảm bảo tương thích tối đa
        window.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            android.view.WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
            android.view.WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )
        
        // Check for app updates
        checkForUpdates()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Log.i("MainActivity", "onNewIntent: Re-applying wake-up flags")
        
        // Cần gọi lại setShowWhenLocked và setTurnScreenOn khi activity được tái sử dụng từ background
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        }
        
        window.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            android.view.WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
            android.view.WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )
    }
    
    /**
     * Check for app updates from GitHub releases
     */
    private fun checkForUpdates() {
        Log.d("MainActivity", "Checking for app updates...")
        updateDialogHelper = UpdateDialogHelper(this)
        // Force check to always show if update available (for testing)
        updateDialogHelper?.checkAndShowUpdateDialog(forceCheck = true)
    }

    private fun setupBottomNavigation() {
        val navView = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottom_navigation)
        
        // Load default fragment
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, CallFragment())
            .commit()

        navView.setOnItemSelectedListener { item ->
            val fragment = when (item.itemId) {
                R.id.nav_call -> CallFragment()
                R.id.nav_settings -> SettingsFragment()
                else -> CallFragment()
            }
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, fragment)
                .commit()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        sessionExtensionHandler.post(sessionExtensionRunnable)
        checkAndRequestCriticalPermissions()
        // Bắt đầu phantom check loop
        phantomCheckHandler.removeCallbacks(phantomCheckRunnable)
        phantomCheckHandler.postDelayed(phantomCheckRunnable, 5_000L)
    }

    private fun checkAndRequestCriticalPermissions() {
        if (!isAccessibilityServiceEnabled(CallAutoAnswerService::class.java)) {
            Toast.makeText(this, "Vui lòng bật dịch vụ Hỗ trợ tiếp cận cho ứng dụng", Toast.LENGTH_LONG).show()
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                startPermissionCheckLoop()
            } catch (e: Exception) {}
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Vui lòng cấp quyền Vẽ lên ứng dụng khác", Toast.LENGTH_LONG).show()
            try {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                startPermissionCheckLoop()
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                startPermissionCheckLoop()
            }
            return
        }

        // Yêu cầu bỏ qua tối ưu hóa pin để chạy ngầm ổn định (Background Task)
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
                // Không cần loop check vì đây là quyền tùy chọn nhưng khuyến khích
            } catch (e: Exception) {
                Log.e("MainActivity", "Failed to request ignore battery optimizations", e)
            }
        }
    }
    
    private fun areAllCriticalPermissionsGranted(): Boolean {
        val accessibilityEnabled = isAccessibilityServiceEnabled(CallAutoAnswerService::class.java)
        val overlayEnabled = Settings.canDrawOverlays(this)
        return accessibilityEnabled && overlayEnabled
    }
    
    private fun startPermissionCheckLoop() {
        isWaitingForPermission = true
        permissionCheckHandler.removeCallbacks(permissionCheckRunnable)
        permissionCheckHandler.postDelayed(permissionCheckRunnable, 1000)
    }

    /**
     * Kiểm tra xem có kết nối mạng không
     * Dùng để phân biệt giữa "mất mạng" vs "user thực sự bị xóa"
     */
    private fun isNetworkAvailable(): Boolean {
        try {
            val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val activeNetwork = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
            
            val hasInternet = capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isValidated = capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            
            return hasInternet && isValidated
        } catch (e: Exception) {
            Log.e("MainActivity", "Error checking network", e)
            return false
        }
    }
    
    private fun bringAppToFront() {
        try {
            val intent = Intent(this, MainActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Log.e("MainActivity", "Không thể quay về app", e)
        }
    }

    override fun onPause() {
        super.onPause()
        // Dừng gia hạn session và phantom check khi app không focus
        sessionExtensionHandler.removeCallbacks(sessionExtensionRunnable)
        phantomCheckHandler.removeCallbacks(phantomCheckRunnable)
    }


    override fun onDestroy() {
        super.onDestroy()
        sessionExtensionHandler.removeCallbacks(sessionExtensionRunnable)
        permissionCheckHandler.removeCallbacks(permissionCheckRunnable)
        phantomCheckHandler.removeCallbacks(phantomCheckRunnable)
        keepaliveHandler.removeCallbacks(keepaliveRunnable)
        stopFallbackListener()
        isWaitingForPermission = false
        updateDialogHelper?.dismiss()
        updateDialogHelper = null
        try { myUserListener?.remove(); myUserListener = null } catch (_: Exception) {}
        try { accountDeletedReceiver?.let { unregisterReceiver(it) }; accountDeletedReceiver = null } catch (_: Exception) {}
    }

    // ─── PHANTOM DETECTION & SERVICE RESTART ────────────────────────────────────

    /**
     * Kiểm tra phantom accessibility và xử lý:
     * - Nếu service thật đang chạy: dừng fallback nếu có
     * - Nếu phantom: cố restart service + khởi động fallback minimal (chỉ STATUS_CHECK)
     */
    private fun checkPhantomAndRestart() {
        val repo = AuthRepository.getInstance(this)
        if (!repo.isLoggedIn) return

        val settingsOn = isAccessibilityServiceEnabled(CallAutoAnswerService::class.java)
        val trulyAlive = CallAutoAnswerService.isServiceTrulyAlive()

        Log.d("MainActivity", "PhantomCheck: settingsOn=$settingsOn alive=$trulyAlive " +
            "lastHb=${CallAutoAnswerService.lastHeartbeatMs} fallback=$isFallbackActive")

        when {
            settingsOn && !trulyAlive -> {
                // PHANTOM: bật trong settings nhưng service process chết
                Log.w("MainActivity", "⚠️ PHANTOM detected! Cố restart service...")
                // 1. Reset DB để không bị loại khỏi pool admin
                repo.phone?.let { phone ->
                    repo.updateDisconnected(phone, false)
                    repo.updateUserStatusParing(phone, true)
                }
                // 2. Cố restart accessibility service
                tryRestartAccessibilityService()
                // 3. Khởi động fallback minimal (chỉ STATUS_CHECK)
                if (!isFallbackActive) startFallbackListener(repo)
            }
            trulyAlive && isFallbackActive -> {
                // Service đã khôi phục - dừng fallback
                Log.i("MainActivity", "✅ Service alive. Dừng fallback.")
                stopFallbackListener()
            }
            !settingsOn && isFallbackActive -> {
                stopFallbackListener()
            }
        }
    }

    /**
     * Cố gắng khởi động lại Accessibility Service bằng cách toggle tắt/bật
     * qua WRITE_SECURE_SETTINGS (cần grant 1 lần qua ADB:
     * adb shell pm grant com.example.call android.permission.WRITE_SECURE_SETTINGS)
     */
    private fun tryRestartAccessibilityService() {
        try {
            if (ContextCompat.checkSelfPermission(this, "android.permission.WRITE_SECURE_SETTINGS")
                != PackageManager.PERMISSION_GRANTED) {
                Log.w("MainActivity", "[PHANTOM-FIX] Cần WRITE_SECURE_SETTINGS - grant qua ADB:\n" +
                    "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS")
                return
            }

            val componentName = "$packageName/${CallAutoAnswerService::class.java.name}"
            val enabledServices = Settings.Secure.getString(
                contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""

            // Tắt service (xóa khỏi danh sách)
            val withoutService = enabledServices.split(":").filter { it != componentName }.joinToString(":")
            Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withoutService)
            Log.d("MainActivity", "[PHANTOM-FIX] Đã TẮT accessibility service")

            // Bật lại sau 800ms để OS khởi tạo lại process
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    val withService = if (withoutService.isBlank()) componentName else "$withoutService:$componentName"
                    Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withService)
                    Settings.Secure.putInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                    Log.i("MainActivity", "[PHANTOM-FIX] Đã BẬT lại accessibility service → OS đang khởi tạo")
                } catch (e: Exception) {
                    Log.e("MainActivity", "[PHANTOM-FIX] Lỗi bật lại service: ${e.message}")
                }
            }, 800L)
        } catch (e: Exception) {
            Log.e("MainActivity", "[PHANTOM-FIX] Lỗi restart accessibility service: ${e.message}")
        }
    }

    /**
     * Fallback TỐI GIẢN: chỉ xử lý STATUS_CHECK (online ping từ admin).
     * USSD balance check → trigger USSD intent + đợi service thật khôi phục để đọc popup.
     * Cancel/Login → xử lý vì đơn giản và không cần accessibility.
     */
    private fun startFallbackListener(repo: AuthRepository) {
        val myPhone = repo.phone ?: return
        Log.i("MainActivity", "[FALLBACK] Khởi động minimal fallback cho $myPhone")

        fallbackSignalRepo?.stopListening()
        val fbRepo = TursoSignalRepository()
        fbRepo.roomCode = repo.roomCode
        fallbackSignalRepo = fbRepo
        isFallbackActive = true

        // Reset ngay lập tức để thoát khỏi vòng lặp bị loại
        repo.updateDisconnected(myPhone, false)
        repo.updateUserStatusParing(myPhone, true)

        // Bắt đầu keepalive 30s
        keepaliveHandler.removeCallbacks(keepaliveRunnable)
        keepaliveHandler.postDelayed(keepaliveRunnable, 30_000L)

        fbRepo.listenForSignals(myPhone) { from, ip, type, target ->
            when (type) {
                Constants.TYPE_STATUS_CHECK -> {
                    Log.i("MainActivity", "[FALLBACK] STATUS_CHECK → set online=true + trigger USSD")
                    repo.updateUserStatusParing(myPhone, true)
                    repo.updateDisconnected(myPhone, false)
                    
                    // Wake up device before dialing USSD in fallback mode
                    wakeUpDevice()
                    
                    // Gọi USSD để device thực hiện kiểm tra số dư
                    // Service thật (sau khi restart) sẽ đọc popup và gửi kết quả về admin
                    fallbackDialUssd()
                }
                Constants.TYPE_CANCEL_CHECK -> {
                    Log.i("MainActivity", "[FALLBACK] CANCEL_CHECK → set online=false")
                    repo.updateUserStatusParing(myPhone, false)
                }
                Constants.TYPE_LOGIN_CHECK -> {
                    if (repo.isLoggedIn && repo.sessionKey.isNotEmpty()) {
                        Log.i("MainActivity", "[FALLBACK] LOGIN_CHECK → gửi login response")
                        repo.sendCustomSignal(myPhone + "_login_res", myPhone, Constants.TYPE_LOGIN_RESPONSE)
                    } else {
                        Log.w("MainActivity", "[FALLBACK] LOGIN_CHECK bị bỏ qua vì không có session key hợp lệ")
                    }
                }
                else -> {
                    // Bỏ qua - service thật sẽ xử lý khi đã restart
                    Log.d("MainActivity", "[FALLBACK] Bỏ qua type='$type' (cần service thật)")
                }
            }
        }
    }

    private fun stopFallbackListener() {
        fallbackSignalRepo?.stopListening()
        fallbackSignalRepo = null
        isFallbackActive = false
        keepaliveHandler.removeCallbacks(keepaliveRunnable)
        Log.i("MainActivity", "[FALLBACK] Đã dừng fallback listener")
    }

    private fun wakeUpDevice() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            @Suppress("DEPRECATION")
            val wakeLock = pm.newWakeLock(
                android.os.PowerManager.FULL_WAKE_LOCK or 
                android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or 
                android.os.PowerManager.ON_AFTER_RELEASE, "CallApp:FallbackWakeUp"
            )
            wakeLock.acquire(5000)
            Log.d("MainActivity", "[WAKE] Device woken up via FallbackWakeUp")
        } catch (e: Exception) {
            Log.e("MainActivity", "Failed to wake up device in fallback", e)
        }
    }

    /**
     * Gọi USSD *101# từ MainActivity (khi service phantom chưa khôi phục kịp).
     * Popup USSD sẽ hiển thị. Khi service thật restart xong trong ~1s,
     * nó sẽ detect popup qua onAccessibilityEvent và đọc balance.
     */
    private fun fallbackDialUssd() {
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
                != PackageManager.PERMISSION_GRANTED) {
                Log.e("MainActivity", "[FALLBACK] Thiếu quyền CALL_PHONE")
                return
            }
            Log.i("MainActivity", "[FALLBACK] Gọi USSD *101# qua Intent...")
            val intent = Intent(Intent.ACTION_CALL)
            intent.data = Uri.parse("tel:*101" + Uri.encode("#"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            // Service thật (sau restart ~800ms) sẽ detect popup USSD qua accessibility event
            // và tự đọc balance + gửi kết quả về admin
        } catch (e: Exception) {
            Log.e("MainActivity", "[FALLBACK] Lỗi gọi USSD: ${e.message}")
        }
    }
    
    private fun updateLocalIpInDb() {
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            val ipInt = wifi.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                val ip = ((ipInt and 0xff).toString() + "." + ((ipInt shr 8) and 0xff) + "." + ((ipInt shr 16) and 0xff) + "." + ((ipInt shr 24) and 0xff))
                viewModel.updateMyIp(ip)
            }
        } catch (_: Exception) { }
    }
    
    private fun isAccessibilityServiceEnabled(serviceClass: Class<*>): Boolean {
        try {
            val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
            val expected = packageName + "/" + serviceClass.name
            val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            for (svc in enabledList) {
                if (svc.id == expected) return true
            }
            val enabledServices = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabledServices?.contains(expected) == true
        } catch (e: Exception) {
            return false
        }
    }

    private fun ensurePermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.RECORD_AUDIO)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.ANSWER_PHONE_CALLS)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.READ_PHONE_STATE)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.READ_CALL_LOG)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.CALL_PHONE)
        if (needed.isNotEmpty()) requestPermissionLauncher.launch(needed.toTypedArray())
    }

    fun placePhoneCall(phone: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            try {
                val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$phone"))
                startActivity(callIntent)
                
                val peer = viewModel.selectedPeer.value
                val peerIp = peer?.second ?: ""
                
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                val ipInt = wifi.connectionInfo?.ipAddress ?: 0
                val myIp = ((ipInt and 0xff).toString() + "." + ((ipInt shr 8) and 0xff) + "." + ((ipInt shr 16) and 0xff) + "." + ((ipInt shr 24) and 0xff))
                
                viewModel.initiateCall(phone, myIp)

                val streamIntent = Intent(this, AudioStreamService::class.java)
                streamIntent.putExtra("peer_ip", peerIp)
                streamIntent.putExtra("listen_only", false)
                startService(streamIntent)

            } catch (se: SecurityException) {
                Log.w("MainActivity", "SecurityException", se)
            }
        } else {
            pendingPhoneToCall = phone
            requestPermissionLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE))
        }
    }

    /**
     * Xử lý lệnh tự động gọi từ admin
     */
    private fun handleAutoCall(targetPhone: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            Log.w("MainActivity", "Không có quyền CALL_PHONE để thực hiện auto call")
            return
        }
        
        try {
            Log.i("MainActivity", "Thực hiện AUTO CALL đến: $targetPhone")
            
            val repo = AuthRepository.getInstance(this)
            
            // Lấy thông tin IP của target user từ Firestore
            repo.getUser(targetPhone) { targetUser ->
                if (targetUser == null) {
                    Log.w("MainActivity", "Không tìm thấy thông tin user: $targetPhone")
                    return@getUser
                }
                
                val targetIp = targetUser.ip
                
                // Chuẩn bị outgoing call
                viewModel.prepareOutgoingCall()
                
                // Thực hiện cuộc gọi
                val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$targetPhone"))
                startActivity(callIntent)
                
                // Gửi tín hiệu và khởi động audio stream
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                val ipInt = wifi.connectionInfo?.ipAddress ?: 0
                val myIp = ((ipInt and 0xff).toString() + "." + ((ipInt shr 8) and 0xff) + "." + ((ipInt shr 16) and 0xff) + "." + ((ipInt shr 24) and 0xff))
                
                viewModel.initiateCall(targetPhone, myIp)
                
                if (targetIp.isNotEmpty()) {
                    val streamIntent = Intent(this, AudioStreamService::class.java)
                    streamIntent.putExtra("peer_ip", targetIp)
                    streamIntent.putExtra("listen_only", false)
                    startService(streamIntent)
                }
                
                Toast.makeText(this, "Đang gọi tự động đến $targetPhone", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Lỗi khi thực hiện auto call", e)
        }
    }

    /**
     * Xử lý lệnh tự động ngắt máy từ admin
     */
    private fun handleAutoHangup() {
        try {
            Log.i("MainActivity", "Thực hiện AUTO HANGUP")
            
            // Dừng audio stream service
            val streamIntent = Intent(this, AudioStreamService::class.java)
            stopService(streamIntent)
            
            // Đặt cờ auto hangup để CallAutoAnswerService xử lý
            val prefs = getSharedPreferences(Constants.PREFS_AUTH, Context.MODE_PRIVATE)
            prefs.edit().putLong(Constants.KEY_AUTO_HANGUP_TS, System.currentTimeMillis()).apply()
            
            Toast.makeText(this, "Đang ngắt máy tự động", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e("MainActivity", "Lỗi khi thực hiện auto hangup", e)
        }
    }
}

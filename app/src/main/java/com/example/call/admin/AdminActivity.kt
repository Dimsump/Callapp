package com.example.call.admin

import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import com.example.call.BaseActivity
import com.example.call.Constants
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.LoginActivity
import com.example.call.R
import com.example.call.update.UpdateDialogHelper
import com.google.android.material.navigation.NavigationView
import com.example.call.repository.DataListenerRegistration
import com.example.call.TursoClient

class AdminActivity : BaseActivity() {

    private lateinit var viewModel: AdminViewModel
    
    // Update dialog helper
    private var updateDialogHelper: UpdateDialogHelper? = null

    // Listener for own user document deletion
    private var myUserListener: DataListenerRegistration? = null

    // Broadcast receiver for zero balance users notification
    private val zeroBalanceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Constants.ACTION_ZERO_BALANCE_USERS) {
                val phones = intent.getStringArrayListExtra(Constants.EXTRA_ZERO_BALANCE_PHONES) ?: return
                if (phones.isNotEmpty()) {
                    val dialog = ZeroBalanceDialog.newInstance(phones)
                    dialog.setRepository(AuthRepository.getInstance(this@AdminActivity))
                    dialog.show(supportFragmentManager, "zero_balance_dialog")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_admin)

        viewModel = ViewModelProvider(this).get(AdminViewModel::class.java)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        val toolbarTitle = findViewById<TextView>(R.id.toolbar_title)
        val btnLogout = findViewById<ImageButton>(R.id.btn_logout)

        btnLogout.setOnClickListener {
            AuthRepository.getInstance(this).logout()
            val intent = Intent(this, com.example.call.LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)

            // Delay finishing affinity slightly and disable activity animations
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try {
                    finishAffinity()
                    overridePendingTransition(0, 0)
                } catch (e: Exception) {
                    // best-effort; ignore
                }
            }, 250)
        }

        viewModel.operationStatus.observe(this) { status ->
            Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
        }

        // Listen for call-timeout notifications coming via signals
        viewModel.callTimeoutNotification.observe(this) { pair ->
            pair?.let { (from, target) ->
                if (from.isNotEmpty() || target.isNotEmpty()) {
                    val msg = "Cuộc gọi từ $from tới $target không được trả lời"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        // Start underlying signal listener in ViewModel so Admin can receive timeout events
        viewModel.startCallTimeoutListener()

        // Listen for auto-disable events
        viewModel.autoDisableNotification.observe(this) { code ->
            code?.let {
                val message = when {
                    it == "AUTO_DISABLE_NOT_ENOUGH_USERS" -> 
                        "Hệ thống đã tự động tắt 'Gọi toàn cục' vì số lượng người dùng đang sẵn sàng ghép cặp ít hơn 2."
                    it.contains("_NOT_ENOUGH_USERS") -> {
                        val groupName = it.replace("AUTO_DISABLE_GROUP_", "").replace("_NOT_ENOUGH_USERS", "")
                        "Hệ thống đã tự động tắt 'Ghép cặp nhóm $groupName' vì số lượng thành viên sẵn sàng trong nhóm ít hơn 2."
                    }
                    else -> "Hệ thống tự động tắt ghép cặp do không đủ điều kiện."
                }
                
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Thông báo hệ thống")
                    .setMessage(message)
                    .setPositiveButton("Đã hiểu", null)
                    .show()
            }
        }
        
        setupBottomNavigation(toolbarTitle)
        
        // Check for app updates
        checkForUpdates()

        val repo = AuthRepository.getInstance(this)
        val myPhone = repo.phone ?: ""
        if (myPhone.isNotEmpty()) {
            myUserListener?.remove()
            myUserListener = repo.listenUser(myPhone) { me ->
                if (me != null) {
                    if (repo.isSessionConflict(me)) {
                        runOnUiThread {
                            Toast.makeText(this, "Tài khoản đã đăng nhập trên thiết bị khác. Đăng xuất...", Toast.LENGTH_LONG).show()
                        }
                        try { stopService(Intent(this, AutoPairingService::class.java)) } catch (_: Exception) {}
                        try { stopService(Intent(this, com.example.call.AudioStreamService::class.java)) } catch (_: Exception) {}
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
                    // Listener returned null - could be network error or real deletion
                    // Only logout if network is available
                    
                    if (isNetworkAvailable()) {
                        // Network working, but account not found → real deletion
                        runOnUiThread {
                            Toast.makeText(this, "Tài khoản Admin đã bị xóa. Đăng xuất...", Toast.LENGTH_LONG).show()
                        }
                        try { stopService(Intent(this, AutoPairingService::class.java)) } catch (_: Exception) {}
                        try { stopService(Intent(this, com.example.call.AudioStreamService::class.java)) } catch (_: Exception) {}
                        repo.logout()
                        val intent = Intent(this, LoginActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        }
                        startActivity(intent)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ try { finishAffinity() } catch (_: Exception) {} }, 250)
                    } else {
                        // Network error or offline mode - ignore null and use cache
                        Log.w("AdminActivity", "Listener returned null but offline - using cache")
                        repo.setOfflineMode(true)
                    }
                }
            }
        }

        // Register zero balance broadcast receiver
        val filter = IntentFilter(Constants.ACTION_ZERO_BALANCE_USERS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(zeroBalanceReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(zeroBalanceReceiver, filter)
        }

        // Restore navigation state if saved
        if (savedInstanceState != null) {
            val selectedId = savedInstanceState.getInt("selected_nav_item", R.id.nav_users)
            val bottomNav = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.admin_bottom_navigation)
            bottomNav.selectedItemId = selectedId
            // Trigger title update
            updateToolbarTitle(selectedId, toolbarTitle)
        }
    }

    private fun updateToolbarTitle(itemId: Int, toolbarTitle: TextView) {
        toolbarTitle.text = when (itemId) {
            R.id.nav_users -> "Quản lý Người dùng"
            R.id.nav_groups -> "Quản lý Nhóm"
            R.id.nav_settings -> "Cài đặt Mặc định"
            R.id.nav_schedule -> "Lich tu dong goi"
            R.id.nav_stats -> "Thống kê cuộc gọi"
            else -> "Quản lý Người dùng"
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val bottomNav = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.admin_bottom_navigation)
        outState.putInt("selected_nav_item", bottomNav.selectedItemId)
    }
    
    /**
     * Kiểm tra xem có kết nối mạng không
     * Dùng để phân biệt giữa "mất mạng" vs "admin thực sự bị xóa"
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
            Log.e("AdminActivity", "Error checking network", e)
            return false
        }
    }
    
    /**
     * Check for app updates from GitHub releases
     */
    private fun checkForUpdates() {
        Log.d("AdminActivity", "Checking for app updates...")
        updateDialogHelper = UpdateDialogHelper(this)
        // Force check to always show if update available (for testing)
        updateDialogHelper?.checkAndShowUpdateDialog(forceCheck = true)
    }
    
    override fun onDestroy() {
        super.onDestroy()
        TursoClient.disableUIPolling()
        updateDialogHelper?.dismiss()
        updateDialogHelper = null
        try {
            unregisterReceiver(zeroBalanceReceiver)
        } catch (_: Exception) {}
        try {
            myUserListener?.remove()
            myUserListener = null
        } catch (_: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        // Enable fast polling for real-time UI updates when admin is viewing
        TursoClient.enableUIPolling()
    }

    override fun onPause() {
        super.onPause()
        // Revert to normal polling when admin activity is not in foreground
        TursoClient.disableUIPolling()
    }

    private fun setupBottomNavigation(toolbarTitle: TextView) {
        val bottomNav = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.admin_bottom_navigation)
        
        // Default fragment - only set when no fragment has been restored (preserve on rotation)
        if (supportFragmentManager.findFragmentById(R.id.admin_container) == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.admin_container, AdminUserFragment())
                .commit()
        }

        bottomNav.setOnItemSelectedListener { item ->
            updateToolbarTitle(item.itemId, toolbarTitle)
            val fragment = when (item.itemId) {
                R.id.nav_users -> AdminUserFragment()
                R.id.nav_groups -> AdminGroupFragment()
                R.id.nav_settings -> AdminSettingsFragment()
                R.id.nav_schedule -> AdminScheduleFragment()
                R.id.nav_stats -> AdminStatsFragment()
                else -> AdminUserFragment()
            }
            
            supportFragmentManager.beginTransaction()
                .replace(R.id.admin_container, fragment)
                .commit()
            true
        }
    }
}

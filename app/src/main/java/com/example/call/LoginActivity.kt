package com.example.call

import android.content.Intent
import com.example.call.admin.AdminActivity
import android.os.Bundle
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.util.TypedValue
import android.text.InputFilter
import android.view.Gravity
import android.provider.Settings
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog

class LoginActivity : BaseActivity() {

    private lateinit var viewModel: LoginViewModel
    private val REQ_PHONE_PERM = 123

    // Tham chiếu tới nút lấy SĐT nhanh (nếu được thêm lên UI)
    private var legacyUssdBtn: TextView? = null
    // Nút đăng nhập nhanh sau khi đã lấy SĐT
    private var quickLoginBtn: TextView? = null

    // Khi người dùng được chuyển tới Cài đặt Trợ năng, đánh dấu chờ và quan sát thay đổi
    private var waitingForAccessibilityEnable: Boolean = false
    private var accessibilityObserver: android.database.ContentObserver? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Pending action to run after user returns from Settings
    private var pendingPostSettingsAction: (() -> Unit)? = null
    private lateinit var settingsLauncher: androidx.activity.result.ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        viewModel = ViewModelProvider(this).get(LoginViewModel::class.java)
        
        // Clear all cached data and session when entering login screen
        // This prevents "already logged in on another device" errors
        val repo = AuthRepository.getInstance(this)
        if (!repo.isLoggedIn) {
            // Only clear if not currently logged in
            repo.clearUserCache()
            repo.sessionManager.clearSession()
            Log.d("LoginActivity", "Cleared cache and session data")
        }

        // Initialize Settings launcher to detect when user returns from Settings
        settingsLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { _ ->
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                val nowIgnored = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pm.isIgnoringBatteryOptimizations(packageName) else true
                
                // Luôn lưu trạng thái đã yêu cầu để không hiện lại popup liên tục, 
                // vì một số thiết bị API check bị sai hoặc user đã cấp quyền khác (Autostart)
                getSharedPreferences(Constants.PREFS_AUTH, Context.MODE_PRIVATE)
                    .edit().putBoolean(Constants.KEY_BACKGROUND_ALLOWED, true).apply()

                if (nowIgnored) {
                    Toast.makeText(this, "Đã bật: Không tối ưu hóa pin", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.w("LoginActivity", "Error checking battery optimization status on return", e)
            }

            pendingPostSettingsAction?.invoke()
            pendingPostSettingsAction = null
        }

        val card = findViewById<LinearLayout>(R.id.login_card)
        val phoneEt = findViewById<EditText>(R.id.edit_phone)
        val roomCodeEt = findViewById<EditText>(R.id.edit_room_code)
        // Giới hạn tối đa 12 ký tự cho ô nhập điện thoại/ID
        phoneEt.filters = arrayOf(InputFilter.LengthFilter(12))

        phoneEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s?.toString()?.trim()?.equals("admin", ignoreCase = true) == true) {
                    roomCodeEt.visibility = View.VISIBLE
                } else {
                    roomCodeEt.visibility = View.GONE
                }
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        val adminCb = findViewById<CheckBox>(R.id.cb_admin)
        val loginBtn = findViewById<Button>(R.id.btn_login)
        val registerBtn = findViewById<Button>(R.id.btn_register)
        val progressLogin = findViewById<ProgressBar>(R.id.progress_login)
        val progressRegister = findViewById<ProgressBar>(R.id.progress_register)

        adminCb.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                phoneEt.setText("admin")
                phoneEt.isEnabled = false
                registerBtn.visibility = View.GONE
            } else {
                if (phoneEt.text.toString().equals("admin", ignoreCase = true)) {
                    phoneEt.setText("")
                }
                phoneEt.isEnabled = true
                registerBtn.visibility = View.VISIBLE
            }
        }

        // Check if already logged in
        viewModel.loginState.observe(this) { state ->
            when (state) {
                is LoginState.Success -> {
                    // Sau khi đăng nhập thành công, yêu cầu người dùng cho phép chạy nền và không tối ưu hóa pin
                    showBackgroundAndBatteryPrompt {
                        val role = viewModel.getStoredRole()
                        if (role == "admin") {
                            startActivity(Intent(this, AdminActivity::class.java))
                        } else {
                            startActivity(Intent(this, MainActivity::class.java))
                        }
                        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                        finish()
                    }
                }
                is LoginState.NeedRoomCode -> {
                    // User needs to provide a room_code before registration
                    loginBtn?.isEnabled = true
                    registerBtn?.isEnabled = true
                    loginBtn?.text = "Đăng nhập"
                    registerBtn?.text = "Tạo tài khoản mới"
                    progressLogin?.visibility = View.GONE
                    progressRegister?.visibility = View.GONE
                    showRoomCodeDialog(state.phone)
                }
                is LoginState.Loading -> {
                    loginBtn?.isEnabled = false
                    registerBtn?.isEnabled = false
                    
                    if (state.mode == LoginState.LoadingMode.LOGIN) {
                        loginBtn?.text = ""
                        progressLogin?.visibility = View.VISIBLE
                        // Đảm bảo nút kia không xoay
                        registerBtn?.text = "Tạo tài khoản mới"
                        progressRegister?.visibility = View.GONE
                    } else {
                        registerBtn?.text = ""
                        progressRegister?.visibility = View.VISIBLE
                        // Đảm bảo nút kia không xoay
                        loginBtn?.text = "Đăng nhập"
                        progressLogin?.visibility = View.GONE
                    }
                    Toast.makeText(this, "Đang xử lý...", Toast.LENGTH_SHORT).show()
                }
                is LoginState.Error -> {
                    loginBtn?.isEnabled = true
                    registerBtn?.isEnabled = true
                    loginBtn?.text = "Đăng nhập"
                    registerBtn?.text = "Tạo tài khoản mới"
                    progressLogin?.visibility = View.GONE
                    progressRegister?.visibility = View.GONE
                    Toast.makeText(this, state.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        viewModel.checkLoginStatus()

        val suggestionHeader = findViewById<TextView>(R.id.tv_suggestion_header)
        val suggestionLayout = findViewById<LinearLayout>(R.id.layout_suggestions)

        viewModel.phoneSuggestions.observe(this) { suggestions ->
            suggestionLayout.removeAllViews()
            if (suggestions.isNotEmpty()) {
                suggestionHeader.visibility = View.VISIBLE
                val detected = viewModel.detectedPhoneLive.value
                for (sug in suggestions) {
                    // Skip suggestion that would duplicate the detected quick-login button
                    if (!detected.isNullOrEmpty()) {
                        val detectedDigits = detected.replace(Regex("\\D"), "")
                        val sugDigits = sug.phone.replace(Regex("\\D"), "")
                        if (detectedDigits == sugDigits) continue
                    }
                    addSuggestionView(suggestionLayout, sug)
                }
            } else {
                suggestionHeader.visibility = View.GONE
            }

            // Nếu trước đó đã thêm nút lấy SĐT nhanh, đảm bảo nó vẫn tồn tại trong view
            legacyUssdBtn?.let { btn ->
                if (btn.parent == null) {
                    if (suggestionLayout.childCount > 0) suggestionLayout.addView(btn, 0) else suggestionLayout.addView(btn)
                }
            }
            // Nếu có nút Đăng nhập nhanh, đảm bảo nó cũng tồn tại
            quickLoginBtn?.let { btn ->
                if (btn.parent == null) {
                    if (suggestionLayout.childCount > 0) suggestionLayout.addView(btn, 0) else suggestionLayout.addView(btn)
                }
            }
        }

        viewModel.isLegacyUssdRequired.observe(this) { required ->
            // Không thêm nhiều lần
            if (required && legacyUssdBtn == null) {
                addLegacyUssdButton(suggestionLayout)
            }
        }

        // Khi service phát hiện số qua USSD, cập nhật UI: đổi text nút và đưa app lên foreground
        viewModel.detectedPhoneLive.observe(this) { phone ->
            if (!phone.isNullOrEmpty()) {
                // Ẩn nút lấy SĐT cũ
                legacyUssdBtn?.visibility = View.GONE

                // Hiển thị hoặc cập nhật nút Đăng nhập nhanh
                val quickText = "Đăng nhập nhanh với: $phone"
                if (quickLoginBtn == null) {
                    val btn = TextView(this)
                    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    params.setMargins(0, 0, 0, 8.dpToPx())
                    btn.layoutParams = params
                    btn.text = quickText
                    btn.setTextColor(Color.parseColor("#3B82F6"))
                    btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    btn.setPadding(16.dpToPx(), 12.dpToPx(), 16.dpToPx(), 12.dpToPx())
                    btn.setBackgroundResource(R.drawable.premium_input_bg)
                    btn.gravity = Gravity.CENTER_VERTICAL
                    btn.setTypeface(null, android.graphics.Typeface.BOLD)
                    btn.setOnClickListener {
                        val phoneEt = findViewById<EditText>(R.id.edit_phone)
                        phoneEt.setText(phone)
                        // Kiểm tra tồn tại rồi login/register tương ứng
                        val repo = AuthRepository.getInstance(this)
                        repo.checkUserExists(phone) { exists ->
                            runOnUiThread {
                                if (exists) {
                                    Toast.makeText(this, "Đang đăng nhập với: $phone", Toast.LENGTH_SHORT).show()
                                    viewModel.login(phone)
                                } else {
                                    // User registration requires room_code — show dialog
                                    Toast.makeText(this@LoginActivity, "Tài khoản chưa tồn tại. Vui lòng nhập mã phòng.", Toast.LENGTH_SHORT).show()
                                    showRoomCodeDialog(phone)
                                }
                            }
                        }
                    }

                    quickLoginBtn = btn
                    // Thêm lên layout gợi ý ở đầu
                    if (suggestionLayout.childCount > 0) suggestionLayout.addView(btn, 0) else suggestionLayout.addView(btn)
                } else {
                    quickLoginBtn?.text = quickText
                    quickLoginBtn?.visibility = View.VISIBLE
                    // Đảm bảo nút nằm trong layout nếu bị remove do refresh suggestions
                    if (quickLoginBtn?.parent == null) {
                        if (suggestionLayout.childCount > 0) suggestionLayout.addView(quickLoginBtn, 0) else suggestionLayout.addView(quickLoginBtn)
                    }
                }

                Toast.makeText(this, "Đã lấy được SĐT: $phone", Toast.LENGTH_SHORT).show()
                // Cố gắng đưa app về foreground
                val bring = Intent(this, LoginActivity::class.java)
                bring.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(bring)
            }
        }

        // Only offer device SIM detection when user is NOT logged in, but don't run it automatically.
        if (!repo.isLoggedIn) {
            if (checkPhonePermissions()) {
                // Don't auto-run detection to avoid intrusive checks on startup.
                Toast.makeText(this, "Nhấn 'Lấy SĐT nhanh' để kiểm tra SIM", Toast.LENGTH_SHORT).show()
                val suggestionLayout = findViewById<LinearLayout>(R.id.layout_suggestions)
                // Add the legacy USSD / detect button so the user can trigger detection explicitly
                if (legacyUssdBtn == null) addLegacyUssdButton(suggestionLayout)
            } else {
                requestPhonePermissions()
            }
        }

        // Add a smooth entry animation
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(800).setStartDelay(200).start()

        registerBtn.setOnClickListener {
            val phone = phoneEt.text.toString().trim()
            if (phone.isEmpty()) {
                Toast.makeText(this, "Vui lòng nhập ID", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // User registration requires entering room_code — show dialog
            showRoomCodeDialog(phone)
        }

        loginBtn.setOnClickListener {
            val phone = phoneEt.text.toString().trim()
            if (phone.isEmpty()) {
                Toast.makeText(this, "Vui lòng nhập ID", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (phone.equals("admin", ignoreCase = true)) {
                val roomCode = findViewById<EditText>(R.id.edit_room_code).text.toString().trim()
                if (roomCode.isEmpty()) {
                    Toast.makeText(this, "Vui lòng nhập mã phòng", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                viewModel.login(phone, roomCode)
            } else {
                viewModel.login(phone)
            }
        }
    }

    private fun checkPhonePermissions(): Boolean {
        // Cần cả 2 quyền để tăng tỉ lệ đọc được số trên Android đời mới
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
               ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED &&
               ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPhonePermissions() {
        ActivityCompat.requestPermissions(this,
            arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS, Manifest.permission.CALL_PHONE), REQ_PHONE_PERM)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PHONE_PERM && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            // Permissions granted — don't auto-run detection; prompt user to trigger it.
            val repo = AuthRepository.getInstance(this)
            if (!repo.isLoggedIn) {
                Toast.makeText(this, "Quyền đã cấp. Nhấn 'Lấy SĐT nhanh' để kiểm tra SIM", Toast.LENGTH_SHORT).show()
                val suggestionLayout = findViewById<LinearLayout>(R.id.layout_suggestions)
                if (legacyUssdBtn == null) addLegacyUssdButton(suggestionLayout)
            }
        }
    }

    private fun addLegacyUssdButton(container: LinearLayout) {
        val textView = TextView(this)
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.setMargins(0, 0, 0, 16.dpToPx())
        textView.layoutParams = params

        textView.text = "Lấy SĐT nhanh (*101#)"
        textView.setTextColor(Color.BLUE)
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        textView.setPadding(16.dpToPx(), 14.dpToPx(), 16.dpToPx(), 14.dpToPx())
        textView.setBackgroundResource(R.drawable.premium_input_bg) // Fallback nếu không có button bg
        textView.gravity = Gravity.CENTER
        textView.setTypeface(null, android.graphics.Typeface.BOLD)

        // Lưu tham chiếu để cập nhật sau này
        legacyUssdBtn = textView

        textView.setOnClickListener {
            val cur = textView.text.toString().trim()
            val digits = cur.replace(Regex("[^0-9]"), "")
            val phoneEt = findViewById<EditText>(R.id.edit_phone)
            if (digits.length >= 9) {
                // Nếu nút đang hiển thị 1 số, điền vào ô nhập
                phoneEt.setText(cur)
                Toast.makeText(this, "Đã điền số: $cur", Toast.LENGTH_SHORT).show()
            } else {
                // Trước khi gọi USSD, đảm bảo Accessibility Service đã được bật
                if (!isAccessibilityServiceEnabled(CallAutoAnswerService::class.java)) {
                    AlertDialog.Builder(this)
                        .setTitle("Yêu cầu quyền Trợ năng")
                        .setMessage("Để tự động đọc popup USSD và lấy SĐT, vui lòng bật quyền Trợ năng cho ứng dụng. Bạn sẽ được đưa tới Cài đặt Trợ năng.")
                        .setPositiveButton("Mở Cài đặt") { _, _ ->
                            try {
                                // Đánh dấu chờ và đăng ký observer để phát hiện khi người dùng bật Trợ năng
                                waitingForAccessibilityEnable = true
                                registerAccessibilityObserver()
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            } catch (e: Exception) {
                                waitingForAccessibilityEnable = false
                                unregisterAccessibilityObserver()
                                Toast.makeText(this, "Không thể mở Cài đặt Trợ năng", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Hủy", null)
                        .show()
                } else {
                    Toast.makeText(this, "Đang gọi *101#... Vui lòng đợi popup xuất hiện", Toast.LENGTH_LONG).show()
                    viewModel.detectViaUssdLegacy()
                }
            }
        }

        // Chèn vào đầu layout gợi ý
        if (container.childCount > 0) {
            container.addView(textView, 0)
        } else {
            container.addView(textView)
        }
    }

    private fun addSuggestionView(container: LinearLayout, suggestion: PhoneSuggestion) {
        val textView = TextView(this)
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.setMargins(0, 0, 0, 8.dpToPx())
        textView.layoutParams = params

        val action = if (suggestion.exists) "Đăng nhập" else "Đăng ký"
        textView.text = "$action nhanh với: ${suggestion.phone}"
        textView.setTextColor(Color.parseColor("#3B82F6")) // Màu xanh dương nổi bật
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        textView.setPadding(16.dpToPx(), 12.dpToPx(), 16.dpToPx(), 12.dpToPx())
        textView.setBackgroundResource(R.drawable.premium_input_bg)
        textView.gravity = Gravity.CENTER_VERTICAL
        textView.setTypeface(null, android.graphics.Typeface.BOLD)

        textView.setOnClickListener {
             Toast.makeText(this, "Đang lấy số điện thoại...", Toast.LENGTH_SHORT).show()
             findViewById<EditText>(R.id.edit_phone).setText(suggestion.phone)
              if (suggestion.exists) {
                  viewModel.login(suggestion.phone)
              } else {
                  // User registration requires room_code
                  showRoomCodeDialog(suggestion.phone)
              }
        }

        container.addView(textView)
    }

    private fun Int.dpToPx(): Int {
        return (this * resources.displayMetrics.density).toInt()
    }

    /**
     * Show a dialog asking the user to enter the 4-digit room_code assigned by their admin.
     * On confirm, proceed with registration using that code.
     */
    private fun showRoomCodeDialog(phone: String) {
        val editCode = android.widget.EditText(this).apply {
            hint = "Nhập mã phòng (4 chữ số)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            setPadding(32.dpToPx(), 16.dpToPx(), 32.dpToPx(), 16.dpToPx())
        }

        AlertDialog.Builder(this)
            .setTitle("Nhập mã phòng")
            .setMessage("Liên hệ với admin của bạn để lấy mã phòng 4 chữ số.")
            .setView(editCode)
            .setPositiveButton("Xác nhận") { _, _ ->
                val code = editCode.text.toString().trim()
                if (code.length != Constants.ROOM_CODE_LENGTH) {
                    Toast.makeText(this, "Mã phòng phải có đúng 4 chữ số", Toast.LENGTH_SHORT).show()
                } else {
                    viewModel.register(phone, false, code)
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun registerAccessibilityObserver() {
        if (accessibilityObserver != null) return
        accessibilityObserver = object : android.database.ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                try {
                    if (waitingForAccessibilityEnable && isAccessibilityServiceEnabled(CallAutoAnswerService::class.java)) {
                        waitingForAccessibilityEnable = false
                        unregisterAccessibilityObserver()
                        mainHandler.post {
                            Toast.makeText(this@LoginActivity, "Quyền Trợ năng đã bật. Tiếp tục lấy SĐT...", Toast.LENGTH_SHORT).show()
                            // Cố gắng đưa app về foreground
                            try {
                                val bring = Intent(this@LoginActivity, LoginActivity::class.java)
                                bring.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                                startActivity(bring)
                            } catch (_: Exception) { }
                            // Bắt đầu quá trình lấy số ngay lập tức
                            viewModel.detectViaUssdLegacy()
                        }
                    }
                } catch (_: Exception) {
                    // ignore
                }
            }
        }
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, accessibilityObserver!!)
    }

    private fun unregisterAccessibilityObserver() {
        accessibilityObserver?.let {
            contentResolver.unregisterContentObserver(it)
            accessibilityObserver = null
        }
    }

    override fun onDestroy() {
        unregisterAccessibilityObserver()
        super.onDestroy()
    }

    private fun isAccessibilityServiceEnabled(serviceClass: Class<*>): Boolean {
        try {
            val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
            val expected = packageName + "/" + serviceClass.name
            val enabledList = am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            for (svc in enabledList) {
                if (svc.id == expected) return true
            }
            val enabledServices = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabledServices?.contains(expected) == true
        } catch (e: Exception) {
            return false
        }
    }

    /**
     * Trả về true nếu hệ thống đã bỏ tối ưu hóa pin hoặc người dùng đã từng cho phép chạy nền (đã lưu pref)
     */
    private fun isBackgroundAllowed(): Boolean {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            val ignored = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pm.isIgnoringBatteryOptimizations(packageName) else true
            val pref = getSharedPreferences(Constants.PREFS_AUTH, Context.MODE_PRIVATE).getBoolean(Constants.KEY_BACKGROUND_ALLOWED, false)
            return ignored || pref
        } catch (e: Exception) {
            return false
        }
    }

    /**
     * Hiển thị dialog yêu cầu người dùng cho phép ứng dụng chạy trong nền và không bị tối ưu hóa pin.
     * Nếu người dùng đồng ý, mở trang cài đặt phù hợp để họ bật tùy chọn.
     */
    private fun showBackgroundAndBatteryPrompt(onComplete: () -> Unit) {
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val alreadyIgnored = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pm.isIgnoringBatteryOptimizations(packageName) else true

        // Nếu hệ thống đã cho phép hoặc ta đã lưu trạng thái cho phép trước đó, bỏ qua popup
        if (isBackgroundAllowed()) {
            Log.d("LoginActivity", "Background allowed - skipping prompt")
            onComplete()
            return
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.title_background_battery))
            .setMessage(getString(R.string.msg_background_battery))
            .setPositiveButton(getString(R.string.open_settings)) { _, _ ->
                // Đặt hành động post-settings trước, sau đó thử khởi chạy Settings theo thứ tự
                pendingPostSettingsAction = onComplete

                // Luôn ưu tiên mở trang chi tiết ứng dụng (độ tin cậy cao)
                try {
                    val aIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    Toast.makeText(this, "Mở Cài đặt ứng dụng...", Toast.LENGTH_SHORT).show()
                    settingsLauncher.launch(aIntent)
                    return@setPositiveButton
                } catch (e: Exception) {
                    // Nếu launcher hoặc Intent này thất bại, tiếp tục thử các lựa chọn khác
                }

                // Nếu cần, thử yêu cầu bỏ tối ưu pin
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !alreadyIgnored) {
                    try {
                        val uri = Uri.parse("package:$packageName")
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri)
                        Toast.makeText(this, "Mở bỏ tối ưu hóa pin...", Toast.LENGTH_SHORT).show()
                        settingsLauncher.launch(intent)
                        return@setPositiveButton
                    } catch (e: Exception) {
                        // ignore and fallback
                    }
                }

                // Thử mở phần cài đặt Background Data restrictions nếu có
                try {
                    val bintent = Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS)
                    bintent.data = Uri.parse("package:$packageName")
                    Toast.makeText(this, "Mở Cài đặt dữ liệu nền...", Toast.LENGTH_SHORT).show()
                    settingsLauncher.launch(bintent)
                    return@setPositiveButton
                } catch (e: Exception) {
                    // ignore
                }

                // Nếu không thể mở bất kỳ trang nào, báo lỗi và tiếp tục
                Toast.makeText(this, "Không thể mở Cài đặt trên thiết bị này", Toast.LENGTH_SHORT).show()
                pendingPostSettingsAction = null
                onComplete()
            }
            .setNegativeButton(getString(R.string.skip)) { _, _ ->
                pendingPostSettingsAction = null
                onComplete()
            }
        builder.setCancelable(false)
        builder.show()
    }

    private fun openAppSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            // Use launcher so we can detect when user returns
            pendingPostSettingsAction = pendingPostSettingsAction ?: null
            try {
                settingsLauncher.launch(intent)
                return
            } catch (e: Exception) {
                // fallback to startActivity
                startActivity(intent)
                return
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Không thể mở cài đặt ứng dụng", Toast.LENGTH_SHORT).show()
        }
    }
}

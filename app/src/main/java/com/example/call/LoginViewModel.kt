package com.example.call

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.util.Log
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.util.regex.Pattern
import android.content.Intent
import android.net.Uri

class LoginViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = AuthRepository.getInstance(application)

    private val _loginState = MutableLiveData<LoginState>()
    val loginState: LiveData<LoginState> = _loginState

    private val _phoneSuggestions = MutableLiveData<List<PhoneSuggestion>>()
    val phoneSuggestions: LiveData<List<PhoneSuggestion>> = _phoneSuggestions

    private val _isLegacyUssdRequired = MutableLiveData<Boolean>(false)
    val isLegacyUssdRequired: LiveData<Boolean> = _isLegacyUssdRequired

    // LiveData để thông báo khi một số điện thoại được phát hiện qua USSD
    private val _detectedPhoneLive = MutableLiveData<String?>()
    val detectedPhoneLive: LiveData<String?> = _detectedPhoneLive

    fun checkLoginStatus() {
        if (repository.isLoggedIn) {
            _loginState.value = LoginState.Success
        }
    }

    fun detectDevicePhoneNumbers() {
        val context = getApplication<Application>()
        val hasState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val hasNumbers = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED
        
        Log.d("LoginViewModel", "detectDevicePhoneNumbers: hasState=$hasState, hasNumbers=$hasNumbers")
        
        if (!hasState && !hasNumbers) {
            Log.w("LoginViewModel", "No permissions to read phone numbers")
            return
        }

        val phoneNumbers = mutableSetOf<String>()
        try {
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val line1Number = telephonyManager.line1Number
            Log.d("LoginViewModel", "TelephonyManager line1Number: $line1Number")
            if (!line1Number.isNullOrEmpty()) {
                phoneNumbers.add(line1Number)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                val subscriptionManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                val activeSubscriptionInfoList = subscriptionManager.activeSubscriptionInfoList
                Log.d("LoginViewModel", "SubscriptionManager count: ${activeSubscriptionInfoList?.size ?: 0}")
                if (activeSubscriptionInfoList != null) {
                    for (info in activeSubscriptionInfoList) {
                        val number = info.number
                        Log.d("LoginViewModel", "Subscription info number: $number")
                        if (!number.isNullOrEmpty()) {
                            phoneNumbers.add(number)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LoginViewModel", "Error detecting phone numbers", e)
        }

        val normalizedNumbers = phoneNumbers.map { normalizePhoneNumber(it) }.filter { it.isNotEmpty() }.distinct()
        Log.d("LoginViewModel", "Normalized numbers for check: $normalizedNumbers")
        
        if (normalizedNumbers.isEmpty()) {
            // Hiển thị nút lấy SĐT nhanh
            _isLegacyUssdRequired.postValue(true)
        } else {
            checkSuggestions(normalizedNumbers)
        }
    }

    fun detectViaUssdLegacy() {
        _isLegacyUssdRequired.value = false
        val context = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        
        try {
            Log.d("LoginViewModel", "Legacy USSD: Đang thực hiện cuộc gọi *101#")
            // Xóa số cũ nếu có
            repository.detectedPhone = null
            
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode("*101#")))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            
            // Bắt đầu theo dõi repository xem Accessibility có bắt được số không
            startWatchingDetectedPhone()
        } catch (e: Exception) {
            Log.e("LoginViewModel", "Error in legacy USSD detection", e)
        }
    }

    private fun startWatchingDetectedPhone() {
        val handler = Handler(Looper.getMainLooper())
        var attempts = 0
        val maxAttempts = 20 // Tăng lên 20s cho máy yếu
        
        handler.post(object : Runnable {
            override fun run() {
                val detected = repository.detectedPhone
                if (!detected.isNullOrEmpty()) {
                    val normalizedPhone = normalizePhoneNumber(detected)
                    // Thông báo cho UI biết ngay khi phát hiện
                    _detectedPhoneLive.postValue(normalizedPhone)
                    checkSuggestions(listOf(normalizedPhone))
                    repository.detectedPhone = null // Xong thì xóa
                } else if (attempts < maxAttempts) {
                    attempts++
                    handler.postDelayed(this, 1000)
                }
            }
        })
    }


    private fun normalizePhoneNumber(phone: String): String {
        var clean = phone.replace(Regex("[^0-9+]"), "")
        if (clean.startsWith("+84")) {
            clean = "0" + clean.substring(3)
        } else if (clean.startsWith("84") && clean.length > 10) {
            clean = "0" + clean.substring(2)
        }
        
        // Ensure it starts with 0 and has correct length for VN
        if (clean.startsWith("0") && clean.length >= 10) {
             return clean
        }
        return clean
    }

    private fun checkSuggestions(numbers: List<String>) {
        val suggestions = mutableListOf<PhoneSuggestion>()
        var count = 0
        if (numbers.isEmpty()) {
            _phoneSuggestions.postValue(emptyList())
            return
        }

        for (num in numbers) {
            repository.checkUserExists(num) { exists ->
                suggestions.add(PhoneSuggestion(num, exists))
                count++
                if (count == numbers.size) {
                    _phoneSuggestions.postValue(suggestions)
                }
            }
        }
    }

    fun login(phone: String, inputRoomCode: String? = null) {
        if (phone.isEmpty()) {
            _loginState.value = LoginState.Error("Vui lòng nhập ID hoặc Số điện thoại")
            return
        }

        _loginState.value = LoginState.Loading(LoginState.LoadingMode.LOGIN)
        
        // 1. Kiểm tra tài khoản có tồn tại hay không trước
        repository.loginUser(phone) { success, role, hDelay, rDelay, mDelay, mrDelay, error ->
            if (success && role != null) {
                // 2. Hoàn tất đăng nhập + lấy room_code từ DB
                repository.getUser(phone, true) { user ->
                    repository.phone = phone
                    repository.role = role
                    repository.hangupDelaySec = hDelay
                    repository.recallDelaySec = rDelay
                    repository.maxHangupDelaySec = mDelay
                    repository.maxRecallDelaySec = mrDelay
                    if (phone.equals("admin", ignoreCase = true) && !inputRoomCode.isNullOrEmpty()) {
                        repository.roomCode = inputRoomCode
                    } else {
                        repository.roomCode = user?.roomCode ?: ""
                    }
                    repository.syncRoomCodeToRepos()
                    repository.isLoggedIn = true
                    repository.startSession()
                    repository.cacheCurrentUserData()

                    // Mỗi lần đăng nhập tạo một session key mới (dùng cột ip trong DB).
                    repository.bindSessionKeyForCurrentUser { ok ->
                        if (ok) {
                            _loginState.value = LoginState.Success
                        } else {
                            repository.logout(clearRemoteSession = false)
                            _loginState.value = LoginState.Error("Không thể tạo phiên đăng nhập. Vui lòng thử lại")
                        }
                    }
                }
            } else {
                _loginState.value = LoginState.Error("Tài khoản không tồn tại")
            }
        }
    }

    fun register(phone: String, isAdmin: Boolean = false, roomCode: String = "") {
        if (phone.isEmpty()) {
            _loginState.value = LoginState.Error("Vui lòng nhập ID hoặc Số điện thoại")
            return
        }

        _loginState.value = LoginState.Loading(LoginState.LoadingMode.REGISTER)
        
        val role = if (isAdmin) "admin" else "user"

        if (role == "admin") {
            // Admin: generate a unique room_code then register
            repository.generateUniqueRoomCode { generatedCode ->
                repository.registerUser(phone, role, generatedCode) { success, error ->
                    if (success) {
                        repository.phone = phone
                        repository.role = role
                        repository.roomCode = generatedCode
                        repository.getDefaultSettings { hangup, recall, max, maxR ->
                            repository.hangupDelaySec = hangup
                            repository.recallDelaySec = recall
                            repository.maxHangupDelaySec = max
                            repository.maxRecallDelaySec = maxR
                            repository.syncRoomCodeToRepos()
                            repository.isLoggedIn = true
                            // Khởi tạo session khi register thành công
                            repository.startSession()
                            // Cache user data để sử dụng khi offline
                            repository.cacheCurrentUserData()
                            repository.bindSessionKeyForCurrentUser { ok ->
                                if (ok) {
                                    _loginState.value = LoginState.Success
                                } else {
                                    repository.logout(clearRemoteSession = false)
                                    _loginState.value = LoginState.Error("Không thể tạo phiên đăng nhập. Vui lòng thử lại")
                                }
                            }
                        }
                    } else {
                        _loginState.value = LoginState.Error(error ?: "Lỗi đăng ký admin")
                    }
                }
            }
        } else {
            // User: roomCode must be provided and valid
            if (roomCode.length != com.example.call.Constants.ROOM_CODE_LENGTH) {
                _loginState.value = LoginState.Error("Mã phòng không hợp lệ (cần 4 chữ số)")
                return
            }
            repository.validateRoomCode(roomCode) { valid ->
                if (!valid) {
                    _loginState.value = LoginState.Error("Mã phòng không tồn tại")
                } else {
                    repository.registerUser(phone, role, roomCode) { success, error ->
                        if (success) {
                            repository.phone = phone
                            repository.role = role
                            repository.roomCode = roomCode
                            repository.getDefaultSettings { hangup, recall, max, maxR ->
                                repository.hangupDelaySec = hangup
                                repository.recallDelaySec = recall
                                repository.maxHangupDelaySec = max
                                repository.maxRecallDelaySec = maxR
                                repository.syncRoomCodeToRepos()
                                repository.isLoggedIn = true
                                // Khởi tạo session khi register thành công
                                repository.startSession()
                                // Cache user data để sử dụng khi offline
                                repository.cacheCurrentUserData()
                                repository.bindSessionKeyForCurrentUser { ok ->
                                    if (ok) {
                                        _loginState.value = LoginState.Success
                                    } else {
                                        repository.logout(clearRemoteSession = false)
                                        _loginState.value = LoginState.Error("Không thể tạo phiên đăng nhập. Vui lòng thử lại")
                                    }
                                }
                            }
                        } else {
                            _loginState.value = LoginState.Error(error ?: "Lỗi đăng ký")
                        }
                    }
                }
            }
        }
    }

    fun getStoredPhone(): String? {
        return repository.phone
    }

    fun getStoredRole(): String? {
        return repository.role
    }
}

sealed class LoginState {
    enum class LoadingMode { LOGIN, REGISTER }
    object Success : LoginState()
    data class Loading(val mode: LoadingMode) : LoginState()
    data class Error(val message: String) : LoginState()
    /** Emitted when a new user needs to enter a room_code before registration completes. */
    data class NeedRoomCode(val phone: String) : LoginState()
}

data class PhoneSuggestion(
    val phone: String,
    val exists: Boolean
)

package com.example.call

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import android.util.Log
import com.example.call.models.User
import com.example.call.repository.DataListenerRegistration

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val authRepository = AuthRepository.getInstance(application)

    private val _discoveredPeers = MutableLiveData<List<User>>(emptyList())
    val discoveredPeers: LiveData<List<User>> = _discoveredPeers

    private val _status = MutableLiveData<String>()
    val status: LiveData<String> = _status

    private val _incomingCallEvent = MutableLiveData<Pair<String, String>?>()
    val incomingCallEvent: LiveData<Pair<String, String>?> = _incomingCallEvent

    private val _autoCallCommand = MutableLiveData<String?>()
    val autoCallCommand: LiveData<String?> = _autoCallCommand

    private val _autoHangupCommand = MutableLiveData<Boolean>()
    val autoHangupCommand: LiveData<Boolean> = _autoHangupCommand

    private var usersListener: DataListenerRegistration? = null

    fun startListeningForUsers() {
        _status.value = "Đang kết nối danh sách..."
        usersListener?.remove()
        usersListener = authRepository.listenAllUsers { users ->
            val myPhone = authRepository.phone
            val me = users.find { it.phone == myPhone }
            val myGroupId = me?.groupId ?: ""
            
            var others = if (myGroupId.isNotEmpty()) {
                users.filter { it.phone != myPhone && it.groupId == myGroupId }
            } else {
                users.filter { it.phone != myPhone }
            }
            
            // Nếu người hiện tại không phải admin thì ẩn các tài khoản admin khỏi danh sách
            if (me?.role != "admin") {
                others = others.filter { it.role != "admin" }
            }
            
            _discoveredPeers.postValue(others)
            _status.postValue(if (myGroupId.isNotEmpty()) "Nhóm: ${others.size} thành viên" else "Toàn hệ thống: ${others.size} người")
        }
    }

    init {
        startListeningForUsers()
        fetchConfig()
    }

    // Removed: Signal listening now handled exclusively by CallAutoAnswerService to avoid conflicts.
    // fun startListeningForSignals() { ... }

    fun clearIncomingCallEvent() {
        _incomingCallEvent.value = null
    }

    fun clearAutoCallCommand() {
        _autoCallCommand.value = null
    }

    fun clearAutoHangupCommand() {
        _autoHangupCommand.value = false
    }

    fun updateMyIp(ip: String) {
        authRepository.updateStatus(ip)
    }

    fun initiateCall(toPhone: String, myIp: String) {
        val myPhone = authRepository.phone ?: return
        authRepository.sendCallSignal(toPhone, myPhone, myIp)
        prepareOutgoingCall()
    }

    private val _selectedPeer = MutableLiveData<Pair<String,String>?>()
    val selectedPeer: LiveData<Pair<String,String>?> = _selectedPeer

    fun selectPeer(phone: String, ip: String) {
        _selectedPeer.value = Pair(phone, ip)
        _status.value = "Đã chọn: $phone"
    }

    fun fetchConfig() {
        authRepository.fetchMySettings { hDelay, rDelay, mDelay, mrDelay, mode ->
             Log.d("MainViewModel", "Settings: hangup=$hDelay s, recall=$rDelay s, maxH=$mDelay, maxR=$mrDelay, mode=$mode")
        }
    }
    
    fun logout() {
        authRepository.logout()
    }

    fun prepareOutgoingCall() {
        authRepository.isOutgoingCall = true
        // Cập nhật trạng thái cho user đang thực hiện cuộc gọi (thể hiện bằng "calling")
        authRepository.phone?.let { authRepository.updateUserStatus(it, "calling") }
        authRepository.clearAutoHangupTs()
        authRepository.clearPendingCall()
    }

    override fun onCleared() {
        super.onCleared()
        // Removed: authRepository.stopListeningForSignals()
        usersListener?.remove()
    }
}

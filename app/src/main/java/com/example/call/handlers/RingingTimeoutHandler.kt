package com.example.call.handlers

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.example.call.AudioStreamService
import com.example.call.AuthRepository
import com.example.call.Constants

class RingingTimeoutHandler(
    private val context: Context,
    private val repository: AuthRepository
) {
    private val TAG = "RingingTimeoutHandler"
    private val handler = Handler(Looper.getMainLooper())
    private var checkRunnable: Runnable? = null
    
    // Providers set by Service
    var outgoingCallStartTimeProvider: () -> Long = { 0L }
    var isOutgoingCallConnectedProvider: () -> Boolean = { false }
    var currentActiveCallPhoneProvider: () -> String? = { null }
    var rootNodeProvider: () -> AccessibilityNodeInfo? = { null }
    
    // Callbacks to Service
    var onConnectedDetected: () -> Unit = {}
    var onTimeoutAction: () -> Unit = {} // Service should perform hangup and notification

    fun start() {
        if (checkRunnable != null) return // Already running
        
        checkRunnable = object : Runnable {
            override fun run() {
                val startTime = outgoingCallStartTimeProvider()
                val isConnected = isOutgoingCallConnectedProvider()
                val activePhone = currentActiveCallPhoneProvider()
                
                if (repository.isOutgoingCall && startTime > 0L && !isConnected && activePhone != null) {
                    val elapsedSec = (System.currentTimeMillis() - startTime) / 1000
                    
                    if (elapsedSec % 5 == 0L) {
                         Log.v(TAG, "Ringing check: elapsed=${elapsedSec}s, target=$activePhone, connected=$isConnected")
                    }
                    
                    val root = rootNodeProvider()
                    if (root != null) {
                         if (AccessibilityScanner.detectActiveCallTimer(root)) {
                             Log.i(TAG, "Cuộc gọi đi đã được kết nối (phát hiện timer)")
                             onConnectedDetected()
                         }
                    }
                    
                    if (elapsedSec >= Constants.RINGING_TIMEOUT_SEC) {
                        Log.w(TAG, "=== RINGING TIMEOUT ===")
                        onTimeoutAction()
                        // Don't stop loop here, service logic will reset state which stops condition
                    }
                }
                
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(checkRunnable!!)
    }

    fun stop() {
        checkRunnable?.let { handler.removeCallbacks(it) }
        checkRunnable = null
    }
    
    // Helper to finalize timeout logic (Called by Service)
    fun finalizeRingingTimeout(targetPhone: String?) {
        Log.i(TAG, "=== KẾT THÚC QUY TRÌNH DO TIMEOUT ===")
        
        repository.updateUserStatus(repository.phone ?: "", "idle")
        
        repository.updateUserPair(repository.phone ?: "", "", "")
        if (targetPhone != null) {
             repository.updateUserPair(targetPhone, "", "")
        }
        
        repository.isOutgoingCall = false
        repository.clearAutoHangupTs()
        repository.clearPendingCall()
        
        try {
            context.stopService(Intent(context, AudioStreamService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khi dừng AudioStreamService", e)
        }
    }
}

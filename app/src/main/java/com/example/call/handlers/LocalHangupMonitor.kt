package com.example.call.handlers

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.call.AuthRepository

/**
 * LocalHangupMonitor: Giám sát cuộc gọi local và phát hiện khi cuộc gọi kéo dài quá thời gian quy định.
 * 
 * Logic:
 * - Kiểm tra mỗi 5 giây xem cuộc gọi có đang diễn ra không
 * - Nếu cuộc gọi kéo dài quá (hangupDelay + 15s) hoặc (maxHangupDelay + 15s nếu có random)
 * - Sau 3 lần kiểm tra liên tiếp mà vẫn không thấy gác máy
 * - Kích hoạt "Emergency Hangup Mode": Tìm nút gác máy trong vòng 1 phút cho đến khi thành công
 */
class LocalHangupMonitor(
    private val context: Context,
    private val repo: AuthRepository,
    private val autoHangupHandler: AutoHangupHandler
) {
    private val TAG = "LocalHangupMonitor"
    private val handler = Handler(Looper.getMainLooper())
    
    // Tracking state
    private var callStartTime: Long = 0L
    private var expectedHangupTime: Long = 0L
    private var maxHangupTime: Long = 0L
    private var missedHangupCount: Int = 0
    private var isEmergencyMode: Boolean = false
    private var emergencyStartTime: Long = 0L
    private var currentCallPhone: String? = null
    
    // Check interval
    private val CHECK_INTERVAL_MS = 5000L // 5 seconds
    private val GRACE_PERIOD_MS = 15000L // 15 seconds grace period
    private val EMERGENCY_DURATION_MS = 60000L // 1 minute emergency mode
    private val EMERGENCY_RETRY_INTERVAL_MS = 2000L // Retry every 2 seconds in emergency
    
    private var monitorRunnable: Runnable? = null
    private var emergencyRunnable: Runnable? = null
    
    /**
     * Bắt đầu theo dõi cuộc gọi mới
     */
    fun startMonitoring(callPhone: String, hangupDelaySec: Int, maxHangupDelaySec: Int) {
        stopMonitoring() // Stop any existing monitoring
        
        val now = System.currentTimeMillis()
        callStartTime = now
        currentCallPhone = callPhone
        
        // Calculate expected hangup times
        val baseHangupMs = hangupDelaySec * 1000L
        expectedHangupTime = now + baseHangupMs
        
        // If random is enabled, use max hangup delay
        maxHangupTime = if (maxHangupDelaySec > 0) {
            now + (maxHangupDelaySec * 1000L)
        } else {
            expectedHangupTime
        }
        
        missedHangupCount = 0
        isEmergencyMode = false
        
        Log.i(TAG, "Bắt đầu giám sát cuộc gọi: phone=$callPhone, hangup=${hangupDelaySec}s, max=${maxHangupDelaySec}s")
        Log.i(TAG, "Expected hangup: ${expectedHangupTime - now}ms, Max: ${maxHangupTime - now}ms")
        
        scheduleNextCheck()
    }
    
    /**
     * Dừng theo dõi (khi cuộc gọi kết thúc bình thường)
     */
    fun stopMonitoring() {
        handler.removeCallbacksAndMessages(null)
        monitorRunnable?.let { handler.removeCallbacks(it) }
        emergencyRunnable?.let { handler.removeCallbacks(it) }
        
        if (isEmergencyMode) {
            Log.i(TAG, "Dừng Emergency Mode")
        }
        
        callStartTime = 0L
        expectedHangupTime = 0L
        maxHangupTime = 0L
        missedHangupCount = 0
        isEmergencyMode = false
        emergencyStartTime = 0L
        currentCallPhone = null
        monitorRunnable = null
        emergencyRunnable = null
    }
    
    /**
     * Lên lịch kiểm tra tiếp theo
     */
    private fun scheduleNextCheck() {
        monitorRunnable = Runnable {
            performCheck()
        }
        handler.postDelayed(monitorRunnable!!, CHECK_INTERVAL_MS)
    }
    
    /**
     * Thực hiện kiểm tra cuộc gọi
     */
    private fun performCheck() {
        if (callStartTime == 0L) {
            Log.d(TAG, "Không có cuộc gọi đang được giám sát")
            return
        }
        
        val now = System.currentTimeMillis()
        val callDuration = now - callStartTime
        val thresholdTime = maxHangupTime + GRACE_PERIOD_MS
        
        Log.d(TAG, "Kiểm tra cuộc gọi: duration=${callDuration}ms, threshold=${thresholdTime - callStartTime}ms")
        
        // Check if call is still active
        if (!isCallActive()) {
            Log.i(TAG, "Cuộc gọi đã kết thúc bình thường")
            stopMonitoring()
            return
        }
        
        // Check if call exceeded threshold
        if (now > thresholdTime) {
            missedHangupCount++
            Log.w(TAG, "Cuộc gọi vượt quá thời gian cho phép! Lần thứ $missedHangupCount/3")
            
            if (missedHangupCount >= 3) {
                Log.e(TAG, "!!! KÍCH HOẠT EMERGENCY HANGUP MODE !!!")
                enterEmergencyMode()
                return
            }
        }
        
        // Continue monitoring
        scheduleNextCheck()
    }
    
    /**
     * Kiểm tra xem cuộc gọi có đang active không
     */
    private fun isCallActive(): Boolean {
        // Check if we still have an active call timestamp
        val hangupTs = context.getSharedPreferences(com.example.call.Constants.PREFS_AUTH, Context.MODE_PRIVATE)
            .getLong(com.example.call.Constants.KEY_AUTO_HANGUP_TS, 0L)
        
        // If hangup timestamp is cleared, call likely ended
        if (hangupTs == 0L && callStartTime > 0L) {
            val timeSinceStart = System.currentTimeMillis() - callStartTime
            // If more than 5 seconds passed and no hangup timestamp, call probably ended
            if (timeSinceStart > 5000L) {
                return false
            }
        }
        
        return true
    }
    
    /**
     * Vào chế độ Emergency: Tìm và nhấn nút gác máy liên tục trong 1 phút
     */
    private fun enterEmergencyMode() {
        isEmergencyMode = true
        emergencyStartTime = System.currentTimeMillis()
        
        Log.e(TAG, "=== EMERGENCY MODE ACTIVATED ===")
        Log.e(TAG, "Sẽ tìm và nhấn nút gác máy mỗi ${EMERGENCY_RETRY_INTERVAL_MS}ms trong ${EMERGENCY_DURATION_MS}ms")
        
        scheduleEmergencyHangup()
    }
    
    /**
     * Lên lịch thử gác máy trong emergency mode
     */
    private fun scheduleEmergencyHangup() {
        emergencyRunnable = Runnable {
            performEmergencyHangup()
        }
        handler.postDelayed(emergencyRunnable!!, EMERGENCY_RETRY_INTERVAL_MS)
    }
    
    /**
     * Thực hiện gác máy khẩn cấp
     */
    private fun performEmergencyHangup() {
        if (!isEmergencyMode) return
        
        val now = System.currentTimeMillis()
        val emergencyDuration = now - emergencyStartTime
        
        if (emergencyDuration > EMERGENCY_DURATION_MS) {
            Log.e(TAG, "Emergency mode timeout sau ${emergencyDuration}ms. Dừng giám sát.")
            stopMonitoring()
            return
        }
        
        Log.w(TAG, "Emergency hangup attempt (${emergencyDuration}ms/${EMERGENCY_DURATION_MS}ms)")
        
        // Try to get accessibility windows and perform hangup
        // Note: This requires the Service to provide windows/root
        // For now, we'll use a callback approach
        onEmergencyHangupRequest?.invoke()
        
        // Check if call ended
        if (!isCallActive()) {
            Log.i(TAG, "Emergency hangup thành công!")
            stopMonitoring()
            return
        }
        
        // Schedule next attempt
        scheduleEmergencyHangup()
    }
    
    /**
     * Callback để Service thực hiện emergency hangup
     */
    var onEmergencyHangupRequest: (() -> Unit)? = null
    
    /**
     * Thông báo rằng cuộc gọi đã kết thúc (được gọi từ Service)
     */
    fun notifyCallEnded() {
        if (isEmergencyMode) {
            Log.i(TAG, "Emergency mode: Cuộc gọi đã kết thúc")
        }
        stopMonitoring()
    }
}

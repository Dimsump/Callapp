package com.example.call.utils

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.call.Constants

/**
 * SessionManager - Quản lý vòng đời session, offline mode, và session timeout.
 * Cho phép ứng dụng vẫn hoạt động khi mất mạng trong khoảng thời gian nhất định.
 */
class SessionManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_SESSION, Context.MODE_PRIVATE)
    private val TAG = "SessionManager"

    companion object {
        private const val PREFS_SESSION = "session"
        private const val KEY_SESSION_START_TS = "session_start_ts"
        private const val KEY_SESSION_EXPIRES_AT = "session_expires_at"
        private const val KEY_LAST_NETWORK_CHECK = "last_network_check"
        private const val KEY_IS_OFFLINE_MODE = "is_offline_mode"
        private const val KEY_OFFLINE_GRACE_START = "offline_grace_start"
        
        // Session có hiệu lực trong 24 giờ
        const val SESSION_VALIDITY_MS = 24 * 60 * 60 * 1000L
        
        // Cho phép hoạt động offline trong 30 giây trước khi buộc đăng nhập lại
        const val OFFLINE_GRACE_PERIOD_MS = 30 * 1000L
    }

    /**
     * Khởi tạo session mới khi user đăng nhập
     */
    fun initializeSession() {
        val now = System.currentTimeMillis()
        val expiresAt = now + SESSION_VALIDITY_MS
        
        prefs.edit().apply {
            putLong(KEY_SESSION_START_TS, now)
            putLong(KEY_SESSION_EXPIRES_AT, expiresAt)
            putBoolean(KEY_IS_OFFLINE_MODE, false)
            apply()
        }
        
        Log.d(TAG, "Session initialized. Expires at: $expiresAt (${SESSION_VALIDITY_MS / 1000 / 60} minutes)")
    }

    /**
     * Kiểm tra session còn hợp lệ hay không
     */
    fun isSessionValid(): Boolean {
        val expiresAt = prefs.getLong(KEY_SESSION_EXPIRES_AT, 0L)
        if (expiresAt == 0L) return false
        
        val isValid = System.currentTimeMillis() < expiresAt
        Log.d(TAG, "Session valid check: $isValid (expires at $expiresAt, now ${System.currentTimeMillis()})")
        return isValid
    }

    /**
     * Gia hạn session (gọi khi user active hoặc thực hiện hành động)
     */
    fun extendSession() {
        val now = System.currentTimeMillis()
        val expiresAt = now + SESSION_VALIDITY_MS
        
        prefs.edit().putLong(KEY_SESSION_EXPIRES_AT, expiresAt).apply()
        Log.d(TAG, "Session extended. New expiry: $expiresAt")
    }

    /**
     * Đặt chế độ offline khi mất mạng
     */
    fun enterOfflineMode() {
        if (!isInOfflineMode()) {
            prefs.edit().apply {
                putBoolean(KEY_IS_OFFLINE_MODE, true)
                putLong(KEY_OFFLINE_GRACE_START, System.currentTimeMillis())
                apply()
            }
            Log.d(TAG, "Entered offline mode")
        }
    }

    /**
     * Thoát chế độ offline khi mạng khôi phục
     */
    fun exitOfflineMode() {
        prefs.edit().apply {
            putBoolean(KEY_IS_OFFLINE_MODE, false)
            remove(KEY_OFFLINE_GRACE_START)
            apply()
        }
        Log.d(TAG, "Exited offline mode")
    }

    /**
     * Kiểm tra có đang ở chế độ offline không
     */
    fun isInOfflineMode(): Boolean = prefs.getBoolean(KEY_IS_OFFLINE_MODE, false)

    /**
     * Kiểm tra grace period cho phép hoạt động offline còn không
     * True = Vẫn trong grace period, cho phép hoạt động
     * False = Hết grace period, buộc đăng nhập lại
     */
    fun isOfflineGracePeriodValid(): Boolean {
        if (!isInOfflineMode()) return false
        
        val graceStart = prefs.getLong(KEY_OFFLINE_GRACE_START, 0L)
        if (graceStart == 0L) return false
        
        val elapsed = System.currentTimeMillis() - graceStart
        val isValid = elapsed < OFFLINE_GRACE_PERIOD_MS
        
        Log.d(TAG, "Offline grace period check: $isValid (elapsed: ${elapsed}ms, grace period: ${OFFLINE_GRACE_PERIOD_MS}ms)")
        return isValid
    }

    /**
     * Xóa session (khi logout hoặc session hết hạn)
     */
    fun clearSession() {
        prefs.edit().apply {
            remove(KEY_SESSION_START_TS)
            remove(KEY_SESSION_EXPIRES_AT)
            remove(KEY_IS_OFFLINE_MODE)
            remove(KEY_OFFLINE_GRACE_START)
            apply()
        }
        Log.d(TAG, "Session cleared")
    }

    /**
     * Kiểm tra session - cho phép hoạt động trong 2 trường hợp:
     * 1. Session còn hợp lệ
     * 2. Offline mode + grace period còn hiệu lực
     */
    fun canOperateWithSession(): Boolean {
        // Nếu session còn hợp lệ
        if (isSessionValid()) {
            return true
        }
        
        // Nếu đang offline và grace period chưa hết
        if (isInOfflineMode() && isOfflineGracePeriodValid()) {
            Log.d(TAG, "Operating in offline grace period")
            return true
        }
        
        Log.d(TAG, "Cannot operate - session expired and offline period exceeded")
        return false
    }

    /**
     * Lấy thông tin debug về session
     */
    fun getSessionDebugInfo(): String {
        return buildString {
            appendLine("=== Session Debug Info ===")
            appendLine("Valid: ${isSessionValid()}")
            appendLine("Offline Mode: ${isInOfflineMode()}")
            appendLine("Offline Grace Valid: ${isOfflineGracePeriodValid()}")
            appendLine("Can Operate: ${canOperateWithSession()}")
            appendLine("Expiry: ${prefs.getLong(KEY_SESSION_EXPIRES_AT, 0L)}")
            appendLine("Now: ${System.currentTimeMillis()}")
        }
    }
}

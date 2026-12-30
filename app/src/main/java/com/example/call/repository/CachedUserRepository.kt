package com.example.call.repository

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.call.models.User
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

/**
 * CachedUserRepository - Cache user data để dùng khi offline.
 * Lưu dữ liệu user, group, settings vào SharedPreferences khi online.
 */
class CachedUserRepository(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val TAG = "CachedUserRepo"

    companion object {
        private const val PREFS_CACHE = "user_cache"
        private const val KEY_CACHED_USER_PREFIX = "cached_user_"
        private const val KEY_CACHED_SETTINGS_PREFIX = "cached_settings_"
        private const val KEY_CACHE_TIMESTAMP = "cache_timestamp"
        
        // Cache có hiệu lực trong 6 giờ
        const val CACHE_VALIDITY_MS = 6 * 60 * 60 * 1000L
    }

    /**
     * Cache dữ liệu user khi online
     */
    fun cacheUser(user: User) {
        try {
            val json = Json.encodeToString(user)
            prefs.edit().apply {
                putString(KEY_CACHED_USER_PREFIX + user.phone, json)
                putLong(KEY_CACHE_TIMESTAMP + user.phone, System.currentTimeMillis())
                apply()
            }
            Log.d(TAG, "Cached user: ${user.phone}")
        } catch (e: Exception) {
            Log.e(TAG, "Error caching user", e)
        }
    }

    /**
     * Lấy user từ cache
     */
    fun getCachedUser(phone: String): User? {
        return try {
            val json = prefs.getString(KEY_CACHED_USER_PREFIX + phone, null) ?: return null
            val timestamp = prefs.getLong(KEY_CACHE_TIMESTAMP + phone, 0L)
            
            // Kiểm tra cache còn hợp lệ không
            val age = System.currentTimeMillis() - timestamp
            if (age > CACHE_VALIDITY_MS) {
                Log.d(TAG, "Cache expired for user: $phone (age: ${age/1000}s)")
                clearCachedUser(phone)
                return null
            }
            
            Json.decodeFromString<User>(json).also {
                Log.d(TAG, "Retrieved cached user: $phone")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error retrieving cached user", e)
            null
        }
    }

    /**
     * Xóa cache user
     */
    fun clearCachedUser(phone: String) {
        prefs.edit().apply {
            remove(KEY_CACHED_USER_PREFIX + phone)
            remove(KEY_CACHE_TIMESTAMP + phone)
            apply()
        }
    }

    /**
     * Xóa toàn bộ cache
     */
    fun clearAllCache() {
        val keys = prefs.all.keys.filter { 
            it.startsWith(KEY_CACHED_USER_PREFIX) || it.startsWith(KEY_CACHED_SETTINGS_PREFIX)
        }
        prefs.edit().apply {
            keys.forEach { remove(it) }
            apply()
        }
        Log.d(TAG, "Cleared all cache")
    }

    /**
     * Cache user settings (delays, mode, etc)
     */
    fun cacheUserSettings(phone: String, hangupDelay: Int, recallDelay: Int, maxHangup: Int, maxRecall: Int, callMode: String) {
        try {
            val settingsJson = buildString {
                append("""{"phone":"$phone","hangupDelay":$hangupDelay,"recallDelay":$recallDelay,""")
                append(""""maxHangup":$maxHangup,"maxRecall":$maxRecall,"callMode":"$callMode"}""")
            }
            prefs.edit().apply {
                putString(KEY_CACHED_SETTINGS_PREFIX + phone, settingsJson)
                apply()
            }
            Log.d(TAG, "Cached settings for: $phone")
        } catch (e: Exception) {
            Log.e(TAG, "Error caching settings", e)
        }
    }

    /**
     * Lấy cached settings
     */
    fun getCachedSettings(phone: String): Map<String, Any?>? {
        return try {
            val json = prefs.getString(KEY_CACHED_SETTINGS_PREFIX + phone, null) ?: return null
            // Parse JSON string to map
            Json.decodeFromString<Map<String, Any?>>(json).also {
                Log.d(TAG, "Retrieved cached settings for: $phone")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error retrieving cached settings", e)
            null
        }
    }

    /**
     * Kiểm tra cache còn hợp lệ không
     */
    fun isCacheValid(phone: String): Boolean {
        val timestamp = prefs.getLong(KEY_CACHE_TIMESTAMP + phone, 0L)
        if (timestamp == 0L) return false
        
        val age = System.currentTimeMillis() - timestamp
        return age < CACHE_VALIDITY_MS
    }
}

package com.example.call.utils

import android.content.Context
import android.util.Log
import com.example.call.repository.TursoRandomPoolRepository

object RandomPoolUtil {
    private const val TAG = "RandomPoolUtil"

    // Singleton repository - khởi tạo lazy
    @Volatile
    private var _dbRepo: TursoRandomPoolRepository? = null
    private val dbRepo: TursoRandomPoolRepository
        get() = _dbRepo ?: TursoRandomPoolRepository().also { _dbRepo = it }

    // ─────────────────────────────────────────────────────────────────────────
    // DB-backed shared pool (dùng chung giữa các thiết bị cùng room_code + range)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Lấy giá trị random hangup delay chung từ DB.
     * Callback-based, gọi từ UI/non-suspend context.
     */
    fun getSharedHangupDelay(roomCode: String, base: Int, max: Int, callback: (Int) -> Unit) {
        if (max <= base) { callback(base); return }
        dbRepo.getSharedHangupDelay(roomCode, base, max, callback)
    }

    /**
     * Lấy giá trị random recall delay chung từ DB.
     * Callback-based, gọi từ UI/non-suspend context.
     */
    fun getSharedRecallDelay(roomCode: String, base: Int, max: Int, callback: (Int) -> Unit) {
        if (max <= base) { callback(base); return }
        dbRepo.getSharedRecallDelay(roomCode, base, max, callback)
    }

    /**
     * Suspend version dùng trong coroutines (PairingExecutor, RecallHandler, etc.)
     */
    suspend fun getSharedHangupDelaySuspend(roomCode: String, base: Int, max: Int): Int {
        if (max <= base) return base
        return dbRepo.getSharedHangupDelaySuspend(roomCode, base, max)
    }

    suspend fun getSharedRecallDelaySuspend(roomCode: String, base: Int, max: Int): Int {
        if (max <= base) return base
        return dbRepo.getSharedRecallDelaySuspend(roomCode, base, max)
    }

    /**
     * Reset toàn bộ shared pool của room_code trên DB.
     * Gọi khi Admin reset cấu hình hoặc bắt đầu chu kỳ mới.
     */
    fun clearSharedPool(roomCode: String) {
        if (roomCode.isBlank()) return
        dbRepo.clearRoomPool(roomCode)
        Log.i(TAG, "Cleared shared random pool for room=$roomCode")
    }

    /**
     * Đánh dấu giá trị hangup hiện tại là đã dùng, xóa để chu kỳ sau chọn mới.
     * Gọi SAU KHI cuộc gọi/chu kỳ kết thúc.
     */
    suspend fun forceNewDelaysSuspend(roomCode: String, baseH: Int, maxH: Int, baseR: Int, maxR: Int) {
        if (roomCode.isBlank()) return
        dbRepo.forceNewDelaysSuspend(roomCode, baseH, maxH, baseR, maxR)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Local SharedPreferences pool (legacy / fallback khi không có roomCode)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Chọn giá trị ngẫu nhiên trong khoảng [baseDelay, maxDelay] từ local pool.
     * Dùng khi không có room_code hoặc không bật tính năng shared_random.
     */
    fun getNextDelay(context: Context, poolName: String, baseDelay: Int, maxDelay: Int): Int {
        if (maxDelay <= baseDelay) return baseDelay

        val prefs = context.getSharedPreferences("${poolName}_pool", Context.MODE_PRIVATE)
        val configKey = "${baseDelay}_${maxDelay}"
        val usedValuesKey = "used_values_$configKey"
        val currentValueKey = "current_value_$configKey"

        prefs.getInt(currentValueKey, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }?.let { cached ->
            Log.d(TAG, "Pool Random [$poolName]: range [$baseDelay, $maxDelay], shared cached value: $cached")
            return cached
        }

        val usedValuesString = prefs.getString(usedValuesKey, "") ?: ""
        val usedValues = if (usedValuesString.isEmpty()) {
            mutableSetOf<Int>()
        } else {
            usedValuesString.split(",").mapNotNull { it.toIntOrNull() }.toMutableSet()
        }

        val allValues = (baseDelay..maxDelay).toList()
        val availableValues = allValues.filterNot { usedValues.contains(it) }

        val chosen = if (availableValues.isEmpty()) {
            val pick = allValues.random()
            usedValues.clear()
            usedValues.add(pick)
            pick
        } else {
            val pick = availableValues.random()
            usedValues.add(pick)
            pick
        }

        prefs.edit()
            .putString(usedValuesKey, usedValues.joinToString(","))
            .putInt(currentValueKey, chosen)
            .apply()

        Log.d(
            TAG,
            "Pool Random [$poolName]: range [$baseDelay, $maxDelay], chosen shared value: $chosen, used: ${usedValues.size}/${allValues.size}."
        )
        return chosen
    }

    /**
     * Xóa toàn bộ local SharedPreferences pools.
     */
    fun clearAllPools(context: Context) {
        val pools = listOf("hangup_pool", "recall_pool", "hangup_sim_pool", "recall_sim_pool")
        pools.forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().apply()
        }
        Log.i(TAG, "Da xoa sach toan bo local pool ngau nhien.")
    }

    /**
     * Xóa cached current_value của một pool để buộc chọn lại lần sau.
     * Gọi sau mỗi lần ghép cặp xong một chu kỳ.
     */
    fun clearCurrentValue(context: Context, poolName: String, baseDelay: Int, maxDelay: Int) {
        val prefs = context.getSharedPreferences("${poolName}_pool", Context.MODE_PRIVATE)
        val configKey = "${baseDelay}_${maxDelay}"
        prefs.edit().remove("current_value_$configKey").apply()
    }
}

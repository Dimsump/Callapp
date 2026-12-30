package com.example.call.repository

import android.util.Log
import com.example.call.TursoClient
import com.example.call.TursoClient.textArg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Repository quản lý bảng shared_random_pool.
 *
 * Cấu trúc 1 row/room_code:
 *   room_code                → PK, định danh phòng
 *   random_hangup_delay_sec  → giá trị hangup random ĐANG DÙNG cho chu kỳ hiện tại (ví dụ "13")
 *   random_recall_delay_sec  → giá trị recall random ĐANG DÙNG cho chu kỳ hiện tại (ví dụ "7")
 *   used_values_hangup       → CSV các giá trị hangup ĐÃ DÙNG (để tránh lặp trong vòng tiếp theo)
 *   used_values_recall       → CSV các giá trị recall ĐÃ DÙNG
 *   list_users               → CSV số điện thoại áp dụng pool này ("" = tất cả user trong room)
 *
 * Quy trình:
 *   1. Khi bắt đầu chu kỳ ghép cặp → getOrSetSharedHangupDelay / getOrSetSharedRecallDelay
 *      - Nếu đã có giá trị trong row → trả về luôn (các user khác cùng room dùng chung)
 *      - Nếu chưa có → chọn random chưa nằm trong used_values, lưu vào row, trả về
 *   2. Khi chu kỳ kết thúc (cuộc gọi xong) → advancePool
 *      - Thêm giá trị hiện tại vào used_values
 *      - Xóa giá trị hiện tại (= "") để chu kỳ sau sẽ chọn mới
 *      - Nếu used_values đã đủ toàn bộ [base..max] → reset used_values (vòng mới)
 */
class TursoRandomPoolRepository {
    private val TAG = "TursoRandomPoolRepo"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun parseUsedValues(csv: String): MutableSet<Int> {
        if (csv.isBlank()) return mutableSetOf()
        return csv.split(",").mapNotNull { it.trim().toIntOrNull() }.toMutableSet()
    }

    private fun csvFromSet(set: Set<Int>): String = set.sorted().joinToString(",")

    // ── Get/create row ────────────────────────────────────────────────────────

    private suspend fun getRow(roomCode: String): Map<String, Any?>? {
        return try {
            val rows = TursoClient.query(
                """SELECT room_code, random_hangup_delay_sec, random_recall_delay_sec,
                          used_values_hangup, used_values_recall, list_users
                   FROM shared_random_pool WHERE room_code = ?""",
                listOf(textArg(roomCode))
            )
            rows.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "getRow failed: room=$roomCode", e)
            null
        }
    }

    private suspend fun ensureRow(roomCode: String) {
        try {
            val rows = TursoClient.query(
                "SELECT 1 FROM shared_random_pool WHERE room_code = ?",
                listOf(textArg(roomCode))
            )
            if (rows.isEmpty()) {
                TursoClient.execute(
                    """INSERT INTO shared_random_pool
                       (room_code, random_hangup_delay_sec, random_recall_delay_sec,
                        used_values_hangup, used_values_recall, list_users)
                       VALUES (?, '', '', '', '', '')""",
                    listOf(textArg(roomCode))
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "ensureRow failed: room=$roomCode", e)
        }
    }

    // ── Core: chọn/trả giá trị hiện tại ──────────────────────────────────────

    private suspend fun getOrSetCurrentDelay(
        roomCode: String,
        base: Int,
        max: Int,
        isHangup: Boolean
    ): Int {
        ensureRow(roomCode)
        val row = getRow(roomCode) ?: return base

        val currentField = if (isHangup) "random_hangup_delay_sec" else "random_recall_delay_sec"
        val usedField    = if (isHangup) "used_values_hangup" else "used_values_recall"
        val label        = if (isHangup) "hangup" else "recall"

        val currentVal = (row[currentField] as? String ?: "").trim()

        // Nếu đã có giá trị hiện tại → Mọi user cùng room dùng chung ĐÚNG giá trị này, KHÔNG KIỂM TRA NGƯỠNG ở client.
        val existing = currentVal.toIntOrNull()
        if (existing != null && existing > 0) {
            Log.d(TAG, "[$roomCode] Reuse current $label delay: $existing")
            return existing
        }

        // --- TRƯỜNG HỢP FETCH ĐẦU TIÊN DO POOL TRỐNG ---
        val usedValues = parseUsedValues(row[usedField] as? String ?: "")
        val allValues  = (base..max).toList()
        val available  = allValues.filterNot { it in usedValues }

        val chosen: Int
        val newUsed: Set<Int>

        if (available.isEmpty()) {
            // Đã dùng hết toàn bộ khả năng -> reset vòng mới
            chosen  = allValues.random()
            newUsed = setOf(chosen)
            Log.i(TAG, "[$roomCode] $label pool reset (all ${allValues.size} values used). New value: $chosen")
        } else {
            chosen  = available.random()
            val tempUsed = usedValues.toMutableSet()
            tempUsed.add(chosen)
            if (tempUsed.containsAll(allValues)) {
                newUsed = emptySet()
            } else {
                newUsed = tempUsed
            }
            Log.i(TAG, "[$roomCode] $label fallback new value chosen: $chosen (available ${available.size}/${allValues.size})")
        }

        val newUsedCsv = csvFromSet(newUsed)
        // Lưu giá trị được chọn vào cột current VÀ cập nhật luôn used_values
        try {
            TursoClient.execute(
                """UPDATE shared_random_pool
                   SET $currentField = ?, $usedField = ?, updated_at = CURRENT_TIMESTAMP
                   WHERE room_code = ?""",
                listOf(textArg(chosen.toString()), textArg(newUsedCsv), textArg(roomCode))
            )
        } catch (e: Exception) {
            Log.e(TAG, "[$roomCode] Failed to save $label fallback value", e)
        }

        return chosen
    }

    /**
     * Chọn mới lại giá trị hangup và recall cho Room.
     * Cực kỳ cẩn thận với Race Condition khi có 100 thiết bị gọi đổi delay cùng lúc 
     * (thường xảy ra khi Admin set "calling" cho nhiều cặp hoặc nhiều đt cùng trigger).
     * -> Bắt buộc kiểm tra 'updated_at' trên DB trước (lệnh debounce 7s).
     */
    private val lastResetMap = java.util.concurrent.ConcurrentHashMap<String, Long>()

    suspend fun forceNewDelaysSuspend(roomCode: String, baseH: Int, maxH: Int, baseR: Int, maxR: Int) {
        if (roomCode.isBlank()) return
        
        // --- Mem-Debounce level 1 ---
        val now = System.currentTimeMillis()
        val lastTime = lastResetMap[roomCode] ?: 0L
        if (now - lastTime < 5000L) {
            Log.d(TAG, "[$roomCode] Skipping forceNewDelaysSuspend: Mem-debounced for 5s")
            return
        }
        lastResetMap[roomCode] = now

        try {
            // --- SQL-Debounce level 2 --- 
            // Fetch used_values VÀ diff thời gian từ lần cập nhật trước
            val rows = TursoClient.query(
                "SELECT used_values_hangup, used_values_recall, list_users, " +
                "CAST(strftime('%s', 'now') - strftime('%s', updated_at) AS INTEGER) AS diff_sec " +
                "FROM shared_random_pool WHERE room_code = ?",
                listOf(textArg(roomCode))
            )

            // NẾU Tồn tại rows và DB mới được cập nhật trong vòng 7 giây qua => Bỏ chạy! (Đã có máy khác tạo giùm)
            val recentlyUpdated = rows.any { row ->
                val diffSec = row["diff_sec"]?.toString()?.toIntOrNull()
                diffSec != null && diffSec < 7
            }

            if (recentlyUpdated) {
                Log.i(TAG, "[$roomCode] DB newly updated < 7s ago. Skipping new pool generation.")
                return 
            }
            
            val usedHStr = rows.mapNotNull { it["used_values_hangup"] as? String }.filter { it.isNotBlank() }.maxByOrNull { it.length } ?: ""
            val usedRStr = rows.mapNotNull { it["used_values_recall"] as? String }.filter { it.isNotBlank() }.maxByOrNull { it.length } ?: ""
            val listU    = rows.firstOrNull()?.get("list_users") as? String ?: ""

            // Sinh Số Ngẫu Nhiên TRỰC TIẾP Ở ĐÂY CHO CẢ HANGUP VÀ RECALL 
            // Và Thêm vào Used List luôn. 
            // 1. Sinh cho Hangup
            val usedValuesH = parseUsedValues(usedHStr)
            val allValuesH  = (baseH..maxH).toList()
            val availableH  = allValuesH.filterNot { it in usedValuesH }
            val chosenH: Int
            var newUsedH: Set<Int>
            if (availableH.isEmpty()) {
                chosenH = allValuesH.random()
                newUsedH = setOf(chosenH)
            } else {
                chosenH = availableH.random()
                val temp = usedValuesH.toMutableSet(); temp.add(chosenH);
                newUsedH = if (temp.containsAll(allValuesH)) emptySet() else temp
            }

            // 2. Sinh cho Recall
            val usedValuesR = parseUsedValues(usedRStr)
            val allValuesR  = (baseR..maxR).toList()
            val availableR  = allValuesR.filterNot { it in usedValuesR }
            val chosenR: Int
            var newUsedR: Set<Int>
            if (availableR.isEmpty()) {
                chosenR = allValuesR.random()
                newUsedR = setOf(chosenR)
            } else {
                chosenR = availableR.random()
                val temp = usedValuesR.toMutableSet(); temp.add(chosenR);
                newUsedR = if (temp.containsAll(allValuesR)) emptySet() else temp
            }

            // Xóa tất cả Row rác PK để tránh Constraint Collision
            TursoClient.execute(
                "DELETE FROM shared_random_pool WHERE room_code = ?",
                listOf(textArg(roomCode))
            )

            // CHÈN SINGLE ROW MỚI, VỚI DELAY ĐÃ ĐƯỢC CHỌN, VÀ ĐÃ NỐI USED_VALUES => 1 LẦN DUY NHẤT
            TursoClient.execute(
                """INSERT INTO shared_random_pool
                   (room_code, random_hangup_delay_sec, random_recall_delay_sec,
                    used_values_hangup, used_values_recall, list_users, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)""",
                listOf(
                    textArg(roomCode), 
                    textArg(chosenH.toString()), textArg(chosenR.toString()), 
                    textArg(csvFromSet(newUsedH)), textArg(csvFromSet(newUsedR)), 
                    textArg(listU)
                )
            )

            Log.i(TAG, "[$roomCode] Successfully generated NEW delays for next cycle H=$chosenH, R=$chosenR")
        } catch (e: Exception) {
            Log.e(TAG, "[$roomCode] forceNewDelaysSuspend failed", e)
        }
    }

    // ── Public API: Suspend ───────────────────────────────────────────────────

    suspend fun getSharedHangupDelaySuspend(roomCode: String, base: Int, max: Int): Int {
        if (max <= base) return base
        return getOrSetCurrentDelay(roomCode, base, max, isHangup = true)
    }

    suspend fun getSharedRecallDelaySuspend(roomCode: String, base: Int, max: Int): Int {
        if (max <= base) return base
        return getOrSetCurrentDelay(roomCode, base, max, isHangup = false)
    }

    // ── Public API: Callback ──────────────────────────────────────────────────

    fun getSharedHangupDelay(roomCode: String, base: Int, max: Int, callback: (Int) -> Unit) {
        if (max <= base) { callback(base); return }
        scope.launch {
            val result = getSharedHangupDelaySuspend(roomCode, base, max)
            withContext(Dispatchers.Main) { callback(result) }
        }
    }

    fun getSharedRecallDelay(roomCode: String, base: Int, max: Int, callback: (Int) -> Unit) {
        if (max <= base) { callback(base); return }
        scope.launch {
            val result = getSharedRecallDelaySuspend(roomCode, base, max)
            withContext(Dispatchers.Main) { callback(result) }
        }
    }

    // ── Cleanup ───────────────────────────────────────────────────────────────

    /**
     * Xóa toàn bộ pool của room (reset cả giá trị hiện tại và lịch sử).
     * Gọi khi Admin dừng auto-pairing hoặc reset cấu hình.
     */
    fun clearRoomPool(roomCode: String) {
        if (roomCode.isBlank()) return
        scope.launch {
            try {
                TursoClient.execute(
                    "DELETE FROM shared_random_pool WHERE room_code = ?",
                    listOf(textArg(roomCode))
                )
                Log.i(TAG, "Cleared shared_random_pool for room=$roomCode")
            } catch (e: Exception) {
                Log.e(TAG, "clearRoomPool failed for room=$roomCode", e)
            }
        }
    }

    /**
     * Cập nhật danh sách user áp dụng pool.
     * Nếu listUsers rỗng → áp dụng toàn bộ user trong room.
     */
    fun updateListUsers(roomCode: String, userPhones: List<String>) {
        if (roomCode.isBlank()) return
        scope.launch {
            try {
                // Đảm bảo row tồn tại trước khi update
                ensureRow(roomCode)
                TursoClient.execute(
                    """UPDATE shared_random_pool
                       SET list_users = ?, updated_at = CURRENT_TIMESTAMP
                       WHERE room_code = ?""",
                    listOf(textArg(userPhones.joinToString(",")), textArg(roomCode))
                )
            } catch (e: Exception) {
                Log.e(TAG, "updateListUsers failed for room=$roomCode", e)
            }
        }
    }
}

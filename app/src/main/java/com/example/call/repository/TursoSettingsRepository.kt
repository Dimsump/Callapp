package com.example.call.repository

import android.util.Log
import com.example.call.Constants
import com.example.call.TursoClient
import com.example.call.TursoClient.intArg
import com.example.call.TursoClient.textArg
import com.example.call.models.AutoCallSchedule
import kotlinx.coroutines.*
import java.util.UUID

class TursoSettingsRepository {
    private val TAG = "TursoSettingsRepo"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    var roomCode: String = ""

    private fun currentAutoPairingId(): String = roomCode.ifEmpty { "global" }

    private fun toBooleanValue(value: Any?): Boolean {
        return when (value) {
            is Boolean -> value
            is Long -> value != 0L
            is Int -> value != 0
            is String -> {
                val v = value.trim().lowercase()
                v == "1" || v == "true" || v == "yes" || v == "on"
            }
            else -> false
        }
    }

    private fun toLongValue(value: Any?, default: Long = 0L): Long {
        return when (value) {
            is Long -> value
            is Int -> value.toLong()
            is Boolean -> if (value) 1L else 0L
            is String -> value.trim().toLongOrNull() ?: default
            else -> default
        }
    }

    private suspend fun ensureConfigRow() {
        try {
            val rows = TursoClient.query(
                "SELECT room_code FROM global_config WHERE room_code = ?",
                listOf(textArg(roomCode))
            )
            if (rows.isEmpty()) {
                TursoClient.execute(
                    "INSERT OR IGNORE INTO global_config (room_code) VALUES (?)",
                    listOf(textArg(roomCode))
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "ensureConfigRow failed", e)
        }
    }

    private suspend fun ensureAutoPairingRow() {
        try {
            val rowId = currentAutoPairingId()
            val rows = TursoClient.query("SELECT id FROM auto_pairing WHERE id = ?", listOf(textArg(rowId)))
            if (rows.isEmpty()) {
                TursoClient.execute(
                    "INSERT OR IGNORE INTO auto_pairing (id, enabled, next_pairing_check_ts, controller_id, controller_ts, test_mode, room_code) VALUES (?, 0, 0, '', 0, 0, ?)",
                    listOf(textArg(rowId), textArg(roomCode))
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "ensureAutoPairingRow failed", e)
        }
    }

    private suspend fun getAutoPairingRow(): Map<String, Any?>? {
        return try {
            val preferredId = currentAutoPairingId()
            var rows = TursoClient.query("SELECT id, enabled, next_pairing_check_ts, controller_id, controller_ts, test_mode FROM auto_pairing WHERE id = ?", listOf(textArg(preferredId)))
            if (rows.isEmpty() && preferredId != "global") {
                rows = TursoClient.query("SELECT id, enabled, next_pairing_check_ts, controller_id, controller_ts, test_mode FROM auto_pairing WHERE id = 'global'", emptyList())
            }
            rows.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "getAutoPairingRow failed", e)
            null
        }
    }

    // ---- Default Settings ----

    fun getDefaultSettings(callback: (Int, Int, Int, Int) -> Unit) {
        scope.launch {
            try {
                val rows = TursoClient.query(
                    "SELECT default_hangup_delay_sec, default_recall_delay_sec, default_max_hangup_delay_sec, default_max_recall_delay_sec FROM global_config WHERE room_code = ?",
                    listOf(textArg(roomCode))
                )
                val config = rows.firstOrNull()
                if (config != null) {
                    withContext(Dispatchers.Main) {
                        callback(
                            (config["default_hangup_delay_sec"] as? Long)?.toInt() ?: Constants.DEFAULT_HANGUP_DELAY_SEC,
                            (config["default_recall_delay_sec"] as? Long)?.toInt() ?: Constants.DEFAULT_RECALL_DELAY_SEC,
                            (config["default_max_hangup_delay_sec"] as? Long)?.toInt() ?: 0,
                            (config["default_max_recall_delay_sec"] as? Long)?.toInt() ?: 0
                        )
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        callback(Constants.DEFAULT_HANGUP_DELAY_SEC, Constants.DEFAULT_RECALL_DELAY_SEC, 0, 0)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    callback(Constants.DEFAULT_HANGUP_DELAY_SEC, Constants.DEFAULT_RECALL_DELAY_SEC, 0, 0)
                }
            }
        }
    }

    fun setDefaultSettings(hangupDelay: Int, recallDelay: Int, maxHangupDelay: Int, maxRecallDelay: Int, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                ensureConfigRow()
                TursoClient.execute(
                    "UPDATE global_config SET default_hangup_delay_sec = ?, default_recall_delay_sec = ?, default_max_hangup_delay_sec = ?, default_max_recall_delay_sec = ? WHERE room_code = ?",
                    listOf(intArg(hangupDelay), intArg(recallDelay), intArg(maxHangupDelay), intArg(maxRecallDelay), textArg(roomCode))
                )
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    // ---- Master Auto Call ----

    fun setMasterAutoCallEnabled(enabled: Boolean) {
        scope.launch {
            try {
                ensureConfigRow()
                TursoClient.execute(
                    "UPDATE global_config SET master_auto_call_enabled = ? WHERE room_code = ?",
                    listOf(intArg(enabled), textArg(roomCode))
                )
            } catch (e: Exception) {
                Log.e(TAG, "setMasterAutoCallEnabled failed", e)
            }
        }
    }

    fun getMasterAutoCallEnabled(callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val rows = TursoClient.query(
                    "SELECT master_auto_call_enabled FROM global_config WHERE room_code = ?",
                    listOf(textArg(roomCode))
                )
                val enabled = toBooleanValue(rows.firstOrNull()?.get("master_auto_call_enabled"))
                withContext(Dispatchers.Main) { callback(enabled) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun listenMasterAutoCallEnabled(onUpdate: (Boolean) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val rows = TursoClient.query(
                        "SELECT master_auto_call_enabled FROM global_config WHERE room_code = ?",
                        listOf(textArg(roomCode))
                    )
                    val enabled = toBooleanValue(rows.firstOrNull()?.get("master_auto_call_enabled"))
                    withContext(Dispatchers.Main) { onUpdate(enabled) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    // ==== AUTO PAIRING ====

    fun setGlobalAutoPairingEnabled(enabled: Boolean) {
        scope.launch {
            try {
                ensureAutoPairingRow()
                val rowId = getAutoPairingRow()?.get("id") as? String ?: currentAutoPairingId()
                TursoClient.execute(
                    "UPDATE auto_pairing SET enabled = ? WHERE id = ?",
                    listOf(intArg(enabled), textArg(rowId))
                )
            } catch (e: Exception) {
                Log.e(TAG, "setGlobalAutoPairingEnabled failed", e)
            }
        }
    }

    fun getGlobalAutoPairingEnabled(callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val row = getAutoPairingRow()
                val enabled = toBooleanValue(row?.get("enabled"))
                withContext(Dispatchers.Main) { callback(enabled) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun listenGlobalAutoPairingEnabled(onUpdate: (Boolean) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val row = getAutoPairingRow()
                    val enabled = toBooleanValue(row?.get("enabled"))
                    withContext(Dispatchers.Main) { onUpdate(enabled) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun setGlobalNextPairingCheckTs(ts: Long) {
        scope.launch {
            try {
                ensureAutoPairingRow()
                val rowId = getAutoPairingRow()?.get("id") as? String ?: currentAutoPairingId()
                TursoClient.execute(
                    "UPDATE auto_pairing SET next_pairing_check_ts = ? WHERE id = ?",
                    listOf(intArg(ts), textArg(rowId))
                )
            } catch (e: Exception) {
                Log.e(TAG, "setGlobalNextPairingCheckTs failed", e)
            }
        }
    }

    fun listenGlobalNextPairingCheckTs(onUpdate: (Long) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val row = getAutoPairingRow()
                    val ts = toLongValue(row?.get("next_pairing_check_ts"))
                    withContext(Dispatchers.Main) { onUpdate(ts) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    // ---- Controller Logic ----

    fun setAsController(myId: String, callback: ((Boolean) -> Unit)? = null) {
        scope.launch {
            try {
                ensureAutoPairingRow()
                val rowId = getAutoPairingRow()?.get("id") as? String ?: currentAutoPairingId()
                TursoClient.execute(
                    "UPDATE auto_pairing SET controller_id = ?, controller_ts = ? WHERE id = ?",
                    listOf(textArg(myId), intArg(System.currentTimeMillis()), textArg(rowId))
                )
                withContext(Dispatchers.Main) { callback?.invoke(true) }
            } catch (e: Exception) {
                Log.e(TAG, "setAsController failed", e)
                withContext(Dispatchers.Main) { callback?.invoke(false) }
            }
        }
    }

    fun refreshControllerTimestamp(myId: String) {
        scope.launch {
            try {
                val row = getAutoPairingRow()
                if (row?.get("controller_id") as? String == myId) {
                    val rowId = row["id"] as? String ?: return@launch
                    TursoClient.execute(
                        "UPDATE auto_pairing SET controller_ts = ? WHERE id = ?",
                        listOf(intArg(System.currentTimeMillis()), textArg(rowId))
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "refreshControllerTimestamp failed", e)
            }
        }
    }

    fun isCurrentController(myId: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val row = getAutoPairingRow()
                val controllerId = row?.get("controller_id") as? String ?: ""
                val controllerTs = toLongValue(row?.get("controller_ts"))
                val now = System.currentTimeMillis()
                val isController = (controllerId == myId) && (now - controllerTs < Constants.CONTROLLER_TIMEOUT_MS)
                withContext(Dispatchers.Main) { callback(isController) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun listenControllerStatus(myId: String, onUpdate: (Boolean) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val row = getAutoPairingRow()
                    val controllerId = row?.get("controller_id") as? String ?: ""
                    val controllerTs = toLongValue(row?.get("controller_ts"))
                    val now = System.currentTimeMillis()
                    val isController = (controllerId == myId) && (now - controllerTs < Constants.CONTROLLER_TIMEOUT_MS)
                    withContext(Dispatchers.Main) { onUpdate(isController) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun clearController(myId: String) {
        scope.launch {
            try {
                val row = getAutoPairingRow()
                if (row?.get("controller_id") as? String == myId) {
                    val rowId = row["id"] as? String ?: return@launch
                    TursoClient.execute(
                        "UPDATE auto_pairing SET controller_id = '', controller_ts = 0 WHERE id = ?",
                        listOf(textArg(rowId))
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "clearController failed", e)
            }
        }
    }

    // ---- Test Mode ----

    fun setTestModeEnabled(enabled: Boolean) {
        scope.launch {
            try {
                ensureAutoPairingRow()
                val rowId = getAutoPairingRow()?.get("id") as? String ?: currentAutoPairingId()
                TursoClient.execute(
                    "UPDATE auto_pairing SET test_mode = ? WHERE id = ?",
                    listOf(intArg(enabled), textArg(rowId))
                )
            } catch (e: Exception) {
                Log.e(TAG, "setTestModeEnabled failed", e)
            }
        }
    }

    fun getTestModeEnabled(callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val row = getAutoPairingRow()
                val enabled = toBooleanValue(row?.get("test_mode"))
                withContext(Dispatchers.Main) { callback(enabled) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun listenTestModeEnabled(onUpdate: (Boolean) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val row = getAutoPairingRow()
                    val enabled = toBooleanValue(row?.get("test_mode"))
                    withContext(Dispatchers.Main) { onUpdate(enabled) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    // ==== GLOBAL HISTORY ====

    fun getGlobalHistory(callback: (List<String>) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val rows = TursoClient.query(
                    "SELECT pair_key FROM pairing_history WHERE scope_type = 'global' AND scope_id = ''$rcFilter",
                    rcArgs
                )
                val pairKeys = rows.mapNotNull { it["pair_key"] as? String }
                withContext(Dispatchers.Main) { callback(pairKeys) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    fun addToGlobalHistory(pairKey: String) {
        scope.launch {
            try {
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    "INSERT INTO pairing_history (id, scope_type, scope_id, room_code, pair_key, created_at) VALUES (?, 'global', '', ?, ?, ?)",
                    listOf(textArg(id), textArg(roomCode), textArg(pairKey), intArg(System.currentTimeMillis()))
                )
            } catch (e: Exception) {
                Log.e(TAG, "addToGlobalHistory failed", e)
            }
        }
    }

    fun resetGlobalHistory() {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "DELETE FROM pairing_history WHERE scope_type = 'global' AND scope_id = ''$rcFilter",
                    rcArgs
                )
            } catch (e: Exception) {
                Log.e(TAG, "resetGlobalHistory failed", e)
            }
        }
    }

    fun isHistoryEmpty(roomCode: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                // Check if any record exists for this room in pairing_history
                val rows = TursoClient.query(
                    "SELECT id FROM pairing_history WHERE room_code = ? LIMIT 1",
                    listOf(textArg(roomCode))
                )
                withContext(Dispatchers.Main) { callback(rows.isEmpty()) }
            } catch (e: Exception) {
                Log.e(TAG, "isHistoryEmpty check failed", e)
                withContext(Dispatchers.Main) { callback(false) } // Default to not empty on error for safety
            }
        }
    }

    // ---- Auto Call Schedules ----

    fun upsertAutoCallSchedule(schedule: AutoCallSchedule, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val id = schedule.id.ifEmpty { UUID.randomUUID().toString() }
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()

                val existing = TursoClient.query(
                    "SELECT id FROM auto_call_schedules WHERE id = ?$rcFilter",
                    mutableListOf(textArg(id)).apply { addAll(rcArgs) }
                )

                if (existing.isEmpty()) {
                    TursoClient.execute(
                        """INSERT INTO auto_call_schedules (id, room_code, start_time, end_time, scope, target_group_id, schedule_enabled, enabled, days_of_week, run_on_date, last_updated)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                        listOf(
                            textArg(id), textArg(roomCode),
                            textArg(schedule.startTime), textArg(schedule.endTime),
                            textArg(schedule.scope), textArg(schedule.targetGroupId),
                            intArg(schedule.scheduleEnabled), intArg(schedule.enabled),
                            textArg(schedule.daysOfWeek.joinToString(",")),
                            textArg(schedule.runOnDate), intArg(System.currentTimeMillis())
                        )
                    )
                } else {
                    TursoClient.execute(
                        """UPDATE auto_call_schedules SET start_time = ?, end_time = ?, scope = ?, target_group_id = ?,
                        schedule_enabled = ?, enabled = ?, days_of_week = ?, run_on_date = ?, last_updated = ?
                        WHERE id = ?$rcFilter""",
                        mutableListOf(
                            textArg(schedule.startTime), textArg(schedule.endTime),
                            textArg(schedule.scope), textArg(schedule.targetGroupId),
                            intArg(schedule.scheduleEnabled), intArg(schedule.enabled),
                            textArg(schedule.daysOfWeek.joinToString(",")),
                            textArg(schedule.runOnDate), intArg(System.currentTimeMillis()),
                            textArg(id)
                        ).apply { addAll(rcArgs) }
                    )
                }
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun updateAutoCallScheduleToggle(scheduleId: String, scheduleEnabled: Boolean, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "UPDATE auto_call_schedules SET schedule_enabled = ?, last_updated = ? WHERE id = ?$rcFilter",
                    mutableListOf(intArg(scheduleEnabled), intArg(System.currentTimeMillis()), textArg(scheduleId)).apply { addAll(rcArgs) }
                )
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun updateAutoCallScheduleRuntimeEnabled(scheduleId: String, enabled: Boolean, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "UPDATE auto_call_schedules SET enabled = ?, last_updated = ? WHERE id = ?$rcFilter",
                    mutableListOf(intArg(enabled), intArg(System.currentTimeMillis()), textArg(scheduleId)).apply { addAll(rcArgs) }
                )
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    private fun rowToSchedule(row: Map<String, Any?>): AutoCallSchedule {
        val daysStr = row["days_of_week"] as? String ?: ""
        return AutoCallSchedule(
            id = row["id"] as? String ?: "",
            startTime = row["start_time"] as? String ?: "",
            endTime = row["end_time"] as? String ?: "",
            scope = row["scope"] as? String ?: "system",
            targetGroupId = row["target_group_id"] as? String ?: "",
            scheduleEnabled = toBooleanValue(row["schedule_enabled"]),
            enabled = toBooleanValue(row["enabled"]),
            daysOfWeek = daysStr.split(",").mapNotNull { it.trim().toIntOrNull() },
            runOnDate = row["run_on_date"] as? String ?: "",
            lastUpdated = toLongValue(row["last_updated"])
        )
    }

    private val SCHEDULE_COLS = "id, start_time, end_time, scope, target_group_id, schedule_enabled, enabled, days_of_week, run_on_date, last_updated"

    fun getAutoCallSchedules(callback: (List<AutoCallSchedule>) -> Unit) {
        scope.launch {
            try {
                val sql = if (roomCode.isNotEmpty()) {
                    "SELECT $SCHEDULE_COLS FROM auto_call_schedules WHERE room_code = ?"
                } else {
                    "SELECT $SCHEDULE_COLS FROM auto_call_schedules"
                }
                val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToSchedule(it) }) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    fun listenAutoCallSchedules(callback: (List<AutoCallSchedule>) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val sql = if (roomCode.isNotEmpty()) {
                        "SELECT $SCHEDULE_COLS FROM auto_call_schedules WHERE room_code = ?"
                    } else {
                        "SELECT $SCHEDULE_COLS FROM auto_call_schedules"
                    }
                    val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                    val rows = TursoClient.query(sql, args)
                    withContext(Dispatchers.Main) { callback(rows.map { rowToSchedule(it) }) }
                } catch (_: Exception) { }
                delay(3000)
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun deleteAutoCallSchedule(scheduleId: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "DELETE FROM auto_call_schedules WHERE id = ?$rcFilter",
                    mutableListOf(textArg(scheduleId)).apply { addAll(rcArgs) }
                )
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }
}

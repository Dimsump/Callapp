package com.example.call.repository

import android.util.Log
import com.example.call.Constants
import com.example.call.TursoClient
import com.example.call.TursoClient.intArg
import com.example.call.TursoClient.textArg
import com.example.call.models.User
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

class TursoUserRepository : IUserRepository {
    private val TAG = "TursoUserRepo"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    var roomCode: String = ""

    private fun hasRoomScope() = roomCode.isNotEmpty()

    companion object {
        private const val USER_COLS = "phone, role, ip, last_active, hangup_delay_sec, recall_delay_sec, " +
            "max_hangup_delay_sec, max_recall_delay_sec, group_id, current_partner, pair_role, call_mode, " +
            "pair_timestamp, status, recall_timestamp, bidirectional_completed, status_timestamp, " +
            "status_paring, disconnected, account_balance, insufficient_balance, always_pair_zero_balance, " +
            "reservation, reservation_ts, room_code"
    }

    private fun rowToUser(row: Map<String, Any?>): User {
        fun toBool(key: String): Boolean {
            val v = row[key]
            return when (v) {
                is String -> v.lowercase() == "true" || v == "1"
                is Long -> v != 0L
                is Int -> v != 0
                is Boolean -> v
                else -> false
            }
        }

        return User(
            phone = row["phone"] as? String ?: "",
            role = row["role"] as? String ?: "user",
            ip = row["ip"] as? String ?: "",
            lastActive = (row["last_active"] as? Long) ?: 0L,
            hangupDelay = (row["hangup_delay_sec"] as? Long)?.toInt() ?: 0,
            recallDelay = (row["recall_delay_sec"] as? Long)?.toInt() ?: 0,
            maxHangupDelay = (row["max_hangup_delay_sec"] as? Long)?.toInt() ?: 0,
            maxRecallDelay = (row["max_recall_delay_sec"] as? Long)?.toInt() ?: 0,
            groupId = row["group_id"] as? String ?: "",
            currentPartner = row["current_partner"] as? String ?: "",
            pairRole = row["pair_role"] as? String ?: "",
            callMode = row["call_mode"] as? String ?: Constants.CALL_MODE_BIDIRECTIONAL,
            pairTimestamp = (row["pair_timestamp"] as? Long) ?: 0L,
            status = row["status"] as? String ?: "",
            recallTimestamp = (row["recall_timestamp"] as? Long) ?: 0L,
            bidirectionalCompleted = toBool("bidirectional_completed"),
            statusTimestamp = (row["status_timestamp"] as? Long) ?: 0L,
            status_paring = toBool("status_paring"),
            disconnected = toBool("disconnected"),
            accountBalance = (row["account_balance"] as? Long) ?: -1L,
            insufficientBalance = toBool("insufficient_balance"),
            alwaysPairZeroBalance = toBool("always_pair_zero_balance"),
            reservation = row["reservation"] as? String ?: "",
            reservation_ts = (row["reservation_ts"] as? Long) ?: 0L,
            roomCode = row["room_code"] as? String ?: ""
        )
    }

    private fun roomFilter(): String = if (hasRoomScope()) " AND room_code = ?" else ""
    private fun roomArgs(): List<TursoClient.TursoValue> = if (hasRoomScope()) listOf(textArg(roomCode)) else emptyList()

    override fun registerUser(phone: String, role: String, defaultSettings: Pair<Triple<Int, Int, Int>, Int>, roomCode: String, callback: (Boolean, String?) -> Unit) {
        registerUser(phone, role, defaultSettings, roomCode, callback, null)
    }
    
    fun registerUser(phone: String, role: String, defaultSettings: Pair<Triple<Int, Int, Int>, Int>, roomCode: String, callback: (Boolean, String?) -> Unit, onRetry: ((Int) -> Unit)?) {
        val (hDelaySet, maxR) = defaultSettings
        val (hDelay, rDelay, maxH) = hDelaySet
        val now = System.currentTimeMillis()
        scope.launch {
            var lastError: Exception? = null
            val maxRetries = 2
            
            for (attempt in 1..maxRetries) {
                try {
                    Log.d(TAG, "registerUser: phone=$phone, role=$role, roomCode=$roomCode (attempt $attempt/$maxRetries)")
                    
                    if (attempt > 1) {
                        withContext(Dispatchers.Main) {
                            onRetry?.invoke(attempt)
                        }
                    }
                    
                    // Simplified INSERT with only essential columns - let DB use defaults for others
                    withContext(Dispatchers.IO) {
                        withTimeout(15000L) { // 15 second timeout
                            TursoClient.execute(
                                """INSERT OR REPLACE INTO users 
                                   (phone, role, last_active, hangup_delay_sec, recall_delay_sec, 
                                    max_hangup_delay_sec, max_recall_delay_sec, status_timestamp, room_code)
                                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                                listOf(
                                    textArg(phone), textArg(role), intArg(now),
                                    intArg(hDelay), intArg(rDelay), intArg(maxH), intArg(maxR),
                                    intArg(now), textArg(roomCode)
                                )
                            )
                        }
                    }
                    
                    Log.d(TAG, "registerUser: success for phone=$phone")
                    withContext(Dispatchers.Main) { callback(true, null) }
                    return@launch
                    
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    lastError = Exception("Timeout: Kết nối quá chậm")
                    Log.e(TAG, "registerUser timeout for phone=$phone (attempt $attempt/$maxRetries)")
                    if (attempt < maxRetries) {
                        delay(1000L) // Wait 1 second before retry
                    }
                } catch (e: Exception) {
                    lastError = e
                    Log.e(TAG, "registerUser failed for phone=$phone (attempt $attempt/$maxRetries)", e)
                    
                    // Don't retry on certain errors
                    if (e.message?.contains("UNIQUE constraint", ignoreCase = true) == true) {
                        break
                    }
                    
                    if (attempt < maxRetries) {
                        delay(1000L) // Wait 1 second before retry
                    }
                }
            }
            
            // All retries failed
            val errorMsg = when {
                lastError?.message?.contains("timeout", ignoreCase = true) == true -> "Kết nối quá chậm. Vui lòng thử lại."
                lastError?.message?.contains("offline", ignoreCase = true) == true -> "Không có kết nối mạng"
                lastError?.message?.contains("UNIQUE constraint", ignoreCase = true) == true -> "Tài khoản đã tồn tại"
                else -> lastError?.message ?: "Lỗi kết nối database"
            }
            Log.e(TAG, "registerUser: all attempts failed for phone=$phone, error=$errorMsg")
            withContext(Dispatchers.Main) { callback(false, errorMsg) }
        }
    }

    override fun createUser(phone: String, role: String, hangupDelay: Int, recallDelay: Int, maxHangup: Int, maxRecall: Int, callMode: String, roomCode: String, callback: (Boolean, String?) -> Unit) {
        val now = System.currentTimeMillis()
        scope.launch {
            var lastError: Exception? = null
            val maxRetries = 2
            
            for (attempt in 1..maxRetries) {
                try {
                    Log.d(TAG, "createUser: phone=$phone, role=$role, roomCode=$roomCode (attempt $attempt/$maxRetries)")
                    
                    // Simplified INSERT with only essential columns
                    withContext(Dispatchers.IO) {
                        withTimeout(15000L) { // 15 second timeout
                            TursoClient.execute(
                                """INSERT OR REPLACE INTO users 
                                   (phone, role, last_active, hangup_delay_sec, recall_delay_sec,
                                    max_hangup_delay_sec, max_recall_delay_sec, call_mode, status_timestamp, room_code)
                                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                                listOf(
                                    textArg(phone), textArg(role), intArg(now),
                                    intArg(hangupDelay), intArg(recallDelay), intArg(maxHangup), intArg(maxRecall),
                                    textArg(callMode), intArg(now), textArg(roomCode)
                                )
                            )
                        }
                    }
                    
                    Log.d(TAG, "createUser: success for phone=$phone")
                    withContext(Dispatchers.Main) { callback(true, null) }
                    return@launch
                    
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    lastError = Exception("Timeout: Kết nối quá chậm")
                    Log.e(TAG, "createUser timeout for phone=$phone (attempt $attempt/$maxRetries)")
                    if (attempt < maxRetries) {
                        delay(1000L)
                    }
                } catch (e: Exception) {
                    lastError = e
                    Log.e(TAG, "createUser failed for phone=$phone (attempt $attempt/$maxRetries)", e)
                    
                    if (e.message?.contains("UNIQUE constraint", ignoreCase = true) == true) {
                        break
                    }
                    
                    if (attempt < maxRetries) {
                        delay(1000L)
                    }
                }
            }
            
            val errorMsg = when {
                lastError?.message?.contains("timeout", ignoreCase = true) == true -> "Kết nối quá chậm. Vui lòng thử lại."
                lastError?.message?.contains("offline", ignoreCase = true) == true -> "Không có kết nối mạng"
                lastError?.message?.contains("UNIQUE constraint", ignoreCase = true) == true -> "Tài khoản đã tồn tại"
                else -> lastError?.message ?: "Lỗi kết nối database"
            }
            Log.e(TAG, "createUser: all attempts failed for phone=$phone, error=$errorMsg")
            withContext(Dispatchers.Main) { callback(false, errorMsg) }
        }
    }

    override fun loginUser(phone: String, callback: (Boolean, String?, Int, Int, Int, Int, String?) -> Unit) {
        scope.launch {
            try {
                val rows = TursoClient.query(
                    "SELECT role, hangup_delay_sec, recall_delay_sec, max_hangup_delay_sec, max_recall_delay_sec FROM users WHERE phone = ?",
                    listOf(textArg(phone))
                )
                val row = rows.firstOrNull()
                withContext(Dispatchers.Main) {
                    if (row != null) {
                        callback(
                            true,
                            row["role"] as? String ?: "user",
                            (row["hangup_delay_sec"] as? Long)?.toInt() ?: 0,
                            (row["recall_delay_sec"] as? Long)?.toInt() ?: 0,
                            (row["max_hangup_delay_sec"] as? Long)?.toInt() ?: 0,
                            (row["max_recall_delay_sec"] as? Long)?.toInt() ?: 0,
                            null
                        )
                    } else {
                        callback(false, null, 0, 0, 0, 0, "User not found")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false, null, 0, 0, 0, 0, e.message) }
            }
        }
    }

    override fun checkUserExists(phone: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                Log.d(TAG, "checkUserExists: checking phone=$phone")
                val rows = TursoClient.query("SELECT 1 FROM users WHERE phone = ? LIMIT 1", listOf(textArg(phone)))
                val exists = rows.isNotEmpty()
                Log.d(TAG, "checkUserExists: phone=$phone, exists=$exists")
                withContext(Dispatchers.Main) { callback(exists) }
            } catch (e: Exception) {
                Log.e(TAG, "checkUserExists failed for phone=$phone", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun getUser(phone: String, forceRefresh: Boolean, callback: (User?) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                val rows = TursoClient.query(sql, args)
                val user = rows.firstOrNull()?.let { rowToUser(it) }
                withContext(Dispatchers.Main) { callback(user) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(null) }
            }
        }
    }

    override fun listenUser(phone: String, onUpdate: (User?) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val sql = "SELECT $USER_COLS FROM users WHERE phone = ?" + roomFilter()
                    val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                    val rows = TursoClient.query(sql, args)
                    val user = rows.firstOrNull()?.let { rowToUser(it) }
                    withContext(Dispatchers.Main) { onUpdate(user) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    override fun getAllUsers(callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users" + if (hasRoomScope()) " WHERE room_code = ?" else ""
                val args = roomArgs()
                val rows = TursoClient.query(sql, args)
                val users = rows.map { rowToUser(it) }
                withContext(Dispatchers.Main) { callback(users) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun listenAllUsers(onUpdate: (List<User>) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val sql = "SELECT $USER_COLS FROM users" + if (hasRoomScope()) " WHERE room_code = ?" else ""
                    val rows = TursoClient.query(sql, roomArgs())
                    withContext(Dispatchers.Main) { onUpdate(rows.map { rowToUser(it) }) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    override fun getUsersByRoomCode(roomCode: String, callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val rows = TursoClient.query("SELECT $USER_COLS FROM users WHERE room_code = ?", listOf(textArg(roomCode)))
                val users = rows.map { rowToUser(it) }
                withContext(Dispatchers.Main) { callback(users) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun listenUsersByRoomCode(roomCode: String, onUpdate: (List<User>) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val rows = TursoClient.query("SELECT $USER_COLS FROM users WHERE room_code = ?", listOf(textArg(roomCode)))
                    withContext(Dispatchers.Main) { onUpdate(rows.map { rowToUser(it) }) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    override fun validateRoomCode(roomCode: String, callback: (Boolean) -> Unit) {
        if (roomCode.length != Constants.ROOM_CODE_LENGTH) {
            callback(false)
            return
        }
        scope.launch {
            try {
                Log.d(TAG, "validateRoomCode: checking roomCode=$roomCode")
                val rows = TursoClient.query(
                    "SELECT 1 FROM users WHERE room_code = ? AND role = 'admin' LIMIT 1",
                    listOf(textArg(roomCode))
                )
                val isValid = rows.isNotEmpty()
                Log.d(TAG, "validateRoomCode: roomCode=$roomCode, valid=$isValid")
                withContext(Dispatchers.Main) { callback(isValid) }
            } catch (e: Exception) {
                Log.e(TAG, "validateRoomCode failed for roomCode=$roomCode", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun getUsersByGroup(groupId: String, role: String, callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users WHERE group_id = ? AND role = ?" + roomFilter()
                val args = mutableListOf(textArg(groupId), textArg(role)).apply { addAll(roomArgs()) }
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToUser(it) }) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun getConnectedUsersDirect(callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users WHERE role = 'user' AND disconnected = 0" + roomFilter()
                val rows = TursoClient.query(sql, roomArgs())
                withContext(Dispatchers.Main) { callback(rows.map { rowToUser(it) }) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun getReadyUsersDirect(callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                // Sử dụng SQL linh hoạt để khớp cả kiểu TEXT ('1','true') và INTEGER (1)
                val statusParingCond = "(status_paring = 1 OR status_paring = '1' OR status_paring = 'true')"
                val disconnectedCond = "(disconnected = 0 OR disconnected = '0' OR disconnected = 'false')"
                val balanceCond = "(insufficient_balance = 0 OR insufficient_balance = '0' OR insufficient_balance = 'false')"
                
                val sql = "SELECT ${USER_COLS} FROM users WHERE role = 'user' " +
                          "AND $statusParingCond AND $disconnectedCond AND $balanceCond" + roomFilter()
                
                val rows = TursoClient.query(sql, roomArgs())
                withContext(Dispatchers.Main) { callback(rows.map { rowToUser(it) }) }
            } catch (e: Exception) {
                Log.e(TAG, "getReadyUsersDirect failed", e)
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun batchResetStatusParing(phones: List<String>, onComplete: (() -> Unit)?) {
        if (phones.isEmpty()) { onComplete?.invoke(); return }
        scope.launch {
            try {
                val placeholders = phones.joinToString(",") { "?" }
                val sql = "UPDATE users SET status_paring = 0 WHERE phone IN ($placeholders)" + roomFilter()
                val args = phones.map { textArg(it) } + roomArgs()
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { onComplete?.invoke() }
            } catch (e: Exception) {
                Log.e(TAG, "batchResetStatusParing failed", e)
                withContext(Dispatchers.Main) { onComplete?.invoke() }
            }
        }
    }

    override fun getActivePairedUsers(callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users WHERE current_partner != ''" + roomFilter()
                val rows = TursoClient.query(sql, roomArgs())
                withContext(Dispatchers.Main) { callback(rows.map { rowToUser(it) }) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun getUsersByStatus(status: String, callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users WHERE status = ?" + roomFilter()
                val args = mutableListOf(textArg(status)).apply { addAll(roomArgs()) }
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToUser(it) }) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun getUsersByRole(role: String, callback: (List<User>) -> Unit) {
        scope.launch {
            try {
                val sql = "SELECT $USER_COLS FROM users WHERE role = ?" + roomFilter()
                val args = mutableListOf(textArg(role)).apply { addAll(roomArgs()) }
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToUser(it) }) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    override fun updateStatusParing(phone: String, status: Boolean) {
        scope.launch {
            try {
                val sql = "UPDATE users SET status_paring = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(status), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun updateAccountBalance(phone: String, balance: Long) {
        scope.launch {
            try {
                val sql = "UPDATE users SET account_balance = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(balance), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun updateInsufficientBalance(phone: String, value: Boolean) {
        scope.launch {
            try {
                val sql = "UPDATE users SET insufficient_balance = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(value), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun updateDisconnected(phone: String, disconnected: Boolean) {
        scope.launch {
            try {
                val sql = "UPDATE users SET disconnected = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(disconnected), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun updateStatus(phone: String, ip: String) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val sql = "UPDATE users SET ip = ?, last_active = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(ip), intArg(now), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun updateSessionKey(phone: String, sessionKey: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val sql = "UPDATE users SET ip = ?, last_active = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(sessionKey), intArg(now), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                Log.e(TAG, "updateSessionKey failed for $phone", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun clearSessionKeyIfMatch(phone: String, expectedSessionKey: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val sql = "UPDATE users SET ip = '', last_active = ? WHERE phone = ? AND ip = ?" + roomFilter()
                val args = mutableListOf(intArg(now), textArg(phone), textArg(expectedSessionKey)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                Log.e(TAG, "clearSessionKeyIfMatch failed for $phone", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserRole(phone: String, newRole: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "UPDATE users SET role = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(newRole), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserHangupDelay(phone: String, delay: Int, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "UPDATE users SET hangup_delay_sec = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(delay), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserMaxHangupDelay(phone: String, delay: Int, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "UPDATE users SET max_hangup_delay_sec = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(delay), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserRecallDelay(phone: String, delay: Int, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "UPDATE users SET recall_delay_sec = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(delay), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserMaxRecallDelay(phone: String, delay: Int, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "UPDATE users SET max_recall_delay_sec = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(intArg(delay), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserCallMode(phone: String, mode: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "UPDATE users SET call_mode = ? WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(mode), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserAlwaysPairZeroBalance(phone: String, enabled: Boolean, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = if (enabled) {
                    "UPDATE users SET always_pair_zero_balance = 1, insufficient_balance = 0, status_paring = 1 WHERE phone = ?" + roomFilter()
                } else {
                    "UPDATE users SET always_pair_zero_balance = 0 WHERE phone = ?" + roomFilter()
                }
                val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserSettings(phone: String, hDelay: Int, rDelay: Int, maxHangup: Int, maxRecall: Int, alwaysPair: Boolean, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = if (alwaysPair) {
                    "UPDATE users SET hangup_delay_sec = ?, recall_delay_sec = ?, max_hangup_delay_sec = ?, max_recall_delay_sec = ?, always_pair_zero_balance = 1, insufficient_balance = 0, status_paring = 1 WHERE phone = ?" + roomFilter()
                } else {
                    "UPDATE users SET hangup_delay_sec = ?, recall_delay_sec = ?, max_hangup_delay_sec = ?, max_recall_delay_sec = ?, always_pair_zero_balance = 0 WHERE phone = ?" + roomFilter()
                }
                val args = mutableListOf(intArg(hDelay), intArg(rDelay), intArg(maxHangup), intArg(maxRecall), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                Log.e(TAG, "updateUserSettings failed", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun deleteUser(phone: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val sql = "DELETE FROM users WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    override fun updateUserStatus(phone: String, status: String, recallTimestamp: Long) {
        scope.launch {
            try {
                if (status == "calling") {
                    val sqlGet = "SELECT status, room_code, hangup_delay_sec, max_hangup_delay_sec, recall_delay_sec, max_recall_delay_sec FROM users WHERE phone = ?"
                    val row = TursoClient.query(sqlGet, listOf(textArg(phone))).firstOrNull()
                    if (row != null) {
                        val oldStatus = row["status"] as? String ?: ""
                        if (oldStatus == "idle" || oldStatus == "waiting_recall" || oldStatus.isBlank()) {
                            val rCode = row["room_code"] as? String ?: ""
                            val hBase = (row["hangup_delay_sec"] as? Long)?.toInt() ?: 0
                            val hMax = (row["max_hangup_delay_sec"] as? Long)?.toInt() ?: 0
                            val rBase = (row["recall_delay_sec"] as? Long)?.toInt() ?: 0
                            val rMax = (row["max_recall_delay_sec"] as? Long)?.toInt() ?: 0
                            if (rCode.isNotEmpty()) {
                                com.example.call.utils.RandomPoolUtil.forceNewDelaysSuspend(rCode, hBase, hMax, rBase, rMax)
                            }
                        }
                    }
                }

                val now = System.currentTimeMillis()
                val rt = if (recallTimestamp > 0L) recallTimestamp else 0L
                val sql = when (status) {
                    "waiting_recall" -> {
                        // Do NOT reset status_paring during waiting_recall:
                        // the health-check pipeline needs status_paring signals from both devices.
                        "UPDATE users SET status = ?, status_timestamp = ?, recall_timestamp = ? WHERE phone = ?" + roomFilter()
                    }
                    "idle" -> {
                        // Protect users who are already waiting for a scheduled recall:
                        // if recall_timestamp is still in the future, preserve their state.
                        // This prevents a concurrent pair's dissolvePair from killing an active recall.
                        "UPDATE users SET " +
                        "status = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN 'waiting_recall' ELSE ? END, " +
                        "status_timestamp = ?, recall_timestamp = ?, status_paring = 0 WHERE phone = ?" + roomFilter()
                    }
                    else -> {
                        "UPDATE users SET status = ?, status_timestamp = ?, recall_timestamp = ?, status_paring = 0 WHERE phone = ?" + roomFilter()
                    }
                }
                val args = mutableListOf(textArg(status), intArg(now), intArg(rt), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun markBidirectionalCompleted(phone: String) {
        scope.launch {
            try {
                val sql = "UPDATE users SET bidirectional_completed = 1 WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun resetBidirectionalCompleted(phone: String) {
        scope.launch {
            try {
                val sql = "UPDATE users SET bidirectional_completed = 0 WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun updateUserPair(phone: String, partner: String, role: String) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val sql = if (partner.isEmpty()) {
                    // Preserve "waiting_recall" status when dissolving a pair:
                    // a concurrent pair's dissolution must NOT reset the receiver's recall timer to idle.
                    "UPDATE users SET current_partner = '', pair_role = '', pair_timestamp = 0, status_timestamp = ?, " +
                    "status = CASE WHEN status = 'waiting_recall' THEN 'waiting_recall' ELSE 'idle' END, " +
                    "bidirectional_completed = 0 WHERE phone = ?" + roomFilter()
                } else {
                    "UPDATE users SET current_partner = ?, pair_role = ?, pair_timestamp = ?, status_timestamp = ? WHERE phone = ?" + roomFilter()
                }
                val args = if (partner.isEmpty()) {
                    mutableListOf(intArg(now), textArg(phone)).apply { addAll(roomArgs()) }
                } else {
                    mutableListOf(textArg(partner), textArg(role), intArg(now), intArg(now), textArg(phone)).apply { addAll(roomArgs()) }
                }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun tryReserveUsers(phones: List<String>, pairKey: String, callback: (Boolean, String?) -> Unit) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                for (phone in phones) {
                    val sql = "SELECT current_partner, reservation, reservation_ts FROM users WHERE phone = ?" + roomFilter()
                    val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                    val rows = TursoClient.query(sql, args)
                    val row = rows.firstOrNull()

                    if (row == null) {
                        withContext(Dispatchers.Main) { callback(false, "no_doc") }
                        return@launch
                    }
                    val currentPartner = row["current_partner"] as? String ?: ""
                    if (currentPartner.isNotEmpty()) {
                        withContext(Dispatchers.Main) { callback(false, "already_paired") }
                        return@launch
                    }
                    val reservation = row["reservation"] as? String ?: ""
                    val reservationTs = (row["reservation_ts"] as? Long) ?: 0L
                    if (reservation.isNotEmpty() && now - reservationTs < 60000L) {
                        withContext(Dispatchers.Main) { callback(false, "already_reserved") }
                        return@launch
                    }
                }

                for (phone in phones) {
                    val sql = "UPDATE users SET reservation = ?, reservation_ts = ? WHERE phone = ?" + roomFilter()
                    val args = mutableListOf(textArg(pairKey), intArg(now), textArg(phone)).apply { addAll(roomArgs()) }
                    TursoClient.execute(sql, args)
                }

                withContext(Dispatchers.Main) { callback(true, null) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false, e.message) }
            }
        }
    }

    override fun clearReservation(phone: String) {
        scope.launch {
            try {
                val sql = "UPDATE users SET reservation = '', reservation_ts = 0 WHERE phone = ?" + roomFilter()
                val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun tryReserveUsersCentralized(phones: List<String>, pairKey: String, callback: (Boolean, String?) -> Unit) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val reservationTtlMs = 120000L

                val existingRows = TursoClient.query(
                    "SELECT created_ts FROM reservations WHERE pair_key = ?" + if (hasRoomScope()) " AND room_code = ?" else "",
                    mutableListOf(textArg(pairKey)).apply { addAll(roomArgs()) }
                )

                if (existingRows.isNotEmpty()) {
                    val createdTs = (existingRows[0]["created_ts"] as? Long) ?: 0L
                    val age = now - createdTs
                    val isStale = createdTs <= 0L || age > reservationTtlMs
                    if (isStale) {
                        TursoClient.execute(
                            "DELETE FROM reservations WHERE pair_key = ?" + if (hasRoomScope()) " AND room_code = ?" else "",
                            mutableListOf(textArg(pairKey)).apply { addAll(roomArgs()) }
                        )
                    } else {
                        withContext(Dispatchers.Main) { callback(false, "reservation_exists_recent") }
                        return@launch
                    }
                }

                for (phone in phones) {
                    val sql = "SELECT current_partner FROM users WHERE phone = ?" + roomFilter()
                    val args = mutableListOf(textArg(phone)).apply { addAll(roomArgs()) }
                    val rows = TursoClient.query(sql, args)
                    val row = rows.firstOrNull()

                    if (row == null) {
                        withContext(Dispatchers.Main) { callback(false, "no_doc") }
                        return@launch
                    }
                    val currentPartner = row["current_partner"] as? String ?: ""
                    if (currentPartner.isNotEmpty()) {
                        withContext(Dispatchers.Main) { callback(false, "already_paired") }
                        return@launch
                    }
                }

                val phonesJson = phones.joinToString(",") { "\"$it\"" }
                TursoClient.execute(
                    "INSERT INTO reservations (pair_key, phones, room_code, created_ts) VALUES (?, ?, ?, ?)",
                    listOf(textArg(pairKey), textArg("[$phonesJson]"), textArg(roomCode), intArg(now))
                )

                withContext(Dispatchers.Main) { callback(true, null) }
            } catch (e: Exception) {
                Log.e(TAG, "tryReserveUsersCentralized failed", e)
                withContext(Dispatchers.Main) { callback(false, e.message) }
            }
        }
    }

    override fun clearReservationByPairKey(pairKey: String) {
        scope.launch {
            try {
                TursoClient.execute(
                    "DELETE FROM reservations WHERE pair_key = ?" + if (hasRoomScope()) " AND room_code = ?" else "",
                    mutableListOf(textArg(pairKey)).apply { addAll(roomArgs()) }
                )
            } catch (e: Exception) {
                Log.e(TAG, "clearReservationByPairKey failed", e)
            }
        }
    }

    override fun clearAutoPairingState(phone: String) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                // Robust protection for all pair-related fields during waiting_recall
                val sql = """UPDATE users SET 
                    current_partner = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN current_partner ELSE '' END,
                    pair_role = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN pair_role ELSE '' END,
                    pair_timestamp = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN pair_timestamp ELSE 0 END,
                    status = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN 'waiting_recall' ELSE 'idle' END,
                    status_timestamp = ?,
                    recall_timestamp = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN recall_timestamp ELSE 0 END,
                    reservation = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN reservation ELSE '' END,
                    reservation_ts = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN reservation_ts ELSE 0 END
                    WHERE phone = ?""" + roomFilter()
                
                val args = mutableListOf(intArg(now), textArg(phone)).apply { addAll(roomArgs()) }
                TursoClient.execute(sql, args)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun batchHangupAndClear(phones: List<String>) {
        if (phones.isEmpty()) return
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val placeholders = phones.joinToString(",") { "?" }
                // Preserve "waiting_recall" if the recall is still scheduled in the future.
                val sql = """UPDATE users SET current_partner = '', pair_role = '', pair_timestamp = 0,
                    status = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN 'waiting_recall' ELSE 'idle' END,
                    status_timestamp = ?,
                    recall_timestamp = CASE WHEN status = 'waiting_recall' AND recall_timestamp > $now THEN recall_timestamp ELSE 0 END,
                    reservation = '', reservation_ts = 0
                    WHERE phone IN ($placeholders)""" + roomFilter()
                val args = mutableListOf(intArg(now)) + phones.map { textArg(it) } + roomArgs()
                TursoClient.execute(sql, args)
            } catch (e: Exception) {
                Log.e(TAG, "batchHangupAndClear failed", e)
            }
        }
    }

    override fun resetAllPairingData(roomCode: String) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                // Bulk reset for all users in the room
                val sql = "UPDATE users SET current_partner = '', pair_role = '', pair_timestamp = 0, " +
                        "status = 'idle', status_timestamp = ?, recall_timestamp = 0, status_paring = 0, " +
                        "reservation = '', reservation_ts = 0 " +
                        "WHERE room_code = ? AND role = 'user'"
                TursoClient.execute(sql, listOf(intArg(now), textArg(roomCode)))
            } catch (e: Exception) {
                Log.e(TAG, "resetAllPairingData failed", e)
            }
        }
    }

    override fun resetGroupPairingData(groupId: String, roomCode: String) {
        if (groupId.isEmpty()) return
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                // Bulk reset for all users in the specific group
                val sql = "UPDATE users SET current_partner = '', pair_role = '', pair_timestamp = 0, " +
                        "status = 'idle', status_timestamp = ?, recall_timestamp = 0, status_paring = 0, " +
                        "reservation = '', reservation_ts = 0 " +
                        "WHERE group_id = ? AND room_code = ? AND role = 'user'"
                TursoClient.execute(sql, listOf(intArg(now), textArg(groupId), textArg(roomCode)))
            } catch (e: Exception) {
                Log.e(TAG, "resetGroupPairingData failed", e)
            }
        }
    }
}

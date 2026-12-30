package com.example.call.repository

import android.util.Log
import com.example.call.Constants
import com.example.call.TursoClient
import com.example.call.TursoClient.intArg
import com.example.call.TursoClient.textArg
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TursoSignalRepository {
    private val TAG = "TursoSignalRepo"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var signalListenerJob: Job? = null
    private val processedSignalIds = ConcurrentHashMap.newKeySet<String>()
    var roomCode: String = ""

    private suspend fun resolveRoomCodeForPhone(phone: String): String {
        if (roomCode.isNotEmpty()) return roomCode
        return try {
            val rows = TursoClient.query("SELECT room_code FROM users WHERE phone = ?", listOf(textArg(phone)))
            rows.firstOrNull()?.get("room_code") as? String ?: ""
        } catch (_: Exception) { "" }
    }

    fun sendCallSignal(toPhone: String, fromPhone: String, ip: String) {
        sendCustomSignal(toPhone, fromPhone, "call", ip)
    }

    fun sendCustomSignal(toPhone: String, fromPhone: String, type: String, ip: String? = null, target: String? = null) {
        scope.launch {
            try {
                val signalRoomCode = resolveRoomCodeForPhone(toPhone)
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    """INSERT INTO signals (id, phone, phone_id, room_code, "to", "from", from_ip, type, command_target, timestamp)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    listOf(
                        textArg(id), textArg(toPhone), textArg(toPhone), textArg(signalRoomCode),
                        textArg(toPhone), textArg(fromPhone), textArg(ip ?: ""),
                        textArg(type), textArg(target ?: ""), intArg(System.currentTimeMillis())
                    )
                )
                Log.d(TAG, "Signal $type sent to $toPhone")
            } catch (e: Exception) {
                Log.e(TAG, "sendCustomSignal failed", e)
            }
        }
    }

    fun listenForSignals(myPhone: String, onSignal: (String, String, String?, String?) -> Unit) {
        signalListenerJob?.cancel()
        processedSignalIds.clear()
        signalListenerJob = scope.launch {
            while (isActive) {
                try {
                    val roomFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                    val sql = """SELECT id, "from", from_ip, type, command_target, timestamp, room_code FROM signals WHERE "to" = ?$roomFilter ORDER BY timestamp ASC"""
                    val args = mutableListOf(textArg(myPhone))
                    if (roomCode.isNotEmpty()) args.add(textArg(roomCode))

                    val rows = TursoClient.query(sql, args)

                    for (row in rows) {
                        val signalId = row["id"] as? String ?: ""
                        val from = row["from"] as? String ?: ""
                        val fromIp = row["from_ip"] as? String ?: ""
                        val type = row["type"] as? String ?: ""
                        val commandTarget = row["command_target"] as? String
                        val timestamp = (row["timestamp"] as? Long) ?: 0L

                        val signalKey = signalId.ifEmpty {
                            listOf(row["to"], from, type, timestamp.toString()).joinToString("|")
                        }
                        if (!processedSignalIds.add(signalKey)) continue

                        if (type.isNotEmpty() && System.currentTimeMillis() - timestamp < 30000) {
                            withContext(Dispatchers.Main) {
                                onSignal(from, fromIp, type, commandTarget)
                            }
                        }

                        if (signalId.isNotEmpty()) {
                            try {
                                val signalRoom = row["room_code"] as? String ?: roomCode
                                val delSql = if (signalRoom.isNotEmpty()) {
                                    "DELETE FROM signals WHERE id = ? AND room_code = ?"
                                } else {
                                    "DELETE FROM signals WHERE id = ?"
                                }
                                val delArgs = mutableListOf(textArg(signalId))
                                if (signalRoom.isNotEmpty()) delArgs.add(textArg(signalRoom))
                                TursoClient.execute(delSql, delArgs)
                            } catch (_: Exception) { /* ignore */ }
                        }
                    }
                } catch (e: Exception) { /* ignore transient */ }
                delay(1500)
            }
        }
    }

    fun stopListening() {
        signalListenerJob?.cancel()
        signalListenerJob = null
        processedSignalIds.clear()
    }

    fun checkExistingLogin(phone: String, callback: (Boolean) -> Unit) {
        val loginResId = "${phone}_login_res"

        scope.launch {
            try {
                val roomFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val delSql = """DELETE FROM signals WHERE "to" = ? AND type = ?$roomFilter"""
                val delArgs = mutableListOf(textArg(loginResId), textArg(Constants.TYPE_LOGIN_RESPONSE))
                if (roomCode.isNotEmpty()) delArgs.add(textArg(roomCode))
                TursoClient.execute(delSql, delArgs)
            } catch (_: Exception) { /* ignore */ }
        }

        var responded = false
        scope.launch {
            val startTime = System.currentTimeMillis()
            while (isActive && !responded && System.currentTimeMillis() - startTime < 5000) {
                try {
                    val roomFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                    val sql = """SELECT id, type, timestamp FROM signals WHERE "to" = ?$roomFilter ORDER BY timestamp DESC LIMIT 1"""
                    val args = mutableListOf(textArg(loginResId))
                    if (roomCode.isNotEmpty()) args.add(textArg(roomCode))

                    val rows = TursoClient.query(sql, args)
                    val signal = rows.firstOrNull { (it["type"] as? String) == Constants.TYPE_LOGIN_RESPONSE }

                    if (signal != null) {
                        val ts = (signal["timestamp"] as? Long) ?: 0L
                        if (System.currentTimeMillis() - ts < 10000) {
                            responded = true
                            withContext(Dispatchers.Main) { callback(true) }
                            val signalId = signal["id"] as? String ?: ""
                            if (signalId.isNotEmpty()) {
                                try {
                                    TursoClient.execute("DELETE FROM signals WHERE id = ?", listOf(textArg(signalId)))
                                } catch (_: Exception) {}
                            }
                            return@launch
                        }
                    }
                } catch (_: Exception) { /* ignore */ }
                delay(500)
            }
            if (!responded) {
                responded = true
                withContext(Dispatchers.Main) { callback(false) }
            }
        }

        sendCustomSignal(phone, "LOGIN_CHECKER", Constants.TYPE_LOGIN_CHECK)
    }

    fun sendCallCommand(toPhone: String, targetPhone: String) {
        scope.launch {
            try {
                val signalRoomCode = resolveRoomCodeForPhone(toPhone)
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    """INSERT INTO signals (id, phone, phone_id, room_code, "to", "from", from_ip, type, command_target, timestamp)
                    VALUES (?, ?, ?, ?, ?, '', '', ?, ?, ?)""",
                    listOf(
                        textArg(id), textArg(toPhone), textArg(toPhone), textArg(signalRoomCode),
                        textArg(toPhone), textArg(Constants.TYPE_CALL_COMMAND),
                        textArg(targetPhone), intArg(System.currentTimeMillis())
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "sendCallCommand failed", e)
            }
        }
    }

    fun sendHangupCommand(toPhone: String) {
        scope.launch {
            try {
                val signalRoomCode = resolveRoomCodeForPhone(toPhone)
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    """INSERT INTO signals (id, phone, phone_id, room_code, "to", "from", from_ip, type, command_target, timestamp)
                    VALUES (?, ?, ?, ?, ?, '', '', ?, '', ?)""",
                    listOf(
                        textArg(id), textArg(toPhone), textArg(toPhone), textArg(signalRoomCode),
                        textArg(toPhone), textArg(Constants.TYPE_HANGUP_COMMAND),
                        intArg(System.currentTimeMillis())
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "sendHangupCommand failed", e)
            }
        }
    }

    fun sendCallTimeoutNotification(fromPhone: String, toPhone: String, message: String) {
        scope.launch {
            try {
                val notificationRoomCode = resolveRoomCodeForPhone(toPhone)
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    """INSERT INTO call_notifications (id, "from", "to", room_code, type, timestamp, message)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""",
                    listOf(
                        textArg(id), textArg(fromPhone), textArg(toPhone),
                        textArg(notificationRoomCode), textArg(Constants.TYPE_CALL_TIMEOUT_NOTIFICATION),
                        intArg(System.currentTimeMillis()), textArg(message)
                    )
                )
                Log.i(TAG, "Timeout notification sent")
            } catch (e: Exception) {
                Log.e(TAG, "sendCallTimeoutNotification failed", e)
            }
        }
    }

    fun listenForCallTimeoutNotifications(onNotification: (from: String, to: String, message: String, timestamp: Long, docId: String) -> Unit): DataListenerRegistration {
        var lastSeenTs = System.currentTimeMillis()
        val job = scope.launch {
            while (isActive) {
                try {
                    val roomFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                    val sql = """SELECT id, "from", "to", message, timestamp FROM call_notifications WHERE type = ? AND timestamp > ?$roomFilter ORDER BY timestamp ASC"""
                    val args = mutableListOf(textArg(Constants.TYPE_CALL_TIMEOUT_NOTIFICATION), intArg(lastSeenTs))
                    if (roomCode.isNotEmpty()) args.add(textArg(roomCode))

                    val rows = TursoClient.query(sql, args)

                    for (row in rows) {
                        val ts = (row["timestamp"] as? Long) ?: 0L
                        if (ts > lastSeenTs) lastSeenTs = ts
                        withContext(Dispatchers.Main) {
                            onNotification(
                                row["from"] as? String ?: "",
                                row["to"] as? String ?: "",
                                row["message"] as? String ?: "",
                                ts,
                                row["id"] as? String ?: ""
                            )
                        }
                    }
                } catch (e: Exception) { /* ignore */ }
                delay(3000)
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun deleteNotification(docId: String) {
        scope.launch {
            try {
                val roomFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val sql = "DELETE FROM call_notifications WHERE id = ?$roomFilter"
                val args = mutableListOf(textArg(docId))
                if (roomCode.isNotEmpty()) args.add(textArg(roomCode))
                TursoClient.execute(sql, args)
            } catch (e: Exception) {
                Log.e(TAG, "deleteNotification failed", e)
            }
        }
    }
}

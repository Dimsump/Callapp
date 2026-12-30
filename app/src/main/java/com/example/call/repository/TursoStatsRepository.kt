package com.example.call.repository

import android.util.Log
import com.example.call.TursoClient
import com.example.call.TursoClient.intArg
import com.example.call.TursoClient.textArg
import kotlinx.coroutines.*
import com.example.call.models.CallStat
import java.util.UUID

class TursoStatsRepository {
    private val TAG = "TursoStatsRepo"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    var roomCode: String = ""

    private fun rowToCallStat(row: Map<String, Any?>): CallStat {
        return CallStat(
            id = row["id"] as? String ?: "",
            from = row["from"] as? String ?: "",
            to = row["to"] as? String ?: "",
            startTs = (row["start_ts"] as? Long) ?: 0L,
            endTs = (row["end_ts"] as? Long) ?: 0L
        )
    }

    fun logCallStat(fromPhone: String, toPhone: String, startTs: Long, endTs: Long) {
        scope.launch {
            try {
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    """INSERT INTO stats (id, "from", "to", room_code, start_ts, end_ts) VALUES (?, ?, ?, ?, ?, ?)""",
                    listOf(textArg(id), textArg(fromPhone), textArg(toPhone), textArg(roomCode), intArg(startTs), intArg(endTs))
                )
                Log.i(TAG, "Logged call: $fromPhone -> $toPhone")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to log call", e)
            }
        }
    }

    private val STATS_COLS = """id, "from", "to", start_ts, end_ts"""

    fun getCallStats(callback: (List<CallStat>) -> Unit) {
        scope.launch {
            try {
                val sql = if (roomCode.isNotEmpty()) {
                    "SELECT $STATS_COLS FROM stats WHERE room_code = ? ORDER BY start_ts DESC"
                } else {
                    "SELECT $STATS_COLS FROM stats ORDER BY start_ts DESC"
                }
                val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToCallStat(it) }) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch call stats", e)
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    fun getCallStatsRange(fromTs: Long, toTs: Long, callback: (List<CallStat>) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val sql = "SELECT $STATS_COLS FROM stats WHERE start_ts >= ? AND start_ts <= ?${rcFilter} ORDER BY start_ts DESC"
                val args = mutableListOf(intArg(fromTs), intArg(toTs))
                if (roomCode.isNotEmpty()) args.add(textArg(roomCode))
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToCallStat(it) }) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch call stats range", e)
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    fun listenCallStats(onUpdate: (List<CallStat>) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val sql = if (roomCode.isNotEmpty()) {
                        "SELECT $STATS_COLS FROM stats WHERE room_code = ? ORDER BY start_ts DESC"
                    } else {
                        "SELECT $STATS_COLS FROM stats ORDER BY start_ts DESC"
                    }
                    val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                    val rows = TursoClient.query(sql, args)
                    withContext(Dispatchers.Main) { onUpdate(rows.map { rowToCallStat(it) }) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun listenCallStatsRange(fromTs: Long, toTs: Long, onUpdate: (List<CallStat>) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                    val sql = "SELECT $STATS_COLS FROM stats WHERE start_ts >= ? AND start_ts <= ?${rcFilter} ORDER BY start_ts DESC"
                    val args = mutableListOf(intArg(fromTs), intArg(toTs))
                    if (roomCode.isNotEmpty()) args.add(textArg(roomCode))
                    val rows = TursoClient.query(sql, args)
                    withContext(Dispatchers.Main) { onUpdate(rows.map { rowToCallStat(it) }) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun cleanOldCallStats(thresholdMs: Long) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val sql = "DELETE FROM stats WHERE start_ts < ?${rcFilter}"
                val args = mutableListOf(intArg(thresholdMs))
                if (roomCode.isNotEmpty()) args.add(textArg(roomCode))
                TursoClient.execute(sql, args)
                Log.i(TAG, "Cleaned old call stats before $thresholdMs")
            } catch (e: Exception) {
                Log.e(TAG, "Error cleaning old stats", e)
            }
        }
    }
}

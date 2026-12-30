package com.example.call.repository

import android.util.Log
import com.example.call.TursoClient
import com.example.call.TursoClient.intArg
import com.example.call.TursoClient.textArg
import com.example.call.models.Group
import kotlinx.coroutines.*
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

class TursoGroupRepository {
    private val TAG = "TursoGroupRepo"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    var roomCode: String = ""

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

    private fun rowToGroup(row: Map<String, Any?>): Group {
        val membersStr = row["members"] as? String ?: "[]"
        val members = try {
            json.decodeFromString<List<String>>(membersStr)
        } catch (_: Exception) { emptyList() }
        return Group(
            id = row["id"] as? String ?: "",
            name = row["name"] as? String ?: "",
            members = members,
            autoPairingEnabled = toBooleanValue(row["auto_pairing_enabled"]),
            nextPairingCheckTs = toLongValue(row["next_pairing_check_ts"]),
            roomCode = row["room_code"] as? String ?: ""
        )
    }

    fun createGroup(name: String, roomCode: String = "", callback: (Boolean, String?) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val sql = "SELECT phone FROM users WHERE role = 'user' AND group_id = ''$rcFilter"
                val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val ungrouped = TursoClient.query(sql, args)

                if (ungrouped.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        callback(false, "Không có người dùng chưa có nhóm để thêm, không thể tạo nhóm mới")
                    }
                    return@launch
                }

                val id = UUID.randomUUID().toString()
                TursoClient.execute(
                    "INSERT INTO groups (id, name, members, auto_pairing_enabled, next_pairing_check_ts, room_code) VALUES (?, ?, '[]', 0, 0, ?)",
                    listOf(textArg(id), textArg(name), textArg(roomCode))
                )
                withContext(Dispatchers.Main) { callback(true, null) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false, e.message) }
            }
        }
    }

    private val GROUP_COLS = "id, name, members, auto_pairing_enabled, next_pairing_check_ts, room_code"

    fun getAllGroups(roomCode: String = "", callback: (List<Group>) -> Unit) {
        scope.launch {
            try {
                val sql = if (roomCode.isNotEmpty()) {
                    "SELECT $GROUP_COLS FROM groups WHERE room_code = ? ORDER BY name ASC"
                } else {
                    "SELECT $GROUP_COLS FROM groups ORDER BY name ASC"
                }
                val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val rows = TursoClient.query(sql, args)
                withContext(Dispatchers.Main) { callback(rows.map { rowToGroup(it) }) }
            } catch (e: Exception) {
                Log.e(TAG, "getAllGroups failed", e)
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    fun listenAllGroups(roomCode: String = "", onUpdate: (List<Group>) -> Unit): DataListenerRegistration {
        val job = scope.launch {
            while (isActive) {
                try {
                    val sql = if (roomCode.isNotEmpty()) {
                        "SELECT $GROUP_COLS FROM groups WHERE room_code = ? ORDER BY name ASC"
                    } else {
                        "SELECT $GROUP_COLS FROM groups ORDER BY name ASC"
                    }
                    val args = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                    val rows = TursoClient.query(sql, args)
                    withContext(Dispatchers.Main) { onUpdate(rows.map { rowToGroup(it) }) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun deleteGroup(groupId: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()

                TursoClient.execute(
                    "UPDATE users SET group_id = '' WHERE group_id = ?$rcFilter",
                    mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                )
                TursoClient.execute(
                    "DELETE FROM groups WHERE id = ?$rcFilter",
                    mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                )
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                Log.e(TAG, "deleteGroup failed", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun addUserToGroup(phone: String, groupId: String, callback: (Boolean, String?) -> Unit) {
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()

                val userRows = TursoClient.query(
                    "SELECT group_id FROM users WHERE phone = ?$rcFilter",
                    mutableListOf(textArg(phone)).apply { addAll(rcArgs) }
                )
                if (userRows.isEmpty()) {
                    withContext(Dispatchers.Main) { callback(false, "Số điện thoại không tồn tại") }
                    return@launch
                }
                val currentGroup = userRows[0]["group_id"] as? String ?: ""
                if (currentGroup.isNotEmpty() && currentGroup != groupId) {
                    withContext(Dispatchers.Main) { callback(false, "Người dùng đã thuộc nhóm khác") }
                    return@launch
                }

                val groupRows = TursoClient.query(
                    "SELECT members FROM groups WHERE id = ?$rcFilter",
                    mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                )
                if (groupRows.isEmpty()) {
                    withContext(Dispatchers.Main) { callback(false, "Nhóm không tồn tại") }
                    return@launch
                }

                val membersStr = groupRows[0]["members"] as? String ?: "[]"
                val members = try {
                    json.decodeFromString<List<String>>(membersStr)
                } catch (_: Exception) { emptyList() }
                if (members.size >= 10) {
                    withContext(Dispatchers.Main) { callback(false, "Nhóm đã đầy (tối đa 10 người)") }
                    return@launch
                }
                if (phone in members) {
                    withContext(Dispatchers.Main) { callback(false, "Người dùng đã có trong nhóm") }
                    return@launch
                }

                val newMembers = members + phone
                val membersJson = json.encodeToString(ListSerializer(String.serializer()), newMembers)

                TursoClient.execute(
                    "UPDATE groups SET members = ? WHERE id = ?$rcFilter",
                    mutableListOf(textArg(membersJson), textArg(groupId)).apply { addAll(rcArgs) }
                )
                TursoClient.execute(
                    "UPDATE users SET group_id = ? WHERE phone = ?$rcFilter",
                    mutableListOf(textArg(groupId), textArg(phone)).apply { addAll(rcArgs) }
                )

                withContext(Dispatchers.Main) { callback(true, null) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false, e.message) }
            }
        }
    }

    fun removeUserFromGroup(phone: String, groupId: String, callback: (Boolean) -> Unit) {
        scope.launch {
            try {
                removeUserFromGroupDirect(phone, groupId)
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "UPDATE users SET group_id = '' WHERE phone = ?$rcFilter",
                    mutableListOf(textArg(phone)).apply { addAll(rcArgs) }
                )
                withContext(Dispatchers.Main) { callback(true) }
            } catch (e: Exception) {
                Log.e(TAG, "removeUserFromGroup failed", e)
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    /**
     * Removes a user's phone from a group's members list in DB directly.
     * Does NOT update the users table. Used for teardown/sync logic.
     */
    suspend fun removeUserFromGroupDirect(phone: String, groupId: String) {
        val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
        val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()

        val groupRows = TursoClient.query(
            "SELECT members FROM groups WHERE id = ?$rcFilter",
            mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
        )
        if (groupRows.isNotEmpty()) {
            val membersStr = groupRows[0]["members"] as? String ?: "[]"
            val currentMembers = try {
                json.decodeFromString<List<String>>(membersStr)
            } catch (_: Exception) { emptyList() }
            
            if (phone in currentMembers) {
                val newMembers = currentMembers.filter { it != phone }
                val membersJson = json.encodeToString(ListSerializer(String.serializer()), newMembers)
                TursoClient.execute(
                    "UPDATE groups SET members = ? WHERE id = ?$rcFilter",
                    mutableListOf(textArg(membersJson), textArg(groupId)).apply { addAll(rcArgs) }
                )
            }
        }
    }

    fun setGroupAutoPairingEnabled(groupId: String, enabled: Boolean) {
        if (groupId.isEmpty()) return
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "UPDATE groups SET auto_pairing_enabled = ? WHERE id = ?$rcFilter",
                    mutableListOf(intArg(enabled), textArg(groupId)).apply { addAll(rcArgs) }
                )
            } catch (e: Exception) {
                Log.e(TAG, "setGroupAutoPairingEnabled failed", e)
            }
        }
    }

    fun getGroupAutoPairingEnabled(groupId: String, callback: (Boolean) -> Unit) {
        if (groupId.isEmpty()) { callback(false); return }
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val rows = TursoClient.query(
                    "SELECT auto_pairing_enabled FROM groups WHERE id = ?$rcFilter",
                    mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                )
                val enabled = toBooleanValue(rows.firstOrNull()?.get("auto_pairing_enabled"))
                withContext(Dispatchers.Main) { callback(enabled) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(false) }
            }
        }
    }

    fun listenGroupAutoPairingEnabled(groupId: String, onUpdate: (Boolean) -> Unit): DataListenerRegistration {
        if (groupId.isEmpty()) return object : DataListenerRegistration { override fun remove() {} }
        val job = scope.launch {
            while (isActive) {
                try {
                    val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                    val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                    val rows = TursoClient.query(
                        "SELECT auto_pairing_enabled FROM groups WHERE id = ?$rcFilter",
                        mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                    )
                    val enabled = toBooleanValue(rows.firstOrNull()?.get("auto_pairing_enabled"))
                    withContext(Dispatchers.Main) { onUpdate(enabled) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun setGroupNextPairingCheckTs(groupId: String, ts: Long) {
        if (groupId.isEmpty()) return
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "UPDATE groups SET next_pairing_check_ts = ? WHERE id = ?$rcFilter",
                    mutableListOf(intArg(ts), textArg(groupId)).apply { addAll(rcArgs) }
                )
            } catch (e: Exception) {
                Log.e(TAG, "setGroupNextPairingCheckTs failed", e)
            }
        }
    }

    fun listenGroupNextPairingCheckTs(groupId: String, onUpdate: (Long) -> Unit): DataListenerRegistration {
        if (groupId.isEmpty()) return object : DataListenerRegistration { override fun remove() {} }
        val job = scope.launch {
            while (isActive) {
                try {
                    val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                    val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                    val rows = TursoClient.query(
                        "SELECT next_pairing_check_ts FROM groups WHERE id = ?$rcFilter",
                        mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                    )
                    val ts = toLongValue(rows.firstOrNull()?.get("next_pairing_check_ts"))
                    withContext(Dispatchers.Main) { onUpdate(ts) }
                } catch (e: Exception) { /* ignore */ }
                TursoClient.delayPolling()
            }
        }
        return object : DataListenerRegistration { override fun remove() { job.cancel() } }
    }

    fun getGroupHistory(groupId: String, callback: (List<String>) -> Unit) {
        if (groupId.isEmpty()) { callback(emptyList()); return }
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                val rows = TursoClient.query(
                    "SELECT pair_key FROM pairing_history WHERE scope_type = 'group' AND scope_id = ?$rcFilter",
                    mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                )
                val pairKeys = rows.mapNotNull { it["pair_key"] as? String }
                withContext(Dispatchers.Main) { callback(pairKeys) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { callback(emptyList()) }
            }
        }
    }

    fun addToGroupHistory(groupId: String, pairKey: String) {
        if (groupId.isEmpty()) return
        scope.launch {
            try {
                val id = UUID.randomUUID().toString().replace("-", "").take(32)
                TursoClient.execute(
                    "INSERT INTO pairing_history (id, scope_type, scope_id, room_code, pair_key, created_at) VALUES (?, 'group', ?, ?, ?, ?)",
                    listOf(textArg(id), textArg(groupId), textArg(roomCode), textArg(pairKey), intArg(System.currentTimeMillis()))
                )
            } catch (e: Exception) {
                Log.e(TAG, "addToGroupHistory failed", e)
            }
        }
    }

    fun resetGroupHistory(groupId: String) {
        if (groupId.isEmpty()) return
        scope.launch {
            try {
                val rcFilter = if (roomCode.isNotEmpty()) " AND room_code = ?" else ""
                val rcArgs = if (roomCode.isNotEmpty()) listOf(textArg(roomCode)) else emptyList()
                TursoClient.execute(
                    "DELETE FROM pairing_history WHERE scope_type = 'group' AND scope_id = ?$rcFilter",
                    mutableListOf(textArg(groupId)).apply { addAll(rcArgs) }
                )
            } catch (e: Exception) {
                Log.e(TAG, "resetGroupHistory failed", e)
            }
        }
    }
}

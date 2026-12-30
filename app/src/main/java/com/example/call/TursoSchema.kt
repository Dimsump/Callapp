package com.example.call

import android.util.Log
import kotlinx.coroutines.delay

object TursoSchema {
    private const val TAG = "TursoSchema"
    private var initialized = false
    private const val MAX_RETRIES = 3
    private const val RETRY_DELAY_MS = 1000L

    suspend fun initialize() {
        if (initialized) return
        try {
            // Break schema initialization into smaller batches to avoid timeout
            initializeTableBatch1()
            initializeTableBatch2()
            initializeIndexesAndData()
            initialized = true
            Log.i(TAG, "Turso schema initialized successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize Turso schema", e)
            initialized = false // Allow retry on next attempt
        }
    }

    private suspend fun initializeTableBatch1() {
        val noArgs = emptyList<TursoClient.TursoValue>()
        val statements: List<Pair<String, List<TursoClient.TursoValue>>> = listOf(
            """CREATE TABLE IF NOT EXISTS users (
                    phone TEXT PRIMARY KEY,
                    role TEXT DEFAULT 'user' NOT NULL,
                    ip TEXT DEFAULT '',
                    last_active INTEGER DEFAULT 0,
                    hangup_delay_sec INTEGER DEFAULT 10,
                    recall_delay_sec INTEGER DEFAULT 7,
                    max_hangup_delay_sec INTEGER DEFAULT 0,
                    max_recall_delay_sec INTEGER DEFAULT 0,
                    group_id TEXT DEFAULT '',
                    current_partner TEXT DEFAULT '',
                    pair_role TEXT DEFAULT '',
                    call_mode TEXT DEFAULT 'bidirectional',
                    pair_timestamp INTEGER DEFAULT 0,
                    status TEXT DEFAULT 'idle',
                    recall_timestamp INTEGER DEFAULT 0,
                    bidirectional_completed TEXT DEFAULT 'false',
                    status_timestamp INTEGER DEFAULT 0,
                    status_paring TEXT DEFAULT 'false',
                    disconnected TEXT DEFAULT 'false',
                    account_balance INTEGER DEFAULT -1,
                    insufficient_balance TEXT DEFAULT 'false',
                    always_pair_zero_balance TEXT DEFAULT 'false',
                    reservation TEXT DEFAULT '',
                    reservation_ts INTEGER DEFAULT 0,
                    room_code TEXT DEFAULT '',
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    updated_at TEXT DEFAULT CURRENT_TIMESTAMP
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS signals (
                    id TEXT PRIMARY KEY DEFAULT (lower(hex(randomblob(16)))),
                    phone TEXT DEFAULT '',
                    phone_id TEXT DEFAULT '',
                    room_code TEXT DEFAULT '',
                    "to" TEXT DEFAULT '',
                    "from" TEXT DEFAULT '',
                    from_ip TEXT DEFAULT '',
                    type TEXT DEFAULT '',
                    command_target TEXT,
                    timestamp INTEGER DEFAULT 0,
                    created_at INTEGER DEFAULT (strftime('%s', 'now')),
                    updated_at INTEGER DEFAULT (strftime('%s', 'now'))
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS call_notifications (
                    id TEXT PRIMARY KEY DEFAULT (lower(hex(randomblob(16)))),
                    "from" TEXT DEFAULT '',
                    "to" TEXT DEFAULT '',
                    room_code TEXT DEFAULT '',
                    type TEXT DEFAULT '',
                    timestamp INTEGER DEFAULT 0,
                    message TEXT DEFAULT ''
                )""" to noArgs
        )
        executeWithRetry(statements, "Batch1: Users/Signals/Notifications")
    }

    private suspend fun initializeTableBatch2() {
        val noArgs = emptyList<TursoClient.TursoValue>()
        val statements: List<Pair<String, List<TursoClient.TursoValue>>> = listOf(
            """CREATE TABLE IF NOT EXISTS groups (
                    id TEXT PRIMARY KEY,
                    name TEXT DEFAULT '',
                    members TEXT DEFAULT '[]',
                    auto_pairing_enabled INTEGER DEFAULT 0,
                    next_pairing_check_ts INTEGER DEFAULT 0,
                    room_code TEXT DEFAULT '',
                    created_at INTEGER DEFAULT (strftime('%s', 'now')),
                    updated_at INTEGER DEFAULT (strftime('%s', 'now'))
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS stats (
                    id TEXT PRIMARY KEY DEFAULT (lower(hex(randomblob(16)))),
                    "from" TEXT DEFAULT '',
                    "to" TEXT DEFAULT '',
                    room_code TEXT DEFAULT '',
                    start_ts INTEGER DEFAULT 0,
                    end_ts INTEGER DEFAULT 0,
                    created_at INTEGER DEFAULT (strftime('%s', 'now')),
                    updated_at INTEGER DEFAULT (strftime('%s', 'now'))
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS global_config (
                    room_code TEXT PRIMARY KEY,
                    enabled INTEGER DEFAULT 0,
                    next_pairing_check_ts INTEGER DEFAULT 0,
                    controller_id TEXT DEFAULT '',
                    controller_ts INTEGER DEFAULT 0,
                    test_mode INTEGER DEFAULT 0,
                    default_hangup_delay_sec INTEGER DEFAULT 10,
                    default_recall_delay_sec INTEGER DEFAULT 7,
                    default_max_hangup_delay_sec INTEGER DEFAULT 0,
                    default_max_recall_delay_sec INTEGER DEFAULT 0,
                    master_auto_call_enabled INTEGER DEFAULT 0
                )""" to noArgs
        )
        executeWithRetry(statements, "Batch2: Groups/Stats/Config")
    }

    private suspend fun initializeIndexesAndData() {
        val noArgs = emptyList<TursoClient.TursoValue>()
        val statements: List<Pair<String, List<TursoClient.TursoValue>>> = listOf(
            """CREATE TABLE IF NOT EXISTS auto_pairing (
                    id TEXT PRIMARY KEY,
                    enabled INTEGER DEFAULT 0,
                    next_pairing_check_ts INTEGER DEFAULT 0,
                    controller_id TEXT DEFAULT '',
                    controller_ts INTEGER DEFAULT 0,
                    test_mode INTEGER DEFAULT 0,
                    room_code TEXT DEFAULT ''
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS auto_call_schedules (
                    id TEXT PRIMARY KEY,
                    room_code TEXT DEFAULT '',
                    start_time TEXT DEFAULT '',
                    end_time TEXT DEFAULT '',
                    scope TEXT DEFAULT 'system',
                    target_group_id TEXT DEFAULT '',
                    schedule_enabled INTEGER DEFAULT 0,
                    enabled INTEGER DEFAULT 0,
                    days_of_week TEXT DEFAULT '',
                    run_on_date TEXT DEFAULT '',
                    last_updated INTEGER DEFAULT 0
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS reservations (
                    pair_key TEXT PRIMARY KEY,
                    phones TEXT DEFAULT '[]',
                    room_code TEXT DEFAULT '',
                    created_ts INTEGER DEFAULT 0
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS pairing_history (
                    id TEXT PRIMARY KEY DEFAULT (lower(hex(randomblob(16)))),
                    scope_type TEXT DEFAULT 'global',
                    scope_id TEXT DEFAULT '',
                    room_code TEXT DEFAULT '',
                    pair_key TEXT DEFAULT '',
                    created_at INTEGER DEFAULT 0
                )""" to noArgs,

            """CREATE TABLE IF NOT EXISTS shared_random_pool (
                    room_code TEXT PRIMARY KEY,
                    random_hangup_delay_sec TEXT DEFAULT '',
                    random_recall_delay_sec TEXT DEFAULT '',
                    used_values_hangup TEXT DEFAULT '',
                    used_values_recall TEXT DEFAULT '',
                    list_users TEXT DEFAULT '',
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    updated_at TEXT DEFAULT CURRENT_TIMESTAMP
                )""" to noArgs
        )
        executeWithRetry(statements, "Batch3: AutoPairing/Schedules/Reservations/History/SharedRandomPool")

        // Indexes in final batch
        val indexStatements: List<Pair<String, List<TursoClient.TursoValue>>> = listOf(
            "CREATE INDEX IF NOT EXISTS idx_notifications_room_to ON call_notifications (room_code, \"to\")" to noArgs,
            "CREATE INDEX IF NOT EXISTS idx_groups_room_update ON groups (room_code, updated_at)" to noArgs,
            "CREATE INDEX IF NOT EXISTS idx_schedules_room_update ON auto_call_schedules (room_code, last_updated)" to noArgs,
            "CREATE INDEX IF NOT EXISTS idx_stats_room_start ON stats (room_code, start_ts)" to noArgs,
            "CREATE INDEX IF NOT EXISTS idx_signals_ts ON signals (timestamp)" to noArgs,
            "CREATE INDEX IF NOT EXISTS idx_signals_to_room ON signals (\"to\", room_code)" to noArgs,
            "CREATE INDEX IF NOT EXISTS idx_shared_random_pool_room ON shared_random_pool (room_code)" to noArgs,
            "INSERT OR IGNORE INTO auto_pairing (id) VALUES ('global')" to noArgs
        )
        executeWithRetry(indexStatements, "Batch4: Indexes and Initial Data")
    }

    private suspend fun executeWithRetry(
        statements: List<Pair<String, List<TursoClient.TursoValue>>>,
        batchName: String
    ) {
        var lastError: Exception? = null
        for (attempt in 1..MAX_RETRIES) {
            try {
                Log.d(TAG, "Executing $batchName (attempt $attempt/$MAX_RETRIES)")
                TursoClient.executeBatch(statements)
                Log.d(TAG, "$batchName completed successfully")
                return
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "$batchName failed on attempt $attempt: ${e.message}")
                if (attempt < MAX_RETRIES) {
                    kotlinx.coroutines.delay(RETRY_DELAY_MS * attempt) // Exponential backoff
                }
            }
        }
        throw lastError ?: Exception("Failed to execute $batchName after $MAX_RETRIES attempts")
    }
}

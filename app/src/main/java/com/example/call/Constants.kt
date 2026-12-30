package com.example.call

object Constants {
    const val PREFS_AUTH = "auth"

    val TURSO_URL = BuildConfig.TURSO_URL
    val TURSO_AUTH_TOKEN = BuildConfig.TURSO_AUTH_TOKEN

    // Auth Prefs Keys
    const val KEY_LOGGED_IN = "logged_in"
    const val KEY_PHONE = "phone"
    const val KEY_IS_OUTGOING_CALL = "is_outgoing_call"
    const val KEY_PENDING_CALL_FROM = "pending_call_from"
    const val KEY_PENDING_CALL_TS = "pending_call_ts"
    const val KEY_AUTO_HANGUP_TS = "auto_hangup_ts"
    const val KEY_KNOWN_PEERS = "known_peers"
    const val KEY_ROLE = "role"
    const val KEY_HANGUP_DELAY_SEC = "hangup_delay_sec"
    const val KEY_RECALL_DELAY_SEC = "recall_delay_sec"
    const val KEY_MAX_HANGUP_DELAY_SEC = "max_hangup_delay_sec"
    const val KEY_MAX_RECALL_DELAY_SEC = "max_recall_delay_sec"
    const val KEY_DETECTED_PHONE = "detected_phone"
    const val KEY_BACKGROUND_ALLOWED = "background_allowed"
    const val KEY_SESSION_KEY = "session_key"

    // Default values
    const val DEFAULT_HANGUP_DELAY_SEC = 10
    const val DEFAULT_RECALL_DELAY_SEC = 7
    const val RINGING_TIMEOUT_SEC = 25

    const val TYPE_CALL_COMMAND = "call_command"
    const val TYPE_HANGUP_COMMAND = "hangup_command"
    const val TYPE_LOGIN_CHECK = "login_check"
    const val TYPE_LOGIN_RESPONSE = "login_response"
    const val TYPE_CALL_TIMEOUT_NOTIFICATION = "call_timeout_notification"
    const val TYPE_STATUS_CHECK = "status_check"
    const val TYPE_CANCEL_CHECK = "cancel_check"
    const val TYPE_BALANCE_CHECK = "balance_check"
    const val ACTION_ZERO_BALANCE_USERS = "com.example.call.ACTION_ZERO_BALANCE_USERS"
    const val EXTRA_ZERO_BALANCE_PHONES = "extra_zero_balance_phones"
    const val ACTION_ZERO_BALANCE_USERS_DONE = "com.example.call.ACTION_ZERO_BALANCE_USERS_DONE"
    const val KEY_TEST_MODE = "test_mode"

    // Controller - the device that manages pairing logic
    const val KEY_CONTROLLER_ID = "controller_id"
    const val KEY_CONTROLLER_TS = "controller_ts"
    const val CONTROLLER_TIMEOUT_MS = 180000L

    const val MAX_CONCURRENT_PAIRS = 4

    const val BLOCK_SAME_CARRIER = true
    const val SAME_CARRIER_ALLOW_PERCENT = 20

    // Call Mode constants
    const val KEY_CALL_MODE = "call_mode"
    const val CALL_MODE_BIDIRECTIONAL = "bidirectional"
    const val CALL_MODE_CALL_ONLY = "call_only"
    const val CALL_MODE_RECEIVE_ONLY = "receive_only"
    const val KEY_ALWAYS_PAIR_ZERO_BALANCE = "always_pair_zero_balance"

    const val ACTION_OFFLINE_CHECK_STARTED = "com.example.call.admin.ACTION_OFFLINE_CHECK_STARTED"
    const val EXTRA_CHECK_SCOPE = "extra_check_scope"
    const val EXTRA_CHECK_GROUP_ID = "extra_check_group_id"
    const val OFFLINE_CHECK_DURATION_MS = 25000L

    // Room Code - 4-digit code linking users to their admin
    const val KEY_ROOM_CODE = "room_code"
    const val ROOM_CODE_LENGTH = 4
    const val ACTION_NETWORK_LOST_IMMEDIATE = "com.example.call.ACTION_NETWORK_LOST_IMMEDIATE"

    const val MIN_BALANCE_THRESHOLD = 1000L
}

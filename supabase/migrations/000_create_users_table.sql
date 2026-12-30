-- Migration: Create users table
-- Matches Firestore collection "users" with exact same field names used by app

CREATE TABLE IF NOT EXISTS users (
    phone TEXT PRIMARY KEY,
    role TEXT NOT NULL DEFAULT 'user',
    ip TEXT DEFAULT '',
    last_active BIGINT DEFAULT 0,
    hangup_delay_sec INT DEFAULT 10,
    recall_delay_sec INT DEFAULT 7,
    max_hangup_delay_sec INT DEFAULT 0,
    max_recall_delay_sec INT DEFAULT 0,
    group_id TEXT DEFAULT '',
    current_partner TEXT DEFAULT '',
    pair_role TEXT DEFAULT '',
    call_mode TEXT DEFAULT 'bidirectional',
    pair_timestamp BIGINT DEFAULT 0,
    status TEXT DEFAULT 'idle',
    recall_timestamp BIGINT DEFAULT 0,
    bidirectional_completed BOOLEAN DEFAULT FALSE,
    status_timestamp BIGINT DEFAULT 0,
    status_paring BOOLEAN DEFAULT FALSE,
    disconnected BOOLEAN DEFAULT FALSE,
    account_balance BIGINT DEFAULT -1,
    insufficient_balance BOOLEAN DEFAULT FALSE,
    always_pair_zero_balance BOOLEAN DEFAULT FALSE,
    reservation TEXT DEFAULT '',
    reservation_ts BIGINT DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_users_group_id ON users (group_id);
CREATE INDEX IF NOT EXISTS idx_users_role ON users (role);
CREATE INDEX IF NOT EXISTS idx_users_status ON users (status);

ALTER TABLE users ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_policies
        WHERE schemaname = 'public'
          AND tablename = 'users'
          AND policyname = 'Allow all access to users'
    ) THEN
        CREATE POLICY "Allow all access to users" ON users FOR ALL USING (true) WITH CHECK (true);
    END IF;
END $$;

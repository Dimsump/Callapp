-- Self-contained combined schema for CallApp Supabase database
-- This file inlines all migration SQL and policy SQL so it can be run as a single script
-- Usage:
-- psql "postgresql://<user>:<pass>@<host>:<port>/<db>" -f create_full_schema_inlined.sql

-- NOTE: This file is compatible with Supabase SQL editor (no psql meta-commands).
-- If running via `psql` CLI you can re-add psql meta-commands locally.

-- Extensions
-- `pgcrypto` is required for `gen_random_uuid()`; creating extensions may require elevated privileges in hosted DBs.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- ==================================================
-- migrations/000_create_users_table.sql
-- ==================================================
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

-- ==================================================
-- migrations/001_create_groups_table.sql
-- ==================================================
-- Migration: Create groups table
-- Matches Firestore collection "groups" with exact same field names

CREATE TABLE IF NOT EXISTS groups (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL DEFAULT '',
    members TEXT[] DEFAULT '{}',
    auto_pairing_enabled BOOLEAN DEFAULT FALSE,
    next_pairing_check_ts BIGINT DEFAULT 0,
    pairing_history TEXT[] DEFAULT '{}'
);

ALTER TABLE groups ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to groups" ON groups FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/002_create_signals_table.sql
-- ==================================================
-- Migration: Create signals table
-- Matches Firestore collection "signals" with exact same field names

CREATE TABLE IF NOT EXISTS signals (
    phone TEXT PRIMARY KEY NOT NULL,
    "to" TEXT DEFAULT '',
    "from" TEXT DEFAULT '',
    from_ip TEXT DEFAULT '',
    type TEXT DEFAULT '',
    command_target TEXT,
    "timestamp" BIGINT DEFAULT 0
);

ALTER TABLE signals ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to signals" ON signals FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/003_create_stats_table.sql
-- ==================================================
-- Migration: Create stats table (call statistics)

CREATE TABLE IF NOT EXISTS stats (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    "from" TEXT NOT NULL DEFAULT '',
    "to" TEXT NOT NULL DEFAULT '',
    start_ts BIGINT DEFAULT 0,
    end_ts BIGINT DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_stats_start_ts ON stats (start_ts DESC);

ALTER TABLE stats ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to stats" ON stats FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/004_create_global_config_table.sql
-- ==================================================
-- Migration: Create global_config table

CREATE TABLE IF NOT EXISTS global_config (
    doc_id TEXT PRIMARY KEY,
    default_hangup_delay_sec INT DEFAULT 10,
    default_recall_delay_sec INT DEFAULT 7,
    default_max_hangup_delay_sec INT DEFAULT 0,
    default_max_recall_delay_sec INT DEFAULT 0,
    enabled BOOLEAN DEFAULT FALSE,
    next_pairing_check_ts BIGINT DEFAULT 0,
    controller_id TEXT DEFAULT '',
    controller_ts BIGINT DEFAULT 0,
    history TEXT[] DEFAULT '{}',
    test_mode BOOLEAN DEFAULT FALSE,
    start_time TEXT DEFAULT '',
    end_time TEXT DEFAULT '',
    scope TEXT DEFAULT 'system',
    target_group_id TEXT DEFAULT '',
    last_updated BIGINT DEFAULT 0
);

INSERT INTO global_config (doc_id) VALUES ('defaults') ON CONFLICT DO NOTHING;
INSERT INTO global_config (doc_id) VALUES ('auto_pairing') ON CONFLICT DO NOTHING;
INSERT INTO global_config (doc_id) VALUES ('master_auto_call') ON CONFLICT DO NOTHING;

ALTER TABLE global_config ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to global_config" ON global_config FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/005_create_reservations_table.sql
-- ==================================================
CREATE TABLE IF NOT EXISTS reservations (
    pair_key TEXT PRIMARY KEY,
    phones TEXT[] DEFAULT '{}',
    created_ts BIGINT DEFAULT 0
);

ALTER TABLE reservations ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to reservations" ON reservations FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/006_create_call_notifications_table.sql
-- ==================================================
CREATE TABLE IF NOT EXISTS call_notifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    "from" TEXT DEFAULT '',
    "to" TEXT DEFAULT '',
    type TEXT DEFAULT '',
    "timestamp" BIGINT DEFAULT 0,
    message TEXT DEFAULT ''
);

ALTER TABLE call_notifications ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to call_notifications" ON call_notifications FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/007_fix_signals_table_phone_id.sql
-- ==================================================
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'signals' AND column_name = 'phone_id'
    ) THEN
        ALTER TABLE signals ADD COLUMN phone_id TEXT;
    END IF;
END $$;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.table_constraints
        WHERE table_name = 'signals' AND constraint_type = 'PRIMARY KEY'
    ) THEN
        EXECUTE 'ALTER TABLE signals DROP CONSTRAINT ' ||
            (SELECT constraint_name FROM information_schema.table_constraints
             WHERE table_name = 'signals' AND constraint_type = 'PRIMARY KEY');
    END IF;

    ALTER TABLE signals ADD PRIMARY KEY (phone_id);
EXCEPTION
    WHEN others THEN
        RAISE NOTICE 'Could not modify primary key: %', SQLERRM;
END $$;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'to') THEN
        ALTER TABLE signals ADD COLUMN "to" TEXT DEFAULT '';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'from') THEN
        ALTER TABLE signals ADD COLUMN "from" TEXT DEFAULT '';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'from_ip') THEN
        ALTER TABLE signals ADD COLUMN from_ip TEXT DEFAULT '';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'type') THEN
        ALTER TABLE signals ADD COLUMN type TEXT DEFAULT '';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'command_target') THEN
        ALTER TABLE signals ADD COLUMN command_target TEXT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'timestamp') THEN
        ALTER TABLE signals ADD COLUMN "timestamp" BIGINT DEFAULT 0;
    END IF;
END $$;

-- ==================================================
-- migrations/007_fix_users_schema_compat.sql
-- ==================================================
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'public'
          AND table_name = 'users'
    ) THEN
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'hangup_delay'
        ) AND NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'hangup_delay_sec'
        ) THEN
            ALTER TABLE users RENAME COLUMN hangup_delay TO hangup_delay_sec;
        END IF;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'recall_delay'
        ) AND NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'recall_delay_sec'
        ) THEN
            ALTER TABLE users RENAME COLUMN recall_delay TO recall_delay_sec;
        END IF;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'max_hangup_delay'
        ) AND NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'max_hangup_delay_sec'
        ) THEN
            ALTER TABLE users RENAME COLUMN max_hangup_delay TO max_hangup_delay_sec;
        END IF;

        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'max_recall_delay'
        ) AND NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'max_recall_delay_sec'
        ) THEN
            ALTER TABLE users RENAME COLUMN max_recall_delay TO max_recall_delay_sec;
        END IF;

        ALTER TABLE users ADD COLUMN IF NOT EXISTS ip TEXT DEFAULT '';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS last_active BIGINT DEFAULT 0;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS hangup_delay_sec INT DEFAULT 10;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS recall_delay_sec INT DEFAULT 7;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS max_hangup_delay_sec INT DEFAULT 0;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS max_recall_delay_sec INT DEFAULT 0;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS group_id TEXT DEFAULT '';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS current_partner TEXT DEFAULT '';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS pair_role TEXT DEFAULT '';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS call_mode TEXT DEFAULT 'bidirectional';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS pair_timestamp BIGINT DEFAULT 0;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS status TEXT DEFAULT 'idle';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS recall_timestamp BIGINT DEFAULT 0;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS bidirectional_completed BOOLEAN DEFAULT FALSE;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS status_timestamp BIGINT DEFAULT 0;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS status_paring BOOLEAN DEFAULT FALSE;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS disconnected BOOLEAN DEFAULT FALSE;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS account_balance BIGINT DEFAULT -1;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS insufficient_balance BOOLEAN DEFAULT FALSE;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS always_pair_zero_balance BOOLEAN DEFAULT FALSE;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS reservation TEXT DEFAULT '';
        ALTER TABLE users ADD COLUMN IF NOT EXISTS reservation_ts BIGINT DEFAULT 0;
    END IF;
END $$;

-- ==================================================
-- migrations/008_cleanup_signals_phone_id.sql
-- ==================================================
UPDATE signals SET phone = phone_id WHERE phone IS NULL OR phone = '';

-- ==================================================
-- migrations/009_create_auto_pairing_table.sql
-- ==================================================
CREATE TABLE IF NOT EXISTS auto_pairing (
    id TEXT PRIMARY KEY DEFAULT 'global',
    enabled BOOLEAN DEFAULT FALSE,
    next_pairing_check_ts BIGINT DEFAULT 0,
    controller_id TEXT DEFAULT '',
    controller_ts BIGINT DEFAULT 0,
    test_mode BOOLEAN DEFAULT FALSE
);

INSERT INTO auto_pairing (id) VALUES ('global') ON CONFLICT DO NOTHING;

ALTER TABLE auto_pairing ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to auto_pairing" ON auto_pairing FOR ALL USING (true) WITH CHECK (true);

-- ==================================================
-- migrations/010_create_pairing_history_table.sql
-- ==================================================
CREATE TABLE IF NOT EXISTS pairing_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope_type TEXT NOT NULL DEFAULT 'global',
    scope_id TEXT NOT NULL DEFAULT '',
    pair_key TEXT NOT NULL,
    created_at BIGINT DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_pairing_history_scope ON pairing_history (scope_type, scope_id);

ALTER TABLE pairing_history ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_policies
        WHERE schemaname = 'public'
          AND tablename = 'pairing_history'
          AND policyname = 'Allow all access to pairing_history'
    ) THEN
        CREATE POLICY "Allow all access to pairing_history"
        ON pairing_history
        FOR ALL
        USING (true)
        WITH CHECK (true);
    END IF;
END $$;

GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE pairing_history TO anon, authenticated;

-- ==================================================
-- migrations/011_cleanup_global_config.sql
-- ==================================================
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM global_config WHERE doc_id = 'auto_pairing') THEN
        INSERT INTO auto_pairing (id, enabled, next_pairing_check_ts, controller_id, controller_ts, test_mode)
        VALUES (
            'global',
            COALESCE((SELECT enabled FROM global_config WHERE doc_id = 'auto_pairing'), FALSE),
            COALESCE((SELECT next_pairing_check_ts FROM global_config WHERE doc_id = 'auto_pairing'), 0),
            COALESCE((SELECT controller_id FROM global_config WHERE doc_id = 'auto_pairing'), ''),
            COALESCE((SELECT controller_ts FROM global_config WHERE doc_id = 'auto_pairing'), 0),
            COALESCE((SELECT test_mode FROM global_config WHERE doc_id = 'auto_pairing'), FALSE)
        )
        ON CONFLICT (id) DO UPDATE SET
            enabled = EXCLUDED.enabled,
            next_pairing_check_ts = EXCLUDED.next_pairing_check_ts,
            controller_id = EXCLUDED.controller_id,
            controller_ts = EXCLUDED.controller_ts,
            test_mode = EXCLUDED.test_mode;

        DELETE FROM global_config WHERE doc_id = 'auto_pairing';
    END IF;
END $$;

ALTER TABLE global_config DROP COLUMN IF EXISTS next_pairing_check_ts;
ALTER TABLE global_config DROP COLUMN IF EXISTS controller_id;
ALTER TABLE global_config DROP COLUMN IF EXISTS controller_ts;
ALTER TABLE global_config DROP COLUMN IF EXISTS history;
ALTER TABLE global_config DROP COLUMN IF EXISTS test_mode;

-- ==================================================
-- migrations/012_remove_groups_pairing_history.sql
-- ==================================================
DO $$
DECLARE
    grp RECORD;
    pk TEXT;
    col_type TEXT;
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'groups' AND column_name = 'pairing_history'
    ) THEN
        SELECT data_type INTO col_type
        FROM information_schema.columns
        WHERE table_name = 'groups' AND column_name = 'pairing_history'
        LIMIT 1;

        IF col_type = 'jsonb' THEN
            FOR grp IN
                SELECT id, pairing_history
                FROM groups
                WHERE pairing_history IS NOT NULL
                  AND jsonb_typeof(pairing_history) = 'array'
                  AND jsonb_array_length(pairing_history) > 0
            LOOP
                FOR pk IN
                    SELECT jsonb_array_elements_text(grp.pairing_history)
                LOOP
                    INSERT INTO pairing_history (scope_type, scope_id, pair_key, created_at)
                    VALUES ('group', grp.id, pk, EXTRACT(EPOCH FROM NOW()) * 1000);
                END LOOP;
            END LOOP;
        ELSE
            FOR grp IN
                SELECT id, pairing_history
                FROM groups
                WHERE pairing_history IS NOT NULL
                  AND array_length(pairing_history, 1) > 0
            LOOP
                FOREACH pk IN ARRAY grp.pairing_history
                LOOP
                    INSERT INTO pairing_history (scope_type, scope_id, pair_key, created_at)
                    VALUES ('group', grp.id, pk, EXTRACT(EPOCH FROM NOW()) * 1000);
                END LOOP;
            END LOOP;
        END IF;

        ALTER TABLE groups DROP COLUMN pairing_history;
    END IF;
END $$;

-- ==================================================
-- migrations/013_fix_pairing_history_permissions.sql
-- ==================================================
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'public'
          AND table_name = 'pairing_history'
    ) THEN
        ALTER TABLE pairing_history ENABLE ROW LEVEL SECURITY;

        IF NOT EXISTS (
            SELECT 1
            FROM pg_policies
            WHERE schemaname = 'public'
              AND tablename = 'pairing_history'
              AND policyname = 'Allow all access to pairing_history'
        ) THEN
            CREATE POLICY "Allow all access to pairing_history"
            ON pairing_history
            FOR ALL
            USING (true)
            WITH CHECK (true);
        END IF;

        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE pairing_history TO anon, authenticated;
    END IF;
END $$;

-- ==================================================
-- migrations/014_add_performance_indexes_auto_call.sql
-- ==================================================
CREATE INDEX IF NOT EXISTS idx_users_ready_filter
    ON users (role, status_paring, disconnected);

CREATE INDEX IF NOT EXISTS idx_users_group_role
    ON users (group_id, role);

CREATE INDEX IF NOT EXISTS idx_users_status_filter
    ON users (status);

CREATE INDEX IF NOT EXISTS idx_users_current_partner_nonempty
    ON users (current_partner)
    WHERE current_partner <> '';

CREATE INDEX IF NOT EXISTS idx_users_reservation_nonempty
    ON users (reservation)
    WHERE reservation <> '';

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'phone'
    ) THEN
        CREATE INDEX IF NOT EXISTS idx_signals_phone ON signals (phone);
    END IF;

    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'phone_id'
    ) THEN
        CREATE INDEX IF NOT EXISTS idx_signals_phone_id ON signals (phone_id);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_call_notifications_type_ts
    ON call_notifications (type, "timestamp");

CREATE INDEX IF NOT EXISTS idx_stats_start_ts
    ON stats (start_ts DESC);

CREATE INDEX IF NOT EXISTS idx_pairing_history_scope_created
    ON pairing_history (scope_type, scope_id, created_at DESC);

-- ==================================================
-- migrations/015_add_room_code.sql (placeholder)
-- ==================================================

-- ==================================================
-- migrations/016_global_config_per_room.sql (placeholder)
-- ==================================================

-- ==================================================
-- migrations/017_convert_signals_to_queue.sql (placeholder)
-- ==================================================

-- ==================================================
-- Database policies (inlined from database/supabase_policies.sql)
-- ==================================================
DO $$ BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policy WHERE polname = 'enable_read_access_for_all_users' AND polrelid = 'public.users'::regclass
    ) THEN
        CREATE POLICY enable_read_access_for_all_users
        ON public.users
        FOR SELECT
        USING (true);
    END IF;
END$$;

DO $$ BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policy WHERE polname = 'enable_insert_access_for_all_users' AND polrelid = 'public.users'::regclass
    ) THEN
        CREATE POLICY enable_insert_access_for_all_users
        ON public.users
        FOR INSERT
        WITH CHECK (true);
    END IF;
END$$;

\echo 'Inlined schema load complete. Inspect tables with: \dt'

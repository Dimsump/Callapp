-- Migration: Backward compatibility for older users schema
-- Handles old column names from early SQL scripts.

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'public'
          AND table_name = 'users'
    ) THEN
        -- Rename old delay columns if needed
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

        -- Ensure all columns used by app exist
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

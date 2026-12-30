-- Migration 016: Make config explicit per room
--
-- Final shape:
--   global_config      : 1 row / room_code
--     - default_* columns
--     - master_auto_call_enabled
--   auto_call_schedule : 1 row / room_code
--   auto_pairing       : 1 row / room_code

-- ============================
-- STEP 1: Ensure global_config has room_code
-- Keep old PK/doc rows long enough to backfill data safely
-- ============================
ALTER TABLE global_config ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';
UPDATE global_config SET room_code = '3904' WHERE room_code IS NULL OR room_code = '';
ALTER TABLE global_config ALTER COLUMN room_code SET NOT NULL;

-- Explicit flag for master auto call
ALTER TABLE global_config
ADD COLUMN IF NOT EXISTS master_auto_call_enabled BOOLEAN NOT NULL DEFAULT FALSE;

-- If old doc-based schema still exists, merge master_auto_call into defaults row
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name = 'global_config'
          AND column_name = 'doc_id'
    ) THEN
        UPDATE global_config AS defaults_cfg
        SET master_auto_call_enabled = COALESCE(master_cfg.enabled, defaults_cfg.master_auto_call_enabled)
        FROM global_config AS master_cfg
        WHERE defaults_cfg.doc_id = 'defaults'
          AND master_cfg.doc_id = 'master_auto_call'
          AND master_cfg.room_code = defaults_cfg.room_code;
    END IF;
END $$;

-- ============================
-- STEP 2: Tách auto_call_schedule ra bảng riêng
-- ============================
CREATE TABLE IF NOT EXISTS auto_call_schedule (
    room_code TEXT PRIMARY KEY,
    start_time TEXT DEFAULT '',
    end_time TEXT DEFAULT '',
    scope TEXT DEFAULT 'system',
    target_group_id TEXT DEFAULT '',
    enabled BOOLEAN DEFAULT FALSE,
    last_updated BIGINT DEFAULT 0
);

ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS room_code TEXT;
ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS start_time TEXT DEFAULT '';
ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS end_time TEXT DEFAULT '';
ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS scope TEXT DEFAULT 'system';
ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS target_group_id TEXT DEFAULT '';
ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS enabled BOOLEAN DEFAULT FALSE;
ALTER TABLE auto_call_schedule ADD COLUMN IF NOT EXISTS last_updated BIGINT DEFAULT 0;

UPDATE auto_call_schedule
SET room_code = '3904'
WHERE room_code IS NULL OR room_code = '';

CREATE UNIQUE INDEX IF NOT EXISTS uq_auto_call_schedule_room_code
ON auto_call_schedule (room_code);

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name = 'global_config'
          AND column_name = 'doc_id'
    ) THEN
        INSERT INTO auto_call_schedule (
            room_code,
            start_time,
            end_time,
            scope,
            target_group_id,
            enabled,
            last_updated
        )
        SELECT
            room_code,
            start_time,
            end_time,
            scope,
            target_group_id,
            enabled,
            last_updated
        FROM global_config
        WHERE doc_id = 'auto_call_schedule'
        ON CONFLICT (room_code) DO UPDATE SET
            start_time = EXCLUDED.start_time,
            end_time = EXCLUDED.end_time,
            scope = EXCLUDED.scope,
            target_group_id = EXCLUDED.target_group_id,
            enabled = EXCLUDED.enabled,
            last_updated = EXCLUDED.last_updated;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_auto_call_schedule_room_code
ON auto_call_schedule (room_code);

ALTER TABLE auto_call_schedule ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_policies
        WHERE schemaname = 'public'
          AND tablename = 'auto_call_schedule'
          AND policyname = 'Allow all access to auto_call_schedule'
    ) THEN
        CREATE POLICY "Allow all access to auto_call_schedule"
        ON auto_call_schedule
        FOR ALL
        USING (true)
        WITH CHECK (true);
    END IF;
END $$;

GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE auto_call_schedule TO anon, authenticated;

-- ============================
-- STEP 3: Collapse global_config to one explicit row per room
-- ============================
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name = 'global_config'
          AND column_name = 'doc_id'
    ) THEN
        DELETE FROM global_config
        WHERE doc_id IN ('master_auto_call', 'auto_call_schedule');
    END IF;
END $$;

ALTER TABLE global_config DROP CONSTRAINT IF EXISTS global_config_pkey;
ALTER TABLE global_config DROP COLUMN IF EXISTS doc_id;
ALTER TABLE global_config DROP COLUMN IF EXISTS enabled;
ALTER TABLE global_config DROP COLUMN IF EXISTS start_time;
ALTER TABLE global_config DROP COLUMN IF EXISTS end_time;
ALTER TABLE global_config DROP COLUMN IF EXISTS scope;
ALTER TABLE global_config DROP COLUMN IF EXISTS target_group_id;
ALTER TABLE global_config DROP COLUMN IF EXISTS last_updated;
ALTER TABLE global_config ADD CONSTRAINT global_config_pkey PRIMARY KEY (room_code);

CREATE INDEX IF NOT EXISTS idx_global_config_room_code
ON global_config (room_code);

-- ============================
-- STEP 4: auto_pairing cũng phải per-room
-- ============================
ALTER TABLE auto_pairing ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';
UPDATE auto_pairing SET room_code = '3904' WHERE room_code IS NULL OR room_code = '';
UPDATE auto_pairing SET room_code = '3904' WHERE id = 'global';
UPDATE auto_pairing SET id = room_code WHERE id = 'global' AND room_code <> '';

ALTER TABLE auto_pairing DROP CONSTRAINT IF EXISTS auto_pairing_pkey;
ALTER TABLE auto_pairing ADD CONSTRAINT auto_pairing_pkey PRIMARY KEY (id);

CREATE INDEX IF NOT EXISTS idx_auto_pairing_room_code
ON auto_pairing (room_code);

-- ============================
-- STEP 5: pairing_history filter theo room_code
-- ============================
UPDATE pairing_history
SET room_code = '3904'
WHERE room_code IS NULL OR room_code = '';

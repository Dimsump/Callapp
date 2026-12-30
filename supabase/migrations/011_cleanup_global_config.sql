-- Migration: Clean up global_config - remove auto_pairing fields
-- These fields have been moved to the dedicated auto_pairing table
-- Run AFTER creating the auto_pairing table and migrating data

-- Migrate existing auto_pairing data from global_config if present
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

        -- Remove the old auto_pairing row from global_config
        DELETE FROM global_config WHERE doc_id = 'auto_pairing';
    END IF;
END $$;

-- Remove columns that are no longer needed in global_config
-- (Only auto_pairing-specific columns; keep defaults, master_auto_call, schedule columns)
ALTER TABLE global_config DROP COLUMN IF EXISTS next_pairing_check_ts;
ALTER TABLE global_config DROP COLUMN IF EXISTS controller_id;
ALTER TABLE global_config DROP COLUMN IF EXISTS controller_ts;
ALTER TABLE global_config DROP COLUMN IF EXISTS history;
ALTER TABLE global_config DROP COLUMN IF EXISTS test_mode;

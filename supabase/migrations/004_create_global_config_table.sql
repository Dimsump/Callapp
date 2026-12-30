-- Migration: Create global_config table
-- Matches Firestore collection "settings" (which stores multiple document types)
-- Each row represents a different config document:
--   'defaults'           - default delay settings
--   'auto_pairing'       - global auto pairing config + controller + history
--   'master_auto_call'   - master auto call toggle
--   'auto_call_schedule' - auto call schedule config

CREATE TABLE IF NOT EXISTS global_config (
    doc_id TEXT PRIMARY KEY,

    -- Fields for 'defaults' document
    default_hangup_delay_sec INT DEFAULT 10,
    default_recall_delay_sec INT DEFAULT 7,
    default_max_hangup_delay_sec INT DEFAULT 0,
    default_max_recall_delay_sec INT DEFAULT 0,

    -- Fields for 'auto_pairing' and 'master_auto_call'
    enabled BOOLEAN DEFAULT FALSE,
    next_pairing_check_ts BIGINT DEFAULT 0,
    controller_id TEXT DEFAULT '',
    controller_ts BIGINT DEFAULT 0,
    history TEXT[] DEFAULT '{}',
    test_mode BOOLEAN DEFAULT FALSE,

    -- Fields for 'auto_call_schedule'
    start_time TEXT DEFAULT '',
    end_time TEXT DEFAULT '',
    scope TEXT DEFAULT 'system',
    target_group_id TEXT DEFAULT '',
    last_updated BIGINT DEFAULT 0
);

-- Pre-insert config rows
INSERT INTO global_config (doc_id) VALUES ('defaults') ON CONFLICT DO NOTHING;
INSERT INTO global_config (doc_id) VALUES ('auto_pairing') ON CONFLICT DO NOTHING;
INSERT INTO global_config (doc_id) VALUES ('master_auto_call') ON CONFLICT DO NOTHING;

-- Allow anonymous access
ALTER TABLE global_config ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to global_config" ON global_config FOR ALL USING (true) WITH CHECK (true);

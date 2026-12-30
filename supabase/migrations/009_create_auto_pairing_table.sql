-- Migration: Restructure - Create dedicated auto_pairing table
-- Extracted from global_config for cleaner separation

CREATE TABLE IF NOT EXISTS auto_pairing (
    id TEXT PRIMARY KEY DEFAULT 'global',
    enabled BOOLEAN DEFAULT FALSE,
    next_pairing_check_ts BIGINT DEFAULT 0,
    controller_id TEXT DEFAULT '',
    controller_ts BIGINT DEFAULT 0,
    test_mode BOOLEAN DEFAULT FALSE
);

-- Pre-insert the single global row
INSERT INTO auto_pairing (id) VALUES ('global') ON CONFLICT DO NOTHING;

-- Allow anonymous access
ALTER TABLE auto_pairing ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to auto_pairing" ON auto_pairing FOR ALL USING (true) WITH CHECK (true);

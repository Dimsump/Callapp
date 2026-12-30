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

-- Allow anonymous access (matching Firestore open rules)
ALTER TABLE groups ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to groups" ON groups FOR ALL USING (true) WITH CHECK (true);

-- Migration: Create reservations table
-- Matches Firestore collection "reservations" with exact same field names

CREATE TABLE IF NOT EXISTS reservations (
    pair_key TEXT PRIMARY KEY,
    phones TEXT[] DEFAULT '{}',
    created_ts BIGINT DEFAULT 0
);

-- Allow anonymous access
ALTER TABLE reservations ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to reservations" ON reservations FOR ALL USING (true) WITH CHECK (true);

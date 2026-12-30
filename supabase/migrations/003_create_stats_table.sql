-- Migration: Create stats table (call statistics)
-- Matches Firestore collection "stats" with exact same field names

CREATE TABLE IF NOT EXISTS stats (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    "from" TEXT NOT NULL DEFAULT '',
    "to" TEXT NOT NULL DEFAULT '',
    start_ts BIGINT DEFAULT 0,
    end_ts BIGINT DEFAULT 0
);

-- Index for ordering and range queries
CREATE INDEX IF NOT EXISTS idx_stats_start_ts ON stats (start_ts DESC);

-- Allow anonymous access
ALTER TABLE stats ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to stats" ON stats FOR ALL USING (true) WITH CHECK (true);

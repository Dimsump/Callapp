-- Migration: Create signals table
-- Matches Firestore collection "signals" with exact same field names
-- phone = Firestore document ID (phone number or phone + "_login_res")

CREATE TABLE IF NOT EXISTS signals (
    phone TEXT PRIMARY KEY NOT NULL,
    "to" TEXT DEFAULT '',
    "from" TEXT DEFAULT '',
    from_ip TEXT DEFAULT '',
    type TEXT DEFAULT '',
    command_target TEXT,
    "timestamp" BIGINT DEFAULT 0
);

-- Allow anonymous access
ALTER TABLE signals ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to signals" ON signals FOR ALL USING (true) WITH CHECK (true);

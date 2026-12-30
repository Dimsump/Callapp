-- Migration: Create call_notifications table
-- Matches Firestore collection "call_notifications" with exact same field names

CREATE TABLE IF NOT EXISTS call_notifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    "from" TEXT DEFAULT '',
    "to" TEXT DEFAULT '',
    type TEXT DEFAULT '',
    "timestamp" BIGINT DEFAULT 0,
    message TEXT DEFAULT ''
);

-- Allow anonymous access
ALTER TABLE call_notifications ENABLE ROW LEVEL SECURITY;
CREATE POLICY "Allow all access to call_notifications" ON call_notifications FOR ALL USING (true) WITH CHECK (true);

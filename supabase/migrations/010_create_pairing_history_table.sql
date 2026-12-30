-- Migration: Restructure - Create shared pairing_history table
-- Stores pairing history for BOTH global auto-pairing and per-group pairing
--
-- scope_type: 'global' or 'group'
-- scope_id:   '' for global, group_id for group
-- pair_key:   the pair key string (e.g. "phone1_phone2")

CREATE TABLE IF NOT EXISTS pairing_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope_type TEXT NOT NULL DEFAULT 'global',
    scope_id TEXT NOT NULL DEFAULT '',
    pair_key TEXT NOT NULL,
    created_at BIGINT DEFAULT 0
);

-- Index for fast lookups by scope
CREATE INDEX IF NOT EXISTS idx_pairing_history_scope ON pairing_history (scope_type, scope_id);

-- Allow anonymous access
ALTER TABLE pairing_history ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_policies
        WHERE schemaname = 'public'
          AND tablename = 'pairing_history'
          AND policyname = 'Allow all access to pairing_history'
    ) THEN
        CREATE POLICY "Allow all access to pairing_history"
        ON pairing_history
        FOR ALL
        USING (true)
        WITH CHECK (true);
    END IF;
END $$;

-- Explicit grants for PostgREST roles
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE pairing_history TO anon, authenticated;

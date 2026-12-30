-- Migration: Ensure pairing_history permissions and policy are correct
-- Use this for existing databases where table already exists.

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'public'
          AND table_name = 'pairing_history'
    ) THEN
        ALTER TABLE pairing_history ENABLE ROW LEVEL SECURITY;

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

        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE pairing_history TO anon, authenticated;
    END IF;
END $$;

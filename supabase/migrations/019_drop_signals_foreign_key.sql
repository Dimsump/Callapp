-- Migration 019: Drop all foreign key constraints on signals table
-- Issue: App sends system signals with non-user from values (ADMIN_CHECK, LOGIN_CHECKER, empty string)
-- These violate FK constraints that expect from/to to be real user phones
-- Solution: Drop all FK constraints; signals are often system-generated, not user-to-user

-- Drop all foreign key constraints on signals
DO $$
DECLARE
    fk_record RECORD;
BEGIN
    FOR fk_record IN
        SELECT constraint_name
        FROM information_schema.table_constraints
        WHERE table_schema = 'public'
          AND table_name = 'signals'
          AND constraint_type = 'FOREIGN KEY'
    LOOP
        EXECUTE 'ALTER TABLE signals DROP CONSTRAINT "' || fk_record.constraint_name || '"';
        RAISE NOTICE 'Dropped constraint: %', fk_record.constraint_name;
    END LOOP;
END $$;

-- Specific drop attempts for known constraints (as safety net)
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_from_phone";
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_to_phone";
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_owner_phone";
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_room";

-- Ensure signals columns remain as they are (nullable strings)
-- from, to, phone can be empty or non-existent users (system signals)
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'from'
    ) THEN
        ALTER TABLE signals ADD COLUMN "from" TEXT DEFAULT '';
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'to'
    ) THEN
        ALTER TABLE signals ADD COLUMN "to" TEXT DEFAULT '';
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'phone'
    ) THEN
        ALTER TABLE signals ADD COLUMN phone TEXT DEFAULT '';
    END IF;
END $$;

-- Ensure RLS is properly configured
ALTER TABLE signals ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_policies
        WHERE schemaname = 'public'
          AND tablename = 'signals'
          AND policyname = 'Allow all access to signals'
    ) THEN
        CREATE POLICY "Allow all access to signals" ON signals FOR ALL USING (true) WITH CHECK (true);
    END IF;
END $$;

-- Grant permissions
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE signals TO anon, authenticated;

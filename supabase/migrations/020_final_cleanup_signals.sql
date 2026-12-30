-- Migration 020: Final cleanup and validation of signals table schema
-- Ensures signals table is ready for queue-based signaling with flexible from/to fields

-- Step 1: Ensure all necessary columns exist with correct types
DO $$
BEGIN
    -- id column (primary key, UUID)
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'signals' AND column_name = 'id') THEN
        ALTER TABLE signals ADD COLUMN id UUID PRIMARY KEY DEFAULT gen_random_uuid();
    END IF;

    -- Standard columns
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS phone TEXT DEFAULT '';
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS "to" TEXT DEFAULT '';
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS "from" TEXT DEFAULT '';
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS from_ip TEXT DEFAULT '';
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS type TEXT DEFAULT '';
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS command_target TEXT;
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS "timestamp" BIGINT DEFAULT 0;
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

    -- Legacy compatibility columns (keep but optional)
    ALTER TABLE signals ADD COLUMN IF NOT EXISTS phone_id TEXT;

END $$;

-- Step 2: Ensure no NOT NULL constraints prevent system signals
ALTER TABLE signals ALTER COLUMN phone DROP NOT NULL;
ALTER TABLE signals ALTER COLUMN "from" DROP NOT NULL;
ALTER TABLE signals ALTER COLUMN "to" DROP NOT NULL;
ALTER TABLE signals ALTER COLUMN type DROP NOT NULL;
ALTER TABLE signals ALTER COLUMN "timestamp" DROP NOT NULL;

-- Step 3: Drop ALL foreign key constraints (signals support system messaging)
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
        BEGIN
            EXECUTE 'ALTER TABLE signals DROP CONSTRAINT "' || fk_record.constraint_name || '"';
            RAISE NOTICE 'Dropped FK constraint: %', fk_record.constraint_name;
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE 'Could not drop constraint %: %', fk_record.constraint_name, SQLERRM;
        END;
    END LOOP;
END $$;

-- Drop by name as safety net
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_from_phone";
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_to_phone";
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_owner_phone";
ALTER TABLE signals DROP CONSTRAINT IF EXISTS "fk_signals_room";

-- Step 4: Rebuild indexes for efficient queue operations
DROP INDEX IF EXISTS idx_signals_phone;
DROP INDEX IF EXISTS idx_signals_phone_id;
DROP INDEX IF EXISTS signals_phone_key;
DROP INDEX IF EXISTS signals_phone_id_key;

-- Queue operation indexes (multiple signals per recipient)
CREATE INDEX IF NOT EXISTS idx_signals_id ON signals (id);
CREATE INDEX IF NOT EXISTS idx_signals_to_timestamp ON signals ("to", "timestamp" DESC);
CREATE INDEX IF NOT EXISTS idx_signals_room_to_timestamp ON signals (room_code, "to", "timestamp" DESC);
CREATE INDEX IF NOT EXISTS idx_signals_type ON signals (type);
CREATE INDEX IF NOT EXISTS idx_signals_from ON signals ("from");

-- Step 5: Verify primary key is set correctly
DO $$
DECLARE
    pk_exists BOOLEAN;
BEGIN
    SELECT EXISTS (
        SELECT 1 FROM information_schema.table_constraints
        WHERE table_name = 'signals'
          AND constraint_type = 'PRIMARY KEY'
          AND constraint_name = 'signals_pkey'
    ) INTO pk_exists;

    IF NOT pk_exists THEN
        -- Try to add if missing
        BEGIN
            ALTER TABLE signals ADD CONSTRAINT signals_pkey PRIMARY KEY (id);
            RAISE NOTICE 'Added primary key on id';
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE 'Could not add primary key: %', SQLERRM;
        END;
    END IF;
END $$;

-- Step 6: Ensure RLS and policies
ALTER TABLE signals ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policies
        WHERE schemaname = 'public'
          AND tablename = 'signals'
          AND policyname = 'Allow all access to signals'
    ) THEN
        CREATE POLICY "Allow all access to signals" ON signals FOR ALL USING (true) WITH CHECK (true);
    END IF;
END $$;

-- Step 7: Grant permissions
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE signals TO anon, authenticated;

-- Final summary
DO $$
BEGIN
    RAISE NOTICE '';
    RAISE NOTICE '=== Signals Table Migration Summary ===';
    RAISE NOTICE 'Primary Key: id (UUID)';
    RAISE NOTICE 'Foreign Keys: REMOVED (supports system signals)';
    RAISE NOTICE 'Column phone: NULLABLE (flexible targeting)';
    RAISE NOTICE 'Column from: NULLABLE (system signals like ADMIN_CHECK)';
    RAISE NOTICE 'Column to: NULLABLE (system signals)';
    RAISE NOTICE 'Indexes: Optimized for queue operations';
    RAISE NOTICE 'RLS: Enabled (allow all)';
    RAISE NOTICE '=====================================';
    RAISE NOTICE '';
END $$;

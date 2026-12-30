-- Migration 018: Fix signals table schema for queue-based signals
-- Issue: "null value in column phone violates not-null constraint"
-- Solution: Convert to UUID primary key + allow flexible recipient targeting

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Step 1: Add UUID column if missing
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_name = 'signals' AND column_name = 'id'
    ) THEN
        ALTER TABLE signals ADD COLUMN id UUID DEFAULT gen_random_uuid();
    END IF;
END $$;

-- Step 2: Update all NULLs in id to actual UUIDs
UPDATE signals
SET id = gen_random_uuid()
WHERE id IS NULL;

-- Step 3: Make id NOT NULL now
ALTER TABLE signals ALTER COLUMN id SET NOT NULL;
ALTER TABLE signals ALTER COLUMN id SET DEFAULT gen_random_uuid();

-- Step 4: Drop old primary key constraint (on "phone" column)
DO $$
DECLARE
    pk_name TEXT;
BEGIN
    SELECT constraint_name
    INTO pk_name
    FROM information_schema.table_constraints
    WHERE table_name = 'signals' 
      AND constraint_type = 'PRIMARY KEY'
    LIMIT 1;

    IF pk_name IS NOT NULL THEN
        EXECUTE 'ALTER TABLE signals DROP CONSTRAINT ' || quote_ident(pk_name);
    END IF;
END $$;

-- Step 5: Drop any unique constraints on phone/phone_id (they prevented queue)
ALTER TABLE signals DROP CONSTRAINT IF EXISTS signals_phone_key;
ALTER TABLE signals DROP CONSTRAINT IF EXISTS signals_phone_id_key;

-- Step 6: Set id as new primary key
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.table_constraints
        WHERE table_name = 'signals'
          AND constraint_type = 'PRIMARY KEY'
          AND constraint_name = 'signals_pkey'
    ) THEN
        ALTER TABLE signals ADD CONSTRAINT signals_pkey PRIMARY KEY (id);
    END IF;
EXCEPTION
    WHEN OTHERS THEN
        NULL; -- Already exists
END $$;

-- Step 7: Make phone column NOT NULL -> NULLABLE (to allow targeting by other means)
DO $$
BEGIN
    ALTER TABLE signals ALTER COLUMN phone DROP NOT NULL;
EXCEPTION
    WHEN OTHERS THEN
        NULL; -- Already nullable
END $$;

-- Step 8: Ensure all columns have sensible defaults
ALTER TABLE signals ALTER COLUMN "to" SET DEFAULT '';
ALTER TABLE signals ALTER COLUMN "from" SET DEFAULT '';
ALTER TABLE signals ALTER COLUMN from_ip SET DEFAULT '';
ALTER TABLE signals ALTER COLUMN type SET DEFAULT '';
ALTER TABLE signals ALTER COLUMN "timestamp" SET DEFAULT 0;

-- Step 9: Add room_code if missing (for multi-tenant support)
ALTER TABLE signals ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

-- Step 10: Drop old indexes and add new ones for queue operations
DROP INDEX IF EXISTS idx_signals_phone;
DROP INDEX IF EXISTS idx_signals_phone_id;
DROP INDEX IF EXISTS signals_phone_key;

-- New composite indexes for efficient queue operations
CREATE INDEX IF NOT EXISTS idx_signals_to_timestamp
    ON signals ("to", "timestamp" DESC);

CREATE INDEX IF NOT EXISTS idx_signals_room_to_timestamp
    ON signals (room_code, "to", "timestamp" DESC);

-- Fast lookup by type (for cleanup/processing)
CREATE INDEX IF NOT EXISTS idx_signals_type
    ON signals (type);

-- From address tracking (for rate limiting, debugging)
CREATE INDEX IF NOT EXISTS idx_signals_from
    ON signals ("from");

-- Ensure RLS is enabled
ALTER TABLE signals ENABLE ROW LEVEL SECURITY;

-- Ensure policy exists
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

-- Optional: Clean up old phone_id column if it exists (only if confirmed it's not used)
-- ALTER TABLE signals DROP COLUMN IF EXISTS phone_id;

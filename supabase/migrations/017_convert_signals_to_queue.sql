-- Migration: convert signals from single-row-per-phone to queue semantics.
-- Multiple pending signals for the same recipient are now allowed.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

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

UPDATE signals
SET id = gen_random_uuid()
WHERE id IS NULL;

DO $$
DECLARE
    pk_name TEXT;
BEGIN
    SELECT constraint_name
    INTO pk_name
    FROM information_schema.table_constraints
    WHERE table_name = 'signals' AND constraint_type = 'PRIMARY KEY'
    LIMIT 1;

    IF pk_name IS NOT NULL THEN
        EXECUTE 'ALTER TABLE signals DROP CONSTRAINT ' || quote_ident(pk_name);
    END IF;

    ALTER TABLE signals ADD CONSTRAINT signals_pkey PRIMARY KEY (id);
END $$;

ALTER TABLE signals ALTER COLUMN id SET NOT NULL;
ALTER TABLE signals ALTER COLUMN id SET DEFAULT gen_random_uuid();

ALTER TABLE signals DROP CONSTRAINT IF EXISTS signals_phone_key;
ALTER TABLE signals DROP CONSTRAINT IF EXISTS signals_phone_id_key;

DROP INDEX IF EXISTS signals_phone_key;
DROP INDEX IF EXISTS signals_phone_id_key;

CREATE INDEX IF NOT EXISTS idx_signals_to_timestamp
    ON signals ("to", "timestamp");

CREATE INDEX IF NOT EXISTS idx_signals_room_to_timestamp
    ON signals (room_code, "to", "timestamp");

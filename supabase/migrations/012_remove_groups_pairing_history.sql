-- Migration: Remove pairing_history column from groups table
-- History is now stored in the shared pairing_history table

-- Migrate existing group history data to the new table
DO $$
DECLARE
    grp RECORD;
    pk TEXT;
    col_type TEXT;
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'groups' AND column_name = 'pairing_history'
    ) THEN
        SELECT data_type INTO col_type
        FROM information_schema.columns
        WHERE table_name = 'groups' AND column_name = 'pairing_history'
        LIMIT 1;

        -- Case 1: pairing_history is jsonb
        IF col_type = 'jsonb' THEN
            FOR grp IN
                SELECT id, pairing_history
                FROM groups
                WHERE pairing_history IS NOT NULL
                  AND jsonb_typeof(pairing_history) = 'array'
                  AND jsonb_array_length(pairing_history) > 0
            LOOP
                FOR pk IN
                    SELECT jsonb_array_elements_text(grp.pairing_history)
                LOOP
                    INSERT INTO pairing_history (scope_type, scope_id, pair_key, created_at)
                    VALUES ('group', grp.id, pk, EXTRACT(EPOCH FROM NOW()) * 1000);
                END LOOP;
            END LOOP;
        -- Case 2: pairing_history is text[]
        ELSE
            FOR grp IN
                SELECT id, pairing_history
                FROM groups
                WHERE pairing_history IS NOT NULL
                  AND array_length(pairing_history, 1) > 0
            LOOP
                FOREACH pk IN ARRAY grp.pairing_history
                LOOP
                    INSERT INTO pairing_history (scope_type, scope_id, pair_key, created_at)
                    VALUES ('group', grp.id, pk, EXTRACT(EPOCH FROM NOW()) * 1000);
                END LOOP;
            END LOOP;
        END IF;

        -- Drop the column
        ALTER TABLE groups DROP COLUMN pairing_history;
    END IF;
END $$;

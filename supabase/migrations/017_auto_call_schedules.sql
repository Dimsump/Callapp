    -- Migration 017: Replace single auto_call_schedule row with multi-schedule table
    --
    -- Final shape:
    --   auto_call_schedules: many rows per room_code
    --     - schedule_enabled: admin on/off switch
    --     - enabled: runtime state when current time enters window
    --     - days_of_week: CSV day list (1..7, Calendar.SUNDAY..SATURDAY)
    --     - run_on_date: one-off date in YYYY-MM-DD

    CREATE TABLE IF NOT EXISTS auto_call_schedules (
        id TEXT PRIMARY KEY,
        room_code TEXT NOT NULL,
        start_time TEXT DEFAULT '',
        end_time TEXT DEFAULT '',
        scope TEXT DEFAULT 'system',
        target_group_id TEXT DEFAULT NULL,
        schedule_enabled BOOLEAN NOT NULL DEFAULT FALSE,
        enabled BOOLEAN NOT NULL DEFAULT FALSE,
        days_of_week TEXT DEFAULT '',
        run_on_date TEXT DEFAULT '',
        last_updated BIGINT NOT NULL DEFAULT 0
    );

    -- Create function to normalize target_group_id (convert empty string to NULL)
    DROP FUNCTION IF EXISTS fn_auto_call_schedules_normalize() CASCADE;
    CREATE FUNCTION fn_auto_call_schedules_normalize()
    RETURNS TRIGGER AS $$
    BEGIN
        IF NEW.target_group_id = '' THEN
            NEW.target_group_id := NULL;
        END IF;
        RETURN NEW;
    END;
    $$ LANGUAGE plpgsql;

    -- Trigger to convert empty string to NULL for target_group_id (MUST BE BEFORE FK)
    DROP TRIGGER IF EXISTS trg_auto_call_schedules_normalize_group_id ON auto_call_schedules;
    CREATE TRIGGER trg_auto_call_schedules_normalize_group_id
    BEFORE INSERT OR UPDATE ON auto_call_schedules
    FOR EACH ROW
    EXECUTE FUNCTION fn_auto_call_schedules_normalize();

    -- Update any existing empty strings to NULL in target_group_id
    UPDATE auto_call_schedules 
    SET target_group_id = NULL 
    WHERE target_group_id = '';

    -- Drop FK constraint if it exists (to recreate it cleanly)
    DO $$
    BEGIN
        IF EXISTS (
            SELECT 1 FROM information_schema.table_constraints 
            WHERE table_schema = 'public'
            AND table_name = 'auto_call_schedules' 
            AND constraint_name = 'fk_acs_groups'
        ) THEN
            ALTER TABLE auto_call_schedules 
            DROP CONSTRAINT fk_acs_groups;
        END IF;
    END $$;

    -- Add the FK constraint
    DO $$
    BEGIN
        ALTER TABLE auto_call_schedules 
        ADD CONSTRAINT fk_acs_groups 
        FOREIGN KEY (target_group_id) 
        REFERENCES public.groups(id) 
        ON DELETE SET NULL;
    END $$;

    CREATE INDEX IF NOT EXISTS idx_auto_call_schedules_room_code
    ON auto_call_schedules (room_code);

    ALTER TABLE auto_call_schedules ENABLE ROW LEVEL SECURITY;

    DO $$
    BEGIN
        IF NOT EXISTS (
            SELECT 1
            FROM pg_policies
            WHERE schemaname = 'public'
            AND tablename = 'auto_call_schedules'
            AND policyname = 'Allow all access to auto_call_schedules'
        ) THEN
            CREATE POLICY "Allow all access to auto_call_schedules"
            ON auto_call_schedules
            FOR ALL
            USING (true)
            WITH CHECK (true);
        END IF;
    END $$;

    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE auto_call_schedules TO anon, authenticated;

    -- Migrate old single-row schedule table if it exists
    DO $$
    DECLARE
        migrated_room_code TEXT;
    BEGIN
        IF EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = 'public'
            AND table_name = 'auto_call_schedule'
        ) THEN
            INSERT INTO auto_call_schedules (
                id,
                room_code,
                start_time,
                end_time,
                scope,
                target_group_id,
                schedule_enabled,
                enabled,
                days_of_week,
                run_on_date,
                last_updated
            )
            SELECT
                'legacy_' || COALESCE(NULLIF(room_code, ''), '3904'),
                COALESCE(NULLIF(room_code, ''), '3904'),
                COALESCE(start_time, ''),
                COALESCE(end_time, ''),
                COALESCE(scope, 'system'),
                NULLIF(target_group_id, ''),
                TRUE,
                COALESCE(enabled, FALSE),
                '',
                '',
                COALESCE(last_updated, 0)
            FROM auto_call_schedule
            WHERE COALESCE(start_time, '') <> '' OR COALESCE(end_time, '') <> ''
            ON CONFLICT (id) DO NOTHING;
        END IF;
    END $$;

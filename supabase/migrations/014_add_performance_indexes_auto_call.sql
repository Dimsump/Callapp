-- Migration: Add performance indexes for Supabase auto-calling and settings flows
-- Focus: speed up frequent SELECT/UPDATE/DELETE filters used by app repositories.

-- 1) USERS: hot filters for pairing and status checks
CREATE INDEX IF NOT EXISTS idx_users_ready_filter
    ON users (role, status_paring, disconnected);

CREATE INDEX IF NOT EXISTS idx_users_group_role
    ON users (group_id, role);

CREATE INDEX IF NOT EXISTS idx_users_status_filter
    ON users (status);

-- Users currently paired (current_partner <> '')
CREATE INDEX IF NOT EXISTS idx_users_current_partner_nonempty
    ON users (current_partner)
    WHERE current_partner <> '';

-- Users currently reserved (reservation <> '')
CREATE INDEX IF NOT EXISTS idx_users_reservation_nonempty
    ON users (reservation)
    WHERE reservation <> '';

-- 2) SIGNALS: compatibility indexes for both possible schemas (phone / phone_id)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'phone'
    ) THEN
        CREATE INDEX IF NOT EXISTS idx_signals_phone ON signals (phone);
    END IF;

    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'signals' AND column_name = 'phone_id'
    ) THEN
        CREATE INDEX IF NOT EXISTS idx_signals_phone_id ON signals (phone_id);
    END IF;
END $$;

-- 3) CALL NOTIFICATIONS: frequently filtered by type (timeout notifications)
CREATE INDEX IF NOT EXISTS idx_call_notifications_type_ts
    ON call_notifications (type, "timestamp");

-- 4) STATS: frequently ordered and ranged by start_ts
CREATE INDEX IF NOT EXISTS idx_stats_start_ts
    ON stats (start_ts DESC);

-- 5) PAIRING HISTORY: scope lookups already indexed; add created_at for cleanup/order patterns
CREATE INDEX IF NOT EXISTS idx_pairing_history_scope_created
    ON pairing_history (scope_type, scope_id, created_at DESC);

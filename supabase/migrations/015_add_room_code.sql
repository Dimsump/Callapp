-- Migration: Add room_code field to all relevant tables
-- room_code is a 4-digit string that links users to their managing admin.
-- Each admin gets a unique room_code upon registration.
-- Users must enter an admin's room_code when self-registering.
-- Users created by admin inherit the admin's room_code automatically.

-- ==== USERS TABLE ====
ALTER TABLE users ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

-- Index for fast lookup of all users in a room
CREATE INDEX IF NOT EXISTS idx_users_room_code ON users (room_code);

-- Combined index for admin dashboard queries (room + role filter)
CREATE INDEX IF NOT EXISTS idx_users_room_role ON users (room_code, role);

-- ==== GROUPS TABLE ====
ALTER TABLE groups ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';
CREATE INDEX IF NOT EXISTS idx_groups_room_code ON groups (room_code);

-- ==== SIGNALS TABLE ====
-- No index needed here — signals are point-to-point lookups by phone.
ALTER TABLE signals ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

-- ==== STATS TABLE ====
ALTER TABLE stats ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';
CREATE INDEX IF NOT EXISTS idx_stats_room_code ON stats (room_code);

-- ==== RESERVATIONS TABLE ====
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

-- ==== CALL NOTIFICATIONS TABLE ====
ALTER TABLE call_notifications ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

-- ==== PAIRING HISTORY TABLE ====
ALTER TABLE pairing_history ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';
CREATE INDEX IF NOT EXISTS idx_pairing_history_room_code ON pairing_history (room_code);

-- ==== AUTO PAIRING TABLE ====
ALTER TABLE auto_pairing ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

-- ==== GLOBAL CONFIG TABLE ====
-- Global config is shared (admin-agnostic) so no room_code needed there.

-- Ensure existing admin users get a generated room_code if they don't have one yet.
-- (Handled at app-level on first login; this is just a safety net to assign stable codes.)
UPDATE users
SET room_code = LPAD((FLOOR(RANDOM() * 9000) + 1000)::TEXT, 4, '0')
WHERE role = 'admin' AND (room_code IS NULL OR room_code = '');

-- Migration: Add room_code column to users table
-- Adds missing column used by app inserts

ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS room_code TEXT DEFAULT '';

CREATE INDEX IF NOT EXISTS idx_users_room_code ON users (room_code);

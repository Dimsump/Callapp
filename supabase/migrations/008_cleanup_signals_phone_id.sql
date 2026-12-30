-- Fix Migration: Clean up signals table
-- The table currently has both "phone" and "phone_id" columns.
-- After running this migration, only "phone" will remain as the primary key.
-- IMPORTANT: Run this AFTER confirming the app works with both columns.

-- Step 1: Copy phone_id data to phone where phone is empty
UPDATE signals SET phone = phone_id WHERE phone IS NULL OR phone = '';

-- Step 2: Drop phone_id column
-- ALTER TABLE signals DROP COLUMN IF EXISTS phone_id;

-- NOTE: Uncomment Step 2 only after updating the app code to remove phone_id references.
-- For now, both columns are kept for backward compatibility.

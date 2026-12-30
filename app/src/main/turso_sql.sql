CREATE TABLE `auto_pairing` (
	`id` text PRIMARY KEY,
	`enabled` integer DEFAULT 0,
	`next_pairing_check_ts` integer DEFAULT 0,
	`controller_id` text DEFAULT '',
	`controller_ts` integer DEFAULT 0,
	`test_mode` integer DEFAULT 0,
	`room_code` text DEFAULT ''
);
CREATE TABLE `call_notifications` (
	`id` text PRIMARY KEY DEFAULT lower(hex(randomblob(16))),
	`from` text DEFAULT '',
	`to` text DEFAULT '',
	`room_code` text DEFAULT '',
	`type` text DEFAULT '',
	`timestamp` integer DEFAULT 0,
	`message` text DEFAULT ''
);
CREATE TABLE `reservations` (
	`pair_key` text PRIMARY KEY,
	`phones` text DEFAULT '[]',
	`room_code` text DEFAULT '',
	`created_ts` integer DEFAULT 0
);
CREATE TABLE `pairing_history` (
	`id` text PRIMARY KEY DEFAULT lower(hex(randomblob(16))),
	`scope_type` text DEFAULT 'global',
	`scope_id` text DEFAULT '',
	`room_code` text DEFAULT '',
	`pair_key` text DEFAULT '',
	`created_at` integer DEFAULT 0
);
CREATE TABLE `global_config` (
	`room_code` text PRIMARY KEY,
	`enabled` integer DEFAULT 0,
	`next_pairing_check_ts` integer DEFAULT 0,
	`controller_id` text DEFAULT '',
	`controller_ts` integer DEFAULT 0,
	`test_mode` integer DEFAULT 0,
	`default_hangup_delay_sec` integer DEFAULT 10,
	`default_recall_delay_sec` integer DEFAULT 7,
	`default_max_hangup_delay_sec` integer DEFAULT 0,
	`default_max_recall_delay_sec` integer DEFAULT 0,
	`master_auto_call_enabled` integer DEFAULT 0
);
CREATE TABLE `groups` (
	`id` text PRIMARY KEY,
	`name` text DEFAULT '',
	`members` text DEFAULT '[]',
	`auto_pairing_enabled` integer DEFAULT 0,
	`next_pairing_check_ts` integer DEFAULT 0,
	`room_code` text DEFAULT '',
	`created_at` integer DEFAULT strftime('%s', 'now'),
	`updated_at` integer DEFAULT strftime('%s', 'now')
);
CREATE TABLE `auto_call_schedules` (
	`id` text PRIMARY KEY,
	`room_code` text DEFAULT '',
	`start_time` text DEFAULT '',
	`end_time` text DEFAULT '',
	`scope` text DEFAULT 'system',
	`target_group_id` text DEFAULT '',
	`schedule_enabled` integer DEFAULT 0,
	`enabled` integer DEFAULT 0,
	`days_of_week` text DEFAULT '',
	`run_on_date` text DEFAULT '',
	`last_updated` integer DEFAULT 0
);
CREATE TABLE `stats` (
	`id` text PRIMARY KEY DEFAULT lower(hex(randomblob(16))),
	`from` text DEFAULT '',
	`to` text DEFAULT '',
	`room_code` text DEFAULT '',
	`start_ts` integer DEFAULT 0,
	`end_ts` integer DEFAULT 0,
	`created_at` integer DEFAULT strftime('%s', 'now'),
	`updated_at` integer DEFAULT strftime('%s', 'now')
);
CREATE TABLE `signals` (
	`id` text PRIMARY KEY DEFAULT lower(hex(randomblob(16))),
	`phone` text DEFAULT '',
	`phone_id` text DEFAULT '',
	`room_code` text DEFAULT '',
	`to` text DEFAULT '',
	`from` text DEFAULT '',
	`from_ip` text DEFAULT '',
	`type` text DEFAULT '',
	`command_target` text,
	`timestamp` integer DEFAULT 0,
	`created_at` integer DEFAULT strftime('%s', 'now'),
	`updated_at` integer DEFAULT strftime('%s', 'now')
);
CREATE TABLE `users` (
	`phone` text PRIMARY KEY,
	`role` text DEFAULT 'user' NOT NULL,
	`ip` text DEFAULT '',
	`last_active` integer DEFAULT 0,
	`hangup_delay_sec` integer DEFAULT 10,
	`recall_delay_sec` integer DEFAULT 7,
	`max_hangup_delay_sec` integer DEFAULT 0,
	`max_recall_delay_sec` integer DEFAULT 0,
	`group_id` text DEFAULT '',
	`current_partner` text DEFAULT '',
	`pair_role` text DEFAULT '',
	`call_mode` text DEFAULT 'bidirectional',
	`pair_timestamp` integer DEFAULT 0,
	`status` text DEFAULT 'idle',
	`recall_timestamp` integer DEFAULT 0,
	`bidirectional_completed` text DEFAULT 'false',
	`status_timestamp` integer DEFAULT 0,
	`status_paring` text DEFAULT 'false',
	`disconnected` text DEFAULT 'false',
	`account_balance` integer DEFAULT -1,
	`insufficient_balance` text DEFAULT 'false',
	`always_pair_zero_balance` text DEFAULT 'false',
	`reservation` text DEFAULT '',
	`reservation_ts` integer DEFAULT 0,
	`room_code` text DEFAULT '',
	`created_at` text DEFAULT CURRENT_TIMESTAMP,
	`updated_at` text DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX `idx_notifications_room_to` ON `call_notifications` (`room_code`,`to`);
CREATE INDEX `idx_groups_room_update` ON `groups` (`room_code`,`updated_at`);
CREATE INDEX `idx_schedules_room_update` ON `auto_call_schedules` (`room_code`,`last_updated`);
CREATE INDEX `idx_stats_room_start` ON `stats` (`room_code`,`start_ts`);
CREATE INDEX `idx_signals_ts` ON `signals` (`timestamp`);
CREATE INDEX `idx_signals_to_room` ON `signals` (`to`,`room_code`);
CREATE TABLE `shared_random_pool` (
	`room_code` TEXT PRIMARY KEY,
	`random_hangup_delay_sec` TEXT DEFAULT '',
	`random_recall_delay_sec` TEXT DEFAULT '',
	`used_values_hangup` TEXT DEFAULT '',
	`used_values_recall` TEXT DEFAULT '',
	`list_users` TEXT DEFAULT '',
	`created_at` text DEFAULT CURRENT_TIMESTAMP,
	`updated_at` text DEFAULT CURRENT_TIMESTAMP
);
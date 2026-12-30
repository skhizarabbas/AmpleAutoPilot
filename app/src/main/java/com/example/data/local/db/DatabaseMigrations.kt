package com.example.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Explicit Room migrations to ensure safe, non-destructive schema evolution
 * across Phase 1, Phase 2, and future Ample AutoPilot releases.
 */
object DatabaseMigrations {

    /**
     * Schema v1 -> v2 (Phase 1):
     * Adds workspace grouping (`profile_group`) and pinning (`is_pinned`) to `browser_sessions`,
     * along with an index on `is_pinned` to accelerate sorted session queries on mid-range devices.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `browser_sessions` ADD COLUMN `profile_group` TEXT NOT NULL DEFAULT 'Default'"
            )
            db.execSQL(
                "ALTER TABLE `browser_sessions` ADD COLUMN `is_pinned` INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_browser_sessions_is_pinned` ON `browser_sessions` (`is_pinned`)"
            )
        }
    }

    /**
     * Schema v2 -> v3 (Phase 2):
     * Adds active-tab & session-recency persistence to `browser_sessions` (`active_tab_id`,
     * `last_opened_at_millis`) and navigation restoration metadata to `session_tabs`
     * (`can_go_back`, `can_go_forward`, `last_visited_at_millis`).
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `browser_sessions` ADD COLUMN `active_tab_id` INTEGER DEFAULT NULL"
            )
            db.execSQL(
                "ALTER TABLE `browser_sessions` ADD COLUMN `last_opened_at_millis` INTEGER DEFAULT NULL"
            )
            db.execSQL(
                "ALTER TABLE `session_tabs` ADD COLUMN `can_go_back` INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE `session_tabs` ADD COLUMN `can_go_forward` INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE `session_tabs` ADD COLUMN `last_visited_at_millis` INTEGER NOT NULL DEFAULT 0"
            )
        }
    }

    /**
     * Schema v3 -> v4 (Phase 3):
     * Adds persistent AndroidX WebKit Multi-Profile metadata (`webkit_profile_name` and
     * `storage_mode`) to `browser_sessions` and backfills deterministic profile identifiers
     * (`ample_session_<id>`) for all pre-existing sessions without losing data.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `browser_sessions` ADD COLUMN `webkit_profile_name` TEXT NOT NULL DEFAULT ''"
            )
            db.execSQL(
                "ALTER TABLE `browser_sessions` ADD COLUMN `storage_mode` TEXT NOT NULL DEFAULT 'UNASSIGNED'"
            )
            db.execSQL(
                "UPDATE `browser_sessions` SET `webkit_profile_name` = 'ample_session_' || `id` WHERE `webkit_profile_name` = ''"
            )
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
}

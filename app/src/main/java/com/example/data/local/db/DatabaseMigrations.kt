package com.example.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Explicit Room migrations to ensure safe, non-destructive schema evolution
 * across Phase 1 and future Ample AutoPilot releases.
 */
object DatabaseMigrations {

    /**
     * Schema v1 -> v2:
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

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)
}

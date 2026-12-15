package com.example.privacyguardian.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Every schema change adds a Migration here and bumps PrivacyGuardianDatabase.VERSION.
 * Destructive migration is deliberately NOT enabled: historical records must survive upgrades.
 * Exported schemas in app/schemas/ allow MigrationTestHelper tests for each step.
 */
object Migrations {

    /** v2 (Phase 4): long-term "last used" time per app from UsageStatsManager. Nullable, so no backfill. */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE applications ADD COLUMN lastUsedAt INTEGER")
        }
    }

    /** v3 (Phase 9): periods during which the user-started network monitor ran. New table, no backfill. */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `vpn_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`startedAt` INTEGER NOT NULL, `lastSeenAt` INTEGER NOT NULL, `endedAt` INTEGER, `endReason` TEXT)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_vpn_sessions_startedAt` ON `vpn_sessions` (`startedAt`)")
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}

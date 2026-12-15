package com.example.privacyguardian

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.privacyguardian.data.local.database.Migrations
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrades a real v1 database file (from the exported schema app/schemas/.../1.json) to v2 and checks
 * that existing rows survive and Room's schema validation passes. Rows are test fixtures.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PrivacyGuardianDatabase::class.java
    )

    @Test
    fun migrate1To2_keepsApplications_andAddsNullableLastUsedAt() {
        helper.createDatabase(dbName, 1).use { db ->
            db.execSQL(
                """
                INSERT INTO applications (packageName, appLabel, uid, versionName, versionCode, targetSdk, minSdk,
                    isSystemApp, installerPackage, firstInstallTime, lastUpdateTime, isInstalled, isMonitored,
                    firstSeenAt, lastScannedAt)
                VALUES ('test.pkg.a', 'A', 10001, '1.0', 1, 34, 24, 0, NULL, 100, 100, 1, 1, 100, 100)
                """.trimIndent()
            )
        }

        // validateDroppedTables = true; Room compares the migrated schema with 2.json.
        helper.runMigrationsAndValidate(dbName, 2, true, *Migrations.ALL).use { db ->
            db.query("SELECT appLabel, isMonitored, lastUsedAt FROM applications WHERE packageName = 'test.pkg.a'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("A", c.getString(0))
                assertEquals(1, c.getInt(1))
                assertTrue("new column starts as NULL (= never checked)", c.isNull(2))
            }
        }
    }

    @Test
    fun migrate1To3_keepsData_andCreatesEmptyVpnSessions() {
        helper.createDatabase(dbName, 1).use { db ->
            db.execSQL(
                """
                INSERT INTO applications (packageName, appLabel, uid, versionName, versionCode, targetSdk, minSdk,
                    isSystemApp, installerPackage, firstInstallTime, lastUpdateTime, isInstalled, isMonitored,
                    firstSeenAt, lastScannedAt)
                VALUES ('test.pkg.b', 'B', 10002, '1.0', 1, 34, 24, 0, NULL, 100, 100, 1, 0, 100, 100)
                """.trimIndent()
            )
        }
        helper.runMigrationsAndValidate(dbName, 3, true, *Migrations.ALL).use { db ->
            db.query("SELECT COUNT(*) FROM applications").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
            db.query("SELECT COUNT(*) FROM vpn_sessions").use { c -> assertTrue(c.moveToFirst()); assertEquals(0, c.getInt(0)) }
            db.execSQL("INSERT INTO vpn_sessions (startedAt, lastSeenAt, endedAt, endReason) VALUES (1, 2, NULL, NULL)")
        }
    }
}

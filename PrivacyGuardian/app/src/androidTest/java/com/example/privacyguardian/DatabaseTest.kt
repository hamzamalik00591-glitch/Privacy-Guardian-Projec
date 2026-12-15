package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.data.local.entities.PermissionHistoryEntity
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room schema tests on an in-memory database. All rows here are test fixtures and never
 * touch the real app database.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseTest {

    private lateinit var db: PrivacyGuardianDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun testApp(pkg: String, now: Long = 1_000L) = ApplicationEntity(
        packageName = pkg, appLabel = pkg, uid = 10_000, versionName = "1.0", versionCode = 1,
        targetSdk = 34, minSdk = 23, isSystemApp = false, installerPackage = null,
        firstInstallTime = now, lastUpdateTime = now, firstSeenAt = now, lastScannedAt = now
    )

    @Test
    fun settings_defaultsUntilWritten_thenPersist() = runTest {
        assertNull(db.settingsDao().get())
        db.settingsDao().upsert(MonitoringSettingsEntity(inactivityThresholdDays = 7))
        assertEquals(7, db.settingsDao().get()!!.inactivityThresholdDays)
        assertTrue(db.settingsDao().get()!!.globalMonitoringEnabled)
    }

    @Test
    fun alerts_withSameDedupKey_areNotDuplicated() = runTest {
        db.applicationDao().upsert(testApp("test.pkg.a"))
        val alert = SecurityAlertEntity(
            packageName = "test.pkg.a", appLabel = "A", category = AlertCategory.NEW_SENSITIVE_PERMISSION,
            severity = AlertSeverity.MEDIUM, title = "t", evidenceSummary = "e", explanation = "x",
            recommendedAction = "r", dedupKey = "test.pkg.a:CAMERA:v2", createdAt = 1, updatedAt = 1
        )
        assertTrue(db.alertDao().insertIfNew(alert) > 0)
        assertEquals(-1L, db.alertDao().insertIfNew(alert.copy(createdAt = 2)))
        assertEquals(1, db.alertDao().observeActive().first().size)
    }

    @Test
    fun riskDistribution_usesLatestAssessmentPerInstalledApp() = runTest {
        db.applicationDao().upsertAll(listOf(testApp("test.pkg.a"), testApp("test.pkg.b")))
        fun risk(pkg: String, score: Int, at: Long) = RiskAssessmentEntity(
            packageName = pkg, score = score, category = RiskCategory.fromScore(score), factorsJson = "[]",
            ruleScore = score, mlContribution = null, engineVersion = "test", assessedAt = at
        )
        db.riskDao().insert(risk("test.pkg.a", 10, 1))
        db.riskDao().insert(risk("test.pkg.a", 80, 2)) // latest for a -> CRITICAL
        db.riskDao().insert(risk("test.pkg.b", 30, 1)) // MEDIUM

        val counts = db.riskDao().observeLatestCategoryCounts().first().associate { it.category to it.count }
        assertEquals(mapOf(RiskCategory.CRITICAL to 1, RiskCategory.MEDIUM to 1), counts)
    }

    @Test
    fun permissionHistory_survivesAppRemoval() = runTest {
        db.applicationDao().upsert(testApp("test.pkg.a"))
        db.permissionDao().insertHistory(
            listOf(
                PermissionHistoryEntity(
                    packageName = "test.pkg.a", permissionName = "android.permission.RECORD_AUDIO",
                    changeType = PermissionChangeType.NEWLY_DECLARED, previousDeclared = false, newDeclared = true,
                    previousGranted = false, newGranted = false, appVersionCode = 2, detectedAt = 5
                )
            )
        )
        db.applicationDao().markRemoved("test.pkg.a")
        assertEquals(1, db.permissionDao().observeHistory("test.pkg.a").first().size)
        assertEquals(0, db.applicationDao().observeInstalledCount().first())
    }
}

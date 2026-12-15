package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.ai.risk.RiskAssessor
import com.example.privacyguardian.ai.risk.RiskEngine
import com.example.privacyguardian.ai.risk.RiskJson
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Risk assessment on an in-memory database. Apps and permissions are SIMULATED fixtures via the scanner. */
@RunWith(AndroidJUnit4::class)
class RiskAssessorTest {

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var source: FakeAppSource
    private lateinit var notifier: FakeNotifier
    private lateinit var scanner: AppInventoryScanner
    private lateinit var assessor: RiskAssessor
    private val settings = MonitoringSettingsEntity()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        source = FakeAppSource()
        notifier = FakeNotifier()
        scanner = testScanner(db, source, notifier)
        val audit = AuditLogger(db.auditLogDao(), KeystoreCipher())
        assessor = RiskAssessor(db, AlertRepository(db.alertDao(), audit), notifier, audit)
    }

    @After
    fun tearDown() = db.close()

    private fun systemSnapshot(pkg: String) = testSnapshot(pkg, permissions = listOf(perm("CAMERA", true))).copy(isSystemApp = true)

    @Test
    fun scoresUserApps_andMonitoredSystemApps_only() = runTest {
        source.apps = listOf(
            testSnapshot("test.user", permissions = listOf(perm("CAMERA", true), perm("RECORD_AUDIO", true))),
            systemSnapshot("test.system"),
            systemSnapshot("test.system.mon")
        )
        scanner.scan()
        db.applicationDao().setMonitored("test.system.mon", true)

        val report = assessor.run(settings)
        assertEquals(2, report.assessed)
        val user = db.riskDao().observeLatest("test.user").first()!!
        // CAMERA + RECORD_AUDIO = 8 points; installer "test.installer" is neither a store nor a sideload tool.
        assertEquals(8, user.score)
        assertEquals(RiskCategory.LOW, user.category)
        assertEquals(RiskEngine.ENGINE_VERSION, user.engineVersion)
        assertNull(user.mlContribution)
        val decoded = RiskJson.decode(user.factorsJson)
        assertEquals("SENSITIVE_GRANTED", decoded.factors.single().id)
        assertTrue(decoded.unassessed.any { it.id == "NETWORK" })

        assertNull(db.riskDao().observeLatest("test.system").first())
        assertTrue(db.riskDao().observeLatest("test.system.mon").first() != null)
        val distribution = db.riskDao().observeLatestCategoryCounts().first().sumOf { it.count }
        assertEquals(2, distribution)
    }

    @Test
    fun unchangedFacts_doNotCreateNewRows_butChangesDo() = runTest {
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", true))))
        scanner.scan()
        assessor.run(settings)
        assessor.run(settings)
        assertEquals(1, db.riskDao().observeHistory("test.a").first().size)

        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", true), perm("RECORD_AUDIO", true))))
        scanner.scan()
        assessor.run(settings)
        val history = db.riskDao().observeHistory("test.a").first()
        assertEquals(2, history.size)
        assertTrue(history.first().score > history.last().score)
    }

    @Test
    fun monitoredAppRisingToHigh_alertsOnce_unmonitoredNever() = runTest {
        val risky = listOf(perm("READ_SMS", true), perm("SEND_SMS", true), perm("READ_CALL_LOG", true),
            perm("CAMERA", true), perm("RECORD_AUDIO", true), perm("READ_CONTACTS", true), perm("ACCESS_FINE_LOCATION", true))
        source.definitions = FakeAppSource.DEFAULT_DEFINITIONS + listOf("READ_SMS", "SEND_SMS", "READ_CALL_LOG").associate {
            "android.permission.$it" to com.example.privacyguardian.monitoring.permissions.PermissionDefinition("android.permission.$it", true, 1, it)
        }
        source.apps = listOf(
            testSnapshot("test.mon", permissions = risky).copy(installerPackage = null, targetSdk = 22),
            testSnapshot("test.quiet", permissions = risky).copy(installerPackage = null, targetSdk = 22)
        )
        scanner.scan()
        db.applicationDao().setMonitored("test.mon", true)

        val report = assessor.run(settings)
        assertEquals(1, report.alerts)
        val latest = db.riskDao().observeLatest("test.mon").first()!!
        // 25 high + 16 medium + 6 unknown source + 15 legacy target = 62 -> High
        assertEquals(62, latest.score)
        assertEquals(RiskCategory.HIGH, latest.category)
        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.HIGH_RISK_SCORE }
        assertEquals("test.mon", alert.packageName)
        assertEquals(AlertSeverity.MEDIUM, alert.severity)
        assertEquals(1, notifier.alerts.size)

        assessor.run(settings) // same facts: no new row, no new alert
        assertEquals(1, db.alertDao().observeActive().first().count { it.category == AlertCategory.HIGH_RISK_SCORE })
    }
}

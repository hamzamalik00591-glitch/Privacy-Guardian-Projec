package com.example.privacyguardian

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.ai.agent.InvestigationTools
import com.example.privacyguardian.ai.agent.RescanRequester
import com.example.privacyguardian.ai.agent.UsageAccessProbe
import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.litert.BehaviourAnomalyModel
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.ai.risk.RiskAssessor
import com.example.privacyguardian.data.export.ReportExporter
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.data.repository.ReportRepository
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.domain.report.ReportBuilder
import com.example.privacyguardian.domain.report.ReportRender
import com.example.privacyguardian.domain.report.TimelineKind
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import com.example.privacyguardian.security.encryption.ReportCrypto
import com.example.privacyguardian.services.vpn.NetworkMonitorController
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** Alert management, report data, PDF and encrypted export on an in-memory database (SIMULATED fixtures). */
@RunWith(AndroidJUnit4::class)
class ReportsTest {

    private lateinit var context: Context
    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var audit: AuditLogger
    private lateinit var alerts: AlertRepository
    private lateinit var reports: ReportRepository
    private lateinit var exporter: ReportExporter

    private object NoModel : BehaviourAnomalyModel {
        override val status: ModelStatus = ModelStatus.Unavailable("Not used in this test.")
        override fun score(vector: List<Float?>, baseline: BaselineProfile) = null
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        val cipher = KeystoreCipher()
        audit = AuditLogger(db.auditLogDao(), cipher)
        alerts = AlertRepository(db.alertDao(), audit)
        val network = NetworkMonitorRepository(db, cipher)
        val controller = NetworkMonitorController(context)
        val model = FakeLanguageModel()
        reports = ReportRepository(
            db, InvestigationTools(db, network, UsageAccessProbe { false }, RescanRequester { }), network,
            DeviceCapabilityChecker(context, NoModel, model, controller), model, controller, SettingsRepository(db.settingsDao(), audit)
        )
        exporter = ReportExporter(context, audit)
    }

    @After
    fun tearDown() = db.close()

    /** A monitored app with SMS, call-log and legacy target SDK rises to High and raises one alert. */
    private suspend fun seed() {
        val source = FakeAppSource()
        source.definitions = FakeAppSource.DEFAULT_DEFINITIONS + listOf("READ_SMS", "SEND_SMS", "READ_CALL_LOG").associate {
            "android.permission.$it" to com.example.privacyguardian.monitoring.permissions.PermissionDefinition("android.permission.$it", true, 1, it)
        }
        val scanner = testScanner(db, source, FakeNotifier())
        source.apps = listOf(testSnapshot("test.base"))
        scanner.scan() // baseline: nothing is "installed" in the period yet
        source.apps = listOf(
            testSnapshot("test.base"),
            testSnapshot("test.risky", installed = System.currentTimeMillis(), permissions = listOf(
                perm("READ_SMS", true), perm("SEND_SMS", true), perm("READ_CALL_LOG", true), perm("CAMERA", true),
                perm("RECORD_AUDIO", true), perm("READ_CONTACTS", true), perm("ACCESS_FINE_LOCATION", true)
            )).copy(installerPackage = null, targetSdk = 22)
        )
        scanner.scan()
        db.applicationDao().setMonitored("test.risky", true)
        RiskAssessor(db, alerts, FakeNotifier(), audit).run(MonitoringSettingsEntity())
    }

    @Test
    fun alertManagement_markAllReviewed_restore_andFilterSourceIncludesDismissed() = runTest {
        seed()
        val all = db.alertDao().observeAll().first()
        val alert = all.first()
        assertEquals(all.count { it.status == AlertStatus.NEW }, alerts.markAllReviewed().getOrThrow())
        assertTrue(db.alertDao().observeAll().first().none { it.status == AlertStatus.NEW })
        assertEquals(AlertStatus.REVIEWED, db.alertDao().get(alert.id)!!.status)
        alerts.setStatus(alert.id, AlertStatus.DISMISSED).getOrThrow()
        assertTrue(db.alertDao().observeActive().first().none { it.id == alert.id })
        assertTrue(db.alertDao().observeAll().first().any { it.id == alert.id })
        alerts.setStatus(alert.id, AlertStatus.NEW).getOrThrow()
        assertEquals(AlertStatus.NEW, db.alertDao().get(alert.id)!!.status)
        assertTrue(db.auditLogDao().observeRecent(20).first().any { it.action == "ALERTS_ALL_REVIEWED" && it.actor == AuditActor.USER })
    }

    @Test
    fun deviceAndAppReports_reflectRecords_andExportAsPdfAndEncryptedJson() = runTest {
        seed()
        val now = System.currentTimeMillis() + 1
        val from = now - 30L * 86_400_000L
        val device = reports.deviceData(from, now)
        assertEquals(2, device.installedApps)
        assertEquals(1, device.installs)
        assertEquals(db.alertDao().getBetween(from, now).size, device.alerts.size)
        assertTrue(device.alerts.any { it.title.contains("risk high") })
        assertEquals(62, device.topRisks.first().score)
        assertTrue(device.timeline.any { it.kind == TimelineKind.INSTALLED && it.appLabel == "Label test.risky" })
        assertTrue(device.timeline.any { it.kind == TimelineKind.ALERT })
        assertTrue(device.timeline.any { it.kind == TimelineKind.RISK })

        val builder = ReportBuilder()
        val report = builder.device(device, from, now, now)
        val json = JSONObject(ReportRender.json(report))
        assertEquals("device", json.getString("kind"))
        assertEquals(report.sections.size, json.getJSONArray("sections").length())

        val app = reports.appData("test.risky", from, now, now)
        assertNotNull(app)
        val appReport = builder.app(app!!, from, now, now, includeDestinations = false)
        val text = ReportRender.text(appReport)
        assertTrue(text.contains("Score: 62/100 (high) [inferred]"))
        assertTrue(text.contains("Read text messages"))

        val pdf = ByteArrayOutputStream().also { exporter.renderPdf(appReport, it) }.toByteArray()
        assertTrue(String(pdf, 0, 5, Charsets.US_ASCII) == "%PDF-")

        val file = File(context.cacheDir, "test-report.pgreport")
        exporter.writeEncrypted(report, "correct horse battery".toCharArray(), Uri.fromFile(file)).getOrThrow()
        val decrypted = String(ReportCrypto.decrypt(file.readText(), "correct horse battery".toCharArray()), Charsets.UTF_8)
        assertEquals(ReportRender.json(report), decrypted)
        assertTrue(!file.readText().contains("Label test.risky"))
        file.delete()
        assertTrue(db.auditLogDao().observeRecent(20).first().any { it.action == "REPORT_SAVED_ENCRYPTED" })
    }
}

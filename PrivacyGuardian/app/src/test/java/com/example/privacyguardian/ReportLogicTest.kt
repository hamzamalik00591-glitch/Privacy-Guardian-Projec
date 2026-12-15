package com.example.privacyguardian

import com.example.privacyguardian.ai.investigation.AnomalyEvidence
import com.example.privacyguardian.ai.investigation.AppDetailsEvidence
import com.example.privacyguardian.ai.investigation.AppFacts
import com.example.privacyguardian.ai.investigation.NetworkEvidence
import com.example.privacyguardian.ai.investigation.PermissionEvidence
import com.example.privacyguardian.ai.investigation.PolicyEvidence
import com.example.privacyguardian.ai.investigation.UsageEvidence
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.domain.model.AlertFilter
import com.example.privacyguardian.domain.model.AlertPresentation
import com.example.privacyguardian.domain.model.AlertStatusFilter
import com.example.privacyguardian.domain.report.AlertRow
import com.example.privacyguardian.domain.report.AppReportData
import com.example.privacyguardian.domain.report.CategoryRow
import com.example.privacyguardian.domain.report.DeviceReportData
import com.example.privacyguardian.domain.report.NetworkAppRow
import com.example.privacyguardian.domain.report.ReportBuilder
import com.example.privacyguardian.domain.report.ReportRender
import com.example.privacyguardian.domain.report.RiskRow
import com.example.privacyguardian.domain.report.TimelineEvent
import com.example.privacyguardian.domain.report.TimelineKind
import com.example.privacyguardian.security.encryption.ReportCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.TimeZone

/** Alert filtering, report building/rendering and export encryption. All data are SIMULATED fixtures. */
class ReportLogicTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 86_400_000L
    private val now = 20_000 * day

    private fun alert(id: Long, severity: AlertSeverity, status: AlertStatus, category: AlertCategory = AlertCategory.HIGH_RISK_SCORE) =
        SecurityAlertEntity(id, "p$id", "App $id", category, severity, "Alert $id", "e", "x", "r", status, "k$id", now - id, now - id)

    @Test
    fun alertFilters_byStatusSeverityAndCategory() {
        val all = listOf(
            alert(1, AlertSeverity.LOW, AlertStatus.NEW, AlertCategory.APP_UPDATED),
            alert(2, AlertSeverity.MEDIUM, AlertStatus.REVIEWED),
            alert(3, AlertSeverity.HIGH, AlertStatus.DISMISSED),
            alert(4, AlertSeverity.CRITICAL, AlertStatus.NEW)
        )
        assertEquals(listOf(1L, 2L, 4L), AlertPresentation.apply(all, AlertFilter()).map { it.id })
        assertEquals(listOf(3L), AlertPresentation.apply(all, AlertFilter(AlertStatusFilter.DISMISSED)).map { it.id })
        assertEquals(listOf(2L, 4L), AlertPresentation.apply(all, AlertFilter(minSeverity = AlertSeverity.MEDIUM)).map { it.id })
        assertEquals(listOf(3L, 4L), AlertPresentation.apply(all, AlertFilter(AlertStatusFilter.ALL, AlertSeverity.HIGH)).map { it.id })
        assertEquals(listOf(1L), AlertPresentation.apply(all, AlertFilter(AlertStatusFilter.ALL, category = AlertCategory.APP_UPDATED)).map { it.id })
        val counts = AlertPresentation.counts(all)
        assertEquals(3, counts[AlertStatusFilter.ACTIVE]); assertEquals(2, counts[AlertStatusFilter.NEW]); assertEquals(4, counts[AlertStatusFilter.ALL])
        assertEquals(DataProvenance.INFERRED, AlertPresentation.evidenceOrigin(AlertCategory.BEHAVIOUR_ANOMALY).provenance)
        assertEquals(DataProvenance.OBSERVED, AlertPresentation.evidenceOrigin(AlertCategory.NEW_SENSITIVE_PERMISSION).provenance)
    }

    private fun deviceData(coverage: Float, usageAccess: Boolean = true) = DeviceReportData(
        installedApps = 120, userApps = 14, monitoredApps = 3, lastScanAt = now - day, usageAccess = usageAccess,
        onDeviceAi = true, geminiNano = "unavailable", networkCoverage = coverage, networkRunning = false,
        riskCounts = mapOf(RiskCategory.HIGH to 1, RiskCategory.LOW to 9),
        topRisks = listOf(RiskRow("Notes", 62, RiskCategory.HIGH, "Highly sensitive permissions allowed")),
        sensitiveCategories = listOf(CategoryRow("Location", 2, 20), CategoryRow("Calendar", 0, 0)),
        installs = 2, updates = 5, removals = 1, permissionChanges = mapOf("granted" to 3),
        alerts = listOf(AlertRow(now - 2 * day, "Notes", "Notes: risk high (62/100)", AlertSeverity.MEDIUM, AlertStatus.NEW)),
        flaggedDays = listOf("Notes" to 2), networkConnections = 40, networkExact = 30,
        networkTopApps = listOf(NetworkAppRow("Notes", 12, 4, 3 * 1_048_576L)),
        investigations = 1, policies = 1, policyGaps = listOf("Notes" to listOf("camera, photos and video")),
        timeline = listOf(TimelineEvent(now - day, TimelineKind.INSTALLED, "Notes", "version 1.0"))
    )

    @Test
    fun deviceReport_containsEverySection_withGapsStated() {
        val b = ReportBuilder(utc, "PG test")
        val r = b.device(deviceData(coverage = 0.25f, usageAccess = false), now - 30 * day, now, now)
        assertEquals(
            listOf("Overview", "Monitoring coverage", "Risk (latest assessment per app)", "Sensitive access allowed now", "Changes in this period",
                "Alerts in this period", "Unusual behaviour (inferred)", "Network (observed metadata)", "Investigations and privacy policies", "History"),
            r.sections.map { it.title }
        )
        assertTrue(r.unavailable.any { it.startsWith("Usage history") })
        val network = r.sections.single { it.title.startsWith("Network") }
        assertTrue(network.note!!.contains("25%") && network.items.single().contains("3.0 MB"))
        assertEquals(listOf("Location: 2 user app(s), 20 app(s) in total"), r.sections.single { it.title.startsWith("Sensitive") }.items)
        assertTrue(r.sections.single { it.title == "History" }.items.single().contains("Installed · Notes: version 1.0"))

        val notMonitored = b.device(deviceData(coverage = 0f), now - 30 * day, now, now).sections.single { it.title.startsWith("Network") }
        assertTrue(notMonitored.lines.isEmpty() && notMonitored.note!!.contains("did not run"))
    }

    @Test
    fun appReport_leavesDestinationsOutUnlessAsked() {
        val app = AppFacts("p.notes", "Notes", false, true, true, "1.0", 1, 34, "com.android.vending", now - 40 * day, now - 40 * day, now, now - day)
        val data = AppReportData(
            details = AppDetailsEvidence(app, emptyList()),
            permissions = PermissionEvidence(true, emptyList(), emptyList(), false, emptyList()),
            usage = UsageEvidence(true, true, emptyList(), 7),
            anomalies = AnomalyEvidence(true, null, 0, emptyList()),
            network = NetworkEvidence(true, 5, 2, 2048, 0.5f, listOf("api.example.test")),
            risk = null, policy = PolicyEvidence(present = false), alerts = emptyList(), latestInvestigation = null, timeline = emptyList()
        )
        val b = ReportBuilder(utc)
        val without = ReportRender.text(b.app(data, now - 7 * day, now, now, includeDestinations = false), utc)
        assertFalse(without.contains("api.example.test"))
        assertTrue(without.contains("Destinations left out"))
        val with = ReportRender.text(b.app(data, now - 7 * day, now, now, includeDestinations = true), utc)
        assertTrue(with.contains("Destination: api.example.test"))
        assertTrue(with.contains("Risk") && with.contains("Not assessed"))
    }

    @Test
    fun renderers_markProvenance_andEscapeJson() {
        val r = ReportBuilder(utc).device(deviceData(0f), now - 7 * day, now, now)
        val text = ReportRender.text(r, utc)
        assertTrue(text.startsWith("Privacy Guardian device report\n"))
        assertTrue(text.contains("Installed apps (visible to Privacy Guardian): 120 [observed]"))
        assertTrue(text.contains("Not available to Privacy Guardian"))
        val json = ReportRender.json(r.copy(title = "Quote \" and \\ and\nnewline"))
        assertTrue(json.startsWith("{\"format\":\"privacy-guardian-report\""))
        assertTrue(json.contains("\"title\":\"Quote \\\" and \\\\ and\\nnewline\""))
        assertTrue(json.contains("\"provenance\":\"OBSERVED\""))
    }

    @Test
    fun encryptedExport_roundTrips_andRejectsWrongPasswordOrTampering() {
        val plain = "{\"report\":\"secret contents\"}".toByteArray()
        val file = ReportCrypto.encrypt(plain, "correct horse battery".toCharArray())
        assertFalse(file.contains("secret"))
        assertTrue(file.lines().first().contains("\"cipher\":\"AES-256-GCM\""))
        assertArrayEquals(plain, ReportCrypto.decrypt(file, "correct horse battery".toCharArray()))

        fun rejects(content: String, pw: String) {
            try { ReportCrypto.decrypt(content, pw.toCharArray()); fail("should not decrypt") } catch (e: Exception) { /* expected */ }
        }
        rejects(file, "wrong password!!")
        rejects(file.replace("\"version\":1", "\"version\":2"), "correct horse battery") // header is authenticated
        val body = file.lines()[1]
        rejects(file.replace(body, (if (body[0] == '0') "1" else "0") + body.substring(1)), "correct horse battery")
        try { ReportCrypto.encrypt(plain, "short".toCharArray()); fail("short password accepted") } catch (e: IllegalArgumentException) { /* expected */ }
        assertEquals("00ff10", ReportCrypto.hex(byteArrayOf(0, -1, 16)))
        assertArrayEquals(byteArrayOf(0, -1, 16), ReportCrypto.unhex("00ff10"))

        // Sample file for checking tools/DecryptReport.java (password: "correct horse battery").
        File("build/test-artifacts").apply { mkdirs() }.resolve("sample.pgreport").writeText(file)
    }
}

package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.ai.agent.InvestigationAgent
import com.example.privacyguardian.ai.agent.InvestigationTools
import com.example.privacyguardian.ai.agent.RescanRequester
import com.example.privacyguardian.ai.agent.UsageAccessProbe
import com.example.privacyguardian.ai.gemini.LanguageModelAvailability
import com.example.privacyguardian.ai.gemini.LanguageModelStatus
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.ai.investigation.AgentTool
import com.example.privacyguardian.ai.investigation.InvestigationJson
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.ai.risk.RiskAssessor
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.InvestigationEngine
import com.example.privacyguardian.data.local.entities.InvestigationStatus
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import com.example.privacyguardian.monitoring.permissions.PermissionDefinition
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Stands in for Gemini Nano (not present on the emulator). SIMULATED: returns fixed text. */
class FakeLanguageModel(
    var availability: LanguageModelAvailability = LanguageModelAvailability.UNAVAILABLE,
    var reply: String = ""
) : OnDeviceLanguageModel {
    val prompts = mutableListOf<String>()
    var statusChecks = 0
    override var lastStatus = LanguageModelStatus(LanguageModelAvailability.NOT_CHECKED, "")
    override suspend fun checkStatus(): LanguageModelStatus {
        statusChecks++
        lastStatus = LanguageModelStatus(availability, "fake status $availability.")
        return lastStatus
    }
    override suspend fun generate(prompt: String): String {
        prompts += prompt
        return reply
    }
}

/** The investigation agent end to end on an in-memory database. Apps and permissions are SIMULATED fixtures. */
@RunWith(AndroidJUnit4::class)
class InvestigationAgentTest {

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var source: FakeAppSource
    private lateinit var notifier: FakeNotifier
    private lateinit var scanner: AppInventoryScanner
    private lateinit var assessor: RiskAssessor
    private lateinit var model: FakeLanguageModel
    private lateinit var agent: InvestigationAgent
    private var rescans = 0
    private val settings = MonitoringSettingsEntity()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        source = FakeAppSource()
        source.definitions = FakeAppSource.DEFAULT_DEFINITIONS + listOf("READ_SMS", "SEND_SMS", "READ_CALL_LOG").associate {
            "android.permission.$it" to PermissionDefinition("android.permission.$it", true, 1, it)
        }
        notifier = FakeNotifier()
        scanner = testScanner(db, source, notifier)
        val audit = AuditLogger(db.auditLogDao(), KeystoreCipher())
        assessor = RiskAssessor(db, AlertRepository(db.alertDao(), audit), notifier, audit)
        model = FakeLanguageModel()
        rescans = 0
        val tools = InvestigationTools(
            db, com.example.privacyguardian.data.repository.NetworkMonitorRepository(db, KeystoreCipher()),
            UsageAccessProbe { false }, RescanRequester { rescans++ }
        )
        agent = InvestigationAgent(db, tools, model, SettingsRepository(db.settingsDao(), audit), audit)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seed(pkg: String = "test.a") {
        source.apps = listOf(testSnapshot(pkg, permissions = listOf(perm("CAMERA", true), perm("READ_CONTACTS", true), perm("RECORD_AUDIO"))))
        scanner.scan()
        assessor.run(settings)
    }

    private suspend fun load(id: Long): AIInvestigationEntity = db.investigationDao().get(id)!!

    @Test
    fun userInvestigation_findingsPointAtRealRecords_andTemplateExplainsWhenNanoUnavailable() = runTest {
        seed()
        val id = agent.investigate("test.a", InvestigationTrigger.user(), useLanguageModel = true)
        val inv = load(id)
        assertEquals(InvestigationStatus.COMPLETED, inv.status)
        assertEquals(InvestigationEngine.LOCAL_TEMPLATE, inv.engine)
        assertNotNull(inv.completedAt)

        val decoded = InvestigationJson.decodeFindings(inv.findingsJson)
        assertEquals(InvestigationJson.Narration("LOCAL_TEMPLATE", decoded.narration.note), decoded.narration)
        assertTrue(decoded.narration.note!!.contains("not available"))
        assertEquals(7, decoded.steps.size)
        assertTrue(decoded.steps.all { it.ok && it.tool.readOnly })

        // Granted CAMERA + READ_CONTACTS rows, not the ungranted RECORD_AUDIO.
        val grantedIds = db.permissionDao().getAppPermissions("test.a").filter { it.isGranted }.map { it.id }.sorted()
        val sensitive = decoded.findings.single { it.id == "SENSITIVE_GRANTED" }
        assertEquals(grantedIds, sensitive.evidenceIds.sorted())
        assertEquals(DataProvenance.OBSERVED, sensitive.provenance)
        val risk = decoded.findings.single { it.id == "RISK_SCORE" }
        assertEquals(listOf(db.riskDao().observeLatest("test.a").first()!!.id), risk.evidenceIds)
        assertEquals(DataProvenance.INFERRED, risk.provenance)

        val unavailable = InvestigationJson.decodeUnavailable(inv.unavailableEvidenceJson).map { it.item }
        assertTrue(unavailable.contains("Usage history"))
        assertTrue(unavailable.contains("Network connections and data sent"))
        assertTrue(unavailable.contains("When the app used its permissions"))
        assertEquals(unavailable.size, unavailable.distinct().size)

        assertTrue(InvestigationJson.decodeRecommendations(inv.recommendationsJson).isNotEmpty())
        assertTrue(inv.summary!!.contains("Label test.a"))
        assertEquals(0, rescans)
        assertTrue(model.prompts.isEmpty())
        val audit = db.auditLogDao().observeRecent(50).first()
        assertTrue(audit.any { it.actor == AuditActor.AGENT && it.action == "INVESTIGATION_COMPLETED" && it.targetPackage == "test.a" })
    }

    @Test
    fun staleEvidence_userRequest_queuesOneRescan_automaticNever() = runTest {
        seed()
        val later = System.currentTimeMillis() + 2 * 60 * 60 * 1000L
        val id = agent.investigate("test.a", InvestigationTrigger.user(), useLanguageModel = false, now = later)
        val decoded = InvestigationJson.decodeFindings(load(id).findingsJson)
        assertEquals(1, rescans)
        assertTrue(decoded.steps.any { it.tool == AgentTool.REQUEST_RESCAN })
        assertTrue(decoded.findings.any { it.id == "RESCAN_REQUESTED" })

        agent.investigate("test.a", InvestigationTrigger(AlertCategory.APP_UPDATED.name, null), useLanguageModel = false, now = later)
        assertEquals(1, rescans)
    }

    @Test
    fun nanoText_mentioningPermissionNotInEvidence_isRejected() = runTest {
        seed()
        model.availability = LanguageModelAvailability.AVAILABLE
        model.reply = "Label test.a records your microphone all day."
        val inv = load(agent.investigate("test.a", InvestigationTrigger.user(), useLanguageModel = true))
        assertEquals(InvestigationEngine.LOCAL_TEMPLATE, inv.engine)
        assertFalse(inv.summary!!.contains("all day"))
        assertTrue(InvestigationJson.decodeFindings(inv.findingsJson).narration.note!!.contains("rejected"))
        assertEquals(1, model.prompts.size)
    }

    @Test
    fun nanoText_withinEvidence_isUsed_andPromptHoldsOnlyFindings() = runTest {
        seed()
        model.availability = LanguageModelAvailability.AVAILABLE
        model.reply = "Label test.a is allowed to use the camera and read contacts. These are observed facts. " +
            "The risk score describes exposure, not intent. You decide whether to change anything."
        val inv = load(agent.investigate("test.a", InvestigationTrigger.user(), useLanguageModel = true))
        assertEquals(InvestigationEngine.GEMINI_NANO, inv.engine)
        assertEquals(model.reply, inv.summary)
        val prompt = model.prompts.single()
        assertTrue(prompt.contains("\"app\":\"Label test.a\"") && prompt.contains("\"findings\":["))
        assertFalse("record tables and ids stay out of the prompt", prompt.contains("app_permissions") || prompt.contains("evidenceIds"))
    }

    @Test
    fun automatic_investigatesNewMediumAlertOfMonitoredApp_once_withoutLanguageModel() = runTest {
        val risky = listOf(perm("READ_SMS", true), perm("SEND_SMS", true), perm("READ_CALL_LOG", true),
            perm("CAMERA", true), perm("RECORD_AUDIO", true), perm("READ_CONTACTS", true), perm("ACCESS_FINE_LOCATION", true))
        source.apps = listOf(
            testSnapshot("test.mon", permissions = risky).copy(installerPackage = null, targetSdk = 22),
            testSnapshot("test.quiet", permissions = risky).copy(installerPackage = null, targetSdk = 22)
        )
        scanner.scan()
        db.applicationDao().setMonitored("test.mon", true)
        assessor.run(settings)
        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.HIGH_RISK_SCORE }

        assertEquals(1, agent.runAutomatic(settings))
        assertEquals(0, agent.runAutomatic(settings))
        val inv = db.investigationDao().findForTrigger(AlertCategory.HIGH_RISK_SCORE.name, alert.id)!!
        assertEquals("test.mon", inv.packageName)
        assertEquals(InvestigationStatus.COMPLETED, inv.status)
        assertEquals(InvestigationEngine.LOCAL_TEMPLATE, inv.engine)
        assertEquals(0, model.statusChecks)
        val decoded = InvestigationJson.decodeFindings(inv.findingsJson)
        assertTrue(decoded.findings.any { it.id == "TRIGGER" && it.evidenceIds == listOf(alert.id) })
        assertTrue(decoded.findings.single { it.id == "SENSITIVE_GRANTED" }.detail.contains("Read text messages"))
        // Opening the alert's investigation reuses the automatic one.
        assertEquals(inv.id, agent.startForAlert(alert.id))
        assertEquals(1, db.investigationDao().observeRecent(10).first().size)

        assertEquals(0, agent.runAutomatic(settings.copy(onDeviceAiEnabled = false)))
    }

    @Test
    fun unknownApp_isRefused_andInterruptedRowsAreClosed() = runTest {
        val refused = runCatching { agent.investigate("test.missing", InvestigationTrigger.user(), useLanguageModel = false) }
        assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
        assertTrue(db.investigationDao().observeRecent(10).first().isEmpty())

        seed()
        val stuckId = db.investigationDao().insert(
            AIInvestigationEntity(
                packageName = "test.a", triggerType = InvestigationTrigger.USER_REQUEST, triggerRefId = null,
                status = InvestigationStatus.RUNNING, engine = null, findingsJson = "{}", summary = null,
                recommendationsJson = "[]", unavailableEvidenceJson = "[]", createdAt = 1_000, completedAt = null
            )
        )
        // The agent also does this once at start-up (asynchronously), so only the end state is asserted.
        db.investigationDao().failInterrupted(startedBefore = 2_000, now = 3_000)
        val stuck = load(stuckId)
        assertEquals(InvestigationStatus.FAILED, stuck.status)
        assertTrue(stuck.summary!!.contains("Interrupted"))
    }
}

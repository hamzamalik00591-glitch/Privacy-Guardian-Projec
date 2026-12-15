package com.example.privacyguardian.ai.agent

import android.util.Log
import com.example.privacyguardian.ai.gemini.LanguageModelAvailability
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.ai.investigation.AgentTool
import com.example.privacyguardian.ai.investigation.Confidence
import com.example.privacyguardian.ai.investigation.Finding
import com.example.privacyguardian.ai.investigation.FindingRules
import com.example.privacyguardian.ai.investigation.FindingSeverity
import com.example.privacyguardian.ai.investigation.InvestigationContext
import com.example.privacyguardian.ai.investigation.InvestigationJson
import com.example.privacyguardian.ai.investigation.InvestigationOutcome
import com.example.privacyguardian.ai.investigation.InvestigationPlanner
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.ai.investigation.NarrationGuard
import com.example.privacyguardian.ai.investigation.NarrationPrompt
import com.example.privacyguardian.ai.investigation.Recommender
import com.example.privacyguardian.ai.investigation.TemplateNarrator
import com.example.privacyguardian.ai.investigation.ToolResult
import com.example.privacyguardian.ai.investigation.ToolStep
import com.example.privacyguardian.ai.investigation.UnavailableEvidence
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.InvestigationEngine
import com.example.privacyguardian.data.local.entities.InvestigationStatus
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.security.audit.AuditLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * The investigation agent. A deterministic orchestrator: [InvestigationPlanner] picks the tools from the
 * trigger, [InvestigationTools] read Privacy Guardian's own records, [FindingRules] turn them into findings
 * with sources, record ids and confidence, and [Recommender] suggests what the user could do. A language
 * model (Gemini Nano, on device) may only word the summary from those findings, and its text is checked by
 * [NarrationGuard]; otherwise the deterministic [TemplateNarrator] is used.
 *
 * The agent never changes permissions, apps or settings. Its only action is asking for a rescan, which
 * enqueues the normal scan. Every run is written to the encrypted audit log with actor AGENT.
 */
@Singleton
class InvestigationAgent @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val tools: InvestigationTools,
    private val languageModel: OnDeviceLanguageModel,
    private val settingsRepository: SettingsRepository,
    private val auditLogger: AuditLogger
) {
    /** Runs user-started investigations so they finish even when the screen that started them closes. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val createdAt = System.currentTimeMillis()

    init {
        // Rows left PENDING/RUNNING by an earlier process can never finish: mark them failed once.
        scope.launch {
            runCatching { database.investigationDao().failInterrupted(startedBefore = createdAt, now = System.currentTimeMillis()) }
        }
    }

    /** Creates the record and runs the investigation in the background. Returns its id at once. */
    suspend fun start(packageName: String, trigger: InvestigationTrigger): Long {
        val now = System.currentTimeMillis()
        val id = createPending(packageName, trigger, now)
        auditLogger.log(AuditActor.USER, "INVESTIGATION_REQUESTED", packageName, "id=$id trigger=${trigger.type}")
        scope.launch { execute(id, packageName, trigger, useLanguageModel = true, now = System.currentTimeMillis()) }
        return id
    }

    /**
     * Investigation for an alert: returns the existing one for this alert if it did not fail, otherwise
     * starts a new one. Null when the alert does not exist or is not about an app.
     */
    suspend fun startForAlert(alertId: Long): Long? {
        val alert = database.alertDao().get(alertId) ?: return null
        val packageName = alert.packageName ?: return null
        database.investigationDao().findForTrigger(alert.category.name, alert.id)
            ?.takeIf { it.status != InvestigationStatus.FAILED }
            ?.let { return it.id }
        return start(packageName, triggerFor(alert))
    }

    /** Runs one investigation to completion in the caller's coroutine (worker and tests). Returns its id. */
    suspend fun investigate(
        packageName: String,
        trigger: InvestigationTrigger,
        useLanguageModel: Boolean,
        now: Long = System.currentTimeMillis()
    ): Long {
        val id = createPending(packageName, trigger, now)
        execute(id, packageName, trigger, useLanguageModel, now)
        return id
    }

    /**
     * After each scan: investigates new MEDIUM+ alerts of monitored apps from the last week that have no
     * investigation yet (at most [MAX_AUTOMATIC_PER_RUN]). These use the template narrator, because Gemini
     * Nano only runs while Privacy Guardian is on screen. Also applies the history retention setting.
     */
    suspend fun runAutomatic(settings: MonitoringSettingsEntity, now: Long = System.currentTimeMillis()): Int {
        val dao = database.investigationDao()
        dao.deleteOlderThan(now - TimeUnit.DAYS.toMillis(settings.dataRetentionDays.toLong()))
        if (!settings.onDeviceAiEnabled) return 0
        var started = 0
        for (alert in database.alertDao().getNewAppAlertsSince(now - TimeUnit.DAYS.toMillis(AUTOMATIC_LOOKBACK_DAYS))) {
            if (started >= MAX_AUTOMATIC_PER_RUN) break
            if (alert.severity < AlertSeverity.MEDIUM) continue
            val packageName = alert.packageName ?: continue
            val app = database.applicationDao().get(packageName) ?: continue
            if (!app.isInstalled || !app.isMonitored) continue
            if (dao.findForTrigger(alert.category.name, alert.id) != null) continue
            investigate(packageName, triggerFor(alert), useLanguageModel = false, now = now)
            started++
        }
        return started
    }

    private suspend fun createPending(packageName: String, trigger: InvestigationTrigger, now: Long): Long {
        require(database.applicationDao().get(packageName) != null) { "$packageName is not in Privacy Guardian's records" }
        return database.investigationDao().insert(
            AIInvestigationEntity(
                packageName = packageName, triggerType = trigger.type, triggerRefId = trigger.refId,
                status = InvestigationStatus.PENDING, engine = null, findingsJson = "{}", summary = null,
                recommendationsJson = "[]", unavailableEvidenceJson = "[]", createdAt = now, completedAt = null
            )
        )
    }

    private suspend fun execute(id: Long, packageName: String, trigger: InvestigationTrigger, useLanguageModel: Boolean, now: Long) {
        lock.withLock {
            val dao = database.investigationDao()
            val pending = dao.get(id) ?: return
            dao.update(pending.copy(status = InvestigationStatus.RUNNING))
            try {
                val settings = settingsRepository.current()
                val (outcome, ctx) = gather(packageName, trigger, settings, now)
                val label = ctx.app?.app?.label ?: packageName
                val narration = narrate(label, outcome, useLanguageModel && settings.onDeviceAiEnabled, settings.onDeviceAiEnabled)
                dao.update(
                    pending.copy(
                        status = InvestigationStatus.COMPLETED,
                        engine = narration.engine,
                        findingsJson = InvestigationJson.encodeFindings(outcome, InvestigationJson.Narration(narration.engine.name, narration.note)),
                        summary = narration.text,
                        recommendationsJson = InvestigationJson.encodeRecommendations(outcome.recommendations),
                        unavailableEvidenceJson = InvestigationJson.encodeUnavailable(outcome.unavailable),
                        completedAt = System.currentTimeMillis()
                    )
                )
                auditLogger.log(
                    AuditActor.AGENT, "INVESTIGATION_COMPLETED", packageName,
                    "id=$id trigger=${trigger.type} tools=${outcome.steps.joinToString(",") { it.tool.name }} " +
                        "findings=${outcome.findings.size} attention=${outcome.attention} engine=${narration.engine}"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Investigation $id failed", e)
                dao.update(
                    pending.copy(
                        status = InvestigationStatus.FAILED,
                        summary = "Investigation failed: ${e.message ?: e.javaClass.simpleName}",
                        completedAt = System.currentTimeMillis()
                    )
                )
                auditLogger.log(AuditActor.AGENT, "INVESTIGATION_FAILED", packageName, "id=$id error=${e.message}")
            }
        }
    }

    /** Runs the plan's tools in order and builds the structured outcome. */
    private suspend fun gather(
        packageName: String,
        trigger: InvestigationTrigger,
        settings: MonitoringSettingsEntity,
        now: Long
    ): Pair<InvestigationOutcome, InvestigationContext> {
        val plan = InvestigationPlanner.plan(trigger)
        var ctx = InvestigationContext(trigger, now)
        val findings = ArrayList<Finding>(FindingRules.trigger(trigger))
        val unavailable = ArrayList<UnavailableEvidence>()
        val steps = ArrayList<ToolStep>()

        for (tool in plan) {
            val started = System.nanoTime()
            try {
                val result: ToolResult = when (tool) {
                    AgentTool.GET_APP_DETAILS -> {
                        val e = tools.getAppDetails(packageName) ?: throw IllegalStateException("$packageName is not in Privacy Guardian's records")
                        ctx = ctx.copy(
                            app = e,
                            riskNotScoredReason = when {
                                !e.app.isInstalled -> "Removed apps are not scored."
                                e.app.isSystemApp && !e.app.isMonitored -> "Preinstalled system apps are scored only when you monitor them."
                                else -> null
                            }
                        )
                        FindingRules.appDetails(e, now)
                    }
                    AgentTool.GET_PERMISSION_HISTORY -> tools.getPermissionHistory(packageName, now).let {
                        ctx = ctx.copy(permissions = it); FindingRules.permissions(it, now)
                    }
                    AgentTool.GET_USAGE -> tools.getUsage(packageName, settings, now).let {
                        ctx = ctx.copy(usage = it); FindingRules.usage(it, ctx.app?.app, ctx.permissions, now)
                    }
                    AgentTool.GET_ANOMALIES -> tools.getAnomalies(packageName, settings, now).let {
                        ctx = ctx.copy(anomalies = it); FindingRules.anomalies(it, now)
                    }
                    AgentTool.GET_NETWORK_METADATA -> tools.getNetworkMetadata(packageName, settings, now).let {
                        ctx = ctx.copy(network = it); FindingRules.network(it)
                    }
                    AgentTool.GET_PRIVACY_POLICY -> tools.getPrivacyPolicy(packageName).let {
                        ctx = ctx.copy(policy = it); FindingRules.policy(it, now)
                    }
                    AgentTool.GET_RISK_SCORE -> {
                        ctx = ctx.copy(risk = tools.getRiskScore(packageName)); FindingRules.risk(ctx)
                    }
                    AgentTool.REQUEST_RESCAN -> ToolResult(emptyList()) // Never planned; requested below when evidence is stale.
                }
                findings += result.findings
                unavailable += result.unavailable
                steps += ToolStep(tool, true, elapsedMs(started))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                steps += ToolStep(tool, false, elapsedMs(started), e.message)
                // Without the app record there is nothing to investigate.
                if (tool == AgentTool.GET_APP_DETAILS) throw e
                unavailable += UnavailableEvidence(tool.label, "The tool could not read its records: ${e.message ?: e.javaClass.simpleName}.")
            }

            if (tool == AgentTool.GET_APP_DETAILS) {
                val lastScan = ctx.app?.app?.lastScannedAt ?: 0L
                if (InvestigationPlanner.shouldRequestRescan(trigger, lastScan, now)) {
                    val t = System.nanoTime()
                    tools.requestRescan()
                    ctx = ctx.copy(rescanRequested = true)
                    steps += ToolStep(AgentTool.REQUEST_RESCAN, true, elapsedMs(t), "Scan queued")
                    findings += Finding(
                        id = "RESCAN_REQUESTED",
                        title = "Fresh scan requested",
                        detail = "This app's records were last refreshed ${FindingRules.ago(lastScan, now)}, so a new scan was queued. " +
                            "Run the investigation again once it finishes to include any changes.",
                        severity = FindingSeverity.INFO,
                        evidenceSource = "Privacy Guardian scan schedule",
                        evidenceTable = "applications",
                        evidenceIds = emptyList(),
                        provenance = DataProvenance.OBSERVED,
                        confidence = Confidence.HIGH,
                        tool = AgentTool.REQUEST_RESCAN
                    )
                    auditLogger.log(AuditActor.AGENT, "RESCAN_REQUESTED", packageName, "reason=stale evidence")
                }
            }
        }

        val ordered = findings.sortedWith(compareByDescending<Finding> { it.severity }.thenBy { if (it.id == "TRIGGER") 0 else 1 })
        val distinctUnavailable = unavailable.distinctBy { it.item }
        val outcome = InvestigationOutcome(
            plan = plan,
            steps = steps,
            findings = ordered,
            unavailable = distinctUnavailable,
            recommendations = Recommender.recommend(ordered, ctx),
            attention = FindingRules.attention(ordered)
        )
        return outcome to ctx
    }

    private data class NarrationResult(val engine: InvestigationEngine, val text: String, val note: String)

    private suspend fun narrate(label: String, outcome: InvestigationOutcome, allowModel: Boolean, aiEnabled: Boolean): NarrationResult {
        val template = TemplateNarrator.narrate(label, outcome)
        if (!allowModel) {
            return NarrationResult(
                InvestigationEngine.LOCAL_TEMPLATE, template,
                if (!aiEnabled) "On-device AI is turned off in Settings, so the template explanation is used."
                else "Automatic investigations use the template explanation: Gemini Nano only runs while Privacy Guardian is on screen."
            )
        }
        val status = languageModel.checkStatus()
        if (status.availability != LanguageModelAvailability.AVAILABLE) {
            return NarrationResult(
                InvestigationEngine.LOCAL_TEMPLATE, template,
                "Gemini Nano is not available (${status.detail}) The template explanation is used."
            )
        }
        val evidence = NarrationPrompt.evidenceJson(label, outcome)
        return try {
            val text = languageModel.generate(NarrationPrompt.prompt(evidence)).trim()
            val verdict = NarrationGuard.check(text, evidence, NarrationPrompt.findingsText(outcome))
            if (verdict.accepted) {
                NarrationResult(
                    InvestigationEngine.GEMINI_NANO, text,
                    "Worded by Gemini Nano on this device from the findings below, and checked against them. It adds no evidence of its own."
                )
            } else {
                NarrationResult(
                    InvestigationEngine.LOCAL_TEMPLATE, template,
                    "Gemini Nano's text was rejected by the evidence check (${verdict.problems.first()}), so the template explanation is used."
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NarrationResult(
                InvestigationEngine.LOCAL_TEMPLATE, template,
                "Gemini Nano could not produce text (${e.message ?: e.javaClass.simpleName}), so the template explanation is used."
            )
        }
    }

    private fun elapsedMs(startNanos: Long) = (System.nanoTime() - startNanos) / 1_000_000

    companion object {
        const val MAX_AUTOMATIC_PER_RUN = 3
        const val AUTOMATIC_LOOKBACK_DAYS = 7L
        private const val TAG = "InvestigationAgent"

        fun triggerFor(alert: SecurityAlertEntity) = InvestigationTrigger(
            type = alert.category.name, refId = alert.id, alertTitle = alert.title, alertEvidence = alert.evidenceSummary
        )
    }
}

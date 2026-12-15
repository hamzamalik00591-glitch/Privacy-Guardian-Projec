package com.example.privacyguardian

import com.example.privacyguardian.ai.investigation.AgentTool
import com.example.privacyguardian.ai.investigation.AnomalyEvidence
import com.example.privacyguardian.ai.investigation.AnomalyFact
import com.example.privacyguardian.ai.investigation.AppDetailsEvidence
import com.example.privacyguardian.ai.investigation.AppFacts
import com.example.privacyguardian.ai.investigation.AttentionLevel
import com.example.privacyguardian.ai.investigation.BehaviourDayFact
import com.example.privacyguardian.ai.investigation.Confidence
import com.example.privacyguardian.ai.investigation.EvidenceLine
import com.example.privacyguardian.ai.investigation.FindingRules
import com.example.privacyguardian.ai.investigation.FindingSeverity
import com.example.privacyguardian.ai.investigation.GrantedPermissionFact
import com.example.privacyguardian.ai.investigation.InvestigationContext
import com.example.privacyguardian.ai.investigation.InvestigationOutcome
import com.example.privacyguardian.ai.investigation.InvestigationPlanner
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.ai.investigation.NarrationGuard
import com.example.privacyguardian.ai.investigation.NarrationPrompt
import com.example.privacyguardian.ai.investigation.NetworkEvidence
import com.example.privacyguardian.ai.investigation.PermissionChangeFact
import com.example.privacyguardian.ai.investigation.PermissionEvidence
import com.example.privacyguardian.ai.investigation.RecommendationAction
import com.example.privacyguardian.ai.investigation.Recommender
import com.example.privacyguardian.ai.investigation.RiskEvidence
import com.example.privacyguardian.ai.investigation.SpecialAccessFact
import com.example.privacyguardian.ai.investigation.TemplateNarrator
import com.example.privacyguardian.ai.investigation.UsageDayFact
import com.example.privacyguardian.ai.investigation.UsageEvidence
import com.example.privacyguardian.ai.risk.RiskFactor
import com.example.privacyguardian.ai.risk.UnassessedFactor
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure investigation logic: planner, finding rules, recommender, template narrator, narration guard. */
class InvestigationLogicTest {

    private val day = 86_400_000L
    private val now = 1_000 * day
    private val p = "android.permission."

    private fun app(lastUsedAt: Long? = now - day, monitored: Boolean = true, installedAt: Long = now - 100 * day) = AppFacts(
        packageName = "test.app", label = "Test App", isSystemApp = false, isInstalled = true, isMonitored = monitored,
        versionName = "1.0", versionCode = 1, targetSdk = 34, installerPackage = "com.android.vending",
        firstInstallTime = installedAt, lastUpdateTime = installedAt, lastScannedAt = now, lastUsedAt = lastUsedAt
    )

    private fun perms(vararg granted: Pair<String, Sensitivity>, special: List<String> = emptyList(), changes: List<PermissionChangeFact> = emptyList()) =
        PermissionEvidence(
            scanned = true,
            granted = granted.mapIndexed { i, (n, s) -> GrantedPermissionFact(i + 1L, p + n, s) },
            specialAccessOn = special.mapIndexed { i, n -> SpecialAccessFact(100L + i, p + n) },
            specialAccessRead = special.isNotEmpty(),
            recentChanges = changes
        )

    // ---------------- planner ----------------

    @Test
    fun planner_isDeterministic_andBracketsWithDetailsAndRisk() {
        for (type in AlertCategory.entries.map { it.name } + InvestigationTrigger.USER_REQUEST + "SOMETHING_ELSE") {
            val t = InvestigationTrigger(type)
            val plan = InvestigationPlanner.plan(t)
            assertEquals(plan, InvestigationPlanner.plan(t))
            assertEquals(AgentTool.GET_APP_DETAILS, plan.first())
            assertEquals(AgentTool.GET_RISK_SCORE, plan.last())
            assertFalse("rescan is never planned", AgentTool.REQUEST_RESCAN in plan)
            assertEquals(plan.size, plan.distinct().size)
            if (AgentTool.GET_USAGE in plan && AgentTool.GET_PERMISSION_HISTORY in plan) {
                assertTrue(plan.indexOf(AgentTool.GET_PERMISSION_HISTORY) < plan.indexOf(AgentTool.GET_USAGE))
            }
        }
        assertEquals(7, InvestigationPlanner.plan(InvestigationTrigger.user()).size)
        assertTrue(AgentTool.GET_PRIVACY_POLICY in InvestigationPlanner.plan(InvestigationTrigger(AlertCategory.NEW_SENSITIVE_PERMISSION.name)))
        assertTrue(AgentTool.GET_ANOMALIES in InvestigationPlanner.plan(InvestigationTrigger(AlertCategory.BEHAVIOUR_ANOMALY.name)))
        assertFalse(AgentTool.GET_ANOMALIES in InvestigationPlanner.plan(InvestigationTrigger(AlertCategory.NEW_SENSITIVE_PERMISSION.name)))
    }

    @Test
    fun rescan_onlyForStaleUserRequests() {
        val stale = now - InvestigationPlanner.STALE_EVIDENCE_MS - 1
        assertTrue(InvestigationPlanner.shouldRequestRescan(InvestigationTrigger.user(), stale, now))
        assertFalse(InvestigationPlanner.shouldRequestRescan(InvestigationTrigger.user(), now - 60_000, now))
        assertFalse(InvestigationPlanner.shouldRequestRescan(InvestigationTrigger(AlertCategory.HIGH_RISK_SCORE.name, 3), stale, now))
    }

    // ---------------- finding rules ----------------

    @Test
    fun permissions_highSensitivityIsConcern_withEvidenceIds_andUnavailableAccessHistory() {
        val r = FindingRules.permissions(perms("READ_SMS" to Sensitivity.HIGH, "CAMERA" to Sensitivity.MEDIUM, "READ_CALENDAR" to Sensitivity.LOW), now)
        val f = r.findings.single { it.id == "SENSITIVE_GRANTED" }
        assertEquals(FindingSeverity.CONCERN, f.severity)
        assertEquals(listOf(1L, 2L), f.evidenceIds) // low-sensitivity calendar is not listed
        assertEquals("app_permissions", f.evidenceTable)
        assertEquals(DataProvenance.OBSERVED, f.provenance)
        assertEquals(Confidence.HIGH, f.confidence)
        assertTrue(f.detail.contains("Read text messages") && f.detail.contains("Camera"))
        assertTrue(r.unavailable.any { it.item.startsWith("When the app used") })
    }

    @Test
    fun permissions_mediumOnlyIsNotice_noneIsInfo_specialAccessIsConcern() {
        assertEquals(FindingSeverity.NOTICE, FindingRules.permissions(perms("CAMERA" to Sensitivity.MEDIUM), now).findings.single().severity)
        val none = FindingRules.permissions(perms(), now).findings.single()
        assertEquals("NO_SENSITIVE_GRANTED", none.id)
        val special = FindingRules.permissions(perms(special = listOf("SYSTEM_ALERT_WINDOW")), now).findings.single { it.id == "SPECIAL_ACCESS_ON" }
        assertEquals(FindingSeverity.CONCERN, special.severity)
        assertEquals(listOf(100L), special.evidenceIds)
        assertEquals("sensitive_operations", special.evidenceTable)
    }

    @Test
    fun permissions_notScanned_isUnavailable_notInvented() {
        val r = FindingRules.permissions(PermissionEvidence(false, emptyList(), emptyList(), false, emptyList()), now)
        assertTrue(r.findings.isEmpty())
        assertEquals("Permissions", r.unavailable.first().item)
    }

    @Test
    fun permissionChanges_onlyRecentSensitive() {
        val changes = listOf(
            PermissionChangeFact(7, p + "CAMERA", PermissionChangeType.GRANTED, Sensitivity.MEDIUM, now - 2 * day),
            PermissionChangeFact(8, p + "READ_CALENDAR", PermissionChangeType.GRANTED, Sensitivity.LOW, now - day),
            PermissionChangeFact(9, p + "RECORD_AUDIO", PermissionChangeType.NEWLY_DECLARED, Sensitivity.MEDIUM, now - 40 * day)
        )
        val f = FindingRules.permissions(perms(changes = changes), now).findings.single { it.id == "RECENT_PERMISSION_CHANGES" }
        assertEquals(listOf(7L), f.evidenceIds)
        assertTrue(f.detail.contains("Camera granted 2 days ago"))
    }

    @Test
    fun usage_noAccess_isUnavailable() {
        val r = FindingRules.usage(UsageEvidence(false, true, emptyList(), 7), app(), null, now)
        assertTrue(r.findings.isEmpty())
        assertEquals("Usage history", r.unavailable.single().item)
    }

    @Test
    fun usage_inactiveWithAccess_backgroundWithoutUse() {
        val days = listOf(
            UsageDayFact(1, now - day, 2 * 60_000, 1, 90 * 60_000),
            UsageDayFact(2, now - 2 * day, 30 * 60_000, 5, 10 * 60_000)
        )
        val r = FindingRules.usage(
            UsageEvidence(true, true, days, 7), app(lastUsedAt = now - 20 * day),
            perms("ACCESS_FINE_LOCATION" to Sensitivity.MEDIUM), now
        )
        val inactive = r.findings.single { it.id == "INACTIVE_WITH_ACCESS" }
        assertTrue(inactive.title.contains("20+ days"))
        assertEquals(listOf(p + "ACCESS_FINE_LOCATION"), inactive.permissions)
        assertEquals(listOf(1L), r.findings.single { it.id == "BACKGROUND_WITHOUT_USE" }.evidenceIds)
        assertEquals(listOf(1L, 2L), r.findings.single { it.id == "USAGE_SUMMARY" }.evidenceIds)
    }

    @Test
    fun usage_recentlyUsedOrNoAccessHeld_isNotInactive() {
        val ev = UsageEvidence(true, true, emptyList(), 7)
        assertNull(FindingRules.usage(ev, app(lastUsedAt = now - day), perms("CAMERA" to Sensitivity.MEDIUM), now).findings.firstOrNull { it.id == "INACTIVE_WITH_ACCESS" })
        assertNull(FindingRules.usage(ev, app(lastUsedAt = now - 30 * day), perms(), now).findings.firstOrNull { it.id == "INACTIVE_WITH_ACCESS" })
        // Installed less than the threshold ago: not called inactive even with no recorded use.
        assertNull(FindingRules.usage(ev, app(lastUsedAt = 0, installedAt = now - 2 * day), perms("CAMERA" to Sensitivity.MEDIUM), now)
            .findings.firstOrNull { it.id == "INACTIVE_WITH_ACCESS" })
    }

    private fun anomaly(id: Long, method: AnomalyMethod, flagged: Boolean, score: Float = 0.7f) =
        AnomalyFact(id, method, score, flagged, if (method == AnomalyMethod.ML_LITERT) "ae-v1-sim" else "zscore-v1",
            listOf(EvidenceLine("Screen time (min)", 300f, 40f, 6f)))

    @Test
    fun anomalies_mlWithoutStatisticalAgreement_isLowConfidence_inferred() {
        val days = listOf(BehaviourDayFact(now - day, anomaly(11, AnomalyMethod.ML_LITERT, true), anomaly(12, AnomalyMethod.STATISTICAL_FALLBACK, false)))
        val f = FindingRules.anomalies(AnomalyEvidence(true, BaselineStatus.ESTABLISHED, 20, days), now).findings.single()
        assertEquals("UNUSUAL_DAYS", f.id)
        assertEquals(DataProvenance.INFERRED, f.provenance)
        assertEquals(Confidence.LOW, f.confidence)
        assertEquals(listOf(11L), f.evidenceIds)
        assertTrue(f.detail.contains("simulated data") && f.detail.contains("not the same as harmful"))

        val agreed = listOf(BehaviourDayFact(now - day, anomaly(11, AnomalyMethod.ML_LITERT, true), anomaly(12, AnomalyMethod.STATISTICAL_FALLBACK, true)))
        assertEquals(Confidence.MEDIUM, FindingRules.anomalies(AnomalyEvidence(true, BaselineStatus.ESTABLISHED, 20, agreed), now).findings.single().confidence)
    }

    @Test
    fun anomalies_noProfileOrAiOff_isUnavailable() {
        assertTrue(FindingRules.anomalies(AnomalyEvidence(false, null, 0, emptyList()), now).unavailable.single().reason.contains("turned off"))
        assertTrue(FindingRules.anomalies(AnomalyEvidence(true, null, 0, emptyList()), now).findings.isEmpty())
        val normal = listOf(BehaviourDayFact(now - day, anomaly(1, AnomalyMethod.STATISTICAL_FALLBACK, false, 0.2f), null))
        assertEquals("NO_UNUSUAL_DAYS", FindingRules.anomalies(AnomalyEvidence(true, BaselineStatus.ESTABLISHED, 10, normal), now).findings.single().id)
    }

    @Test
    fun network_inactive_isUnavailable() {
        val r = FindingRules.network(NetworkEvidence(false, 0, 0, 0))
        assertTrue(r.findings.isEmpty())
        assertTrue(r.unavailable.single().reason.contains("not active"))
    }

    private fun risk(score: Int, ml: Int? = null) = RiskEvidence(
        id = 5, score = score, category = RiskCategory.fromScore(score), ruleScore = score - (ml ?: 0), mlContribution = ml,
        engineVersion = "rules-v1",
        factors = listOf(RiskFactor("HIGH_SENSITIVITY_GRANTED", "Highly sensitive permissions allowed", 25, "r", "PackageManager", DataProvenance.OBSERVED)),
        unassessed = listOf(UnassessedFactor("NETWORK", "Network behaviour", "not active")),
        assessedAt = now, previousScore = 20
    )

    @Test
    fun risk_severityFromCategory_andDuplicateGapsSkipped() {
        val ctx = InvestigationContext(InvestigationTrigger.user(), now, risk = risk(62), network = NetworkEvidence(false, 0, 0, 0))
        val r = FindingRules.risk(ctx)
        val f = r.findings.single()
        assertEquals(FindingSeverity.CONCERN, f.severity)
        assertEquals(Confidence.HIGH, f.confidence)
        assertEquals(listOf(5L), f.evidenceIds)
        assertTrue(f.detail.contains("exposure, not intent") && f.detail.contains("Previously 20/100"))
        assertTrue("network gap already reported by the network tool", r.unavailable.isEmpty())
        assertEquals(Confidence.MEDIUM, FindingRules.risk(ctx.copy(risk = risk(40, ml = 12))).findings.single().confidence)
        assertTrue(FindingRules.risk(InvestigationContext(InvestigationTrigger.user(), now, riskNotScoredReason = "why")).unavailable.single().reason == "why")
    }

    @Test
    fun attention_followsWorstSeverity() {
        val info = FindingRules.appDetails(AppDetailsEvidence(app(), emptyList()), now).findings
        assertEquals(AttentionLevel.NOTHING_CONCERNING, FindingRules.attention(info))
        val notice = FindingRules.permissions(perms("CAMERA" to Sensitivity.MEDIUM), now).findings
        assertEquals(AttentionLevel.WORTH_REVIEWING, FindingRules.attention(info + notice))
        val concern = FindingRules.permissions(perms("READ_SMS" to Sensitivity.HIGH), now).findings
        assertEquals(AttentionLevel.NEEDS_ATTENTION, FindingRules.attention(info + notice + concern))
    }

    // ---------------- recommender and narration ----------------

    private fun outcomeFor(ctx: InvestigationContext): InvestigationOutcome {
        val findings = FindingRules.appDetails(ctx.app!!, now).findings + FindingRules.permissions(ctx.permissions!!, now).findings +
            FindingRules.usage(ctx.usage!!, ctx.app.app, ctx.permissions, now).findings
        val unavailable = FindingRules.permissions(ctx.permissions, now).unavailable
        return InvestigationOutcome(InvestigationPlanner.plan(ctx.trigger), emptyList(), findings, unavailable,
            Recommender.recommend(findings, ctx), FindingRules.attention(findings))
    }

    @Test
    fun recommender_onlySuggests_andPointsToSettings() {
        val ctx = InvestigationContext(
            InvestigationTrigger.user(), now, app = AppDetailsEvidence(app(lastUsedAt = now - 30 * day, monitored = false), emptyList()),
            permissions = perms("READ_SMS" to Sensitivity.HIGH), usage = UsageEvidence(false, true, emptyList(), 7)
        )
        val recs = outcomeFor(ctx).recommendations
        assertTrue(recs.any { it.action == RecommendationAction.OPEN_APP_SETTINGS && it.text.contains("Read text messages") })
        assertTrue(recs.any { it.action == RecommendationAction.OPEN_USAGE_ACCESS })
        assertTrue(recs.any { it.text.contains("Turn on monitoring") })

        val quiet = InvestigationContext(
            InvestigationTrigger.user(), now, app = AppDetailsEvidence(app(), emptyList()),
            permissions = perms(), usage = UsageEvidence(true, true, emptyList(), 7)
        )
        assertEquals(listOf("No action needed. Privacy Guardian keeps recording this app's evidence."), outcomeFor(quiet).recommendations.map { it.text })
    }

    @Test
    fun templateNarrator_isDeterministic_andPassesItsOwnGuard() {
        val ctx = InvestigationContext(
            InvestigationTrigger.user(), now, app = AppDetailsEvidence(app(lastUsedAt = now - 30 * day), emptyList()),
            permissions = perms("READ_SMS" to Sensitivity.HIGH, "CAMERA" to Sensitivity.MEDIUM), usage = UsageEvidence(true, true, emptyList(), 7)
        )
        val outcome = outcomeFor(ctx)
        val text = TemplateNarrator.narrate("Test App", outcome)
        assertEquals(text, TemplateNarrator.narrate("Test App", outcome))
        assertTrue(text.startsWith("Privacy Guardian found 2 points about Test App that need your attention."))
        assertTrue(text.endsWith("Privacy Guardian has not changed anything; any change is your decision."))
        val verdict = NarrationGuard.check(text, NarrationPrompt.evidenceJson("Test App", outcome))
        assertTrue(verdict.problems.toString(), verdict.accepted)
    }

    @Test
    fun guard_rejectsPermissionsNumbersActionsAndIntentNotInEvidence() {
        val evidence = NarrationPrompt.evidenceJson(
            "Test App",
            InvestigationOutcome(emptyList(), emptyList(), FindingRules.permissions(perms("CAMERA" to Sensitivity.MEDIUM), now).findings,
                emptyList(), emptyList(), AttentionLevel.WORTH_REVIEWING)
        )
        assertTrue(NarrationGuard.check("Test App is allowed to use the camera. Review it if you do not need it.", evidence).accepted)
        assertFalse(NarrationGuard.check("Test App can use the camera and the microphone.", evidence).accepted)
        assertFalse(NarrationGuard.check("Test App can read your RECORD_AUDIO data.", evidence).accepted)
        assertFalse(NarrationGuard.check("Test App opened the camera 42 times.", evidence).accepted)
        assertFalse(NarrationGuard.check("Privacy Guardian has revoked the camera permission.", evidence).accepted)
        assertFalse(NarrationGuard.check("Test App is malware that uses the camera.", evidence).accepted)
        assertFalse(NarrationGuard.check("   ", evidence).accepted)
        assertTrue(NarrationGuard.check("Test App has 1 sensitive permission allowed: Camera.", evidence).accepted)
    }

    @Test
    fun guard_permissionMentionedOnlyInUnavailableText_isStillRejected() {
        val outcome = InvestigationOutcome(
            emptyList(), emptyList(), FindingRules.permissions(perms("CAMERA" to Sensitivity.MEDIUM), now).findings,
            listOf(com.example.privacyguardian.ai.investigation.UnavailableEvidence("Microphone history", "Microphone use is not exposed.")),
            emptyList(), AttentionLevel.WORTH_REVIEWING
        )
        val evidence = NarrationPrompt.evidenceJson("Test App", outcome)
        val findings = NarrationPrompt.findingsText(outcome)
        assertTrue(evidence.contains("Microphone"))
        assertFalse(NarrationGuard.check("Test App records your microphone.", evidence, findings).accepted)
        assertTrue(NarrationGuard.check("Test App is allowed to use the camera.", evidence, findings).accepted)
    }

    @Test
    fun promptJson_escapesText() {
        assertEquals("\"a\\\"b\\\\c\\nd\"", NarrationPrompt.quote("a\"b\\c\nd"))
        val prompt = NarrationPrompt.prompt("{}")
        assertTrue(prompt.contains("Use only the facts in the JSON") && prompt.endsWith("JSON:\n{}"))
    }
}

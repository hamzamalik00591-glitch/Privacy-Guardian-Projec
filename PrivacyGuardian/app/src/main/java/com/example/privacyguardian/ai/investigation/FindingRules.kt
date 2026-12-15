package com.example.privacyguardian.ai.investigation

import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.local.entities.VersionEventType
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.Sensitivity

/** Findings and unavailable items produced by one tool. */
data class ToolResult(val findings: List<Finding>, val unavailable: List<UnavailableEvidence> = emptyList())

/**
 * Turns tool evidence into findings. Pure and deterministic: every sentence is built from values in the
 * evidence, every finding names its source table and record ids, and nothing is ever stated about
 * things Android does not expose (those become [UnavailableEvidence]).
 */
object FindingRules {
    const val RECENT_DAYS = 30
    const val USAGE_DAYS = 7
    const val ANOMALY_DAYS = 14
    /** Matches the risk engine's "background work without use" rule. */
    const val BACKGROUND_MINUTES = 60
    const val ON_SCREEN_MINUTES = 5

    private const val DAY_MS = 86_400_000L
    private const val MINUTE_MS = 60_000L

    fun trigger(trigger: InvestigationTrigger): List<Finding> {
        val category = trigger.alertCategory ?: return emptyList()
        val inferred = category == AlertCategory.BEHAVIOUR_ANOMALY || category == AlertCategory.HIGH_RISK_SCORE
        return listOf(
            Finding(
                id = "TRIGGER",
                title = "Started from an alert: ${trigger.alertTitle ?: category.name.lowercase().replace('_', ' ')}",
                detail = trigger.alertEvidence ?: "The alert record has no evidence text.",
                severity = FindingSeverity.INFO,
                evidenceSource = "Security alert",
                evidenceTable = "security_alerts",
                evidenceIds = listOfNotNull(trigger.refId),
                provenance = if (inferred) DataProvenance.INFERRED else DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                tool = null
            )
        )
    }

    fun appDetails(e: AppDetailsEvidence, now: Long): ToolResult {
        val a = e.app
        val findings = ArrayList<Finding>()
        findings += Finding(
            id = "APP_IDENTITY",
            title = "${if (a.isSystemApp) "System" else "User"} app, version ${a.versionName ?: "not set"}",
            detail = "Version code ${a.versionCode}, targets Android API ${a.targetSdk}. Installed ${ago(a.firstInstallTime, now)}; " +
                "installer: ${a.installerPackage ?: "not recorded by Android"}." +
                if (a.isMonitored) " Monitoring is on." else " Monitoring is off, so no alerts are raised for this app.",
            severity = FindingSeverity.INFO,
            evidenceSource = "PackageManager",
            evidenceTable = "applications",
            evidenceIds = emptyList(),
            provenance = DataProvenance.OBSERVED,
            confidence = Confidence.HIGH,
            tool = AgentTool.GET_APP_DETAILS
        )
        if (!a.isInstalled) findings += Finding(
            id = "APP_REMOVED",
            title = "No longer installed",
            detail = "The app was removed; its records are kept so its history stays available.",
            severity = FindingSeverity.INFO,
            evidenceSource = "PackageManager",
            evidenceTable = "app_version_history",
            evidenceIds = e.versionEvents.filter { it.type == VersionEventType.REMOVED }.map { it.id },
            provenance = DataProvenance.OBSERVED,
            confidence = Confidence.HIGH,
            tool = AgentTool.GET_APP_DETAILS
        )
        val recent = e.versionEvents.filter {
            now - it.observedAt <= RECENT_DAYS * DAY_MS && (it.type == VersionEventType.UPDATED || it.type == VersionEventType.INSTALLED)
        }
        recent.maxByOrNull { it.observedAt }?.let { latest ->
            findings += Finding(
                id = if (latest.type == VersionEventType.UPDATED) "RECENT_UPDATE" else "RECENTLY_INSTALLED",
                title = if (latest.type == VersionEventType.UPDATED) "Updated recently" else "Installed recently",
                detail = "${if (latest.type == VersionEventType.UPDATED) "Updated" else "Installed"} ${ago(latest.observedAt, now)} " +
                    "(version ${latest.versionName ?: "code ${latest.versionCode}"}). ${recent.size} install or update event(s) in the last $RECENT_DAYS days.",
                severity = FindingSeverity.INFO,
                evidenceSource = "PackageManager (detected by scan)",
                evidenceTable = "app_version_history",
                evidenceIds = recent.map { it.id },
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                tool = AgentTool.GET_APP_DETAILS
            )
        }
        return ToolResult(findings)
    }

    fun permissions(e: PermissionEvidence, now: Long): ToolResult {
        val unavailable = mutableListOf(
            UnavailableEvidence(
                "When the app used its permissions",
                "Android keeps the history of when apps used sensitive permissions for the system only; other apps cannot read it."
            ),
            UnavailableEvidence(
                "Permission requests that were denied",
                "Android does not tell other apps when an app asked for a permission and was refused."
            )
        )
        if (!e.scanned) {
            unavailable.add(0, UnavailableEvidence(
                "Permissions", "No permission scan is recorded for this app yet, or permission monitoring is turned off in Settings."
            ))
            return ToolResult(emptyList(), unavailable)
        }
        val findings = ArrayList<Finding>()
        val sensitive = e.granted.filter { it.sensitivity >= Sensitivity.MEDIUM }
        val high = sensitive.filter { it.sensitivity == Sensitivity.HIGH }
        if (sensitive.isNotEmpty()) {
            findings += Finding(
                id = "SENSITIVE_GRANTED",
                title = "${sensitive.size} sensitive permission${if (sensitive.size == 1) "" else "s"} allowed",
                detail = "Android currently allows: ${names(sensitive.map { it.name })}." +
                    (if (high.isNotEmpty()) " Highly sensitive: ${names(high.map { it.name })}." else "") +
                    " Allowed means the app may use them; Android does not tell other apps whether or when it did.",
                severity = if (high.isNotEmpty()) FindingSeverity.CONCERN else FindingSeverity.NOTICE,
                evidenceSource = "PackageManager (grant flags)",
                evidenceTable = "app_permissions",
                evidenceIds = sensitive.map { it.rowId },
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                permissions = sensitive.map { it.name },
                tool = AgentTool.GET_PERMISSION_HISTORY
            )
        } else {
            findings += Finding(
                id = "NO_SENSITIVE_GRANTED",
                title = "No sensitive permissions allowed",
                detail = "Android allows this app none of the permissions Privacy Guardian rates as sensitive" +
                    if (e.granted.isEmpty()) "." else " (it holds ${e.granted.size} low-sensitivity runtime permission(s)).",
                severity = FindingSeverity.INFO,
                evidenceSource = "PackageManager (grant flags)",
                evidenceTable = "app_permissions",
                evidenceIds = e.granted.map { it.rowId },
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                tool = AgentTool.GET_PERMISSION_HISTORY
            )
        }
        if (e.specialAccessOn.isNotEmpty()) {
            val perms = e.specialAccessOn.map { it.permission }.distinct()
            findings += Finding(
                id = "SPECIAL_ACCESS_ON",
                title = "Special access turned on",
                detail = "${names(perms)} ${if (perms.size == 1) "is" else "are"} turned on for this app in Android settings.",
                severity = FindingSeverity.CONCERN,
                evidenceSource = "AppOps (mode)",
                evidenceTable = "sensitive_operations",
                evidenceIds = e.specialAccessOn.map { it.rowId },
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                permissions = perms,
                tool = AgentTool.GET_PERMISSION_HISTORY
            )
        }
        val relevantTypes = setOf(PermissionChangeType.NEWLY_DECLARED, PermissionChangeType.GRANTED, PermissionChangeType.REVOKED)
        val changes = e.recentChanges.filter {
            it.changeType in relevantTypes && it.sensitivity >= Sensitivity.MEDIUM && now - it.detectedAt <= RECENT_DAYS * DAY_MS
        }.sortedByDescending { it.detectedAt }
        if (changes.isNotEmpty()) {
            val raising = changes.any { it.changeType != PermissionChangeType.REVOKED }
            findings += Finding(
                id = "RECENT_PERMISSION_CHANGES",
                title = "${changes.size} sensitive permission change${if (changes.size == 1) "" else "s"} in the last $RECENT_DAYS days",
                detail = changes.take(5).joinToString("; ") {
                    "${PermissionCatalog.displayName(it.permission)} ${PermissionCatalog.changeLabel(it.changeType)} ${ago(it.detectedAt, now)}"
                } + (if (changes.size > 5) "; and ${changes.size - 5} more" else "") + ".",
                severity = if (raising) FindingSeverity.NOTICE else FindingSeverity.INFO,
                evidenceSource = "Permission history (scan comparison)",
                evidenceTable = "permission_history",
                evidenceIds = changes.map { it.id },
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                permissions = changes.map { it.permission }.distinct(),
                tool = AgentTool.GET_PERMISSION_HISTORY
            )
        }
        return ToolResult(findings, unavailable)
    }

    fun usage(e: UsageEvidence, app: AppFacts?, permissions: PermissionEvidence?, now: Long): ToolResult {
        if (!e.usageAccess) return ToolResult(
            emptyList(), listOf(UnavailableEvidence("Usage history", "Usage Access is not granted to Privacy Guardian, so Android does not share it."))
        )
        if (!e.usageMonitoringEnabled) return ToolResult(
            emptyList(), listOf(UnavailableEvidence("Usage history", "Usage monitoring is turned off in Settings."))
        )
        val findings = ArrayList<Finding>()
        val unavailable = ArrayList<UnavailableEvidence>()
        val lastUsed = app?.lastUsedAt
        if (lastUsed == null) {
            unavailable += UnavailableEvidence("Last use", "Not collected yet; it is read on the next scan.")
        } else {
            findings += Finding(
                id = "LAST_USED",
                title = if (lastUsed == 0L) "No use recorded" else "Last used ${ago(lastUsed, now)}",
                detail = if (lastUsed == 0L) "Android recorded no on-screen use of this app in its usage history (up to 12 months)."
                else "Android's usage history shows the app was last on screen ${ago(lastUsed, now)}.",
                severity = FindingSeverity.INFO,
                evidenceSource = "UsageStats",
                evidenceTable = "applications",
                evidenceIds = emptyList(),
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                tool = AgentTool.GET_USAGE
            )
            val reference = if (lastUsed == 0L) app.firstInstallTime else lastUsed
            val idleDays = ((now - reference).coerceAtLeast(0) / DAY_MS).toInt()
            val installedLongEnough = now - app.firstInstallTime >= e.inactivityThresholdDays * DAY_MS
            val held = permissions?.granted.orEmpty().filter { it.sensitivity >= Sensitivity.MEDIUM }
            val special = permissions?.specialAccessOn.orEmpty()
            if (app.isInstalled && installedLongEnough && idleDays >= e.inactivityThresholdDays && (held.isNotEmpty() || special.isNotEmpty())) {
                val heldNames = (held.map { it.name } + special.map { it.permission }).distinct()
                findings += Finding(
                    id = "INACTIVE_WITH_ACCESS",
                    title = "Unused for $idleDays+ days but keeps access",
                    detail = "Not used for $idleDays days (your threshold is ${e.inactivityThresholdDays}) while Android still allows " +
                        "${names(heldNames.take(4))}${if (heldNames.size > 4) " and ${heldNames.size - 4} more" else ""}.",
                    severity = FindingSeverity.CONCERN,
                    evidenceSource = "UsageStats and PackageManager",
                    evidenceTable = "app_permissions",
                    evidenceIds = held.map { it.rowId },
                    provenance = DataProvenance.OBSERVED,
                    confidence = Confidence.HIGH,
                    permissions = heldNames,
                    tool = AgentTool.GET_USAGE
                )
            }
        }

        val recent = e.days.filter { now - it.dayStart <= USAGE_DAYS * DAY_MS }
        val fgsKnown = recent.any { it.foregroundServiceMs != null }
        findings += Finding(
            id = "USAGE_SUMMARY",
            title = "Usage in the last $USAGE_DAYS days",
            detail = if (recent.isEmpty()) "No on-screen or foreground-service activity recorded in the last $USAGE_DAYS days."
            else "${minutes(recent.sumOf { it.foregroundMs })} on screen and ${recent.sumOf { it.opens ?: 0 }} opens over ${recent.size} active day(s)" +
                (if (fgsKnown) "; ${minutes(recent.sumOf { it.foregroundServiceMs ?: 0L })} of foreground-service work" else "") + ".",
            severity = FindingSeverity.INFO,
            evidenceSource = "UsageStats",
            evidenceTable = "app_usage",
            evidenceIds = recent.map { it.id },
            provenance = DataProvenance.OBSERVED,
            confidence = Confidence.HIGH,
            tool = AgentTool.GET_USAGE
        )
        val background = recent.filter {
            (it.foregroundServiceMs ?: 0L) >= BACKGROUND_MINUTES * MINUTE_MS && it.foregroundMs < ON_SCREEN_MINUTES * MINUTE_MS
        }
        if (background.isNotEmpty()) {
            findings += Finding(
                id = "BACKGROUND_WITHOUT_USE",
                title = "Background work without being used",
                detail = "On ${background.size} of the last $USAGE_DAYS days the app ran foreground-service work for $BACKGROUND_MINUTES minutes or more " +
                    "while it was on screen for under $ON_SCREEN_MINUTES minutes (longest: ${minutes(background.maxOf { it.foregroundServiceMs ?: 0L })}).",
                severity = FindingSeverity.NOTICE,
                evidenceSource = "UsageStats",
                evidenceTable = "app_usage",
                evidenceIds = background.map { it.id },
                provenance = DataProvenance.OBSERVED,
                confidence = Confidence.HIGH,
                tool = AgentTool.GET_USAGE
            )
        }
        if (recent.isNotEmpty() && !fgsKnown) {
            unavailable += UnavailableEvidence("Foreground-service time", "Android reports it only on Android 10 or later.")
        }
        return ToolResult(findings, unavailable)
    }

    fun anomalies(e: AnomalyEvidence, now: Long): ToolResult {
        if (!e.aiEnabled) return ToolResult(
            emptyList(), listOf(UnavailableEvidence("Behaviour analysis", "On-device AI analysis is turned off in Settings."))
        )
        if (e.baselineStatus == null) return ToolResult(
            emptyList(), listOf(UnavailableEvidence(
                "Behaviour baseline", "No profile yet: it starts after the first full day of usage data (needs Usage Access)."
            ))
        )
        val unavailable = ArrayList<UnavailableEvidence>()
        if (e.baselineStatus != BaselineStatus.ESTABLISHED) {
            unavailable += UnavailableEvidence(
                "Behaviour comparison",
                "The baseline is still learning (${e.baselineDays} day(s) recorded); days are scored once 7 normal days exist."
            )
        }
        val recent = e.days.filter { now - it.windowStart <= ANOMALY_DAYS * DAY_MS }
        val flagged = recent.filter { it.decisive.flagged }
        val findings = ArrayList<Finding>()
        if (flagged.isNotEmpty()) {
            val latest = flagged.maxBy { it.windowStart }
            val d = latest.decisive
            val ml = d.method == AnomalyMethod.ML_LITERT
            val agreement = when {
                !ml -> "Decided by the statistical baseline (z-score); the ML model did not score this day."
                latest.comparison?.flagged == true -> "The statistical baseline flagged the same day."
                latest.comparison != null -> "The statistical baseline did not flag this day."
                else -> "No statistical result exists for comparison."
            }
            findings += Finding(
                id = "UNUSUAL_DAYS",
                title = "Unusual activity on ${flagged.size} of the last $ANOMALY_DAYS days",
                detail = "Latest unusual day (${ago(latest.windowStart, now)}): " +
                    d.evidence.take(3).joinToString("; ") { "${it.label} ${fmt(it.value)} vs usual ${fmt(it.mean)}" }.ifEmpty { "no feature details stored" } +
                    ". ${if (ml) "ML model ${d.modelVersion} (trained on simulated data)" else "Statistical baseline"} score ${"%.2f".format(d.score)} " +
                    "(0.5 = threshold). $agreement Unusual is not the same as harmful.",
                severity = FindingSeverity.NOTICE,
                evidenceSource = if (ml) "Behaviour analysis (LiteRT model)" else "Behaviour analysis (statistical baseline)",
                evidenceTable = "anomalies",
                evidenceIds = flagged.map { it.decisive.id },
                provenance = DataProvenance.INFERRED,
                confidence = when {
                    !ml -> Confidence.MEDIUM
                    latest.comparison?.flagged == true -> Confidence.MEDIUM
                    else -> Confidence.LOW
                },
                tool = AgentTool.GET_ANOMALIES
            )
        } else if (recent.isNotEmpty()) {
            findings += Finding(
                id = "NO_UNUSUAL_DAYS",
                title = "No unusual days recently",
                detail = "${recent.size} day(s) scored in the last $ANOMALY_DAYS days; all were within this app's own normal range.",
                severity = FindingSeverity.INFO,
                evidenceSource = "Behaviour analysis",
                evidenceTable = "anomalies",
                evidenceIds = recent.map { it.decisive.id },
                provenance = DataProvenance.INFERRED,
                confidence = Confidence.MEDIUM,
                tool = AgentTool.GET_ANOMALIES
            )
        } else if (e.baselineStatus == BaselineStatus.ESTABLISHED) {
            unavailable += UnavailableEvidence("Recent behaviour scores", "No day was scored in the last $ANOMALY_DAYS days.")
        }
        return ToolResult(findings, unavailable)
    }

    fun network(e: NetworkEvidence): ToolResult {
        if (!e.monitoringEnabled) return ToolResult(
            emptyList(), listOf(UnavailableEvidence(
                "Network connections and data sent",
                "Network monitoring (local VPN) is not active, so there is no record of this app's connections."
            ))
        )
        val coveragePct = (e.coverage * 100).toInt()
        val ran = if (coveragePct == 0) "under 1%" else "$coveragePct%"
        val partial = if (coveragePct < 100) " Monitoring ran for $ran of that time, so this is a lower bound." else ""
        val unavailable = if (coveragePct < 100) listOf(
            UnavailableEvidence("Network activity outside monitored periods", "The local VPN was off for part of the last $USAGE_DAYS days.")
        ) else emptyList()
        return ToolResult(
            listOf(
                Finding(
                    id = if (e.exactConnections == 0) "NO_NETWORK_RECORDED" else "NETWORK_ACTIVITY",
                    title = if (e.exactConnections == 0) "No connections recorded" else "Network activity recorded",
                    detail = (if (e.exactConnections == 0) "No connections attributed to this app were recorded in the last $USAGE_DAYS days."
                    else "${e.exactConnections} connection(s) to ${e.destinations} destination(s), ${e.bytesOut / 1024} KB sent in the last $USAGE_DAYS days " +
                        "(metadata only, attributed by app UID)." +
                        (if (e.topDestinations.isNotEmpty()) " Busiest: ${e.topDestinations.take(3).joinToString(", ")}." else "")) + partial,
                    severity = FindingSeverity.INFO,
                    evidenceSource = "Local VPN (metadata)",
                    evidenceTable = "network_observations",
                    evidenceIds = emptyList(),
                    provenance = DataProvenance.OBSERVED,
                    confidence = Confidence.HIGH,
                    tool = AgentTool.GET_NETWORK_METADATA
                )
            ),
            unavailable
        )
    }

    fun risk(ctx: InvestigationContext): ToolResult {
        val e = ctx.risk ?: return ToolResult(
            emptyList(), listOf(UnavailableEvidence("Risk score", ctx.riskNotScoredReason ?: "Not assessed yet; it is calculated after the next scan."))
        )
        val top = e.factors.take(3)
        val finding = Finding(
            id = "RISK_SCORE",
            title = "Risk ${e.score}/100 (${e.category.name.lowercase()})",
            detail = "Rules ${e.ruleScore} points" + (e.mlContribution?.let { " + ML model $it points" } ?: ", no ML points") + ". " +
                (if (top.isEmpty()) "No risk factors apply." else "Main factors: ${top.joinToString("; ") { "${it.title} (+${it.points})" }}.") +
                (e.previousScore?.let { " Previously $it/100." } ?: "") +
                " The score estimates exposure, not intent.",
            severity = when (e.category) {
                RiskCategory.HIGH, RiskCategory.CRITICAL -> FindingSeverity.CONCERN
                RiskCategory.MEDIUM -> FindingSeverity.NOTICE
                RiskCategory.LOW -> FindingSeverity.INFO
            },
            evidenceSource = "Risk engine ${e.engineVersion}",
            evidenceTable = "risk_assessments",
            evidenceIds = listOf(e.id),
            provenance = DataProvenance.INFERRED,
            confidence = if ((e.mlContribution ?: 0) == 0) Confidence.HIGH else Confidence.MEDIUM,
            tool = AgentTool.GET_RISK_SCORE
        )
        // Skip "not assessed" items another tool already reported, so the user sees each gap once.
        val unavailable = e.unassessed.filterNot {
            (it.id == "NETWORK" && ctx.network != null) || (it.id == "INACTIVE_WITH_ACCESS" && ctx.usage != null)
        }.map { UnavailableEvidence(it.title, it.reason) }
        return ToolResult(listOf(finding), unavailable)
    }

    /** Findings from the user-provided privacy policy (keyword analysis, so always inferred). */
    fun policy(e: PolicyEvidence, now: Long): ToolResult {
        if (!e.present) return ToolResult(
            emptyList(), listOf(UnavailableEvidence(
                "Privacy policy", "No policy has been added for this app. Add one on its profile (paste the text or enter its address)."
            ))
        )
        val added = e.retrievedAt?.let { ", ${if (e.fetched) "fetched" else "added"} ${ago(it, now)}," } ?: ""
        val findings = ArrayList<Finding>()
        fun finding(id: String, title: String, detail: String, severity: FindingSeverity, permissions: List<String> = emptyList()) =
            Finding(
                id = id, title = title, detail = detail, severity = severity,
                evidenceSource = "Privacy policy you provided$added (keyword analysis)",
                evidenceTable = "privacy_policies", evidenceIds = emptyList(),
                provenance = DataProvenance.INFERRED, confidence = Confidence.MEDIUM,
                permissions = permissions, tool = AgentTool.GET_PRIVACY_POLICY
            )
        if (!e.looksLikePolicy) findings += finding(
            "POLICY_UNCLEAR", "Provided text may not be a privacy policy",
            "It has ${e.wordCount} words and little privacy wording, so the comparison below is unreliable.", FindingSeverity.INFO
        ) else if (e.wordCount < com.example.privacyguardian.ai.privacy.PolicyAnalyzer.SHORT_POLICY_WORDS) findings += finding(
            "POLICY_SHORT", "Provided policy text is short",
            "Only ${e.wordCount} words were stored; it may be an overview page, so missing data types below may simply be missing text.",
            FindingSeverity.INFO
        )
        if (e.gaps.isNotEmpty()) {
            findings += finding(
                "POLICY_GAPS", "Policy does not mention ${e.gaps.map { it.topicLabel.lowercase() }.distinct().joinToString(", ")}",
                "No sentence matched these data types, although the app declares " +
                    e.gaps.joinToString(", ") { PermissionCatalog.displayName(it.permission) + if (it.granted) " (allowed)" else "" } +
                    ". Different wording can be missed; read the policy before drawing conclusions.",
                FindingSeverity.NOTICE, e.gaps.map { it.permission }.distinct()
            )
        } else if (e.covered > 0) {
            findings += finding(
                "POLICY_COVERS", "Policy mentions the app's sensitive data types",
                "Each of the ${e.covered} sensitive permission(s) the app declares relates to a data type the policy mentions.",
                FindingSeverity.INFO
            )
        }
        if (e.mentionsSelling) findings += finding(
            "POLICY_SELLING", "Policy mentions selling data",
            "At least one sentence of the policy talks about selling or the sale of data. Read it in context on the app's policy page.",
            FindingSeverity.NOTICE
        )
        return ToolResult(findings)
    }

    fun attention(findings: List<Finding>): AttentionLevel = when {
        findings.any { it.severity == FindingSeverity.CONCERN } -> AttentionLevel.NEEDS_ATTENTION
        findings.any { it.severity == FindingSeverity.NOTICE } -> AttentionLevel.WORTH_REVIEWING
        else -> AttentionLevel.NOTHING_CONCERNING
    }

    private fun names(permissions: List<String>) = permissions.map { PermissionCatalog.displayName(it) }.distinct().joinToString(", ")

    /** Relative time from [at] to [now], in words, using only whole units. */
    fun ago(at: Long, now: Long): String {
        val diff = (now - at).coerceAtLeast(0)
        val days = diff / DAY_MS
        val hours = diff / (60 * MINUTE_MS)
        return when {
            days >= 2 -> "$days days ago"
            days == 1L -> "1 day ago"
            hours >= 1 -> "$hours hour${if (hours == 1L) "" else "s"} ago"
            else -> "within the last hour"
        }
    }

    private fun minutes(ms: Long): String {
        val m = ms / MINUTE_MS
        return when {
            ms in 1 until MINUTE_MS -> "under 1 min"
            m < 60 -> "$m min"
            else -> "${m / 60} h ${m % 60} min"
        }
    }

    private fun fmt(v: Float): String = if (v >= 10f || v == v.toInt().toFloat()) "%.0f".format(v) else "%.1f".format(v)
}

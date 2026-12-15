package com.example.privacyguardian.domain.report

import com.example.privacyguardian.ai.investigation.FindingRules
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Builds device and per-app reports from snapshots (pure, deterministic for a given time zone). Values are
 * labelled observed / inferred where it matters, and gaps in monitoring are stated instead of filled in.
 */
class ReportBuilder(private val timeZone: TimeZone = TimeZone.getDefault(), private val generator: String = "Privacy Guardian") {

    private fun dateTime(t: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = this@ReportBuilder.timeZone }.format(Date(t))
    private fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = this@ReportBuilder.timeZone }.format(Date(t))
    private fun pct(f: Float): String = if (f > 0f && f < 0.01f) "under 1%" else "${(f * 100).toInt()}%"

    companion object {
        val STANDARD_UNAVAILABLE = listOf(
            "When apps actually used camera, microphone or location (Android keeps that history for the system only).",
            "Permission requests that apps made and were denied (not reported to other apps).",
            "Apps in a work profile or another user on this phone.",
            "The content of network traffic (never decrypted or read)."
        )

        fun bytes(b: Long): String = when {
            b >= 1_048_576 -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
            b >= 1024 -> "${b / 1024} KB"
            else -> "$b B"
        }

        fun timeline(events: List<TimelineEvent>, limit: Int): List<TimelineEvent> = events.sortedByDescending { it.at }.take(limit)
    }

    fun device(d: DeviceReportData, from: Long, to: Long, now: Long): Report {
        val sections = ArrayList<ReportSection>()
        sections += ReportSection(
            "Overview",
            listOf(
                ReportLine("Installed apps (visible to Privacy Guardian)", d.installedApps.toString(), DataProvenance.OBSERVED),
                ReportLine("User-installed apps", d.userApps.toString(), DataProvenance.OBSERVED),
                ReportLine("Apps you monitor", d.monitoredApps.toString()),
                ReportLine("Last full scan", d.lastScanAt?.let { dateTime(it) } ?: "never")
            )
        )
        sections += ReportSection(
            "Monitoring coverage",
            listOf(
                ReportLine("Usage Access", if (d.usageAccess) "granted" else "not granted (usage and inactivity not available)"),
                ReportLine("On-device AI analysis", if (d.onDeviceAi) "on" else "off"),
                ReportLine("Gemini Nano", d.geminiNano),
                ReportLine("Network monitoring in this period", pct(d.networkCoverage) + if (d.networkRunning) " (running now)" else "")
            )
        )
        val assessed = d.riskCounts.values.sum()
        sections += ReportSection(
            "Risk (latest assessment per app)",
            lines = if (assessed == 0) emptyList() else RiskCategory.entries.reversed().map { ReportLine(it.name.lowercase().replaceFirstChar { c -> c.uppercase() }, (d.riskCounts[it] ?: 0).toString(), DataProvenance.INFERRED) },
            items = d.topRisks.map { "${it.appLabel}: ${it.score}/100 (${it.category.name.lowercase()})" + (it.topFactor?.let { f -> " - $f" } ?: "") },
            note = if (assessed == 0) "No app has been assessed yet." else "Scores estimate exposure (what an app can do and how it behaved), not intent. " +
                "User apps and monitored system apps are scored."
        )
        sections += ReportSection(
            "Sensitive access allowed now",
            items = d.sensitiveCategories.filter { it.allApps > 0 }.map { "${it.label}: ${it.userApps} user app(s), ${it.allApps} app(s) in total" },
            note = "Allowed means the app may use it; Android does not tell other apps whether or when it did."
        )
        sections += ReportSection(
            "Changes in this period",
            lines = listOf(
                ReportLine("Apps installed", d.installs.toString(), DataProvenance.OBSERVED),
                ReportLine("Apps updated", d.updates.toString(), DataProvenance.OBSERVED),
                ReportLine("Apps removed", d.removals.toString(), DataProvenance.OBSERVED)
            ) + d.permissionChanges.entries.sortedByDescending { it.value }.map {
                ReportLine("Permission changes: ${it.key}", it.value.toString(), DataProvenance.OBSERVED)
            },
            note = "Detected by comparing scans; times are when Privacy Guardian noticed the change."
        )
        sections += ReportSection(
            "Alerts in this period",
            lines = AlertSeverity.entries.reversed().mapNotNull { s ->
                d.alerts.count { it.severity == s }.takeIf { it > 0 }?.let { ReportLine(s.name.lowercase().replaceFirstChar { c -> c.uppercase() }, it.toString()) }
            },
            items = d.alerts.take(20).map { "${dateTime(it.at)} · ${it.severity.name.lowercase()} · ${it.appLabel ?: "device"}: ${it.title} (${it.status.name.lowercase()})" },
            note = if (d.alerts.isEmpty()) "No alerts were raised in this period." else if (d.alerts.size > 20) "${d.alerts.size - 20} more not listed." else null
        )
        sections += ReportSection(
            "Unusual behaviour (inferred)",
            items = d.flaggedDays.map { "${it.first}: ${it.second} unusual day(s)" },
            note = if (d.flaggedDays.isEmpty()) "No day was flagged as unusual in this period." else "Unusual is not the same as harmful."
        )
        sections += if (d.networkCoverage <= 0f) ReportSection(
            "Network (observed metadata)", note = "Network monitoring did not run in this period, so there are no network records."
        ) else ReportSection(
            "Network (observed metadata)",
            lines = listOf(
                ReportLine("Connections recorded", d.networkConnections.toString(), DataProvenance.OBSERVED),
                ReportLine("Tied to one app by Android", d.networkExact.toString(), DataProvenance.OBSERVED)
            ),
            items = d.networkTopApps.map { "${it.appLabel}: ${bytes(it.bytesOut)} sent over ${it.connections} connection(s) to ${it.destinations} destination(s)" },
            note = "Monitoring covered ${pct(d.networkCoverage)} of the period, so these are lower bounds. Destinations are not included in device reports."
        )
        sections += ReportSection(
            "Investigations and privacy policies",
            lines = listOf(
                ReportLine("Investigations in this period", d.investigations.toString()),
                ReportLine("Privacy policies added", d.policies.toString())
            ),
            items = d.policyGaps.map { "${it.first}: policy does not mention ${it.second.joinToString(", ")}" },
            note = if (d.policies > 0) "Policy comparisons are keyword matches and can miss different wording." else null
        )
        sections += ReportSection("History", items = timeline(d.timeline, 40).map { timelineText(it) },
            note = if (d.timeline.isEmpty()) "No recorded events in this period." else null)
        return Report(
            kind = "device", title = "Privacy Guardian device report", subtitle = "Period ${day(from)} to ${day(to)}",
            generatedAt = now, periodStart = from, periodEnd = to, generator = generator, sections = sections,
            unavailable = STANDARD_UNAVAILABLE + if (!d.usageAccess) listOf("Usage history (Usage Access not granted).") else emptyList()
        )
    }

    fun app(d: AppReportData, from: Long, to: Long, now: Long, includeDestinations: Boolean): Report {
        val a = d.details.app
        val sections = ArrayList<ReportSection>()
        sections += ReportSection(
            "App",
            listOf(
                ReportLine("Name", a.label), ReportLine("Package", a.packageName),
                ReportLine("Version", "${a.versionName ?: "not set"} (code ${a.versionCode})", DataProvenance.OBSERVED),
                ReportLine("Target SDK", a.targetSdk.toString(), DataProvenance.OBSERVED),
                ReportLine("Installer", a.installerPackage ?: "not recorded by Android", DataProvenance.OBSERVED),
                ReportLine("Installed", dateTime(a.firstInstallTime), DataProvenance.OBSERVED),
                ReportLine("Type", if (a.isSystemApp) "system app" else "user app"),
                ReportLine("Status", if (!a.isInstalled) "removed" else if (a.isMonitored) "monitored" else "not monitored")
            )
        )
        val r = d.risk
        sections += if (r == null) ReportSection("Risk", note = "Not assessed (system apps are scored only when monitored).") else ReportSection(
            "Risk",
            lines = listOf(
                ReportLine("Score", "${r.score}/100 (${r.category.name.lowercase()})", DataProvenance.INFERRED),
                ReportLine("Rule points", r.ruleScore.toString()), ReportLine("ML points", r.mlContribution?.toString() ?: "none"),
                ReportLine("Assessed", "${dateTime(r.assessedAt)} (${r.engineVersion})")
            ),
            items = r.factors.map { "+${it.points} ${it.title}: ${it.reason}" } + r.unassessed.map { "Not part of the score - ${it.title}: ${it.reason}" },
            note = "Exposure, not intent."
        )
        val p = d.permissions
        val sensitive = p.granted.filter { it.sensitivity >= Sensitivity.MEDIUM }
        sections += ReportSection(
            "Permissions allowed now",
            items = sensitive.map { "${PermissionCatalog.displayName(it.name)} (${it.sensitivity.name.lowercase()} sensitivity)" } +
                p.specialAccessOn.map { "${PermissionCatalog.displayName(it.permission)} (special access, turned on)" } +
                p.recentChanges.filter { it.detectedAt in from until to }.map {
                    "${dateTime(it.detectedAt)}: ${PermissionCatalog.displayName(it.permission)} ${PermissionCatalog.changeLabel(it.changeType)}"
                },
            note = if (!p.scanned) "No permission scan recorded." else if (sensitive.isEmpty() && p.specialAccessOn.isEmpty()) "No sensitive permission is allowed." else
                "Observed from Android's grant flags and AppOps modes; changes are listed with their detection time."
        )
        val u = d.usage
        val recent = u.days.filter { it.dayStart >= to - 7 * 86_400_000L }
        sections += ReportSection(
            "Usage",
            lines = if (!u.usageAccess) emptyList() else listOf(
                ReportLine("Last used", when (a.lastUsedAt) { null -> "not read yet"; 0L -> "no use recorded"; else -> dateTime(a.lastUsedAt) }, DataProvenance.OBSERVED),
                ReportLine("On screen, last 7 days", "${recent.sumOf { it.foregroundMs } / 60_000} min", DataProvenance.OBSERVED),
                ReportLine("Opens, last 7 days", recent.sumOf { it.opens ?: 0 }.toString(), DataProvenance.OBSERVED),
                ReportLine("Foreground-service work, last 7 days",
                    if (recent.any { it.foregroundServiceMs != null }) "${recent.sumOf { it.foregroundServiceMs ?: 0L } / 60_000} min" else "not available", DataProvenance.OBSERVED)
            ),
            note = if (!u.usageAccess) "Usage Access is not granted, so usage is not available." else null
        )
        val an = d.anomalies
        val flagged = an.days.filter { it.decisive.flagged && it.windowStart in from until to }
        sections += ReportSection(
            "Behaviour (inferred)",
            lines = listOf(
                ReportLine("Baseline", when (an.baselineStatus) {
                    null -> "none yet"; BaselineStatus.ESTABLISHED -> "established (${an.baselineDays} days)"
                    BaselineStatus.LEARNING -> "learning (${an.baselineDays} days)"; BaselineStatus.INSUFFICIENT_DATA -> "not enough data"
                }),
                ReportLine("Unusual days in this period", flagged.size.toString(), DataProvenance.INFERRED)
            ),
            items = flagged.map { "${day(it.windowStart)}: score ${String.format(Locale.US, "%.2f", it.decisive.score)} (${it.decisive.method.name.lowercase()})" },
            note = "Unusual is not the same as harmful. The ML model was trained on simulated data."
        )
        val n = d.network
        sections += if (!n.monitoringEnabled) ReportSection("Network", note = "Network monitoring did not run, so there are no network records.") else ReportSection(
            "Network (observed metadata, last 7 days)",
            lines = listOf(
                ReportLine("Connections", n.exactConnections.toString(), DataProvenance.OBSERVED),
                ReportLine("Destinations", n.destinations.toString(), DataProvenance.OBSERVED),
                ReportLine("Data sent", bytes(n.bytesOut), DataProvenance.OBSERVED),
                ReportLine("Monitoring coverage", pct(n.coverage))
            ),
            items = if (includeDestinations) n.topDestinations.map { "Destination: $it" } else emptyList(),
            note = if (includeDestinations) "Destinations come from DNS answers seen by the monitor." else "Destinations left out (they can reveal browsing); include them when exporting if you need them."
        )
        val pol = d.policy
        sections += if (!pol.present) ReportSection("Privacy policy", note = "No policy has been added for this app.") else ReportSection(
            "Privacy policy (keyword analysis)",
            lines = listOf(
                ReportLine("Added", pol.retrievedAt?.let { dateTime(it) } ?: "-"),
                ReportLine("Length", "${pol.wordCount} words"),
                ReportLine("Mentions", pol.topics.joinToString(", ").ifEmpty { "none of the tracked data types" })
            ),
            items = pol.gaps.map { "Not mentioned: ${it.topicLabel} (app declares ${PermissionCatalog.displayName(it.permission)}${if (it.granted) ", allowed" else ""})" } +
                (if (pol.mentionsSelling) listOf("The policy mentions selling data (read it in context).") else emptyList()),
            note = "What the policy says is not evidence of what the app does."
        )
        sections += ReportSection(
            "Alerts in this period",
            items = d.alerts.map { "${dateTime(it.at)} · ${it.severity.name.lowercase()}: ${it.title} (${it.status.name.lowercase()})" },
            note = if (d.alerts.isEmpty()) "No alerts." else null
        )
        sections += ReportSection(
            "Latest investigation",
            items = d.latestInvestigation?.let { listOf("${dateTime(it.first)}: ${it.second ?: "no summary"}") }.orEmpty(),
            note = if (d.latestInvestigation == null) "Not investigated yet." else null
        )
        sections += ReportSection("History", items = timeline(d.timeline, 40).map { timelineText(it) },
            note = if (d.timeline.isEmpty()) "No recorded events in this period." else null)
        return Report(
            kind = "app", title = "Privacy Guardian report: ${a.label}", subtitle = "${a.packageName} · period ${day(from)} to ${day(to)}",
            generatedAt = now, periodStart = from, periodEnd = to, generator = generator, sections = sections,
            unavailable = STANDARD_UNAVAILABLE
        )
    }

    fun timelineText(e: TimelineEvent): String = "${dateTime(e.at)} · ${e.kind.label}" + (e.appLabel?.let { " · $it" } ?: "") + ": ${e.text}"

    /** Relative wording shared with investigations, for UI previews. */
    fun ago(at: Long, now: Long): String = FindingRules.ago(at, now)
}

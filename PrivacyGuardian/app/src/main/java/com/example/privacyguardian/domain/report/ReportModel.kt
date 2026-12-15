package com.example.privacyguardian.domain.report

import com.example.privacyguardian.ai.investigation.AnomalyEvidence
import com.example.privacyguardian.ai.investigation.AppDetailsEvidence
import com.example.privacyguardian.ai.investigation.NetworkEvidence
import com.example.privacyguardian.ai.investigation.PermissionEvidence
import com.example.privacyguardian.ai.investigation.PolicyEvidence
import com.example.privacyguardian.ai.investigation.RiskEvidence
import com.example.privacyguardian.ai.investigation.UsageEvidence
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.RiskCategory

/*
 * Pure report model (no Android): built from database snapshots by ReportBuilder and rendered as text, JSON
 * or PDF. Every value comes from a stored record; things Android does not provide are listed, never estimated.
 */

data class ReportLine(val label: String, val value: String, val provenance: DataProvenance? = null)

data class ReportSection(
    val title: String,
    val lines: List<ReportLine> = emptyList(),
    /** Free-form entries (lists of events, alerts...). */
    val items: List<String> = emptyList(),
    val note: String? = null
)

data class Report(
    val kind: String,
    val title: String,
    val subtitle: String,
    val generatedAt: Long,
    val periodStart: Long,
    val periodEnd: Long,
    val generator: String,
    val sections: List<ReportSection>,
    val unavailable: List<String>
)

/** One row of the history timeline. */
enum class TimelineKind(val label: String) {
    INSTALLED("Installed"), UPDATED("Updated"), REMOVED("Removed"), PERMISSION("Permission"),
    ALERT("Alert"), RISK("Risk"), INVESTIGATION("Investigation"), NETWORK("Network monitor"), POLICY("Privacy policy")
}

data class TimelineEvent(val at: Long, val kind: TimelineKind, val appLabel: String?, val text: String)

/* ---------------- snapshot inputs ---------------- */

data class RiskRow(val appLabel: String, val score: Int, val category: RiskCategory, val topFactor: String?)

data class CategoryRow(val label: String, val userApps: Int, val allApps: Int)

data class AlertRow(val at: Long, val appLabel: String?, val title: String, val severity: AlertSeverity, val status: AlertStatus)

data class NetworkAppRow(val appLabel: String, val connections: Int, val destinations: Int, val bytesOut: Long)

data class DeviceReportData(
    val installedApps: Int,
    val userApps: Int,
    val monitoredApps: Int,
    val lastScanAt: Long?,
    val usageAccess: Boolean,
    val onDeviceAi: Boolean,
    val geminiNano: String,
    val networkCoverage: Float,
    val networkRunning: Boolean,
    val riskCounts: Map<RiskCategory, Int>,
    val topRisks: List<RiskRow>,
    val sensitiveCategories: List<CategoryRow>,
    val installs: Int,
    val updates: Int,
    val removals: Int,
    val permissionChanges: Map<String, Int>,
    val alerts: List<AlertRow>,
    val flaggedDays: List<Pair<String, Int>>,
    val networkConnections: Int,
    val networkExact: Int,
    val networkTopApps: List<NetworkAppRow>,
    val investigations: Int,
    val policies: Int,
    val policyGaps: List<Pair<String, List<String>>>,
    val timeline: List<TimelineEvent>
)

data class AppReportData(
    val details: AppDetailsEvidence,
    val permissions: PermissionEvidence,
    val usage: UsageEvidence,
    val anomalies: AnomalyEvidence,
    val network: NetworkEvidence,
    val risk: RiskEvidence?,
    val policy: PolicyEvidence,
    val alerts: List<AlertRow>,
    val latestInvestigation: Pair<Long, String?>?,
    val timeline: List<TimelineEvent>
)

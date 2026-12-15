package com.example.privacyguardian.ai.investigation

import com.example.privacyguardian.ai.risk.RiskFactor
import com.example.privacyguardian.ai.risk.UnassessedFactor
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.local.entities.VersionEventType
import com.example.privacyguardian.monitoring.permissions.Sensitivity

/*
 * Pure data types of the investigation agent (no Android, no database), so the planner, the finding
 * rules, the recommender, the template narrator and the narration guard are all JVM-testable.
 */

/** The read-only tools the agent may call, plus the one action it may request (a rescan). */
enum class AgentTool(val label: String, val readOnly: Boolean) {
    GET_APP_DETAILS("App details", true),
    GET_PERMISSION_HISTORY("Permissions and permission history", true),
    GET_USAGE("Usage and background activity", true),
    GET_ANOMALIES("Behaviour anomalies", true),
    GET_NETWORK_METADATA("Network metadata", true),
    GET_RISK_SCORE("Risk score", true),
    /** Phase 10: the user-provided privacy policy's analysis (topics, practices) compared with permissions. */
    GET_PRIVACY_POLICY("Privacy policy", true),
    /** Only enqueues a WorkManager scan. Changes nothing on the device. */
    REQUEST_RESCAN("Request a fresh scan", false)
}

/** What started an investigation. [type] is an AlertCategory name or [USER_REQUEST]. */
data class InvestigationTrigger(
    val type: String,
    val refId: Long? = null,
    /** Alert title and evidence, when the trigger was an alert. */
    val alertTitle: String? = null,
    val alertEvidence: String? = null
) {
    val isUserRequest: Boolean get() = type == USER_REQUEST
    val alertCategory: AlertCategory? get() = AlertCategory.entries.firstOrNull { it.name == type }

    companion object {
        const val USER_REQUEST = "USER_REQUEST"
        fun user() = InvestigationTrigger(USER_REQUEST)
    }
}

/** How much a finding matters. CONCERN items drive the overall attention level. */
enum class FindingSeverity { INFO, NOTICE, CONCERN }

/**
 * How strongly the evidence supports the finding's statement:
 * HIGH = read directly from Android or computed deterministically from such facts;
 * MEDIUM = statistical inference; LOW = ML model trained on simulated data, without statistical agreement.
 */
enum class Confidence { HIGH, MEDIUM, LOW }

/** Overall result, derived from the findings (never from the narrator). */
enum class AttentionLevel { NEEDS_ATTENTION, WORTH_REVIEWING, NOTHING_CONCERNING }

data class Finding(
    /** Stable code, e.g. "SENSITIVE_GRANTED". */
    val id: String,
    val title: String,
    val detail: String,
    val severity: FindingSeverity,
    /** Human-readable source, e.g. "PackageManager (grant flags)". */
    val evidenceSource: String,
    /** Table that holds the records in [evidenceIds]. */
    val evidenceTable: String,
    val evidenceIds: List<Long>,
    val provenance: DataProvenance,
    val confidence: Confidence,
    /** Permission names this finding refers to (used by the narration guard). */
    val permissions: List<String> = emptyList(),
    /** Tool that produced it; null for the trigger itself. */
    val tool: AgentTool?
)

/** Something the agent wanted to check but Android (or this build) does not provide. */
data class UnavailableEvidence(val item: String, val reason: String)

enum class RecommendationAction { NONE, OPEN_APP_SETTINGS, OPEN_USAGE_ACCESS }

/** A suggestion for the user. The agent never performs it. */
data class Recommendation(val text: String, val action: RecommendationAction = RecommendationAction.NONE)

/** One executed tool call, for the transparency log shown to the user. */
data class ToolStep(val tool: AgentTool, val ok: Boolean, val durationMs: Long, val note: String? = null)

/* ---------------- Evidence snapshots returned by the tools ---------------- */

data class AppFacts(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val isInstalled: Boolean,
    val isMonitored: Boolean,
    val versionName: String?,
    val versionCode: Long,
    val targetSdk: Int,
    val installerPackage: String?,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    val lastScannedAt: Long,
    /** null = usage never checked, 0 = Android recorded no use. */
    val lastUsedAt: Long?
)

data class VersionEventFact(val id: Long, val type: VersionEventType, val versionName: String?, val versionCode: Long, val observedAt: Long)

data class AppDetailsEvidence(val app: AppFacts, val versionEvents: List<VersionEventFact>)

/** A declared, applicable runtime permission that Android currently grants. */
data class GrantedPermissionFact(val rowId: Long, val name: String, val sensitivity: Sensitivity)

/** A special-access permission whose latest AppOps mode reads as "on". */
data class SpecialAccessFact(val rowId: Long, val permission: String)

data class PermissionChangeFact(
    val id: Long,
    val permission: String,
    val changeType: PermissionChangeType,
    val sensitivity: Sensitivity,
    val detectedAt: Long
)

data class PermissionEvidence(
    /** False when no permission scan has been recorded for the app yet. */
    val scanned: Boolean,
    val granted: List<GrantedPermissionFact>,
    val specialAccessOn: List<SpecialAccessFact>,
    /** True when at least one special-access mode was read for the app. */
    val specialAccessRead: Boolean,
    val recentChanges: List<PermissionChangeFact>
)

data class UsageDayFact(val id: Long, val dayStart: Long, val foregroundMs: Long, val opens: Int?, val foregroundServiceMs: Long?)

data class UsageEvidence(
    val usageAccess: Boolean,
    val usageMonitoringEnabled: Boolean,
    /** Newest first. Only days with activity have rows. */
    val days: List<UsageDayFact>,
    val inactivityThresholdDays: Int
)

data class EvidenceLine(val label: String, val value: Float, val mean: Float, val z: Float)

data class AnomalyFact(
    val id: Long,
    val method: AnomalyMethod,
    val score: Float,
    val flagged: Boolean,
    val modelVersion: String,
    val evidence: List<EvidenceLine>
)

/** One profiled day: the decisive result (ML when it ran) and the other method's result for comparison. */
data class BehaviourDayFact(val windowStart: Long, val decisive: AnomalyFact, val comparison: AnomalyFact?)

data class AnomalyEvidence(
    val aiEnabled: Boolean,
    val baselineStatus: BaselineStatus?,
    val baselineDays: Int,
    /** Newest first. */
    val days: List<BehaviourDayFact>
)

data class NetworkEvidence(
    /** True when the monitor runs now or ran at some point in the look-back window. */
    val monitoringEnabled: Boolean,
    val exactConnections: Int,
    val destinations: Int,
    val bytesOut: Long,
    /** Share (0..1) of the look-back window the monitor actually ran. */
    val coverage: Float = 1f,
    /** Busiest destinations: DNS name when observed, otherwise the address. */
    val topDestinations: List<String> = emptyList()
)

/** A permission the app declares whose data type no policy sentence mentions. */
data class PolicyGap(val permission: String, val topicLabel: String, val granted: Boolean)

data class PolicyEvidence(
    val present: Boolean,
    val fetched: Boolean = false,
    val retrievedAt: Long? = null,
    val looksLikePolicy: Boolean = false,
    val wordCount: Int = 0,
    val topics: List<String> = emptyList(),
    val mentionsSelling: Boolean = false,
    val mentionsSharing: Boolean = false,
    val gaps: List<PolicyGap> = emptyList(),
    /** Declared sensitive permissions whose data type the policy does mention. */
    val covered: Int = 0
)

data class RiskEvidence(
    val id: Long,
    val score: Int,
    val category: RiskCategory,
    val ruleScore: Int,
    val mlContribution: Int?,
    val engineVersion: String,
    val factors: List<RiskFactor>,
    val unassessed: List<UnassessedFactor>,
    val assessedAt: Long,
    val previousScore: Int?
)

/** Everything gathered so far in one investigation; tools fill it in plan order. */
data class InvestigationContext(
    val trigger: InvestigationTrigger,
    val now: Long,
    val app: AppDetailsEvidence? = null,
    val permissions: PermissionEvidence? = null,
    val usage: UsageEvidence? = null,
    val anomalies: AnomalyEvidence? = null,
    val network: NetworkEvidence? = null,
    val risk: RiskEvidence? = null,
    val policy: PolicyEvidence? = null,
    /** Set when RiskAssessor does not score this app (unmonitored system app or removed app). */
    val riskNotScoredReason: String? = null,
    val rescanRequested: Boolean = false
)

/** The structured result that the narrator explains. */
data class InvestigationOutcome(
    val plan: List<AgentTool>,
    val steps: List<ToolStep>,
    val findings: List<Finding>,
    val unavailable: List<UnavailableEvidence>,
    val recommendations: List<Recommendation>,
    val attention: AttentionLevel
)

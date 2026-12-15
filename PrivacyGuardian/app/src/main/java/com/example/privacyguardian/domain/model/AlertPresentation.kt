package com.example.privacyguardian.domain.model

import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity

/** Which alerts the list shows. ACTIVE = new and reviewed (not dismissed). */
enum class AlertStatusFilter(val label: String) { ACTIVE("Active"), NEW("New"), REVIEWED("Reviewed"), DISMISSED("Dismissed"), ALL("All") }

data class AlertFilter(
    val status: AlertStatusFilter = AlertStatusFilter.ACTIVE,
    /** Show only alerts at or above this severity; null = any. */
    val minSeverity: AlertSeverity? = null,
    /** Show only this category; null = any. */
    val category: AlertCategory? = null
)

/** Where an alert's evidence comes from, and whether it is a direct observation or an analysis result. */
data class EvidenceOrigin(val source: String, val provenance: DataProvenance)

/** Pure helpers for alert lists and details (JVM-tested). */
object AlertPresentation {

    fun apply(alerts: List<SecurityAlertEntity>, filter: AlertFilter): List<SecurityAlertEntity> = alerts.filter { a ->
        val statusOk = when (filter.status) {
            AlertStatusFilter.ACTIVE -> a.status != AlertStatus.DISMISSED
            AlertStatusFilter.NEW -> a.status == AlertStatus.NEW
            AlertStatusFilter.REVIEWED -> a.status == AlertStatus.REVIEWED
            AlertStatusFilter.DISMISSED -> a.status == AlertStatus.DISMISSED
            AlertStatusFilter.ALL -> true
        }
        statusOk && (filter.minSeverity == null || a.severity >= filter.minSeverity) &&
            (filter.category == null || a.category == filter.category)
    }

    /** Number of alerts per status filter, for chip labels. */
    fun counts(alerts: List<SecurityAlertEntity>): Map<AlertStatusFilter, Int> =
        AlertStatusFilter.entries.associateWith { f -> apply(alerts, AlertFilter(status = f)).size }

    fun categoryLabel(c: AlertCategory): String = when (c) {
        AlertCategory.NEW_APP_INSTALLED -> "New app"
        AlertCategory.MONITORING_CHANGED -> "Monitoring changed"
        AlertCategory.NEW_SENSITIVE_PERMISSION -> "New sensitive permission"
        AlertCategory.PERMISSION_STATE_CHANGED -> "Permission changed"
        AlertCategory.PERMISSION_OPERATION -> "Permission operation"
        AlertCategory.BACKGROUND_BEHAVIOUR -> "Background behaviour"
        AlertCategory.NETWORK_PATTERN -> "Network pattern"
        AlertCategory.BEHAVIOUR_ANOMALY -> "Unusual behaviour"
        AlertCategory.HIGH_RISK_SCORE -> "High risk score"
        AlertCategory.INACTIVE_APP -> "Inactive app"
        AlertCategory.APP_UPDATED -> "App updated"
    }

    fun evidenceOrigin(c: AlertCategory): EvidenceOrigin = when (c) {
        AlertCategory.NEW_APP_INSTALLED, AlertCategory.APP_UPDATED ->
            EvidenceOrigin("PackageManager, compared between scans", DataProvenance.OBSERVED)
        AlertCategory.NEW_SENSITIVE_PERMISSION, AlertCategory.PERMISSION_STATE_CHANGED ->
            EvidenceOrigin("PackageManager permission flags, compared between scans", DataProvenance.OBSERVED)
        AlertCategory.PERMISSION_OPERATION ->
            EvidenceOrigin("AppOps mode (what is allowed, not when it was used)", DataProvenance.OBSERVED)
        AlertCategory.INACTIVE_APP ->
            EvidenceOrigin("UsageStats (last use) and PackageManager (grants)", DataProvenance.OBSERVED)
        AlertCategory.BACKGROUND_BEHAVIOUR ->
            EvidenceOrigin("UsageStats foreground-service time", DataProvenance.OBSERVED)
        AlertCategory.NETWORK_PATTERN ->
            EvidenceOrigin("Local VPN connection metadata", DataProvenance.OBSERVED)
        AlertCategory.BEHAVIOUR_ANOMALY ->
            EvidenceOrigin("Behaviour analysis (ML model or statistical baseline)", DataProvenance.INFERRED)
        AlertCategory.HIGH_RISK_SCORE ->
            EvidenceOrigin("Risk engine (rules plus bounded ML points)", DataProvenance.INFERRED)
        AlertCategory.MONITORING_CHANGED ->
            EvidenceOrigin("Privacy Guardian settings", DataProvenance.OBSERVED)
    }
}

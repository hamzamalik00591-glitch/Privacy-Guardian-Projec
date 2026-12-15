package com.example.privacyguardian.domain.model

import com.example.privacyguardian.data.local.dao.PermissionChangeWithApp
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity

data class DashboardSummary(
    val visibleApps: Int,
    val monitoredApps: Int,
    val riskCounts: Map<RiskCategory, Int>,
    val unreviewedAlerts: Int,
    val recentAlerts: List<SecurityAlertEntity>,
    val recentPermissionChanges: List<PermissionChangeWithApp>,
    val anomalyCount: Int,
    val globalMonitoringEnabled: Boolean,
    val networkMonitoringEnabled: Boolean,
    val lastFullScanAt: Long?
) {
    val unmonitoredApps: Int get() = (visibleApps - monitoredApps).coerceAtLeast(0)
    val assessedApps: Int get() = riskCounts.values.sum()
}

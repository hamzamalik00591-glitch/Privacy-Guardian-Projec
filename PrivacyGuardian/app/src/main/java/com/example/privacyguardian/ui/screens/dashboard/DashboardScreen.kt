package com.example.privacyguardian.ui.screens.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.domain.model.DashboardSummary
import com.example.privacyguardian.domain.model.DeviceCapabilities
import com.example.privacyguardian.monitoring.apps.ScanReport
import com.example.privacyguardian.data.local.dao.UsageTotal
import com.example.privacyguardian.data.local.dao.RiskWithApp
import com.example.privacyguardian.ui.components.RiskPill
import com.example.privacyguardian.domain.model.FeatureStatus
import com.example.privacyguardian.utils.SystemSettingsIntents
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalContext
import com.example.privacyguardian.data.local.dao.PermissionCategoryCount
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import androidx.compose.material.icons.outlined.Lock
import com.example.privacyguardian.ui.components.CapabilityRow
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.RiskDistributionBar
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.SeverityPill
import com.example.privacyguardian.ui.components.StatTile
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskCritical
import com.example.privacyguardian.ui.theme.RiskHigh
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium
import com.example.privacyguardian.utils.TimeFormat

@Composable
fun DashboardScreen(
    onOpenApp: (String) -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenCategory: (PermissionCategory) -> Unit,
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()
    val scanRunning by viewModel.scanRunning.collectAsStateWithLifecycle()
    val lastReport by viewModel.lastScanReport.collectAsStateWithLifecycle()
    val sensitiveAccess by viewModel.sensitiveAccess.collectAsStateWithLifecycle()
    val topUsage by viewModel.topUsage.collectAsStateWithLifecycle()
    val topRisks by viewModel.topRisks.collectAsStateWithLifecycle()
    val inactive by viewModel.inactiveApps.collectAsStateWithLifecycle()

    LifecycleResumeEffect(Unit) {
        viewModel.refreshCapabilities()
        onPauseOrDispose { }
    }

    when (val state = uiState) {
        DashboardUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        is DashboardUiState.Error -> EmptyState(Icons.Outlined.ErrorOutline, "Database unavailable", state.message)
        is DashboardUiState.Ready -> DashboardContent(
            summary = state.summary,
            capabilities = capabilities,
            scan = ScanHeaderState(scanRunning, lastReport),
            sensitiveAccess = sensitiveAccess,
            topUsage = topUsage,
            inactive = inactive,
            topRisks = topRisks,
            onScanNow = viewModel::scanNow,
            onOpenApp = onOpenApp,
            onOpenAlerts = onOpenAlerts,
            onOpenCategory = onOpenCategory
        )
    }
}

private data class ScanHeaderState(val running: Boolean, val lastReport: ScanReport?)

@Composable
private fun DashboardContent(
    summary: DashboardSummary,
    capabilities: DeviceCapabilities,
    scan: ScanHeaderState,
    sensitiveAccess: List<PermissionCategoryCount>?,
    topUsage: List<UsageTotal>,
    inactive: InactiveSummary,
    topRisks: List<RiskWithApp>,
    onScanNow: () -> Unit,
    onOpenApp: (String) -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenCategory: (PermissionCategory) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Privacy Guardian", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Android ${capabilities.androidRelease} · API ${capabilities.sdkInt} · " +
                            (summary.lastFullScanAt?.let { "Last scan ${TimeFormat.relative(it)}" } ?: "No scan has run yet"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    scan.lastReport?.let { report ->
                        Text(
                            scanReportText(report),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (scan.running) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Scanning", style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    FilledTonalButton(onClick = onScanNow) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Scan now", Modifier.padding(start = 6.dp))
                    }
                }
            }
        }

        item {
            SectionCard(title = "Security overview") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Visible apps", summary.visibleApps.toString(), Modifier.weight(1f))
                    StatTile("Monitored", summary.monitoredApps.toString(), Modifier.weight(1f))
                    StatTile("Not monitored", summary.unmonitoredApps.toString(), Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Low", summary.riskCounts[RiskCategory.LOW].toString(), Modifier.weight(1f), RiskLow)
                    StatTile("Medium", summary.riskCounts[RiskCategory.MEDIUM].toString(), Modifier.weight(1f), RiskMedium)
                    StatTile("High", summary.riskCounts[RiskCategory.HIGH].toString(), Modifier.weight(1f), RiskHigh)
                    StatTile("Critical", summary.riskCounts[RiskCategory.CRITICAL].toString(), Modifier.weight(1f), RiskCritical)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        if (summary.globalMonitoringEnabled) "Monitoring on" else "Monitoring paused",
                        if (summary.globalMonitoringEnabled) RiskLow else RiskMedium
                    )
                    StatusPill(
                        if (summary.networkMonitoringEnabled) "Network monitoring on" else "Network monitoring off",
                        if (summary.networkMonitoringEnabled) RiskLow else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            SectionCard(
                title = "Risk distribution",
                subtitle = "Latest score of each user app and each monitored system app. Exposure, not intent."
            ) {
                if (summary.assessedApps == 0) {
                    EmptyState(
                        Icons.Outlined.Insights,
                        "No risk assessments yet",
                        "Scores appear after the next scan for user apps and for system apps you monitor. Nothing is estimated in advance."
                    )
                } else {
                    RiskDistributionBar(summary.riskCounts)
                    Text("Highest scores", style = MaterialTheme.typography.titleSmall)
                    topRisks.forEach { r ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenApp(r.risk.packageName) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(r.appLabel ?: r.risk.packageName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            RiskPill(r.risk.category, r.risk.score)
                        }
                    }
                }
            }
        }

        item {
            SectionCard(title = "Recent alerts", subtitle = "${summary.unreviewedAlerts} not reviewed") {
                if (summary.recentAlerts.isEmpty()) {
                    EmptyState(Icons.Outlined.Inbox, "No alerts", "Alerts are created only from recorded evidence.")
                } else {
                    summary.recentAlerts.forEachIndexed { i, alert ->
                        if (i > 0) HorizontalDivider()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { alert.packageName?.let(onOpenApp) ?: onOpenAlerts() }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(alert.title, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${alert.appLabel ?: "Device"} · ${TimeFormat.relative(alert.createdAt)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SeverityPill(alert.severity)
                        }
                    }
                    TextButton(onClick = onOpenAlerts) { Text("View all alerts") }
                }
            }
        }

        item {
            SectionCard(
                title = "Sensitive access",
                subtitle = "Installed apps that Android currently allows to use each runtime permission. Allowed is not the same as used."
            ) {
                when {
                    sensitiveAccess == null -> CircularProgressIndicator(Modifier.size(24.dp))
                    sensitiveAccess.isEmpty() -> EmptyState(
                        Icons.Outlined.Lock,
                        "No permission data yet",
                        "Permissions are read during the next scan, unless permission monitoring is off in Settings."
                    )
                    else -> {
                        val byCategory = sensitiveAccess.associateBy { it.category }
                        PermissionCatalog.overviewCategories.forEach { category ->
                            val count = byCategory[category]
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenCategory(category) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(PermissionCatalog.categoryLabel(category), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${count?.userApps ?: 0} user · ${count?.allApps ?: 0} total",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            UsageOverviewCard(
                usageAccessGranted = capabilities.usageAccess.status == FeatureStatus.AVAILABLE,
                topUsage = topUsage,
                inactive = inactive,
                onOpenApp = onOpenApp
            )
        }

        item {
            SectionCard(title = "Recent permission changes") {
                if (summary.recentPermissionChanges.isEmpty()) {
                    EmptyState(
                        Icons.Outlined.Inbox,
                        "No changes recorded",
                        "Changes are detected by comparing scans. The first permission scan is the baseline."
                    )
                } else {
                    summary.recentPermissionChanges.forEach { item ->
                        val change = item.change
                        Column(Modifier.fillMaxWidth().clickable { onOpenApp(change.packageName) }.padding(vertical = 4.dp)) {
                            Text(
                                "${PermissionCatalog.displayName(change.permissionName)} ${PermissionCatalog.changeLabel(change.changeType)}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                "${item.appLabel ?: change.packageName} · ${TimeFormat.relative(change.detectedAt)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item {
            SectionCard(
                title = "Monitoring capabilities",
                subtitle = "What this device and this build can actually observe"
            ) {
                capabilities.all.forEach { CapabilityRow(it, Modifier.padding(vertical = 4.dp)) }
            }
        }
    }
}

@Composable
private fun UsageOverviewCard(
    usageAccessGranted: Boolean,
    topUsage: List<UsageTotal>,
    inactive: InactiveSummary,
    onOpenApp: (String) -> Unit
) {
    val context = LocalContext.current
    SectionCard(title = "App usage", subtitle = "Observed from Android's usage events over the last 7 days") {
        if (!usageAccessGranted) {
            Text(
                "Usage Access is not granted, so usage, background activity and inactive apps cannot be shown.",
                style = MaterialTheme.typography.bodyMedium
            )
            OutlinedButton(onClick = { SystemSettingsIntents.open(context, SystemSettingsIntents.usageAccess()) }) {
                Text("Open Usage Access settings")
            }
            return@SectionCard
        }
        Text("Most used", style = MaterialTheme.typography.titleSmall)
        if (topUsage.isEmpty()) {
            Text("No foreground use recorded yet. Usage is collected with each scan.", style = MaterialTheme.typography.bodyMedium)
        }
        topUsage.forEach { u ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpenApp(u.packageName) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(u.appLabel, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${minutesText(u.foregroundMs)} · ${u.opens} opens",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text(
            "Unused for ${inactive.thresholdDays}+ days but still allowed sensitive permissions (${inactive.apps.size})",
            style = MaterialTheme.typography.titleSmall
        )
        if (inactive.apps.isEmpty()) {
            Text("None among user apps.", style = MaterialTheme.typography.bodyMedium)
        }
        inactive.apps.take(5).forEach { a ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpenApp(a.packageName) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(a.appLabel, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (a.lastUsedAt == 0L) "No use recorded in 12 months" else "Last used ${TimeFormat.relative(a.lastUsedAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill("${a.grantedRuntime} allowed", RiskMedium)
            }
        }
    }
}

private fun minutesText(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        ms in 1 until 60_000 -> "<1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

private fun scanReportText(r: ScanReport): String =
    if (r.isBaseline) {
        "Baseline recorded: ${r.visibleApps} apps. Later installs and updates are compared with it."
    } else {
        "Latest scan: ${r.visibleApps} apps · ${r.newApps} new · ${r.updatedApps} updated · ${r.removedApps} removed"
    } + (if (r.permissionsScanned) " · ${r.permissionChanges} permission changes" else " · permissions not scanned (off in Settings)") +
        if (r.fullPackageVisibility) "" else " · partial app list"

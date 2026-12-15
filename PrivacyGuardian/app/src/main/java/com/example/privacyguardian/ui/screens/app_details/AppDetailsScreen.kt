package com.example.privacyguardian.ui.screens.app_details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import java.util.concurrent.TimeUnit
import android.os.Build
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.ai.anomaly.StatisticalBaseline
import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.AnomalyEntity
import com.example.privacyguardian.ai.risk.RiskEngine
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.ui.theme.label
import com.example.privacyguardian.ui.theme.RiskHigh
import com.example.privacyguardian.monitoring.permissions.PermissionGroupsUi
import com.example.privacyguardian.monitoring.permissions.PermissionRowUi
import com.example.privacyguardian.monitoring.permissions.PermissionState
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import com.example.privacyguardian.ui.theme.RiskMedium
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.VersionEventType
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.InvestigationStatus
import com.example.privacyguardian.ui.screens.investigation.InvestigationStatusPill
import com.example.privacyguardian.ui.screens.investigation.engineLabel
import com.example.privacyguardian.ui.screens.investigation.triggerLabel
import androidx.compose.ui.text.style.TextOverflow
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.RiskPill
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.SeverityPill
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.utils.SystemSettingsIntents
import com.example.privacyguardian.utils.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailsScreen(
    onBack: () -> Unit,
    onOpenInvestigation: (Long) -> Unit,
    onOpenPolicy: (String) -> Unit,
    onOpenReport: (String) -> Unit,
    viewModel: AppDetailsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val network by viewModel.network.collectAsStateWithLifecycle()
    val policy by viewModel.policy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.openInvestigation.collect(onOpenInvestigation) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Security profile") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                AppDetailsUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                AppDetailsUiState.NotFound -> EmptyState(
                    Icons.AutoMirrored.Outlined.HelpOutline,
                    "Application not found",
                    "${viewModel.packageName} is not in Privacy Guardian's records."
                )
                is AppDetailsUiState.Error -> EmptyState(Icons.Outlined.ErrorOutline, "Could not load", s.message)
                is AppDetailsUiState.Ready -> LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    item {
                        val app = s.app
                        SectionCard(title = app.appLabel, subtitle = app.packageName) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusPill("Observed · PackageManager", RiskLow)
                                StatusPill(if (app.isSystemApp) "System app" else "User app", MaterialTheme.colorScheme.onSurfaceVariant)
                                if (!app.isInstalled) StatusPill("Removed", MaterialTheme.colorScheme.error)
                            }
                            DetailLine("Version", "${app.versionName ?: "not set"} (code ${app.versionCode})")
                            DetailLine("Target SDK", app.targetSdk.toString() + (app.minSdk?.let { " · min SDK $it" } ?: ""))
                            DetailLine("Installer", app.installerPackage ?: "Not recorded by Android (e.g. installed over USB or by a file manager)")
                            DetailLine("Installed", TimeFormat.dateTime(app.firstInstallTime))
                            DetailLine("Last updated", TimeFormat.dateTime(app.lastUpdateTime))
                            DetailLine("First seen by Privacy Guardian", TimeFormat.dateTime(app.firstSeenAt))
                            DetailLine(if (app.isInstalled) "Last scanned" else "Last seen installed", TimeFormat.dateTime(app.lastScannedAt))
                            if (app.isInstalled) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Monitoring", style = MaterialTheme.typography.bodyLarge)
                                        StatusPill(
                                            if (app.isMonitored) "ON" else "OFF",
                                            if (app.isMonitored) RiskLow else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(checked = app.isMonitored, onCheckedChange = viewModel::setMonitored)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        SystemSettingsIntents.open(context, SystemSettingsIntents.appDetails(app.packageName))
                                    }) { Text("Android settings") }
                                    OutlinedButton(onClick = { onOpenReport(app.packageName) }) { Text("Report") }
                                }
                            } else {
                                Text(
                                    "This app is no longer installed. Its records are kept so its history stays available.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    item {
                        RiskCard(s.app, s.risk)
                    }
                    item {
                        PermissionsCard(s.permissions)
                    }
                    item {
                        SectionCard(
                            title = "Permission change history",
                            subtitle = "Detected by comparing scans. The first scan of an app is its baseline."
                        ) {
                            if (s.permissionHistory.isEmpty()) {
                                Text("No changes recorded.", style = MaterialTheme.typography.bodyMedium)
                            } else {
                                s.permissionHistory.forEach { h ->
                                    Text(
                                        "${TimeFormat.dateTime(h.detectedAt)} · ${PermissionCatalog.displayName(h.permissionName)} " +
                                            "${PermissionCatalog.changeLabel(h.changeType)} · version code ${h.appVersionCode}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                    item {
                        SectionCard(title = "Install and update history") {
                            if (s.versionHistory.isEmpty()) {
                                Text("No version events recorded.", style = MaterialTheme.typography.bodyMedium)
                            } else {
                                s.versionHistory.forEach { v ->
                                    Text(
                                        "${TimeFormat.dateTime(v.observedAt)} · ${versionEventLabel(v.eventType)} · " +
                                            "${v.versionName ?: "code ${v.versionCode}"}" +
                                            if (v.eventType == VersionEventType.UPDATED && v.previousVersionCode != null)
                                                " (from code ${v.previousVersionCode})" else "",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Text(
                                    "Times are when Privacy Guardian detected the change.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    item {
                        SectionCard(title = "Alerts for this app") {
                            if (s.alerts.isEmpty()) {
                                Text("No alerts.", style = MaterialTheme.typography.bodyMedium)
                            } else {
                                s.alerts.forEach { a ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(a.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                        SeverityPill(a.severity)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        UsageCard(s.app, s.usage)
                    }
                    item {
                        BehaviourCard(s.behaviour)
                    }
                    item {
                        InvestigationCard(s.app, s.investigations, viewModel::investigate, onOpenInvestigation)
                    }
                    item {
                        NetworkCard(network)
                    }
                    item {
                        SectionCard(
                            title = "Privacy policy",
                            subtitle = "Compare what the app's policy mentions with what the app is allowed to access."
                        ) {
                            val p = policy
                            if (p == null) {
                                Text("No policy added. Android does not provide apps' policies; you can paste it or enter its address.",
                                    style = MaterialTheme.typography.bodyMedium)
                            } else {
                                Text(
                                    "Added ${TimeFormat.relative(p.entity.retrievedAt)} · mentions ${p.meta?.topics?.size ?: 0} data type(s)",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                p.entity.aiSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                            }
                            OutlinedButton(onClick = { onOpenPolicy(s.app.packageName) }) { Text(if (p == null) "Add privacy policy" else "View analysis") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkCard(n: NetworkUi?) {
    SectionCard(
        title = "Network (last 7 days)",
        subtitle = "Connection metadata recorded by the optional local VPN, counted only when Android tied the connection to " +
            "this app. Content is never read."
    ) {
        if (n == null) {
            Text("Loading…", style = MaterialTheme.typography.bodySmall)
            return@SectionCard
        }
        val coverage = (n.coverage * 100).toInt()
        if (coverage == 0 && !n.monitorRunning) {
            Text(
                "Network monitoring has not run in the last 7 days, so there is no record of this app's connections. " +
                    "You can start it in Settings.",
                style = MaterialTheme.typography.bodyMedium
            )
            return@SectionCard
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusPill(if (n.monitorRunning) "Monitoring on" else "Monitoring off", if (n.monitorRunning) RiskLow else MaterialTheme.colorScheme.onSurfaceVariant)
            StatusPill(
                if (coverage == 0) "Ran under 1% of the period" else "Ran $coverage% of the period",
                MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (n.stats.connections == 0) {
            Text("No connections from this app were recorded while monitoring ran.", style = MaterialTheme.typography.bodyMedium)
            return@SectionCard
        }
        Text(
            "${n.stats.connections} connections · ${n.stats.destinations} destinations · ${formatBytes(n.stats.bytesOut)} sent",
            style = MaterialTheme.typography.labelLarge
        )
        n.destinations.forEach { d ->
            DetailLine(
                d.dnsName ?: d.address,
                "${d.connections}× · ↑${formatBytes(d.bytesOut)} ↓${formatBytes(d.bytesIn)}" + if (d.dnsName != null) " · ${d.address}" else ""
            )
        }
        Text(
            "Names come from DNS answers seen by the monitor; an address without a name was not looked up while it ran.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatBytes(b: Long): String = when {
    b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576.0)
    b >= 1024 -> "${b / 1024} KB"
    else -> "$b B"
}

@Composable
private fun InvestigationCard(
    app: ApplicationEntity,
    investigations: List<AIInvestigationEntity>,
    onInvestigate: () -> Unit,
    onOpen: (Long) -> Unit
) {
    SectionCard(
        title = "AI investigation",
        subtitle = "Gathers this app's recorded evidence with read-only tools and explains it. It never changes anything on your phone."
    ) {
        val latest = investigations.firstOrNull()
        val running = latest != null && (latest.status == InvestigationStatus.PENDING || latest.status == InvestigationStatus.RUNNING)
        if (latest == null) {
            Text("This app has not been investigated yet.", style = MaterialTheme.typography.bodyMedium)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                InvestigationStatusPill(latest.status)
                if (latest.status == InvestigationStatus.COMPLETED) {
                    StatusPill(engineLabel(latest.engine), MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "${triggerLabel(latest.triggerType)} · ${TimeFormat.relative(latest.createdAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            latest.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onInvestigate, enabled = !running) {
                Text(if (running) "Running…" else if (app.isInstalled) "Investigate now" else "Investigate history")
            }
            if (latest != null) TextButton(onClick = { onOpen(latest.id) }) { Text("View details") }
        }
        if (investigations.size > 1) {
            Text(
                "${investigations.size - 1} earlier investigation(s) are listed in the AI Security tab.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            label,
            Modifier.weight(0.42f).padding(end = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun RiskCard(app: ApplicationEntity, risk: RiskUi) {
    SectionCard(
        title = "Risk",
        subtitle = "Adds up facts about what this app is allowed to do and how it behaved. It estimates exposure, not intent."
    ) {
        val latest = risk.latest
        val eligible = app.isInstalled && (!app.isSystemApp || app.isMonitored)
        if (!eligible) {
            EmptyState(
                Icons.Outlined.Insights,
                if (!app.isInstalled) "Not assessed" else "System apps are not scored unless monitored",
                if (!app.isInstalled) "This app is no longer installed."
                else "Preinstalled system apps hold powerful permissions by design. Turn on monitoring to score this one."
            )
            return@SectionCard
        }
        if (latest == null) {
            EmptyState(Icons.Outlined.Insights, "Not assessed yet", "The score is calculated after the next scan.")
            return@SectionCard
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RiskPill(latest.category, latest.score)
            Text(
                "Rules ${latest.ruleScore}" + (latest.mlContribution?.let { " + ML model $it (max ${RiskEngine.MAX_ML_POINTS})" } ?: " · no ML points"),
                style = MaterialTheme.typography.labelLarge
            )
        }
        Text(
            "Assessed ${TimeFormat.dateTime(latest.assessedAt)} · engine ${latest.engineVersion}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (risk.factors.isEmpty()) {
            Text("No risk factors found.", style = MaterialTheme.typography.bodyMedium)
        }
        risk.factors.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text("+${f.points}", Modifier.padding(end = 10.dp), style = MaterialTheme.typography.titleSmall)
                Column(Modifier.weight(1f)) {
                    Text(f.title, style = MaterialTheme.typography.bodyMedium)
                    Text(f.reason, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${f.evidenceSource} · ${if (f.provenance == DataProvenance.INFERRED) "inferred" else "observed"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (risk.unassessed.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("Not part of the score", style = MaterialTheme.typography.titleSmall)
            risk.unassessed.forEach { u ->
                Text("${u.title}: ${u.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (risk.history.size > 1) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("Score changes", style = MaterialTheme.typography.titleSmall)
            risk.history.forEach { h ->
                Text("${TimeFormat.dateTime(h.assessedAt)} · ${h.score} (${h.category.label()})", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun UsageCard(app: ApplicationEntity, usage: UsageUi) {
    val context = LocalContext.current
    SectionCard(
        title = "Usage and background activity",
        subtitle = "Observed from Android's usage events. Foreground service time is work the app keeps running while not on screen."
    ) {
        when {
            !usage.usageAccess -> {
                Text(
                    "Usage Access is not granted, so Android does not share this app's usage with Privacy Guardian.",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(onClick = { SystemSettingsIntents.open(context, SystemSettingsIntents.usageAccess()) }) {
                    Text("Open Usage Access settings")
                }
                return@SectionCard
            }
            !usage.usageMonitoringEnabled -> {
                Text("Usage monitoring is turned off in Settings.", style = MaterialTheme.typography.bodyMedium)
                return@SectionCard
            }
        }
        val lastUsed = app.lastUsedAt
        DetailLine(
            "Last used",
            when (lastUsed) {
                null -> "Not checked yet (runs with the next scan)"
                0L -> "No use recorded by Android in the last 12 months"
                else -> "${TimeFormat.dateTime(lastUsed)} (${TimeFormat.relative(lastUsed)})"
            }
        )
        if (lastUsed != null && app.isInstalled) {
            val reference = if (lastUsed == 0L) app.firstInstallTime else lastUsed
            val idleDays = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - reference)
            if (idleDays >= usage.inactivityThresholdDays &&
                System.currentTimeMillis() - app.firstInstallTime >= TimeUnit.DAYS.toMillis(usage.inactivityThresholdDays.toLong())
            ) {
                StatusPill("Inactive · $idleDays+ days (threshold ${usage.inactivityThresholdDays})", RiskMedium)
            }
        }
        if (usage.days.isEmpty()) {
            Text(
                "No foreground or foreground-service activity recorded in the collected days.",
                style = MaterialTheme.typography.bodyMedium
            )
            return@SectionCard
        }
        Text(
            "Recorded days: ${formatDuration(usage.totalForegroundMs)} on screen · ${usage.totalOpens} opens" +
                (usage.totalForegroundServiceMs?.let { " · ${formatDuration(it)} foreground service" } ?: ""),
            style = MaterialTheme.typography.labelLarge
        )
        usage.days.forEach { day ->
            DetailLine(
                TimeFormat.day(day.periodStart),
                "${formatDuration(day.totalForegroundMs)} · ${day.foregroundEventCount ?: 0} opens" +
                    (day.foregroundServiceMs?.takeIf { it > 0 }?.let { " · FGS ${formatDuration(it)}" } ?: "")
            )
        }
        if (usage.totalForegroundServiceMs == null) {
            Text(
                "Foreground-service time needs Android 10 or later.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BehaviourCard(b: BehaviourUi) {
    SectionCard(
        title = "Behaviour profile",
        subtitle = "This app's normal daily pattern, learned on this device from recorded data. Each day is scored by the " +
            "on-device ML model when available, and always by the statistical baseline (z-score) for comparison."
    ) {
        if (!b.aiEnabled) {
            Text("On-device AI analysis is turned off in Settings, so no profile is built.", style = MaterialTheme.typography.bodyMedium)
            return@SectionCard
        }
        when (b.status) {
            null -> {
                Text(
                    "No profile yet. A profile starts after the first full day of usage data (needs Usage Access).",
                    style = MaterialTheme.typography.bodyMedium
                )
                return@SectionCard
            }
            BaselineStatus.LEARNING -> StatusPill(
                "Learning · ${b.sampleCount} of ${StatisticalBaseline.MIN_BASELINE_DAYS} days", MaterialTheme.colorScheme.onSurfaceVariant
            )
            BaselineStatus.ESTABLISHED -> StatusPill("Baseline established · ${b.sampleCount} days", RiskLow)
            BaselineStatus.INSUFFICIENT_DATA -> StatusPill("Not enough data", MaterialTheme.colorScheme.onSurfaceVariant)
        }
        b.baselineStartedAt?.let { DetailLine("Learning since", TimeFormat.day(it)) }
        b.latestWindowStart?.let { DetailLine("Latest day profiled", TimeFormat.day(it)) }

        if (b.mlResult != null || b.statResult != null) {
            b.mlResult?.let { r ->
                ResultRow("ML model (${r.modelVersion}) · decides", r)
                b.mlEvidence.take(3).forEach { e ->
                    Text(
                        "${e.label}: ${fmtValue(e.value)} vs usual ${fmtValue(e.mean)} (largest reconstruction errors)",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            b.statResult?.let { r ->
                ResultRow(if (b.mlResult != null) "Statistical baseline · comparison" else "Statistical baseline · decides", r)
                b.statEvidence.take(if (b.mlResult != null) 1 else 3).forEach { e ->
                    Text(
                        "${e.label}: ${fmtValue(e.value)} vs usual ${fmtValue(e.mean)} (z = ${"%.1f".format(e.z)})",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else if (b.status == BaselineStatus.LEARNING) {
            Text(
                "Days are scored once ${StatisticalBaseline.MIN_BASELINE_DAYS} days of history exist.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val baseline = b.baseline ?: return@SectionCard
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Usual day (mean ± standard deviation) and latest day", style = MaterialTheme.typography.titleSmall)
        BehaviourFeature.entries.forEach { f ->
            val stats = baseline.stats.getOrNull(f.ordinal)
            val latest = b.latestVector?.getOrNull(f.ordinal)
            val unit = if (f.unit.isEmpty()) "" else " ${f.unit}"
            // HOURS_SINCE_LAST_USE is capped at 30 days, which means "no use recorded in that time".
            fun show(v: Float) =
                if (f == BehaviourFeature.HOURS_SINCE_LAST_USE && v >= BehaviourFeature.MAX_HOURS_SINCE_USE) "30+ days" else fmtValue(v)
            DetailLine(
                f.label,
                if (stats == null) "Not available for the profiled days (e.g. network monitoring did not cover them)"
                else "${show(stats.mean)} ± ${fmtValue(stats.std)}$unit · latest ${latest?.let { show(it) } ?: "n/a"}"
            )
        }
    }
}

@Composable
private fun ResultRow(label: String, r: AnomalyEntity) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text("Score ${"%.2f".format(r.anomalyScore)} (0.5 = threshold)", style = MaterialTheme.typography.bodySmall)
        }
        StatusPill(if (r.isAnomalous) "Unusual" else "Normal range", if (r.isAnomalous) RiskHigh else RiskLow)
    }
}

private fun fmtValue(v: Float): String = if (v >= 10f || v == v.toInt().toFloat()) "%.0f".format(v) else "%.1f".format(v)

private fun formatDuration(ms: Long): String {
    val minutes = TimeUnit.MILLISECONDS.toMinutes(ms)
    return when {
        ms in 1 until 60_000 -> "<1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

@Composable
private fun PermissionsCard(groups: PermissionGroupsUi) {
    var showOther by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        title = "Permissions",
        subtitle = "Observed from the app manifest and Android's grant flags. \"Granted\" means allowed, not that it was used."
    ) {
        if (groups.isEmpty) {
            Text(
                "No permission scan recorded yet. Permissions are read on the next scan " +
                    "(unless permission monitoring is turned off in Settings).",
                style = MaterialTheme.typography.bodyMedium
            )
            return@SectionCard
        }
        Text(
            "${groups.sensitive.size} sensitive declared · ${groups.sensitiveGranted} granted · ${groups.other.size} other",
            style = MaterialTheme.typography.labelLarge
        )
        if (groups.sensitive.isEmpty()) {
            Text("This app declares no sensitive permissions.", style = MaterialTheme.typography.bodyMedium)
        }
        groups.sensitive.forEach { PermissionRow(it) }
        if (groups.noLongerDeclared.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("No longer declared", style = MaterialTheme.typography.titleSmall)
            groups.noLongerDeclared.forEach { PermissionRow(it) }
        }
        if (groups.other.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            TextButton(onClick = { showOther = !showOther }) {
                Text(if (showOther) "Hide other permissions" else "Show ${groups.other.size} other permissions")
            }
            if (showOther) {
                groups.other.forEach { p ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.displayName, style = MaterialTheme.typography.bodySmall)
                            Text(p.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        PermissionStatePill(p.state)
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(p: PermissionRowUi) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(p.displayName, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${p.categoryLabel} · ${sensitivityLabel(p.sensitivity)} · ${p.name.substringAfterLast('.')}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val note = when (p.state) {
                PermissionState.NOT_APPLICABLE -> p.reason
                PermissionState.SPECIAL_ACCESS ->
                    if (AppOpsCatalog.opFor(p.name, Build.VERSION.SDK_INT) == null)
                        "Android offers no public way for other apps to read whether this is turned on. Check Android settings › Special app access."
                    else
                        "Its on/off state has not been read yet (App operations monitoring is off, or no scan has run)."
                PermissionState.SPECIAL_ACCESS_ON, PermissionState.SPECIAL_ACCESS_OFF ->
                    "${p.categoryDescription} State read from the AppOps mode."
                PermissionState.NO_LONGER_DECLARED -> "Removed from the manifest in a later version."
                else -> p.modeNote?.let { "${p.categoryDescription} $it" } ?: p.categoryDescription
            }
            if (note != null) {
                Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        PermissionStatePill(p.state)
    }
}

@Composable
private fun PermissionStatePill(state: PermissionState) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (state) {
        PermissionState.GRANTED -> StatusPill("Granted", RiskMedium)
        PermissionState.NOT_GRANTED -> StatusPill("Not granted", RiskLow)
        PermissionState.SPECIAL_ACCESS -> StatusPill("Special access", muted)
        PermissionState.SPECIAL_ACCESS_ON -> StatusPill("Turned on", RiskMedium)
        PermissionState.SPECIAL_ACCESS_OFF -> StatusPill("Turned off", RiskLow)
        PermissionState.NOT_APPLICABLE -> StatusPill("No effect here", muted)
        PermissionState.NO_LONGER_DECLARED -> StatusPill("Removed", muted)
    }
}

private fun sensitivityLabel(s: Sensitivity): String = when (s) {
    Sensitivity.HIGH -> "high sensitivity"
    Sensitivity.MEDIUM -> "medium sensitivity"
    Sensitivity.LOW -> "low sensitivity"
    Sensitivity.NONE -> "not sensitive"
}

private fun versionEventLabel(type: VersionEventType): String = when (type) {
    VersionEventType.FIRST_SEEN -> "present at first scan"
    VersionEventType.INSTALLED -> "installed"
    VersionEventType.UPDATED -> "updated"
    VersionEventType.REMOVED -> "removed"
}

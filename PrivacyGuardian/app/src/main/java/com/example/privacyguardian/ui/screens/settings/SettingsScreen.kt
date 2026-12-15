package com.example.privacyguardian.ui.screens.settings

import android.Manifest
import android.app.Activity
import com.example.privacyguardian.data.local.entities.NetworkAttribution
import com.example.privacyguardian.services.vpn.NetworkMonitorState
import com.example.privacyguardian.utils.TimeFormat
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium
import com.example.privacyguardian.utils.SystemSettingsIntents

@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val usageGranted by viewModel.usageAccessGranted.collectAsStateWithLifecycle()
    val notificationsAllowed by viewModel.notificationsAllowed.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LifecycleResumeEffect(Unit) {
        viewModel.refreshAccess()
        onPauseOrDispose { }
    }

    Box(Modifier.fillMaxSize()) {
        val s = settings
        if (s == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            SettingsContent(s, usageGranted, notificationsAllowed, viewModel)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun SettingsContent(
    s: MonitoringSettingsEntity,
    usageGranted: Boolean,
    notificationsAllowed: Boolean,
    vm: SettingsViewModel
) {
    val context = LocalContext.current
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var showCloudDialog by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
        vm::onNotificationPermissionResult
    )

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Text("Settings", style = MaterialTheme.typography.headlineSmall) }

        item {
            SectionCard(title = "Monitoring") {
                ToggleRow("Monitoring", "Pause or resume all scheduled checks", s.globalMonitoringEnabled, vm::setGlobalMonitoring)
                ToggleRow("Permission monitoring", "Track declared and granted permissions", s.permissionMonitoringEnabled, vm::setPermissionMonitoring, s.globalMonitoringEnabled)
                ToggleRow("Usage monitoring", "Read usage history (needs Usage Access)", s.usageMonitoringEnabled, vm::setUsageMonitoring, s.globalMonitoringEnabled)
                ToggleRow("App operations", "Read AppOps modes where Android allows it", s.appOpsMonitoringEnabled, vm::setAppOpsMonitoring, s.globalMonitoringEnabled)
            }
        }

        item {
            SectionCard(
                title = "Usage Access",
                subtitle = "Special access granted in Android settings. Needed for usage history and inactive-app detection. " +
                    "It does not reveal camera, microphone or location use."
            ) {
                StatusPill(if (usageGranted) "Granted" else "Not granted", if (usageGranted) RiskLow else RiskMedium)
                OutlinedButton(onClick = { SystemSettingsIntents.open(context, SystemSettingsIntents.usageAccess()) }) {
                    Text(if (usageGranted) "Review in Android settings" else "Open Usage Access settings")
                }
            }
        }

        item {
            SectionCard(title = "Notifications") {
                StatusPill(
                    if (notificationsAllowed) "Allowed by Android" else "Not allowed by Android",
                    if (notificationsAllowed) RiskLow else RiskMedium
                )
                ToggleRow("Notify about new apps", "Offer to monitor newly installed apps", s.notifyNewApps, vm::setNotifyNewApps)
                ToggleRow("Monitor new apps automatically", "Otherwise you decide per app", s.autoMonitorNewApps, vm::setAutoMonitorNewApps)
                if (!notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Button(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text("Allow notifications")
                    }
                }
                OutlinedButton(onClick = { SystemSettingsIntents.open(context, SystemSettingsIntents.appNotifications(context)) }) {
                    Text("Android notification settings")
                }
            }
        }

        item { NetworkMonitorCard(vm) }

        item {
            SectionCard(title = "AI") {
                ToggleRow(
                    "On-device AI analysis",
                    "Behaviour profiles, automatic investigations and Gemini Nano explanations, all on this device",
                    s.onDeviceAiEnabled, vm::setOnDeviceAi
                )
                ToggleRow(
                    "Cloud AI explanations",
                    if (s.cloudAiConsentAt != null) "Consent recorded, but no cloud service is configured in this build, so nothing is sent."
                    else "Off. Requires your consent first. Not configured in this build.",
                    s.cloudAiEnabled,
                    { on -> if (on) showCloudDialog = true else vm.disableCloudAi() }
                )
            }
        }

        item {
            SectionCard(title = "Data") {
                StepperRow(
                    "Inactive after", "${s.inactivityThresholdDays} days",
                    onMinus = { vm.setInactivityDays(s.inactivityThresholdDays - 1) },
                    onPlus = { vm.setInactivityDays(s.inactivityThresholdDays + 1) },
                    canMinus = s.inactivityThresholdDays > SettingsViewModel.MIN_INACTIVITY_DAYS,
                    canPlus = s.inactivityThresholdDays < SettingsViewModel.MAX_INACTIVITY_DAYS
                )
                StepperRow(
                    "Keep history for", "${s.dataRetentionDays} days",
                    onMinus = { vm.setRetentionDays(s.dataRetentionDays - 7) },
                    onPlus = { vm.setRetentionDays(s.dataRetentionDays + 7) },
                    canMinus = s.dataRetentionDays > SettingsViewModel.MIN_RETENTION_DAYS,
                    canPlus = s.dataRetentionDays < SettingsViewModel.MAX_RETENTION_DAYS
                )
                Button(
                    onClick = { showDeleteDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete monitoring history") }
            }
        }

        item {
            SectionCard(title = "Privacy") {
                Text(
                    "All records stay on this device. Privacy Guardian contacts a server only when you ask it to fetch a " +
                        "privacy-policy page. Sensitive fields are encrypted with a key held in the Android Keystore. " +
                        "Privacy Guardian does not read other apps' files or messages, does not collect passwords, " +
                        "and never changes permissions or uninstalls apps on its own. Every action you take here is written to an encrypted audit log.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete monitoring history?") },
            text = {
                Text(
                    "This permanently deletes permission history, usage records, operations, network records, anomalies, " +
                        "risk scores, investigations, policies and alerts. Your app list, monitoring choices and settings are kept. " +
                        "This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = { showDeleteDialog = false; vm.deleteAllHistory() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") } }
        )
    }

    if (showCloudDialog) {
        AlertDialog(
            onDismissRequest = { showCloudDialog = false },
            title = { Text("Allow cloud AI explanations?") },
            text = {
                Text(
                    "When this feature is available, Privacy Guardian would send only: app package names, permission names, " +
                        "risk factors and scores. It would never send usage timelines, IP addresses, policy text you provided, " +
                        "or anything identifying you. You can turn this off at any time. In this build nothing is sent."
                )
            },
            confirmButton = {
                TextButton(onClick = { showCloudDialog = false; vm.acceptCloudAiConsent() }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { showCloudDialog = false }) { Text("Not now") } }
        )
    }
}

@Composable
private fun NetworkMonitorCard(vm: SettingsViewModel) {
    val state by vm.networkState.collectAsStateWithLifecycle()
    val counts by vm.networkCounts.collectAsStateWithLifecycle()
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vm.onVpnConsentResult(result.resultCode == Activity.RESULT_OK)
    }
    SectionCard(
        title = "Network monitoring (local VPN)",
        subtitle = "Optional. Other apps' traffic passes through a VPN on this phone that records connection metadata " +
            "(app, address, port, DNS name, bytes, time). Content is never read or decrypted, nothing is blocked, " +
            "and nothing is sent to any server. Covers IPv4 TCP and UDP; IPv6 traffic is not monitored."
    ) {
        when (val s = state) {
            is NetworkMonitorState.Active -> {
                StatusPill("Active since ${TimeFormat.relative(s.since)}", RiskLow)
                Text(
                    "${s.openConnections} open connections · ${s.recordedThisSession} recorded this session" +
                        if (!s.foreground) " · running without a foreground notification (Android refused the type)" else "",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = vm::stopNetworkMonitoring,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Stop network monitoring") }
            }
            NetworkMonitorState.Starting -> {
                StatusPill("Starting…", RiskMedium)
            }
            is NetworkMonitorState.Off -> {
                StatusPill("Off", MaterialTheme.colorScheme.onSurfaceVariant)
                s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Text(
                    "Starting it shows Android's VPN dialog. While it runs, Android shows a key icon. Only one VPN can be " +
                        "active, so this replaces any other VPN you use.",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(onClick = {
                    val intent = vm.vpnConsentIntent()
                    if (intent == null) vm.startNetworkMonitoring() else consent.launch(intent)
                }) { Text("Start network monitoring") }
            }
        }
        val total = counts.values.sum()
        if (total > 0) {
            Text(
                "Last 24 h: $total connections recorded · ${counts[NetworkAttribution.EXACT_UID] ?: 0} tied to one app · " +
                    "${counts[NetworkAttribution.PARTIAL] ?: 0} to a shared or system UID · " +
                    "${counts[NetworkAttribution.DEVICE_WIDE] ?: 0} not attributable",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun StepperRow(
    title: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    canMinus: Boolean,
    canPlus: Boolean
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        IconButton(onClick = onMinus, enabled = canMinus) { Icon(Icons.Outlined.Remove, contentDescription = "Decrease $title") }
        Text(value, style = MaterialTheme.typography.bodyLarge)
        IconButton(onClick = onPlus, enabled = canPlus) { Icon(Icons.Outlined.Add, contentDescription = "Increase $title") }
    }
}

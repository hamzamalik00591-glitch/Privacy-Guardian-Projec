package com.example.privacyguardian.ui.screens.applications

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.RiskPill
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium

@Composable
fun ApplicationsScreen(
    onOpenApp: (String) -> Unit,
    viewModel: ApplicationsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Applications", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "${state.totalInstalled} visible installed apps" +
                                if (state.totalRemoved > 0) " · ${state.totalRemoved} removed" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (state.scanRunning) {
                        CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = viewModel::scanNow) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Scan installed apps now")
                        }
                    }
                }
                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::onQueryChange,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    placeholder = { Text("Search by name or package") }
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppFilter.entries.forEach { f ->
                        FilterChip(
                            selected = state.filter == f,
                            onClick = { viewModel.onFilterChange(f) },
                            label = { Text(f.label) }
                        )
                    }
                }
            }

            when {
                state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state.error != null -> EmptyState(Icons.Outlined.ErrorOutline, "Could not load apps", state.error!!)
                state.totalInstalled == 0 && state.totalRemoved == 0 -> EmptyState(
                    Icons.Outlined.Apps,
                    if (state.scanRunning) "Scanning installed apps" else "No applications discovered yet",
                    if (state.scanRunning) "Reading the app list from Android. This usually takes a few seconds."
                    else "This list shows only apps Privacy Guardian has actually scanned. Tap the refresh button to scan now."
                )
                state.apps.isEmpty() && state.filter == AppFilter.REMOVED -> EmptyState(
                    Icons.Outlined.Apps,
                    "No removed apps",
                    "Apps you uninstall stay listed here with their history."
                )
                state.apps.isEmpty() && state.query.isBlank() -> EmptyState(
                    Icons.Outlined.Apps,
                    when (state.filter) {
                        AppFilter.USER -> "No user-installed apps"
                        AppFilter.SYSTEM -> "No system apps visible"
                        AppFilter.MONITORED -> "No apps are monitored"
                        AppFilter.HIGH_RISK -> "No high-risk apps"
                        else -> "No apps in this view"
                    },
                    when (state.filter) {
                        AppFilter.USER -> "Every visible app on this device is a system app. Choose System or All to see them."
                        AppFilter.MONITORED -> "Turn on monitoring for an app with its switch, or from a new-app notification."
                        AppFilter.HIGH_RISK -> "No user app or monitored system app scores 50 or more."
                        else -> "Choose another filter."
                    }
                )
                state.apps.isEmpty() -> EmptyState(Icons.Outlined.SearchOff, "No matches", "Try another search or filter.")
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(state.apps, key = { it.packageName }) { app ->
                        AppRow(app, state.grantedRuntime[app.packageName] ?: 0, state.risks[app.packageName], onOpenApp, viewModel::setMonitored)
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun AppRow(
    app: ApplicationEntity,
    grantedRuntime: Int,
    risk: RiskAssessmentEntity?,
    onOpenApp: (String) -> Unit,
    onToggle: (String, Boolean) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenApp(app.packageName) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(app.appLabel, style = MaterialTheme.typography.bodyLarge)
            Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (app.isSystemApp) StatusPill("System", MaterialTheme.colorScheme.onSurfaceVariant)
                // Only current scores: a system app that is no longer monitored keeps its old row but is not assessed.
                if (risk != null && app.isInstalled && (!app.isSystemApp || app.isMonitored)) RiskPill(risk.category, risk.score)
                if (app.isInstalled && grantedRuntime > 0) {
                    StatusPill("$grantedRuntime allowed", RiskMedium)
                }
                if (app.isInstalled) {
                    StatusPill(
                        if (app.isMonitored) "Monitoring ON" else "Monitoring OFF",
                        if (app.isMonitored) RiskLow else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    StatusPill("Removed · history kept", MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (app.isInstalled) {
            Switch(
                checked = app.isMonitored,
                onCheckedChange = { onToggle(app.packageName, it) },
                modifier = Modifier.semantics {
                    stateDescription = if (app.isMonitored) "Monitoring on" else "Monitoring off"
                }
            )
        }
    }
}

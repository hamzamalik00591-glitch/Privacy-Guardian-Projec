package com.example.privacyguardian.ui.screens.alerts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.domain.model.AlertPresentation
import com.example.privacyguardian.domain.model.AlertStatusFilter
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.SeverityPill
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.utils.TimeFormat

@Composable
fun AlertsScreen(
    onOpenApp: (String) -> Unit,
    onOpenInvestigation: (Long) -> Unit,
    onOpenAlert: (Long) -> Unit,
    viewModel: AlertsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.openInvestigation.collect(onOpenInvestigation) }

    Box(Modifier.fillMaxSize()) {
        when (val s = state) {
            AlertsUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is AlertsUiState.Error -> EmptyState(Icons.Outlined.ErrorOutline, "Could not load alerts", s.message)
            is AlertsUiState.Ready -> LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Security alerts", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                        if ((s.statusCounts[AlertStatusFilter.NEW] ?: 0) > 0) {
                            TextButton(onClick = viewModel::markAllReviewed) { Text("Mark all reviewed") }
                        }
                    }
                }
                item { FilterBar(s, viewModel) }
                if (s.alerts.isEmpty()) {
                    item {
                        EmptyState(
                            Icons.Outlined.NotificationsNone,
                            if (s.statusCounts[AlertStatusFilter.ALL] == 0) "No alerts" else "No alerts match these filters",
                            if (s.statusCounts[AlertStatusFilter.ALL] == 0)
                                "Alerts are created only when monitoring records evidence, such as a newly declared permission."
                            else "Change the filters above to see other alerts."
                        )
                    }
                } else {
                    items(s.alerts, key = { it.id }) { alert ->
                        AlertCard(alert, onOpenAlert, onOpenApp, viewModel)
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun FilterBar(s: AlertsUiState.Ready, vm: AlertsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AlertStatusFilter.entries.forEach { f ->
                FilterChip(
                    selected = s.filter.status == f,
                    onClick = { vm.setStatusFilter(f) },
                    label = { Text("${f.label} ${s.statusCounts[f] ?: 0}") }
                )
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null to "Any severity", AlertSeverity.MEDIUM to "Medium+", AlertSeverity.HIGH to "High+").forEach { (sev, label) ->
                FilterChip(selected = s.filter.minSeverity == sev, onClick = { vm.setMinSeverity(sev) }, label = { Text(label) })
            }
            s.categories.forEach { c ->
                FilterChip(
                    selected = s.filter.category == c,
                    onClick = { vm.toggleCategory(c) },
                    label = { Text(AlertPresentation.categoryLabel(c)) }
                )
            }
        }
    }
}

@Composable
private fun AlertCard(alert: SecurityAlertEntity, onOpenAlert: (Long) -> Unit, onOpenApp: (String) -> Unit, vm: AlertsViewModel) {
    SectionCard(
        title = alert.title,
        subtitle = "${alert.appLabel ?: "Device"} · ${TimeFormat.dateTime(alert.createdAt)}",
        modifier = Modifier.clickable { onOpenAlert(alert.id) }
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SeverityPill(alert.severity)
            StatusPill(AlertPresentation.categoryLabel(alert.category), MaterialTheme.colorScheme.onSurfaceVariant)
            if (alert.status != AlertStatus.NEW) StatusPill(alert.status.name.lowercase().replaceFirstChar { it.uppercase() }, MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("Evidence: ${alert.evidenceSummary}", style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { onOpenAlert(alert.id) }) { Text("Details") }
            if (alert.packageName != null) TextButton(onClick = { vm.investigate(alert.id) }) { Text("Investigate") }
            alert.packageName?.let { pkg -> TextButton(onClick = { onOpenApp(pkg) }) { Text("App profile") } }
            when (alert.status) {
                AlertStatus.NEW -> {
                    TextButton(onClick = { vm.markReviewed(alert.id) }) { Text("Mark reviewed") }
                    TextButton(onClick = { vm.dismiss(alert.id) }) { Text("Dismiss") }
                }
                AlertStatus.REVIEWED -> TextButton(onClick = { vm.dismiss(alert.id) }) { Text("Dismiss") }
                AlertStatus.DISMISSED -> TextButton(onClick = { vm.restore(alert.id) }) { Text("Restore") }
            }
        }
    }
}

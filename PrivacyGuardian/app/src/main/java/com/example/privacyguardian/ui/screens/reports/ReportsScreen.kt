package com.example.privacyguardian.ui.screens.reports

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.RiskPill
import com.example.privacyguardian.ui.components.SectionCard

/** Device report for a chosen period, its history timeline, exports, and shortcuts to per-app reports. */
@Composable
fun ReportsScreen(onOpenAppReport: (String) -> Unit, viewModel: ReportsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val period by viewModel.periodDays.collectAsStateWithLifecycle()
    val topApps by viewModel.topApps.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Column {
                    Text("Reports", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Built only from records stored on this device. Values are marked observed (read from Android) or inferred (analysis).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item { PeriodChips(period, viewModel::setPeriod) }
            when (val s = state) {
                ReportState.Loading -> item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                is ReportState.Error -> item { EmptyState(Icons.Outlined.ErrorOutline, "Could not build the report", s.message) }
                is ReportState.Ready -> {
                    item { ExportActions(viewModel, "privacy-guardian-device") }
                    reportPreview(s.report)
                }
            }
            item {
                SectionCard(title = "Reports for one app", subtitle = "Also available from every app's profile.") {
                    if (topApps.isEmpty()) Text("No app has a risk assessment yet.", style = MaterialTheme.typography.bodySmall)
                    topApps.forEach { r ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenAppReport(r.risk.packageName) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(r.appLabel ?: r.risk.packageName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            RiskPill(r.risk.category, r.risk.score)
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

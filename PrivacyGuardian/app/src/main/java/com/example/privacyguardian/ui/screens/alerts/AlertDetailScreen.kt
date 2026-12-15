package com.example.privacyguardian.ui.screens.alerts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.ai.agent.InvestigationAgent
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.InvestigationRepository
import com.example.privacyguardian.domain.model.AlertPresentation
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.SeverityPill
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.navigation.AlertDetailDestination
import com.example.privacyguardian.ui.screens.investigation.InvestigationStatusPill
import com.example.privacyguardian.utils.SystemSettingsIntents
import com.example.privacyguardian.utils.TimeFormat
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface AlertDetailState {
    data object Loading : AlertDetailState
    data object NotFound : AlertDetailState
    data class Ready(val alert: SecurityAlertEntity, val investigation: AIInvestigationEntity?) : AlertDetailState
}

@HiltViewModel
class AlertDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val alertRepository: AlertRepository,
    investigationRepository: InvestigationRepository,
    private val agent: InvestigationAgent
) : ViewModel() {
    private val alertId: Long = checkNotNull(savedStateHandle.get<Long>(AlertDetailDestination.ARG_ID))

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()
    private val _openInvestigation = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    val openInvestigation: SharedFlow<Long> = _openInvestigation.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<AlertDetailState> = alertRepository.observe(alertId).flatMapLatest { alert ->
        if (alert == null) flowOf(AlertDetailState.NotFound)
        else investigationRepository.observeForAlert(alert.category.name, alert.id).map { AlertDetailState.Ready(alert, it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlertDetailState.Loading)

    fun setStatus(status: AlertStatus) {
        viewModelScope.launch {
            alertRepository.setStatus(alertId, status).onFailure { _messages.tryEmit("Could not update alert: ${it.message}") }
        }
    }

    fun investigate() {
        viewModelScope.launch {
            runCatching { agent.startForAlert(alertId) }
                .onSuccess { id -> if (id != null) _openInvestigation.tryEmit(id) }
                .onFailure { _messages.tryEmit("Could not start the investigation: ${it.message}") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertDetailScreen(
    onBack: () -> Unit,
    onOpenApp: (String) -> Unit,
    onOpenInvestigation: (Long) -> Unit,
    viewModel: AlertDetailViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.openInvestigation.collect(onOpenInvestigation) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alert") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                AlertDetailState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                AlertDetailState.NotFound -> EmptyState(
                    Icons.AutoMirrored.Outlined.HelpOutline, "Alert not found", "It may have been deleted with the monitoring history."
                )
                is AlertDetailState.Ready -> {
                    val a = s.alert
                    val origin = AlertPresentation.evidenceOrigin(a.category)
                    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        item {
                            SectionCard(title = a.title, subtitle = a.appLabel?.let { "$it · ${a.packageName}" } ?: "Device") {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SeverityPill(a.severity)
                                    StatusPill(AlertPresentation.categoryLabel(a.category), MaterialTheme.colorScheme.onSurfaceVariant)
                                    StatusPill(a.status.name.lowercase().replaceFirstChar { it.uppercase() }, MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    "Raised ${TimeFormat.dateTime(a.createdAt)}" +
                                        if (a.updatedAt != a.createdAt) " · status changed ${TimeFormat.dateTime(a.updatedAt)}" else "",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        item {
                            SectionCard(title = "Evidence") {
                                Text(a.evidenceSummary, style = MaterialTheme.typography.bodyMedium)
                                StatusPill(
                                    "${if (origin.provenance == DataProvenance.INFERRED) "Inferred" else "Observed"} · ${origin.source}",
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        item { SectionCard(title = "What it means") { Text(a.explanation, style = MaterialTheme.typography.bodyMedium) } }
                        item {
                            SectionCard(title = "What you can do", subtitle = "Privacy Guardian never changes permissions or apps itself.") {
                                Text(a.recommendedAction, style = MaterialTheme.typography.bodyMedium)
                                a.packageName?.let { pkg ->
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { onOpenApp(pkg) }) { Text("App profile") }
                                        OutlinedButton(onClick = { SystemSettingsIntents.open(context, SystemSettingsIntents.appDetails(pkg)) }) {
                                            Text("Android app settings")
                                        }
                                    }
                                }
                            }
                        }
                        if (a.packageName != null) item {
                            SectionCard(title = "Investigation") {
                                val inv = s.investigation
                                if (inv == null) {
                                    Text("Not investigated yet.", style = MaterialTheme.typography.bodyMedium)
                                    OutlinedButton(onClick = viewModel::investigate) { Text("Investigate") }
                                } else {
                                    InvestigationStatusPill(inv.status)
                                    inv.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    OutlinedButton(onClick = { onOpenInvestigation(inv.id) }) { Text("Open investigation") }
                                }
                            }
                        }
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (a.status == AlertStatus.NEW) OutlinedButton(onClick = { viewModel.setStatus(AlertStatus.REVIEWED) }) { Text("Mark reviewed") }
                                if (a.status != AlertStatus.DISMISSED) OutlinedButton(onClick = { viewModel.setStatus(AlertStatus.DISMISSED) }) { Text("Dismiss") }
                                if (a.status != AlertStatus.NEW) OutlinedButton(onClick = { viewModel.setStatus(AlertStatus.NEW) }) { Text("Mark as new") }
                            }
                        }
                    }
                }
            }
        }
    }
}

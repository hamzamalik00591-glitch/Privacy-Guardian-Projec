package com.example.privacyguardian.ui.screens.alerts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.ai.agent.InvestigationAgent
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.domain.model.AlertFilter
import com.example.privacyguardian.domain.model.AlertPresentation
import com.example.privacyguardian.domain.model.AlertStatusFilter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface AlertsUiState {
    data object Loading : AlertsUiState
    data class Ready(
        /** Alerts after the filter. */
        val alerts: List<SecurityAlertEntity>,
        val filter: AlertFilter,
        val statusCounts: Map<AlertStatusFilter, Int>,
        /** Categories that occur at all, for the category chips. */
        val categories: List<AlertCategory>
    ) : AlertsUiState
    data class Error(val message: String) : AlertsUiState
}

@HiltViewModel
class AlertsViewModel @Inject constructor(
    private val repository: AlertRepository,
    private val investigationAgent: InvestigationAgent
) : ViewModel() {

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val filter = MutableStateFlow(AlertFilter())

    val uiState: StateFlow<AlertsUiState> = combine(repository.observeAll(), filter) { all, f ->
        AlertsUiState.Ready(
            alerts = AlertPresentation.apply(all, f),
            filter = f,
            statusCounts = AlertPresentation.counts(all),
            categories = all.map { it.category }.distinct().sortedBy { it.ordinal }
        ) as AlertsUiState
    }
        .catch { emit(AlertsUiState.Error(it.message ?: "Could not load alerts")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlertsUiState.Loading)

    fun setStatusFilter(status: AlertStatusFilter) { filter.value = filter.value.copy(status = status) }

    fun setMinSeverity(severity: AlertSeverity?) { filter.value = filter.value.copy(minSeverity = severity) }

    /** Selecting the active category again clears it. */
    fun toggleCategory(category: AlertCategory) {
        filter.value = filter.value.copy(category = if (filter.value.category == category) null else category)
    }

    private val _openInvestigation = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    /** Emits the investigation to open after the user taps "Investigate" on an alert. */
    val openInvestigation: SharedFlow<Long> = _openInvestigation.asSharedFlow()

    /** Opens this alert's existing investigation, or starts one. */
    fun investigate(alertId: Long) {
        viewModelScope.launch {
            runCatching { investigationAgent.startForAlert(alertId) }
                .onSuccess { id -> if (id != null) _openInvestigation.tryEmit(id) else _messages.tryEmit("This alert is not about an app.") }
                .onFailure { _messages.tryEmit("Could not start the investigation: ${it.message}") }
        }
    }

    fun markReviewed(id: Long) = setStatus(id, AlertStatus.REVIEWED)

    fun dismiss(id: Long) = setStatus(id, AlertStatus.DISMISSED)

    /** Brings a dismissed or reviewed alert back to New. */
    fun restore(id: Long) = setStatus(id, AlertStatus.NEW)

    fun markAllReviewed() {
        viewModelScope.launch {
            repository.markAllReviewed()
                .onSuccess { _messages.tryEmit(if (it == 0) "No new alerts to review." else "$it alert(s) marked as reviewed.") }
                .onFailure { _messages.tryEmit("Could not update alerts: ${it.message}") }
        }
    }

    private fun setStatus(id: Long, status: AlertStatus) {
        viewModelScope.launch {
            repository.setStatus(id, status).onFailure { _messages.tryEmit("Could not update alert: ${it.message}") }
        }
    }
}

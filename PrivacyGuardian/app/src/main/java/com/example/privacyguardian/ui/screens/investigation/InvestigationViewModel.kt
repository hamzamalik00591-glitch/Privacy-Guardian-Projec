package com.example.privacyguardian.ui.screens.investigation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.ai.agent.InvestigationAgent
import com.example.privacyguardian.ai.investigation.InvestigationJson
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.ai.investigation.Recommendation
import com.example.privacyguardian.ai.investigation.UnavailableEvidence
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.repository.InvestigationRepository
import com.example.privacyguardian.ui.navigation.InvestigationDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A stored investigation with its JSON columns decoded for display. */
data class InvestigationDetails(
    val entity: AIInvestigationEntity,
    val appLabel: String,
    val decoded: InvestigationJson.Decoded,
    val recommendations: List<Recommendation>,
    val unavailable: List<UnavailableEvidence>
) {
    companion object {
        fun from(entity: AIInvestigationEntity, appLabel: String?) = InvestigationDetails(
            entity = entity,
            appLabel = appLabel ?: entity.packageName,
            decoded = InvestigationJson.decodeFindings(entity.findingsJson),
            recommendations = InvestigationJson.decodeRecommendations(entity.recommendationsJson),
            unavailable = InvestigationJson.decodeUnavailable(entity.unavailableEvidenceJson)
        )
    }
}

sealed interface InvestigationUiState {
    data object Loading : InvestigationUiState
    data object NotFound : InvestigationUiState
    data class Error(val message: String) : InvestigationUiState
    data class Ready(val details: InvestigationDetails) : InvestigationUiState
}

@HiltViewModel
class InvestigationViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    repository: InvestigationRepository,
    private val agent: InvestigationAgent
) : ViewModel() {

    val investigationId: Long = checkNotNull(savedStateHandle.get<Long>(InvestigationDestination.ARG_ID))

    private val _openInvestigation = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    /** Emits the id of a new investigation started from this screen ("Run again"). */
    val openInvestigation: SharedFlow<Long> = _openInvestigation.asSharedFlow()

    val uiState: StateFlow<InvestigationUiState> = repository.observe(investigationId)
        .map<_, InvestigationUiState> { row ->
            if (row == null) InvestigationUiState.NotFound
            else InvestigationUiState.Ready(InvestigationDetails.from(row.investigation, row.appLabel))
        }
        .catch { emit(InvestigationUiState.Error(it.message ?: "Could not load the investigation")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InvestigationUiState.Loading)

    /** Starts a fresh investigation of the same app, requested by the user. */
    fun runAgain(packageName: String) {
        viewModelScope.launch {
            _openInvestigation.tryEmit(agent.start(packageName, InvestigationTrigger.user()))
        }
    }
}

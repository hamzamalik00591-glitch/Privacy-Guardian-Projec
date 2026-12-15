package com.example.privacyguardian.ui.screens.ai_security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.utils.DeviceCapabilityChecker.Companion.genAiItem
import com.example.privacyguardian.ai.profile.BehaviourProfiler
import com.example.privacyguardian.ai.litert.BehaviourAnomalyModel
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.ai.profile.ProfilingReport
import com.example.privacyguardian.data.local.dao.AnomalyWithApp
import com.example.privacyguardian.data.local.dao.InvestigationWithApp
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.repository.AnalysisRepository
import com.example.privacyguardian.data.repository.InvestigationRepository
import com.example.privacyguardian.domain.model.CapabilityItem
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AiSecurityUiState(
    val isLoading: Boolean = true,
    val aiComponents: List<CapabilityItem> = emptyList(),
    /** Installed apps per baseline status. */
    val profileCounts: Map<BaselineStatus, Int> = emptyMap(),
    /** Days scored so far (normal and unusual). */
    val scoredDays: Int = 0,
    val flagged: List<AnomalyWithApp> = emptyList(),
    val investigations: List<InvestigationWithApp> = emptyList(),
    val lastRun: ProfilingReport? = null,
    val model: ModelStatus? = null,
    val error: String? = null
)

@HiltViewModel
class AiSecurityViewModel @Inject constructor(
    analysisRepository: AnalysisRepository,
    investigationRepository: InvestigationRepository,
    capabilityChecker: DeviceCapabilityChecker,
    profiler: BehaviourProfiler,
    anomalyModel: BehaviourAnomalyModel,
    private val languageModel: OnDeviceLanguageModel
) : ViewModel() {

    private val model: ModelStatus = anomalyModel.status
    private val litert: CapabilityItem = capabilityChecker.check().litertModel

    private val components = MutableStateFlow(listOf(litert, genAiItem(languageModel.lastStatus)))

    init {
        // Asks AICore whether Gemini Nano is available (a local system-service call; nothing is downloaded).
        viewModelScope.launch {
            components.value = listOf(litert, genAiItem(languageModel.checkStatus()))
        }
    }

    private val investigationsAndComponents = combine(investigationRepository.observeRecent(30), components) { i, c -> i to c }

    val uiState: StateFlow<AiSecurityUiState> = combine(
        analysisRepository.observeProfileStatusCounts(),
        analysisRepository.observeScoredCount(),
        analysisRepository.observeRecentFlagged(20),
        investigationsAndComponents,
        profiler.lastReport
    ) { counts, scored, flagged, (investigations, comps), lastRun ->
        AiSecurityUiState(
            isLoading = false,
            aiComponents = comps,
            profileCounts = counts.associate { it.status to it.count },
            scoredDays = scored,
            flagged = flagged,
            investigations = investigations,
            lastRun = lastRun,
            model = model
        )
    }
        .catch { emit(AiSecurityUiState(isLoading = false, aiComponents = components.value, model = model, error = it.message)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AiSecurityUiState(aiComponents = components.value, model = model))
}

package com.example.privacyguardian.ui.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.monitoring.work.ScanScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface RootState {
    data object Loading : RootState
    data object Onboarding : RootState
    data object Main : RootState
}

@HiltViewModel
class RootViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val scanScheduler: ScanScheduler
) : ViewModel() {

    private var startupScanRequested = false

    val state: StateFlow<RootState> = settingsRepository.settings
        .map { if (it.onboardingCompleted) RootState.Main else RootState.Onboarding }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RootState.Loading)

    fun completeOnboarding() {
        viewModelScope.launch {
            settingsRepository.update("ONBOARDING_COMPLETED") { it.copy(onboardingCompleted = true) }
        }
    }

    /**
     * Called once the main UI is visible (onboarding done). Starts the periodic inventory scan and
     * refreshes the inventory now, once per app session (this ViewModel survives rotation).
     */
    fun onMainShown() {
        if (startupScanRequested) return
        startupScanRequested = true
        scanScheduler.ensurePeriodicScan()
        scanScheduler.requestScan(requestedByUser = false)
    }
}

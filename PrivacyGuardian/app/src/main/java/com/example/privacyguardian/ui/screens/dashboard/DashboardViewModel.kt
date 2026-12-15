package com.example.privacyguardian.ui.screens.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.data.local.dao.PermissionCategoryCount
import com.example.privacyguardian.data.local.dao.InactiveApp
import com.example.privacyguardian.data.local.dao.UsageTotal
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.data.repository.AnalysisRepository
import com.example.privacyguardian.data.local.dao.RiskWithApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import java.util.concurrent.TimeUnit
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.domain.model.DashboardSummary
import com.example.privacyguardian.domain.model.DeviceCapabilities
import com.example.privacyguardian.domain.usecase.ObserveDashboardSummaryUseCase
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import com.example.privacyguardian.monitoring.apps.ScanReport
import com.example.privacyguardian.monitoring.work.ScanScheduler
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class InactiveSummary(val thresholdDays: Int, val apps: List<InactiveApp>)

sealed interface DashboardUiState {
    data object Loading : DashboardUiState
    data class Ready(val summary: DashboardSummary) : DashboardUiState
    data class Error(val message: String) : DashboardUiState
}

@HiltViewModel
class DashboardViewModel @Inject constructor(
    observeDashboardSummary: ObserveDashboardSummaryUseCase,
    private val capabilityChecker: DeviceCapabilityChecker,
    private val scanScheduler: ScanScheduler,
    scanner: AppInventoryScanner,
    applicationRepository: ApplicationRepository,
    settingsRepository: SettingsRepository,
    analysisRepository: AnalysisRepository
) : ViewModel() {

    val uiState: StateFlow<DashboardUiState> = observeDashboardSummary()
        .map<DashboardSummary, DashboardUiState> { DashboardUiState.Ready(it) }
        .catch { emit(DashboardUiState.Error(it.message ?: "Could not read the local database")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUiState.Loading)

    private val _capabilities = MutableStateFlow(capabilityChecker.check())
    val capabilities: StateFlow<DeviceCapabilities> = _capabilities.asStateFlow()

    val scanRunning: StateFlow<Boolean> = scanScheduler.observeScanRunning()
        .catch { emit(false) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Installed apps holding granted runtime permissions, per category. Null while loading. */
    val sensitiveAccess: StateFlow<List<PermissionCategoryCount>?> = applicationRepository.observeGrantedCategoryCounts()
        .map<List<PermissionCategoryCount>, List<PermissionCategoryCount>?> { it }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Highest current risk scores among assessed apps. */
    val topRisks: StateFlow<List<RiskWithApp>> = analysisRepository.observeTopRisks(5)
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Most-used apps over the last 7 days (foreground time from stored usage rows). */
    val topUsage: StateFlow<List<UsageTotal>> = applicationRepository
        .observeTopForeground(since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7), limit = 5)
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** User apps unused for longer than the inactivity threshold that still hold granted runtime permissions. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val inactiveApps: StateFlow<InactiveSummary> = settingsRepository.settings
        .map { it.inactivityThresholdDays }
        .distinctUntilChanged()
        .flatMapLatest { days ->
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
            applicationRepository.observeInactiveWithGrants(cutoff, includeSystem = false)
                .map { InactiveSummary(days, it) }
        }
        .catch { emit(InactiveSummary(0, emptyList())) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InactiveSummary(0, emptyList()))

    /** Result of the latest scan in this app session; null if none has finished yet. */
    val lastScanReport: StateFlow<ScanReport?> = scanner.lastReport

    /** Called on every resume: the user may have changed special access in system settings. */
    fun refreshCapabilities() {
        _capabilities.value = capabilityChecker.check()
        scanScheduler.requestRefresh()
    }

    fun scanNow() = scanScheduler.requestScan(requestedByUser = true)
}

package com.example.privacyguardian.ui.screens.applications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.data.repository.AnalysisRepository
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.monitoring.work.ScanScheduler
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

enum class AppFilter(val label: String) {
    ALL("All"), USER("User"), SYSTEM("System"), MONITORED("Monitored"), HIGH_RISK("High risk"), REMOVED("Removed")
}

data class ApplicationsUiState(
    val isLoading: Boolean = true,
    val query: String = "",
    val filter: AppFilter = AppFilter.USER,
    val totalInstalled: Int = 0,
    val totalRemoved: Int = 0,
    val apps: List<ApplicationEntity> = emptyList(),
    /** packageName -> granted, applicable runtime permissions. */
    val grantedRuntime: Map<String, Int> = emptyMap(),
    /** packageName -> latest risk assessment (only assessed apps). */
    val risks: Map<String, RiskAssessmentEntity> = emptyMap(),
    val scanRunning: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class ApplicationsViewModel @Inject constructor(
    private val repository: ApplicationRepository,
    private val scanScheduler: ScanScheduler,
    analysisRepository: AnalysisRepository
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(AppFilter.USER)
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val uiState: StateFlow<ApplicationsUiState> = combine(
        repository.observeAllApps(),
        query,
        filter,
        scanScheduler.observeScanRunning().catch { emit(false) },
        combine(repository.observeGrantedRuntimeCounts(), analysisRepository.observeLatestRisks()) { g, r -> g to r }
    ) { apps, q, f, running, (granted, risks) ->
        val needle = q.trim()
        val filtered = apps.asSequence()
            .filter {
                when (f) {
                    AppFilter.ALL -> it.isInstalled
                    AppFilter.USER -> it.isInstalled && !it.isSystemApp
                    AppFilter.SYSTEM -> it.isInstalled && it.isSystemApp
                    AppFilter.MONITORED -> it.isInstalled && it.isMonitored
                    AppFilter.HIGH_RISK -> it.isInstalled && (!it.isSystemApp || it.isMonitored) &&
                        (risks[it.packageName]?.category ?: RiskCategory.LOW) >= RiskCategory.HIGH
                    AppFilter.REMOVED -> !it.isInstalled
                }
            }
            .filter {
                needle.isEmpty() ||
                    it.appLabel.contains(needle, ignoreCase = true) ||
                    it.packageName.contains(needle, ignoreCase = true)
            }
            .toList()
        val installed = apps.count { it.isInstalled }
        ApplicationsUiState(
            isLoading = false, query = q, filter = f,
            totalInstalled = installed, totalRemoved = apps.size - installed,
            apps = if (f == AppFilter.HIGH_RISK) filtered.sortedByDescending { risks[it.packageName]?.score ?: 0 } else filtered,
            grantedRuntime = granted, risks = risks, scanRunning = running
        )
    }
        .catch { emit(ApplicationsUiState(isLoading = false, error = it.message ?: "Could not load applications")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ApplicationsUiState())

    fun onQueryChange(value: String) { query.value = value.take(100) }

    fun onFilterChange(value: AppFilter) { filter.value = value }

    fun scanNow() = scanScheduler.requestScan(requestedByUser = true)

    fun setMonitored(packageName: String, monitored: Boolean) {
        viewModelScope.launch {
            repository.setMonitored(packageName, monitored)
                .onSuccess { scanScheduler.requestScan(requestedByUser = false) }
                .onFailure { _messages.tryEmit("Could not change monitoring: ${it.message}") }
        }
    }
}

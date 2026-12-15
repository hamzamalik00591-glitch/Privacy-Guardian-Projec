package com.example.privacyguardian.ui.screens.app_details

import android.os.Build
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.data.local.dao.AppPermissionWithInfo
import com.example.privacyguardian.ai.agent.InvestigationAgent
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.repository.InvestigationRepository
import com.example.privacyguardian.data.local.dao.NetworkWindowStats
import com.example.privacyguardian.data.repository.DestinationSummary
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.services.vpn.NetworkMonitorController
import com.example.privacyguardian.data.local.entities.AppVersionHistoryEntity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.PermissionHistoryEntity
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.data.repository.AnalysisRepository
import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.profile.BehaviourJson
import com.example.privacyguardian.ai.risk.RiskFactor
import com.example.privacyguardian.ai.risk.RiskJson
import com.example.privacyguardian.ai.risk.UnassessedFactor
import kotlinx.coroutines.flow.map
import com.example.privacyguardian.data.local.entities.AnomalyEntity
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import kotlinx.coroutines.flow.MutableStateFlow
import com.example.privacyguardian.monitoring.permissions.PermissionGroupsUi
import com.example.privacyguardian.monitoring.permissions.PermissionPresentation
import com.example.privacyguardian.monitoring.work.ScanScheduler
import com.example.privacyguardian.ui.navigation.AppDetailsDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface AppDetailsUiState {
    data object Loading : AppDetailsUiState
    data object NotFound : AppDetailsUiState
    data class Error(val message: String) : AppDetailsUiState
    data class Ready(
        val app: ApplicationEntity,
        val risk: RiskUi,
        val permissions: PermissionGroupsUi,
        val permissionHistory: List<PermissionHistoryEntity>,
        val versionHistory: List<AppVersionHistoryEntity>,
        val alerts: List<SecurityAlertEntity>,
        val usage: UsageUi,
        val behaviour: BehaviourUi,
        /** Newest first. */
        val investigations: List<AIInvestigationEntity>
    ) : AppDetailsUiState
}

/** Risk section state: latest assessment with decoded factors, and earlier scores (newest first). */
data class RiskUi(
    val latest: RiskAssessmentEntity?,
    val factors: List<RiskFactor>,
    val unassessed: List<UnassessedFactor>,
    val history: List<RiskAssessmentEntity>
)

/** Behaviour profile section state, decoded from the stored profile, latest vector and latest score. */
data class BehaviourUi(
    val aiEnabled: Boolean,
    val status: BaselineStatus?,
    val sampleCount: Int,
    val baselineStartedAt: Long?,
    val baseline: BaselineProfile?,
    val latestWindowStart: Long?,
    val latestVector: List<Float?>?,
    /** LiteRT result for the latest day, if the model scored it. */
    val mlResult: AnomalyEntity?,
    val mlEvidence: List<BehaviourJson.EvidenceItem>,
    /** Statistical result for the latest day. */
    val statResult: AnomalyEntity?,
    val statEvidence: List<BehaviourJson.EvidenceItem>
)

/** Network section state (last 7 days, exactly attributed connections only). */
data class NetworkUi(
    val monitorRunning: Boolean,
    /** Share of the 7 days the monitor ran. */
    val coverage: Float,
    val stats: NetworkWindowStats,
    val destinations: List<DestinationSummary>
)

/** Usage section state. Every number comes from stored usage rows. */
data class UsageUi(
    val usageAccess: Boolean,
    val usageMonitoringEnabled: Boolean,
    /** Per-day rows, newest first (last [AppDetailsViewModel.USAGE_DAYS] days that had activity). */
    val days: List<AppUsageEntity>,
    val inactivityThresholdDays: Int
) {
    val totalForegroundMs: Long get() = days.sumOf { it.totalForegroundMs }
    val totalOpens: Int get() = days.sumOf { it.foregroundEventCount ?: 0 }
    val totalForegroundServiceMs: Long? get() =
        if (days.any { it.foregroundServiceMs != null }) days.sumOf { it.foregroundServiceMs ?: 0 } else null
}

@HiltViewModel
class AppDetailsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val applicationRepository: ApplicationRepository,
    alertRepository: AlertRepository,
    analysisRepository: AnalysisRepository,
    settingsRepository: SettingsRepository,
    private val scanScheduler: ScanScheduler,
    private val capabilityChecker: DeviceCapabilityChecker,
    investigationRepository: InvestigationRepository,
    private val investigationAgent: InvestigationAgent,
    private val networkRepository: NetworkMonitorRepository,
    private val networkController: NetworkMonitorController,
    policyIntelligence: com.example.privacyguardian.ai.privacy.PolicyIntelligence
) : ViewModel() {

    /** The stored privacy policy (Phase 10), or null when none was added. */
    val policy: StateFlow<com.example.privacyguardian.ai.privacy.StoredPolicy?> = policyIntelligence.observe(packageNameArg(savedStateHandle))
        .catch { emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val packageName: String = checkNotNull(savedStateHandle[AppDetailsDestination.ARG_PACKAGE])

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _openInvestigation = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    /** Emits the id of an investigation the user just started, so the screen can open it. */
    val openInvestigation: SharedFlow<Long> = _openInvestigation.asSharedFlow()

    /** Starts an investigation of this app (read-only; the agent changes nothing on the device). */
    fun investigate() {
        viewModelScope.launch {
            runCatching { investigationAgent.start(packageName, InvestigationTrigger.user()) }
                .onSuccess { _openInvestigation.tryEmit(it) }
                .onFailure { _messages.tryEmit("Could not start the investigation: ${it.message}") }
        }
    }

    private val usageAccess = MutableStateFlow(capabilityChecker.hasUsageAccess())

    private val details = combine(
        applicationRepository.observePermissionsWithInfo(packageName),
        applicationRepository.observePermissionHistory(packageName),
        applicationRepository.observeVersionHistory(packageName),
        alertRepository.observeForApp(packageName),
        applicationRepository.observeOpModes(packageName)
    ) { perms, history, versions, alerts, modes -> Details(perms, history, versions, alerts, modes) }

    private val usage = combine(
        applicationRepository.observeUsage(packageName, USAGE_DAYS),
        usageAccess,
        settingsRepository.settings
    ) { rows, access, settings ->
        UsageUi(access, settings.usageMonitoringEnabled, rows, settings.inactivityThresholdDays)
    }

    private val behaviour = combine(
        analysisRepository.observeProfile(packageName),
        analysisRepository.observeLatestObservation(packageName),
        analysisRepository.observeLatestDayResults(packageName),
        settingsRepository.settings
    ) { profile, observation, results, settings ->
        val ml = results.firstOrNull { it.method == AnomalyMethod.ML_LITERT }
        val stat = results.firstOrNull { it.method == AnomalyMethod.STATISTICAL_FALLBACK }
        BehaviourUi(
            aiEnabled = settings.onDeviceAiEnabled,
            status = profile?.status,
            sampleCount = profile?.sampleCount ?: 0,
            baselineStartedAt = profile?.baselineStartedAt,
            baseline = profile?.let { runCatching { BehaviourJson.decodeBaseline(it.baselineStatsJson, it.sampleCount, it.status) }.getOrNull() },
            latestWindowStart = observation?.windowStart,
            latestVector = observation?.let { runCatching { BehaviourJson.decodeVector(it.featureVectorJson) }.getOrNull() },
            mlResult = ml,
            mlEvidence = ml?.let { BehaviourJson.decodeEvidence(it.evidenceJson) }.orEmpty(),
            statResult = stat,
            statEvidence = stat?.let { BehaviourJson.decodeEvidence(it.evidenceJson) }.orEmpty()
        )
    }

    private val risk = analysisRepository.observeRiskHistory(packageName).map { history ->
        val latest = history.firstOrNull()
        val decoded = latest?.let { RiskJson.decode(it.factorsJson) }
        RiskUi(latest, decoded?.factors.orEmpty(), decoded?.unassessed.orEmpty(), history.take(RISK_HISTORY_SHOWN))
    }

    private val riskAndInvestigations = combine(risk, investigationRepository.observeForApp(packageName)) { r, i -> r to i }

    val uiState: StateFlow<AppDetailsUiState> = combine(
        applicationRepository.observeApp(packageName),
        riskAndInvestigations,
        details,
        usage,
        behaviour
    ) { app, (risk, investigations), d, u, b ->
        if (app == null) AppDetailsUiState.NotFound
        else AppDetailsUiState.Ready(
            app = app,
            risk = risk,
            investigations = investigations,
            permissions = PermissionPresentation.group(d.permissions, Build.VERSION.SDK_INT, app.targetSdk, d.opModes),
            permissionHistory = d.history,
            versionHistory = d.versions,
            alerts = d.alerts,
            usage = u,
            behaviour = b
        )
    }
        .catch { emit(AppDetailsUiState.Error(it.message ?: "Could not load application")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppDetailsUiState.Loading)

    fun setMonitored(monitored: Boolean) {
        viewModelScope.launch {
            applicationRepository.setMonitored(packageName, monitored)
                // Monitoring a system app makes it eligible for risk scoring: refresh now, not in an hour.
                .onSuccess { scanScheduler.requestScan(requestedByUser = false) }
                .onFailure { _messages.tryEmit("Could not change monitoring: ${it.message}") }
        }
    }

    /**
     * Called when the profile becomes visible again, e.g. after the user changed a permission in
     * Android settings. Android does not notify other apps of grant changes, so we re-scan.
     */
    fun refresh() {
        usageAccess.value = capabilityChecker.hasUsageAccess()
        scanScheduler.requestRefresh()
        loadNetwork()
    }

    private val _network = MutableStateFlow<NetworkUi?>(null)
    /** Network metadata of the last 7 days; null while loading. */
    val network: StateFlow<NetworkUi?> = _network

    private fun loadNetwork() {
        viewModelScope.launch {
            runCatching {
                val now = System.currentTimeMillis()
                val from = now - java.util.concurrent.TimeUnit.DAYS.toMillis(NETWORK_DAYS)
                NetworkUi(
                    monitorRunning = networkController.isRunning,
                    coverage = networkRepository.coverageFraction(from, now),
                    stats = networkRepository.appStats(packageName, from, now + 1),
                    destinations = networkRepository.topDestinations(packageName, from, now + 1, 8)
                )
            }.onSuccess { _network.value = it }
        }
    }

    private data class Details(
        val permissions: List<AppPermissionWithInfo>,
        val history: List<PermissionHistoryEntity>,
        val versions: List<AppVersionHistoryEntity>,
        val alerts: List<SecurityAlertEntity>,
        val opModes: Map<String, Int>
    )

    companion object {
        private fun packageNameArg(handle: SavedStateHandle): String = checkNotNull(handle[AppDetailsDestination.ARG_PACKAGE])
        const val NETWORK_DAYS = 7L
        const val USAGE_DAYS = 7
        const val RISK_HISTORY_SHOWN = 6
    }
}

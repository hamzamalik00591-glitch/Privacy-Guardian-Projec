package com.example.privacyguardian.domain.usecase

import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.AnalysisRepository
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.domain.model.DashboardSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject

/** Combines live database flows into the dashboard model. Contains no invented values. */
class ObserveDashboardSummaryUseCase @Inject constructor(
    private val applicationRepository: ApplicationRepository,
    private val alertRepository: AlertRepository,
    private val analysisRepository: AnalysisRepository,
    private val settingsRepository: SettingsRepository
) {
    private data class AppCounts(val visible: Int, val monitored: Int, val risk: Map<RiskCategory, Int>)

    operator fun invoke(): Flow<DashboardSummary> {
        val appCounts = combine(
            applicationRepository.observeInstalledCount(),
            applicationRepository.observeMonitoredCount(),
            analysisRepository.observeRiskDistribution()
        ) { visible, monitored, distribution ->
            val risk = RiskCategory.entries.associateWith { category ->
                distribution.firstOrNull { it.category == category }?.count ?: 0
            }
            AppCounts(visible, monitored, risk)
        }

        return combine(
            appCounts,
            alertRepository.observeUnreviewedCount(),
            alertRepository.observeRecent(RECENT_LIMIT),
            analysisRepository.observeRecentPermissionChanges(RECENT_LIMIT),
            combine(analysisRepository.observeAnomalousCount(), settingsRepository.settings) { a, s -> a to s }
        ) { counts, unreviewed, alerts, changes, (anomalies, settings) ->
            DashboardSummary(
                visibleApps = counts.visible,
                monitoredApps = counts.monitored,
                riskCounts = counts.risk,
                unreviewedAlerts = unreviewed,
                recentAlerts = alerts,
                recentPermissionChanges = changes,
                anomalyCount = anomalies,
                globalMonitoringEnabled = settings.globalMonitoringEnabled,
                networkMonitoringEnabled = settings.networkMonitoringEnabled,
                lastFullScanAt = settings.lastFullScanAt
            )
        }
    }

    private companion object {
        const val RECENT_LIMIT = 5
    }
}

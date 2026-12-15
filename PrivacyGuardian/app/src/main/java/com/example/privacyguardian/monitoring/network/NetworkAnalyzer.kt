package com.example.privacyguardian.monitoring.network

import com.example.privacyguardian.ai.risk.RiskEngine
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.monitoring.usage.UsageAggregator
import com.example.privacyguardian.notifications.AppEventNotifier
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.services.vpn.NetworkMonitorController
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class NetworkRunReport(val yesterdayCovered: Boolean, val alerts: Int)

/** Pure rule for the NETWORK_PATTERN alert (shared threshold with the risk factor). */
object NetworkRules {
    fun sentWithoutUse(bytesOut: Long, foregroundMinutes: Float?): Boolean =
        foregroundMinutes != null && foregroundMinutes < 5f && bytesOut >= RiskEngine.NETWORK_WITHOUT_USE_BYTES
}

/**
 * Runs with each scan: closes monitor sessions left open by a killed process, applies the retention setting
 * to network records, and raises a NETWORK_PATTERN alert for a monitored app that sent a lot of data on a fully
 * monitored day while it was barely on screen.
 */
@Singleton
class NetworkAnalyzer @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val repository: NetworkMonitorRepository,
    private val controller: NetworkMonitorController,
    private val alertRepository: AlertRepository,
    private val notifier: AppEventNotifier,
    private val auditLogger: AuditLogger
) {
    suspend fun run(
        settings: MonitoringSettingsEntity,
        timeZone: TimeZone = TimeZone.getDefault(),
        now: Long = System.currentTimeMillis()
    ): NetworkRunReport {
        if (!controller.isRunning) {
            // The process was killed while monitoring: the session ended at its last heartbeat.
            repository.closeDanglingSessions(exceptId = -1)
            if (settings.networkMonitoringEnabled) repository.setMonitoringFlag(false)
        }
        repository.applyRetention(now - TimeUnit.DAYS.toMillis(settings.dataRetentionDays.toLong()))

        val todayStart = UsageAggregator.startOfDay(now, timeZone)
        val yesterday = UsageAggregator.startOfDay(todayStart - 1, timeZone)
        if (!repository.isCovered(yesterday, todayStart)) return NetworkRunReport(false, 0)

        val stats = database.networkObservationDao().windowStats(yesterday, todayStart)
        val usage = database.usageDao().getForDay(yesterday).associateBy { it.packageName }
        var raised = 0
        for (s in stats) {
            val app = database.applicationDao().get(s.packageName) ?: continue
            if (!app.isInstalled || !app.isMonitored) continue
            // Without Usage Access the on-screen time is unknown, so no claim is made.
            val fgMinutes = if (app.lastUsedAt == null) null else (usage[app.packageName]?.totalForegroundMs ?: 0L) / 60_000f
            if (!NetworkRules.sentWithoutUse(s.bytesOut, fgMinutes)) continue
            val alert = SecurityAlertEntity(
                packageName = app.packageName,
                appLabel = app.appLabel,
                category = AlertCategory.NETWORK_PATTERN,
                severity = AlertSeverity.MEDIUM,
                title = "${app.appLabel} sent data while barely used",
                evidenceSummary = "Yesterday: ${s.bytesOut / 1_048_576} MB sent over ${s.connections} connections to ${s.destinations} " +
                    "destinations, with ${fgMinutes!!.toInt()} min on screen (local VPN metadata, attributed by app UID).",
                explanation = "Privacy Guardian records only connection metadata, so it cannot tell what was sent. Backups, sync and " +
                    "updates also send data in the background; this alert means the amount was unusual for an app you hardly opened.",
                recommendedAction = "If you did not expect this, open the app's profile to see its destinations, and restrict its " +
                    "background data or battery use in Android settings. Privacy Guardian never blocks traffic itself.",
                dedupKey = "NET_SENT:${app.packageName}:$yesterday",
                createdAt = now,
                updatedAt = now
            )
            val id = alertRepository.raise(alert) ?: continue
            notifier.notifySecurityAlert(id, alert)
            raised++
        }
        auditLogger.log(AuditActor.SYSTEM, "NETWORK_ANALYSIS", details = "day=$yesterday apps=${stats.size} alerts=$raised")
        return NetworkRunReport(true, raised)
    }
}

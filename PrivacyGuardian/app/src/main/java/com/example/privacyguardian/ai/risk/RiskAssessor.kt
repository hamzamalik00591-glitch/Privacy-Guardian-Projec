package com.example.privacyguardian.ai.risk

import androidx.room.withTransaction
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.monitoring.usage.OpAccess
import com.example.privacyguardian.monitoring.usage.UsageAggregator
import com.example.privacyguardian.notifications.AppEventNotifier
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.services.vpn.CoveragePeriod
import com.example.privacyguardian.services.vpn.VpnCoverage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class RiskRunReport(val assessed: Int, val changed: Int, val alerts: Int)

/**
 * Collects each eligible app's facts from the database, scores them with [RiskEngine] and stores a new
 * assessment only when the score or its factors changed (so history shows real changes, not hourly copies).
 *
 * Eligible apps: installed user apps, and system apps the user monitors. Preinstalled system apps hold
 * powerful permissions by design (the Phone app needs call logs), so scoring all of them would rate every
 * phone "High" and hide what matters.
 */
@Singleton
class RiskAssessor @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val alertRepository: AlertRepository,
    private val notifier: AppEventNotifier,
    private val auditLogger: AuditLogger
) {
    private val lock = Mutex()

    suspend fun run(
        settings: MonitoringSettingsEntity,
        timeZone: TimeZone = TimeZone.getDefault(),
        now: Long = System.currentTimeMillis()
    ): RiskRunReport = lock.withLock { withContext(Dispatchers.IO) { runInternal(settings, timeZone, now) } }

    private suspend fun runInternal(settings: MonitoringSettingsEntity, tz: TimeZone, now: Long): RiskRunReport {
        val apps = database.applicationDao().getInstalled().filter { !it.isSystemApp || it.isMonitored }
        if (apps.isEmpty()) return RiskRunReport(0, 0, 0)

        val catalogue = database.permissionDao().getCatalogue().associateBy { it.permissionName }
        val permissions = database.permissionDao().getAllAppPermissions().filter { it.isDeclared }.groupBy { it.packageName }
        val since = now - TimeUnit.DAYS.toMillis(RECENT_DAYS)
        val history = database.permissionDao().getHistorySince(since).groupBy { it.packageName }
        val modes = database.sensitiveOperationDao().getLatestModes().groupBy { it.packageName }
        val yesterday = UsageAggregator.startOfDay(UsageAggregator.startOfDay(now, tz) - 1, tz)
        val usageYesterday = database.usageDao().getForDay(yesterday).associateBy { it.packageName }
        val behaviour = database.anomalyDao().getLatestDecisiveResults().associateBy { it.anomaly.packageName }
        val latest = database.riskDao().getLatestAll().associateBy { it.packageName }
        val todayStart = UsageAggregator.startOfDay(now, tz)
        // Network facts only for a day the user-started monitor covered completely.
        val yesterdayCovered = VpnCoverage.covers(
            database.vpnSessionDao().overlapping(yesterday, todayStart).map { CoveragePeriod(it.startedAt, it.endedAt ?: it.lastSeenAt) },
            yesterday, todayStart
        )
        val networkYesterday = if (yesterdayCovered) {
            database.networkObservationDao().windowStats(yesterday, todayStart).associateBy { it.packageName }
        } else null

        val alerts = ArrayList<SecurityAlertEntity>()
        var changed = 0
        database.withTransaction {
            for (app in apps) {
                val perms = permissions[app.packageName].orEmpty()
                val granted = perms.filter { it.isGranted && it.isApplicable && catalogue[it.permissionName]?.isDangerous == true }
                    .map { it.permissionName }
                val specialOn = modes[app.packageName].orEmpty().mapNotNull { row ->
                    val permission = AppOpsCatalog.permissionFor(row.operation) ?: return@mapNotNull null
                    if (!PermissionCatalog.isSpecialAccess(permission)) return@mapNotNull null
                    val grantFlag = perms.firstOrNull { it.permissionName == permission }?.isGranted ?: false
                    permission.takeIf { row.mode != null && AppOpsCatalog.access(row.mode, grantFlag) != OpAccess.DENIED }
                }
                val changes = history[app.packageName].orEmpty()
                fun sensitive(name: String) = PermissionCatalog.sensitivity(name, catalogue[name]?.isDangerous == true) >= Sensitivity.MEDIUM
                val usage = usageYesterday[app.packageName]
                val signal = behaviour[app.packageName]?.let { r ->
                    BehaviourSignal(
                        method = r.anomaly.method, score = r.anomaly.anomalyScore, flagged = r.anomaly.isAnomalous,
                        ageDays = TimeUnit.MILLISECONDS.toDays(todayStart - r.windowStart).toInt(),
                        modelVersion = r.anomaly.modelVersion
                    )
                }
                val result = RiskEngine.assess(
                    RiskInputs(
                        isSystemApp = app.isSystemApp,
                        targetSdk = app.targetSdk,
                        installerPackage = app.installerPackage,
                        grantedRuntime = granted,
                        specialAccessOn = specialOn,
                        recentlyDeclared = changes.filter { it.changeType == PermissionChangeType.NEWLY_DECLARED && sensitive(it.permissionName) }
                            .map { it.permissionName },
                        recentlyGranted = changes.filter { it.changeType == PermissionChangeType.GRANTED && sensitive(it.permissionName) }
                            .map { it.permissionName },
                        inactiveDays = inactiveDays(app, now),
                        inactivityThresholdDays = settings.inactivityThresholdDays,
                        // Yesterday's row exists only when there was activity; with Usage Access but no row, both are 0.
                        backgroundMinutes = if (app.lastUsedAt == null) null else (usage?.foregroundServiceMs ?: 0L) / 60_000f,
                        foregroundMinutes = if (app.lastUsedAt == null) null else (usage?.totalForegroundMs ?: 0L) / 60_000f,
                        behaviour = signal,
                        networkYesterday = networkYesterday?.let { stats ->
                            val s = stats[app.packageName]
                            NetworkDay(s?.connections ?: 0, s?.destinations ?: 0, s?.bytesOut ?: 0L)
                        }
                    )
                )

                val previous = latest[app.packageName]
                if (previous != null && previous.engineVersion == RiskEngine.ENGINE_VERSION &&
                    signatureOf(previous) == result.signature
                ) continue
                database.riskDao().insert(
                    RiskAssessmentEntity(
                        packageName = app.packageName, score = result.score, category = result.category,
                        factorsJson = RiskJson.encode(result), ruleScore = result.ruleScore,
                        mlContribution = result.mlContribution, engineVersion = RiskEngine.ENGINE_VERSION, assessedAt = now
                    )
                )
                changed++
                val rose = previous == null || result.category.ordinal > previous.category.ordinal
                if (app.isMonitored && rose && result.category >= RiskCategory.HIGH) alerts += riskAlert(app, result, previous, now)
            }
        }

        for (alert in alerts) {
            val id = alertRepository.raise(alert)
            if (id != null && alert.severity >= AlertSeverity.MEDIUM) notifier.notifySecurityAlert(id, alert)
        }
        auditLogger.log(
            AuditActor.SYSTEM, "RISK_ASSESSMENT",
            details = "assessed=${apps.size} changed=$changed alerts=${alerts.size} engine=${RiskEngine.ENGINE_VERSION}"
        )
        return RiskRunReport(apps.size, changed, alerts.size)
    }

    private fun inactiveDays(app: ApplicationEntity, now: Long): Int? {
        val lastUsed = app.lastUsedAt ?: return null
        val reference = if (lastUsed == 0L) app.firstInstallTime else lastUsed
        return TimeUnit.MILLISECONDS.toDays((now - reference).coerceAtLeast(0)).toInt()
    }

    /** Rebuilds the signature of a stored assessment from its JSON, to compare with a new result. */
    private fun signatureOf(stored: RiskAssessmentEntity): String =
        "${stored.score}|" + RiskJson.decode(stored.factorsJson).factors.joinToString(",") { "${it.id}:${it.points}" }

    private fun riskAlert(app: ApplicationEntity, result: RiskResult, previous: RiskAssessmentEntity?, now: Long): SecurityAlertEntity {
        val top = result.factors.take(3)
        return SecurityAlertEntity(
            packageName = app.packageName,
            appLabel = app.appLabel,
            category = AlertCategory.HIGH_RISK_SCORE,
            severity = if (result.category == RiskCategory.CRITICAL) AlertSeverity.HIGH else AlertSeverity.MEDIUM,
            title = "${app.appLabel}: risk ${result.category.name.lowercase()} (${result.score}/100)",
            evidenceSummary = (previous?.let { "Was ${it.score}/100. " } ?: "") + "Main reasons: " +
                top.joinToString("; ") { "${it.title} (+${it.points})" } +
                ". Rules ${result.ruleScore} points" + (result.mlContribution?.let { ", ML model $it points (max ${RiskEngine.MAX_ML_POINTS})" } ?: "") + ".",
            explanation = "The risk score adds up concrete facts about what this app is allowed to do and how it has behaved. " +
                "It estimates exposure, not intent: a high score does not mean the app is malicious.",
            recommendedAction = "Open the app's profile to see every factor. If an app does not need a permission or special access, " +
                "turn it off in Android settings. Privacy Guardian never changes this itself.",
            dedupKey = "RISK:${app.packageName}:${result.category.name}:${result.signature.hashCode()}",
            createdAt = now,
            updatedAt = now
        )
    }

    private companion object {
        const val RECENT_DAYS = 30L
    }
}

package com.example.privacyguardian.monitoring.usage

import androidx.room.withTransaction
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.OperationSource
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.local.entities.SensitiveOperationEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import com.example.privacyguardian.notifications.AppEventNotifier
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.utils.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** What one usage/AppOps pass did. Counts come from stored records only. */
data class UsageReport(
    val ranAt: Long,
    /** False when Usage Access is not granted or usage monitoring is off: no usage was read. */
    val usageCollected: Boolean,
    val usageAccessGranted: Boolean,
    val daysCovered: Int,
    val appsWithUsage: Int,
    val appOpsChecked: Boolean,
    val modesChecked: Int,
    val modeChanges: Int,
    val inactiveAlerts: Int
)

/**
 * Collects usage (UsageStatsManager) and AppOps modes for installed apps, evaluates inactivity and
 * applies the data-retention setting. Runs after each inventory scan, in the same worker.
 *
 * Provenance: usage totals are computed directly from Android's usage events (OBSERVED). AppOps rows
 * are the *mode* (allowed/ignored), never an access event; accessTime is always null.
 */
@Singleton
class UsageMonitor @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val source: UsageSource,
    private val alertRepository: AlertRepository,
    private val notifier: AppEventNotifier,
    private val auditLogger: AuditLogger
) {
    private val lock = Mutex()
    private val _lastReport = MutableStateFlow<UsageReport?>(null)
    val lastReport: StateFlow<UsageReport?> = _lastReport.asStateFlow()

    suspend fun run(settings: MonitoringSettingsEntity, timeZone: TimeZone = TimeZone.getDefault()): UsageReport =
        lock.withLock {
            withContext(Dispatchers.IO) { runInternal(settings, timeZone, System.currentTimeMillis()) }
                .also { _lastReport.value = it }
        }

    private suspend fun runInternal(settings: MonitoringSettingsEntity, tz: TimeZone, now: Long): UsageReport {
        val installed = database.applicationDao().getInstalled().associateBy { it.packageName }
        val permissionsByApp = database.permissionDao().getAllAppPermissions()
            .filter { it.isDeclared && it.packageName in installed }
            .groupBy { it.packageName }
        val alerts = ArrayList<SecurityAlertEntity>()

        // 1. Usage
        val hasAccess = source.hasUsageAccess()
        var daysCovered = 0
        var appsWithUsage = 0
        val usageCollected = settings.usageMonitoringEnabled && hasAccess
        if (usageCollected) {
            val firstCollection = database.usageDao().count() == 0
            val daysBack = if (firstCollection) INITIAL_DAYS - 1 else 1
            val windowStart = UsageAggregator.startOfDay(now - TimeUnit.DAYS.toMillis(daysBack.toLong()), tz)
            val events = source.events(windowStart, now)
            val perDay = UsageAggregator.aggregate(events, windowStart, now, tz)
                .filterKeys { it.packageName in installed } // FK: only apps Privacy Guardian knows
            val longTerm = source.lastTimeUsed(now - TimeUnit.DAYS.toMillis(LAST_USED_LOOKBACK_DAYS), now)
            storeUsage(perDay, windowStart, now, tz)
            storeLastUsed(installed.values, longTerm, perDay)
            daysCovered = ((now - windowStart + TimeUnit.DAYS.toMillis(1) - 1) / TimeUnit.DAYS.toMillis(1)).toInt()
            appsWithUsage = perDay.keys.map { it.packageName }.distinct().size
        }

        // 2. AppOps modes (location, special access)
        var modesChecked = 0
        var modeChanges = 0
        if (settings.appOpsMonitoringEnabled) {
            val latest = database.sensitiveOperationDao().getLatestModes().associateBy { it.packageName to it.operation }
            val newRows = ArrayList<SensitiveOperationEntity>()
            for ((pkg, perms) in permissionsByApp) {
                val app = installed.getValue(pkg)
                for (perm in perms) {
                    val op = AppOpsCatalog.opFor(perm.permissionName, source.deviceSdk) ?: continue
                    val mode = source.opMode(op, app.uid, pkg) ?: continue
                    modesChecked++
                    val previous = latest[pkg to op]
                    if (previous?.mode == mode) continue
                    newRows += SensitiveOperationEntity(
                        packageName = pkg, operation = op, mode = mode, accessTime = null,
                        source = OperationSource.APP_OPS_MODE_CHECK, provenance = DataProvenance.OBSERVED, observedAt = now
                    )
                    // The first observation is a baseline; only a later change can raise an alert.
                    val previousMode = previous?.mode
                    if (previousMode != null) {
                        modeChanges++
                        specialAccessAlert(app, perm, op, previousMode, mode, now)?.let { alerts += it }
                    }
                }
            }
            if (newRows.isNotEmpty()) database.sensitiveOperationDao().insert(newRows)
        }

        // 3. Inactivity (needs fresh usage data)
        var inactiveAlerts = 0
        if (usageCollected) {
            val refreshed = database.applicationDao().getInstalled()
            val cutoff = now - TimeUnit.DAYS.toMillis(settings.inactivityThresholdDays.toLong())
            for (app in refreshed) {
                if (!app.isMonitored) continue
                inactiveAlert(app, permissionsByApp[app.packageName].orEmpty(), cutoff, settings.inactivityThresholdDays, now)
                    ?.let { alerts += it; inactiveAlerts++ }
            }
        }

        // 4. Retention (Settings › Keep history for N days)
        val before = now - TimeUnit.DAYS.toMillis(settings.dataRetentionDays.toLong())
        database.usageDao().deleteOlderThan(before)
        database.sensitiveOperationDao().deleteOlderThanKeepingLatest(before)

        for (alert in alerts) {
            val id = alertRepository.raise(alert)
            if (id != null && alert.severity >= AlertSeverity.MEDIUM) notifier.notifySecurityAlert(id, alert)
        }

        val report = UsageReport(
            ranAt = now, usageCollected = usageCollected, usageAccessGranted = hasAccess, daysCovered = daysCovered,
            appsWithUsage = appsWithUsage, appOpsChecked = settings.appOpsMonitoringEnabled,
            modesChecked = modesChecked, modeChanges = modeChanges, inactiveAlerts = inactiveAlerts
        )
        auditLogger.log(
            AuditActor.SYSTEM, "USAGE_COLLECTION",
            details = "usageCollected=$usageCollected access=$hasAccess days=$daysCovered apps=$appsWithUsage " +
                "modesChecked=$modesChecked modeChanges=$modeChanges inactiveAlerts=$inactiveAlerts"
        )
        return report
    }

    /** Writes per-day rows for the recomputed window: new rows inserted, existing rows updated by id. */
    private suspend fun storeUsage(perDay: Map<UsageKey, DayUsage>, windowStart: Long, now: Long, tz: TimeZone) {
        val dao = database.usageDao()
        val existing = dao.getFrom(windowStart).associateBy { it.packageName to it.periodStart }
        val inserts = ArrayList<AppUsageEntity>()
        val updates = ArrayList<AppUsageEntity>()
        val fgsSupported = source.deviceSdk >= 29 // FOREGROUND_SERVICE_START/STOP events exist from API 29
        for ((key, day) in perDay) {
            val row = AppUsageEntity(
                id = existing[key.packageName to key.dayStart]?.id ?: 0,
                packageName = key.packageName,
                periodStart = key.dayStart,
                periodEnd = UsageAggregator.nextDay(key.dayStart, tz),
                totalForegroundMs = day.foregroundMs,
                lastTimeUsed = day.lastUsed,
                foregroundEventCount = day.resumeCount,
                foregroundServiceMs = if (fgsSupported) day.foregroundServiceMs else null,
                provenance = DataProvenance.OBSERVED,
                collectedAt = now
            )
            if (row.id == 0L) inserts += row else updates += row
        }
        database.withTransaction {
            if (updates.isNotEmpty()) dao.update(updates)
            if (inserts.isNotEmpty()) dao.insert(inserts)
        }
    }

    private suspend fun storeLastUsed(
        apps: Collection<ApplicationEntity>,
        longTerm: Map<String, Long>,
        perDay: Map<UsageKey, DayUsage>
    ) {
        val recent = HashMap<String, Long>()
        perDay.forEach { (key, day) -> if (day.lastUsed > (recent[key.packageName] ?: 0)) recent[key.packageName] = day.lastUsed }
        val dao = database.applicationDao()
        database.withTransaction {
            for (app in apps) {
                // 0 means "Android recorded no use in its history", distinct from null ("never checked").
                val value = maxOf(longTerm[app.packageName] ?: 0, recent[app.packageName] ?: 0)
                if (app.lastUsedAt != value) dao.setLastUsed(app.packageName, value)
            }
        }
    }

    private fun specialAccessAlert(
        app: ApplicationEntity, perm: AppPermissionEntity, op: String, oldMode: Int, newMode: Int, now: Long
    ): SecurityAlertEntity? {
        if (!app.isMonitored || !AppOpsCatalog.isSpecialAccessOp(op)) return null
        val before = AppOpsCatalog.access(oldMode, perm.isGranted)
        val after = AppOpsCatalog.access(newMode, perm.isGranted)
        if (before != OpAccess.DENIED || after == OpAccess.DENIED) return null
        val name = PermissionCatalog.displayName(perm.permissionName)
        return SecurityAlertEntity(
            packageName = app.packageName,
            appLabel = app.appLabel,
            category = AlertCategory.PERMISSION_STATE_CHANGED,
            severity = if (PermissionCatalog.sensitivity(perm.permissionName, false) == Sensitivity.HIGH) AlertSeverity.MEDIUM else AlertSeverity.LOW,
            title = "${app.appLabel} was given \"$name\"",
            evidenceSummary = "Observed AppOps mode for $op changed from ${AppOpsCatalog.modeLabel(oldMode)} to " +
                "${AppOpsCatalog.modeLabel(newMode)} (permission ${perm.permissionName}).",
            explanation = "This special access is turned on separately in Android settings. " +
                PermissionCatalog.categoryDescription(PermissionCatalog.category(perm.permissionName)) +
                " The mode shows what is allowed, not whether it has been used.",
            recommendedAction = "If you did not turn this on, review it in Android settings › Apps › Special app access.",
            dedupKey = "SPECIAL_ON:${app.packageName}:$op:$now",
            createdAt = now,
            updatedAt = now
        )
    }

    private fun inactiveAlert(
        app: ApplicationEntity, perms: List<AppPermissionEntity>, cutoff: Long, thresholdDays: Int, now: Long
    ): SecurityAlertEntity? {
        val lastUsed = app.lastUsedAt ?: return null // usage never checked for this app
        if (app.firstInstallTime >= cutoff) return null // too new to be called inactive
        val reference = if (lastUsed == 0L) app.firstInstallTime else lastUsed
        if (reference >= cutoff) return null
        val sensitiveGranted = perms.filter {
            it.isGranted && it.isApplicable && !PermissionCatalog.isSpecialAccess(it.permissionName) &&
                PermissionCatalog.sensitivity(it.permissionName, true) >= Sensitivity.MEDIUM
        }
        if (sensitiveGranted.isEmpty()) return null
        val names = sensitiveGranted.map { PermissionCatalog.displayName(it.permissionName) }.distinct()
        val usedText = if (lastUsed == 0L) "Android has no record of it being opened in the last 12 months"
        else "last opened ${TimeFormat.dateTime(lastUsed)}"
        return SecurityAlertEntity(
            packageName = app.packageName,
            appLabel = app.appLabel,
            category = AlertCategory.INACTIVE_APP,
            severity = AlertSeverity.LOW,
            title = "${app.appLabel} is unused but still has ${names.joinToString(limit = 3, truncated = "more")}",
            evidenceSummary = "Observed: $usedText (threshold $thresholdDays days). Granted sensitive permissions: " +
                sensitiveGranted.joinToString { it.permissionName } + ".",
            explanation = "Apps you no longer use can keep permissions they were given. Android 11+ may reset the permissions " +
                "of apps unused for a few months, depending on the app and device settings.",
            recommendedAction = "If you no longer need ${app.appLabel}, remove its permissions or uninstall it from Android settings. " +
                "Privacy Guardian never does this itself.",
            dedupKey = "INACTIVE:${app.packageName}:$lastUsed",
            createdAt = now,
            updatedAt = now
        )
    }

    companion object {
        /** Days of events read on the first collection (Android keeps detailed events only for a few days). */
        const val INITIAL_DAYS = 7
        /** Range of Android's aggregated history used for "last used". */
        const val LAST_USED_LOOKBACK_DAYS = 365L
    }
}

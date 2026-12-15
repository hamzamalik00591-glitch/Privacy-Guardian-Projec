package com.example.privacyguardian.monitoring.apps

import androidx.room.withTransaction
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AppVersionHistoryEntity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.local.entities.VersionEventType
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.permissions.PermissionAnalyzer
import com.example.privacyguardian.monitoring.permissions.PermissionDefinition
import com.example.privacyguardian.monitoring.permissions.PermissionScanOutcome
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
import javax.inject.Inject
import javax.inject.Singleton

/** Result of one inventory scan. All counts come from the stored diff, nothing is estimated. */
data class ScanReport(
    val scannedAt: Long,
    val visibleApps: Int,
    val isBaseline: Boolean,
    val newApps: Int,
    val updatedApps: Int,
    val removedApps: Int,
    val fullPackageVisibility: Boolean,
    /** False when permission monitoring is turned off in Settings. */
    val permissionsScanned: Boolean = false,
    val permissionChanges: Int = 0
)

/**
 * Compares PackageManager's current list with the stored inventory and records the differences:
 * app rows, install/update/removal history, permission state and history, alerts and notifications.
 *
 * The first scan only records a baseline (FIRST_SEEN). Alerts are raised for changes after that,
 * so installing Privacy Guardian does not flood the user with "new app" alerts.
 */
@Singleton
class AppInventoryScanner @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val source: InstalledAppSource,
    private val permissionAnalyzer: PermissionAnalyzer,
    private val alertRepository: AlertRepository,
    private val notifier: AppEventNotifier,
    private val auditLogger: AuditLogger
) {
    private val scanLock = Mutex()

    private val _lastReport = MutableStateFlow<ScanReport?>(null)

    /** Report of the latest scan in this process run; null until one completes. */
    val lastReport: StateFlow<ScanReport?> = _lastReport.asStateFlow()

    suspend fun scan(): ScanReport = scanLock.withLock {
        withContext(Dispatchers.IO) { runScan() }.also { _lastReport.value = it }
    }

    private data class TransactionResult(
        val changes: List<AppChange>,
        val settings: MonitoringSettingsEntity,
        val isBaseline: Boolean,
        val monitored: Map<String, Boolean>,
        val permissions: PermissionScanOutcome?
    )

    private suspend fun runScan(): ScanReport {
        val snapshot = source.installedApps()
        val fullVisibility = source.hasFullPackageVisibility()
        val deviceSdk = source.deviceSdk
        // Binder calls happen before the transaction so the database is locked as briefly as possible.
        val definitions: Map<String, PermissionDefinition?> = snapshot.asSequence()
            .flatMap { it.permissions.asSequence() }
            .map { it.name }
            .distinct()
            .associateWith { source.permissionDefinition(it) }
        val now = System.currentTimeMillis()
        val appDao = database.applicationDao()
        val settingsDao = database.settingsDao()

        val tx = database.withTransaction {
            val settings = settingsDao.get() ?: MonitoringSettingsEntity()
            val stored = appDao.getAll()
            // Apps are never deleted from this table, so an empty table means no scan has ever completed.
            val isBaseline = stored.isEmpty()
            val changes = AppInventoryDiff.compute(stored, snapshot, isBaseline)
            val rows = applyChanges(changes, settings.autoMonitorNewApps, now)
            val monitored = rows.associate { it.packageName to it.isMonitored }
            val permissions = if (settings.permissionMonitoringEnabled) {
                permissionAnalyzer.apply(changes, definitions, monitored, deviceSdk, now)
            } else null
            settingsDao.insertIfAbsent(MonitoringSettingsEntity())
            settingsDao.setLastFullScanAt(now)
            TransactionResult(changes, settings, isBaseline, monitored, permissions)
        }

        val installed = tx.changes.filterIsInstance<AppChange.Installed>()
        val updated = tx.changes.filterIsInstance<AppChange.Updated>()
        val removedCount = tx.changes.count { it is AppChange.Removed }

        for (change in installed) {
            val monitored = tx.monitored[change.packageName] == true
            if (change.previous == null && monitored) {
                auditLogger.log(AuditActor.SYSTEM, "APP_MONITORING_AUTO_ENABLED", change.packageName,
                    "Setting 'Monitor new apps automatically' is on")
            }
            val sensitive = PermissionAnalyzer.sensitiveDeclared(change.app, definitions, deviceSdk)
            val alertId = alertRepository.raise(newAppAlert(change, monitored, sensitive, now))
            // A null id means this exact install was already alerted: never notify twice.
            if (alertId != null && tx.settings.notifyNewApps) {
                notifier.notifyNewApp(change.packageName, change.app.appLabel, monitored)
            }
        }
        for (change in updated) {
            if (change.previous.isMonitored) alertRepository.raise(updateAlert(change, now))
        }
        tx.permissions?.alerts?.forEach { alert ->
            val id = alertRepository.raise(alert)
            if (id != null && alert.severity >= AlertSeverity.MEDIUM) notifier.notifySecurityAlert(id, alert)
        }

        val report = ScanReport(
            scannedAt = now,
            visibleApps = snapshot.size,
            isBaseline = tx.isBaseline,
            newApps = installed.size,
            updatedApps = updated.size,
            removedApps = removedCount,
            fullPackageVisibility = fullVisibility,
            permissionsScanned = tx.permissions != null,
            permissionChanges = tx.permissions?.changesRecorded ?: 0
        )
        auditLogger.log(
            AuditActor.SYSTEM, "APP_INVENTORY_SCAN",
            details = "visible=${report.visibleApps} baseline=${report.isBaseline} new=${report.newApps} " +
                "updated=${report.updatedApps} removed=${report.removedApps} fullVisibility=$fullVisibility " +
                "permissionsScanned=${report.permissionsScanned} permissionChanges=${report.permissionChanges}"
        )
        return report
    }

    /** Writes app rows and version history; returns the rows of currently installed apps. */
    private suspend fun applyChanges(changes: List<AppChange>, autoMonitorNewApps: Boolean, now: Long): List<ApplicationEntity> {
        val appDao = database.applicationDao()
        val rows = ArrayList<ApplicationEntity>(changes.size)
        val events = ArrayList<AppVersionHistoryEntity>()
        val removed = ArrayList<String>()

        fun event(pkg: String, type: VersionEventType, name: String?, code: Long, prev: Long?) =
            AppVersionHistoryEntity(
                packageName = pkg, eventType = type, versionName = name, versionCode = code,
                previousVersionCode = prev, observedAt = now
            )

        for (change in changes) {
            when (change) {
                is AppChange.FirstSeen -> {
                    rows += change.app.toEntity(previous = null, monitoredIfNew = false, now = now)
                    events += event(change.packageName, VersionEventType.FIRST_SEEN, change.app.versionName, change.app.versionCode, null)
                }
                is AppChange.Installed -> {
                    rows += change.app.toEntity(change.previous, monitoredIfNew = autoMonitorNewApps, now = now)
                    events += event(
                        change.packageName, VersionEventType.INSTALLED, change.app.versionName,
                        change.app.versionCode, change.previous?.versionCode
                    )
                }
                is AppChange.Updated -> {
                    rows += change.app.toEntity(change.previous, monitoredIfNew = false, now = now)
                    events += event(
                        change.packageName, VersionEventType.UPDATED, change.app.versionName,
                        change.app.versionCode, change.previous.versionCode
                    )
                }
                is AppChange.Unchanged -> rows += change.app.toEntity(change.previous, monitoredIfNew = false, now = now)
                is AppChange.Removed -> {
                    removed += change.packageName
                    events += event(
                        change.packageName, VersionEventType.REMOVED, change.previous.versionName,
                        change.previous.versionCode, change.previous.versionCode
                    )
                }
            }
        }
        // Parents first: version history rows reference applications(packageName).
        if (rows.isNotEmpty()) appDao.upsertAll(rows)
        removed.forEach { appDao.markRemoved(it) }
        if (events.isNotEmpty()) appDao.insertVersionEvents(events)
        return rows
    }

    private fun newAppAlert(
        change: AppChange.Installed,
        monitored: Boolean,
        sensitivePermissions: List<String>,
        now: Long
    ): SecurityAlertEntity {
        val app = change.app
        val verb = if (change.isReinstall) "reinstalled" else "installed"
        val permissionText = if (sensitivePermissions.isEmpty()) {
            " It declares no sensitive permissions."
        } else {
            " It declares ${sensitivePermissions.size} sensitive permission(s): " +
                sensitivePermissions.joinToString(limit = 6, truncated = "and more") + "."
        }
        return SecurityAlertEntity(
            packageName = app.packageName,
            appLabel = app.appLabel,
            category = AlertCategory.NEW_APP_INSTALLED,
            severity = AlertSeverity.INFO,
            title = "App $verb: ${app.appLabel}",
            evidenceSummary = "Observed by PackageManager: ${app.packageName}, version ${app.versionName ?: "not set"} " +
                "(code ${app.versionCode}), target SDK ${app.targetSdk}, ${if (app.isSystemApp) "system app" else "user app"}, " +
                "installed ${TimeFormat.dateTime(app.firstInstallTime)}, installer " +
                (app.installerPackage ?: "not recorded by Android") + "." + permissionText,
            explanation = "Privacy Guardian found this app by comparing the current app list with its previous scan. " +
                "An install on its own is not a sign of risk, and declaring a permission does not mean it is used.",
            recommendedAction = if (monitored) {
                "Monitoring is on for this app. Open its profile to review its permissions."
            } else {
                "Open the app's profile to review its permissions and decide whether Privacy Guardian should monitor it."
            },
            // One alert per physical install: a reinstall gets a new firstInstallTime and therefore a new alert.
            dedupKey = "NEW_APP_INSTALLED:${app.packageName}:${app.firstInstallTime}",
            createdAt = now,
            updatedAt = now
        )
    }

    private fun updateAlert(change: AppChange.Updated, now: Long): SecurityAlertEntity {
        val app = change.app
        val prev = change.previous
        return SecurityAlertEntity(
            packageName = app.packageName,
            appLabel = app.appLabel,
            category = AlertCategory.APP_UPDATED,
            severity = if (change.isDowngrade) AlertSeverity.LOW else AlertSeverity.INFO,
            title = if (change.isDowngrade) "App downgraded: ${app.appLabel}" else "App updated: ${app.appLabel}",
            evidenceSummary = "Observed by PackageManager: version ${prev.versionName ?: prev.versionCode} (code ${prev.versionCode}) → " +
                "${app.versionName ?: app.versionCode} (code ${app.versionCode}), updated ${TimeFormat.dateTime(app.lastUpdateTime)}, " +
                "target SDK ${prev.targetSdk} → ${app.targetSdk}.",
            explanation = if (change.isDowngrade) {
                "The installed version code is lower than before. Downgrades are uncommon and can reintroduce fixed bugs."
            } else {
                "A monitored app was updated. Any permission changes in this update are listed in its profile."
            },
            recommendedAction = "Open the app's profile to review its details.",
            dedupKey = "APP_UPDATED:${app.packageName}:${app.versionCode}:${app.lastUpdateTime}",
            createdAt = now,
            updatedAt = now
        )
    }
}

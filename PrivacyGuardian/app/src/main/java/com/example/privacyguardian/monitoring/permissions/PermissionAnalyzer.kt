package com.example.privacyguardian.monitoring.permissions

import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.data.local.entities.PermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionHistoryEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.monitoring.apps.AppChange
import com.example.privacyguardian.monitoring.apps.InstalledAppSnapshot
import javax.inject.Inject
import javax.inject.Singleton

/** What a permission pass produced. Alerts are raised by the caller after the transaction commits. */
data class PermissionScanOutcome(
    val appsScanned: Int,
    val changesRecorded: Int,
    val alerts: List<SecurityAlertEntity>
)

/**
 * Compares each installed app's declared/granted permissions with the stored state and records
 * changes in permission_history. Must be called inside the inventory scan's transaction, after the
 * application rows are written (history rows reference them).
 *
 * Provenance: declared/granted are OBSERVED from PackageManager. Sensitivity and category are
 * Privacy Guardian's classification. Nothing here claims a permission was *used*.
 */
@Singleton
class PermissionAnalyzer @Inject constructor(
    private val database: PrivacyGuardianDatabase
) {

    /**
     * @param definitions how the device defines every permission name in the snapshot (null = undefined).
     * @param monitored package -> monitoring state after this scan. Alerts are only built for monitored apps.
     */
    suspend fun apply(
        changes: List<AppChange>,
        definitions: Map<String, PermissionDefinition?>,
        monitored: Map<String, Boolean>,
        deviceSdk: Int,
        now: Long
    ): PermissionScanOutcome {
        val dao = database.permissionDao()
        // No permission rows at all means permissions have never been scanned (e.g. upgrade from Phase 2):
        // record the current state as a baseline instead of reporting every permission as "new".
        val firstEverScan = dao.countAppPermissions() == 0

        syncCatalogue(definitions)

        val priorByPackage = dao.getAllAppPermissions().groupBy { it.packageName }
        val inserts = ArrayList<AppPermissionEntity>()
        val updates = ArrayList<AppPermissionEntity>()
        val history = ArrayList<PermissionHistoryEntity>()
        val alerts = ArrayList<SecurityAlertEntity>()
        var appsScanned = 0

        for (change in changes) {
            val (app, isFreshInstall) = when (change) {
                is AppChange.FirstSeen -> change.app to true
                is AppChange.Installed -> change.app to (change.previous == null)
                is AppChange.Updated -> change.app to false
                is AppChange.Unchanged -> change.app to false
                is AppChange.Removed -> continue // rows and history stay as they were
            }
            appsScanned++
            val observed = observe(app, definitions, deviceSdk)
            val result = PermissionDiff.compute(
                packageName = app.packageName,
                prior = priorByPackage[app.packageName].orEmpty(),
                observed = observed,
                recordChanges = !firstEverScan && !isFreshInstall,
                now = now
            )
            result.rows.forEach { if (it.id == 0L) inserts += it else updates += it }
            result.deltas.mapTo(history) { d ->
                PermissionHistoryEntity(
                    packageName = app.packageName, permissionName = d.name, changeType = d.type,
                    previousDeclared = d.previousDeclared, newDeclared = d.newDeclared,
                    previousGranted = d.previousGranted, newGranted = d.newGranted,
                    appVersionCode = app.versionCode, detectedAt = now
                )
            }
            if (monitored[app.packageName] == true && result.deltas.isNotEmpty()) {
                val previousVersion = (change as? AppChange.Updated)?.previous?.let { it.versionName ?: it.versionCode.toString() }
                alerts += buildAlerts(app, previousVersion, result.deltas, definitions, now)
            }
        }

        if (updates.isNotEmpty()) dao.updateAppPermissions(updates)
        if (inserts.isNotEmpty()) dao.insertAppPermissions(inserts)
        dao.touchObserved(now)
        if (history.isNotEmpty()) dao.insertHistory(history)

        return PermissionScanOutcome(appsScanned, history.size, alerts)
    }

    private fun observe(
        app: InstalledAppSnapshot,
        definitions: Map<String, PermissionDefinition?>,
        deviceSdk: Int
    ): List<ObservedPermission> = app.permissions.map { p ->
        ObservedPermission(
            name = p.name,
            granted = p.granted,
            applicable = PermissionCatalog.notApplicableReason(p.name, definitions[p.name] != null, deviceSdk, app.targetSdk) == null,
            flags = p.flags,
            specialAccess = PermissionCatalog.isSpecialAccess(p.name)
        )
    }

    /** Inserts unknown permission names and refreshes entries whose device definition changed. */
    private suspend fun syncCatalogue(definitions: Map<String, PermissionDefinition?>) {
        val dao = database.permissionDao()
        val existing = dao.getCatalogue().associateBy { it.permissionName }
        val toInsert = ArrayList<PermissionEntity>()
        val toUpdate = ArrayList<PermissionEntity>()
        for ((name, def) in definitions) {
            val entry = PermissionEntity(
                permissionName = name,
                category = PermissionCatalog.category(name),
                isDangerous = def?.isDangerous ?: false,
                protectionLevel = def?.protectionLevel ?: UNDEFINED_PROTECTION,
                minApiLevel = PermissionCatalog.known(name)?.minApi,
                label = def?.label
            )
            val old = existing[name]
            when {
                old == null -> toInsert += entry
                old != entry -> toUpdate += entry
            }
        }
        if (toInsert.isNotEmpty()) dao.insertCatalogue(toInsert)
        if (toUpdate.isNotEmpty()) dao.updateCatalogue(toUpdate)
    }

    private fun buildAlerts(
        app: InstalledAppSnapshot,
        previousVersion: String?,
        deltas: List<PermissionDelta>,
        definitions: Map<String, PermissionDefinition?>,
        now: Long
    ): List<SecurityAlertEntity> {
        fun sensitivity(name: String) = PermissionCatalog.sensitivity(name, definitions[name]?.isDangerous == true)
        fun display(name: String) = PermissionCatalog.displayName(name, definitions[name]?.label)
        val version = app.versionName ?: app.versionCode.toString()
        val result = ArrayList<SecurityAlertEntity>(2)

        val newSensitive = deltas.filter { it.type == PermissionChangeType.NEWLY_DECLARED && sensitivity(it.name) >= Sensitivity.LOW }
            .sortedByDescending { sensitivity(it.name) }
        if (newSensitive.isNotEmpty()) {
            val top = newSensitive.maxOf { sensitivity(it.name) }
            val names = newSensitive.map { display(it.name) }
            result += SecurityAlertEntity(
                packageName = app.packageName,
                appLabel = app.appLabel,
                category = AlertCategory.NEW_SENSITIVE_PERMISSION,
                severity = top.toSeverity(),
                title = "${app.appLabel} now requests ${names.joinToString(limit = 3, truncated = "more")}",
                evidenceSummary = "Observed in the app manifest " +
                    (previousVersion?.let { "after the update from version $it to $version" } ?: "(version $version)") + ": " +
                    newSensitive.joinToString("; ") { d ->
                        "${d.name} (${display(d.name)}, ${if (PermissionCatalog.isSpecialAccess(d.name)) "special access" else if (d.newGranted) "granted" else "not granted"})"
                    } + ".",
                explanation = "Declaring a permission lets the app ask for it, or receive it automatically if it is an install-time " +
                    "permission. It does not show that the app has used it. " +
                    newSensitive.map { PermissionCatalog.category(it.name) }.distinct()
                        .joinToString(" ") { PermissionCatalog.categoryDescription(it) },
                recommendedAction = "If ${app.appLabel} does not need this, deny it in Android settings › Apps › ${app.appLabel} › Permissions. " +
                    "Privacy Guardian never changes permissions itself.",
                dedupKey = "NEW_PERM:${app.packageName}:${app.versionCode}:${newSensitive.map { it.name }.sorted().joinToString(",").hashCode()}",
                createdAt = now,
                updatedAt = now
            )
        }

        val granted = deltas.filter { it.type == PermissionChangeType.GRANTED && sensitivity(it.name) >= Sensitivity.MEDIUM }
        if (granted.isNotEmpty()) {
            val names = granted.map { display(it.name) }
            val top = granted.maxOf { sensitivity(it.name) }
            result += SecurityAlertEntity(
                packageName = app.packageName,
                appLabel = app.appLabel,
                category = AlertCategory.PERMISSION_STATE_CHANGED,
                severity = if (top == Sensitivity.HIGH) AlertSeverity.MEDIUM else AlertSeverity.LOW,
                title = "${app.appLabel} was granted ${names.joinToString(limit = 3, truncated = "more")}",
                evidenceSummary = "Android now reports as granted (previously not granted): " +
                    granted.joinToString("; ") { "${it.name} (${display(it.name)})" } + ".",
                explanation = "This usually happens when someone allows the permission in a prompt or in Android settings. " +
                    granted.map { PermissionCatalog.category(it.name) }.distinct()
                        .joinToString(" ") { PermissionCatalog.categoryDescription(it) },
                recommendedAction = "If you did not allow this, review it in Android settings › Apps › ${app.appLabel} › Permissions.",
                dedupKey = "PERM_GRANTED:${app.packageName}:${granted.map { it.name }.sorted().joinToString(",").hashCode()}:$now",
                createdAt = now,
                updatedAt = now
            )
        }
        return result
    }

    private fun Sensitivity.toSeverity(): AlertSeverity = when (this) {
        Sensitivity.HIGH -> AlertSeverity.HIGH
        Sensitivity.MEDIUM -> AlertSeverity.MEDIUM
        Sensitivity.LOW -> AlertSeverity.LOW
        Sensitivity.NONE -> AlertSeverity.INFO
    }

    companion object {
        /** protectionLevel stored for permissions the device does not define. */
        const val UNDEFINED_PROTECTION = -1

        /** Friendly names of the applicable, sensitive permissions an app declares (for new-app alerts). */
        fun sensitiveDeclared(
            app: InstalledAppSnapshot,
            definitions: Map<String, PermissionDefinition?>,
            deviceSdk: Int
        ): List<String> = app.permissions
            .filter { p ->
                val def = definitions[p.name]
                PermissionCatalog.sensitivity(p.name, def?.isDangerous == true) >= Sensitivity.LOW &&
                    PermissionCatalog.notApplicableReason(p.name, def != null, deviceSdk, app.targetSdk) == null
            }
            .sortedByDescending { PermissionCatalog.sensitivity(it.name, definitions[it.name]?.isDangerous == true) }
            .map { PermissionCatalog.displayName(it.name, definitions[it.name]?.label) }
            .distinct()
    }
}

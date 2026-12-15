package com.example.privacyguardian

import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import com.example.privacyguardian.monitoring.apps.InstalledAppSnapshot
import com.example.privacyguardian.monitoring.apps.InstalledAppSource
import com.example.privacyguardian.monitoring.permissions.PermissionAnalyzer
import com.example.privacyguardian.monitoring.permissions.PermissionDefinition
import com.example.privacyguardian.monitoring.permissions.RequestedPermission
import com.example.privacyguardian.notifications.AppEventNotifier
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher

/*
 * SIMULATED test fixtures for scanner tests. They replace PackageManager and the notification
 * system; nothing here reads or changes the real device.
 */

/** App list and permission definitions supplied by the test instead of PackageManager. */
class FakeAppSource : InstalledAppSource {
    var apps: List<InstalledAppSnapshot> = emptyList()
    var definitions: Map<String, PermissionDefinition> = DEFAULT_DEFINITIONS
    override var deviceSdk: Int = 34
    override fun installedApps() = apps
    override fun hasFullPackageVisibility() = true
    override fun permissionDefinition(name: String) = definitions[name]

    companion object {
        private const val DANGEROUS = 1
        private const val NORMAL = 0
        val DEFAULT_DEFINITIONS: Map<String, PermissionDefinition> = listOf(
            PermissionDefinition("android.permission.CAMERA", true, DANGEROUS, "take pictures and videos"),
            PermissionDefinition("android.permission.RECORD_AUDIO", true, DANGEROUS, "record audio"),
            PermissionDefinition("android.permission.ACCESS_FINE_LOCATION", true, DANGEROUS, "precise location"),
            PermissionDefinition("android.permission.ACCESS_BACKGROUND_LOCATION", true, DANGEROUS, "background location"),
            PermissionDefinition("android.permission.READ_CONTACTS", true, DANGEROUS, "read contacts"),
            PermissionDefinition("android.permission.INTERNET", false, NORMAL, "full network access")
        ).associateBy { it.name }
    }
}

class FakeNotifier : AppEventNotifier {
    val newApps = mutableListOf<Pair<String, Boolean>>()
    val alerts = mutableListOf<SecurityAlertEntity>()
    override fun notifyNewApp(packageName: String, appLabel: String, alreadyMonitored: Boolean) {
        newApps += packageName to alreadyMonitored
    }
    override fun cancelNewApp(packageName: String) = Unit
    override fun notifySecurityAlert(alertId: Long, alert: SecurityAlertEntity) {
        alerts += alert
    }
}

fun testScanner(db: PrivacyGuardianDatabase, source: FakeAppSource, notifier: FakeNotifier): AppInventoryScanner {
    val audit = AuditLogger(db.auditLogDao(), KeystoreCipher())
    return AppInventoryScanner(db, source, PermissionAnalyzer(db), AlertRepository(db.alertDao(), audit), notifier, audit)
}

fun testSnapshot(
    pkg: String,
    code: Long = 1,
    installed: Long = 100,
    updated: Long = installed,
    permissions: List<RequestedPermission> = emptyList()
) = InstalledAppSnapshot(
    packageName = pkg, appLabel = "Label $pkg", uid = 10_001, versionName = "v$code", versionCode = code,
    targetSdk = 34, minSdk = 24, isSystemApp = false, installerPackage = "test.installer",
    firstInstallTime = installed, lastUpdateTime = updated, permissions = permissions
)

fun perm(short: String, granted: Boolean = false) =
    RequestedPermission("android.permission.$short", granted, if (granted) 2 else 0)

package com.example.privacyguardian.monitoring.apps

import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.monitoring.permissions.RequestedPermission

/**
 * One installed package exactly as PackageManager reported it during a scan (provenance: OBSERVED).
 * Contains no derived or estimated values.
 */
data class InstalledAppSnapshot(
    val packageName: String,
    val appLabel: String,
    val uid: Int,
    val versionName: String?,
    val versionCode: Long,
    val targetSdk: Int,
    val minSdk: Int?,
    val isSystemApp: Boolean,
    val installerPackage: String?,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    /** PackageInfo.requestedPermissions with their grant flags. */
    val permissions: List<RequestedPermission> = emptyList()
) {
    /**
     * Builds the stored row. Fields that belong to Privacy Guardian rather than to Android
     * (monitoring choice, first-seen time) are taken from [previous] when the app is already known.
     */
    fun toEntity(previous: ApplicationEntity?, monitoredIfNew: Boolean, now: Long): ApplicationEntity =
        ApplicationEntity(
            packageName = packageName,
            appLabel = appLabel,
            uid = uid,
            versionName = versionName,
            versionCode = versionCode,
            targetSdk = targetSdk,
            minSdk = minSdk,
            isSystemApp = isSystemApp,
            installerPackage = installerPackage,
            firstInstallTime = firstInstallTime,
            lastUpdateTime = lastUpdateTime,
            isInstalled = true,
            isMonitored = previous?.isMonitored ?: monitoredIfNew,
            firstSeenAt = previous?.firstSeenAt ?: now,
            lastScannedAt = now,
            // Written by the usage monitor; an inventory scan must never erase it.
            lastUsedAt = previous?.lastUsedAt
        )
}

package com.example.privacyguardian.monitoring.apps

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import com.example.privacyguardian.monitoring.permissions.PermissionDefinition
import com.example.privacyguardian.monitoring.permissions.RequestedPermission
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Abstraction over PackageManager so the scan logic can be tested with fixtures. */
interface InstalledAppSource {
    /** All packages visible to Privacy Guardian for the current user (with requested permissions), excluding itself. */
    fun installedApps(): List<InstalledAppSnapshot>

    /**
     * True when Android lets this app see every installed package.
     * On Android 11+ this depends on QUERY_ALL_PACKAGES; on Android 10 and lower all packages are visible.
     */
    fun hasFullPackageVisibility(): Boolean

    /** How this device defines [name], or null if the permission does not exist here. */
    fun permissionDefinition(name: String): PermissionDefinition?

    /** Build.VERSION.SDK_INT of this device. */
    val deviceSdk: Int
}

/**
 * Reads the installed-package list through public PackageManager APIs only.
 * No reflection, no hidden APIs, no shell commands.
 */
@Singleton
class PackageManagerAppSource @Inject constructor(
    @ApplicationContext private val context: Context
) : InstalledAppSource {

    /** Definitions rarely change; only found ones are cached so a newly installed app's custom permission is seen. */
    private val definitionCache = ConcurrentHashMap<String, PermissionDefinition>()

    override val deviceSdk: Int get() = Build.VERSION.SDK_INT

    override fun installedApps(): List<InstalledAppSnapshot> {
        val pm = context.packageManager
        val packages: List<PackageInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        }
        return packages.asSequence()
            .filter { it.packageName != context.packageName }
            .mapNotNull { it.toSnapshot(pm) }
            .toList()
    }

    override fun hasFullPackageVisibility(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.QUERY_ALL_PACKAGES) ==
            PackageManager.PERMISSION_GRANTED

    override fun permissionDefinition(name: String): PermissionDefinition? {
        definitionCache[name]?.let { return it }
        val pm = context.packageManager
        val info: PermissionInfo = try {
            pm.getPermissionInfo(name, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.protection
        } else {
            @Suppress("DEPRECATION")
            info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
        }
        @Suppress("DEPRECATION") // Raw value stored for later analysis; getProtection() covers the base part.
        val raw = info.protectionLevel
        val definition = PermissionDefinition(
            name = name,
            isDangerous = base == PermissionInfo.PROTECTION_DANGEROUS,
            protectionLevel = raw,
            label = runCatching { info.loadLabel(pm).toString() }.getOrNull()
        )
        definitionCache[name] = definition
        return definition
    }

    private fun PackageInfo.toSnapshot(pm: PackageManager): InstalledAppSnapshot? {
        // applicationInfo can be null for packages that were removed while the list was being built.
        val info: ApplicationInfo = applicationInfo ?: return null
        val label = runCatching { info.loadLabel(pm).toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: packageName
        return InstalledAppSnapshot(
            packageName = packageName,
            appLabel = label,
            uid = info.uid,
            versionName = versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(this),
            targetSdk = info.targetSdkVersion,
            minSdk = info.minSdkVersion,
            isSystemApp = (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0,
            installerPackage = installerOf(pm, packageName),
            firstInstallTime = firstInstallTime,
            lastUpdateTime = lastUpdateTime,
            permissions = requestedPermissionsOf(this)
        )
    }

    private fun requestedPermissionsOf(info: PackageInfo): List<RequestedPermission> {
        val names = info.requestedPermissions ?: return emptyList()
        val flags = info.requestedPermissionsFlags
        // A manifest may repeat a permission; merge so each name appears once.
        val merged = LinkedHashMap<String, RequestedPermission>(names.size)
        names.forEachIndexed { i, name ->
            val f = flags?.getOrNull(i) ?: 0
            val granted = (f and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
            val previous = merged[name]
            merged[name] = if (previous == null) RequestedPermission(name, granted, f)
            else RequestedPermission(name, previous.granted || granted, previous.flags or f)
        }
        return merged.values.toList()
    }

    private fun installerOf(pm: PackageManager, packageName: String): String? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(packageName)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null // Removed between listing and this call.
    } catch (e: IllegalArgumentException) {
        null
    }
}

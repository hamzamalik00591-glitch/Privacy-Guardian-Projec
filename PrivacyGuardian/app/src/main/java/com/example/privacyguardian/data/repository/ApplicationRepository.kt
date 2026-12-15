package com.example.privacyguardian.data.repository

import com.example.privacyguardian.data.local.dao.AppPermissionWithInfo
import com.example.privacyguardian.data.local.dao.ApplicationDao
import com.example.privacyguardian.data.local.dao.CategoryApp
import com.example.privacyguardian.data.local.dao.PermissionCategoryCount
import com.example.privacyguardian.data.local.dao.PermissionDao
import com.example.privacyguardian.data.local.dao.InactiveApp
import com.example.privacyguardian.data.local.dao.SensitiveOperationDao
import com.example.privacyguardian.data.local.dao.UsageDao
import com.example.privacyguardian.data.local.dao.UsageTotal
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.data.local.entities.PermissionCategory
import kotlinx.coroutines.flow.map
import com.example.privacyguardian.data.local.dao.RiskDao
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.AppVersionHistoryEntity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.PermissionHistoryEntity
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.security.audit.AuditLogger
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ApplicationRepository @Inject constructor(
    private val applicationDao: ApplicationDao,
    private val permissionDao: PermissionDao,
    private val riskDao: RiskDao,
    private val usageDao: UsageDao,
    private val sensitiveOperationDao: SensitiveOperationDao,
    private val auditLogger: AuditLogger
) {
    fun observeInstalledApps(): Flow<List<ApplicationEntity>> = applicationDao.observeInstalled()

    /** Installed and removed apps (removed ones keep their history). */
    fun observeAllApps(): Flow<List<ApplicationEntity>> = applicationDao.observeAll()

    fun observeApp(packageName: String): Flow<ApplicationEntity?> = applicationDao.observe(packageName)

    fun observeInstalledCount(): Flow<Int> = applicationDao.observeInstalledCount()

    fun observeMonitoredCount(): Flow<Int> = applicationDao.observeMonitoredCount()

    fun observePermissions(packageName: String): Flow<List<AppPermissionEntity>> =
        permissionDao.observeAppPermissions(packageName)

    fun observePermissionsWithInfo(packageName: String): Flow<List<AppPermissionWithInfo>> =
        permissionDao.observeAppPermissionsWithInfo(packageName)

    /** packageName -> number of granted, applicable runtime permissions. */
    fun observeGrantedRuntimeCounts(): Flow<Map<String, Int>> =
        permissionDao.observeGrantedRuntimeCounts().map { list -> list.associate { it.packageName to it.count } }

    fun observeGrantedCategoryCounts(): Flow<List<PermissionCategoryCount>> = permissionDao.observeGrantedCategoryCounts()

    fun observeAppsInCategory(category: PermissionCategory): Flow<List<CategoryApp>> =
        permissionDao.observeAppsInCategory(category)

    /** Per-day usage rows, newest first. */
    fun observeUsage(packageName: String, days: Int): Flow<List<AppUsageEntity>> = usageDao.observeForApp(packageName, days)

    /** permissionName -> latest observed AppOps mode, for permissions whose mode is checked. */
    fun observeOpModes(packageName: String): Flow<Map<String, Int>> =
        sensitiveOperationDao.observeLatestModesForApp(packageName).map { rows ->
            rows.mapNotNull { row ->
                val permission = AppOpsCatalog.permissionFor(row.operation) ?: return@mapNotNull null
                row.mode?.let { permission to it }
            }.toMap()
        }

    fun observeTopForeground(since: Long, limit: Int): Flow<List<UsageTotal>> = usageDao.observeTopForeground(since, limit)

    fun observeInactiveWithGrants(cutoff: Long, includeSystem: Boolean): Flow<List<InactiveApp>> =
        applicationDao.observeInactiveWithGrants(cutoff, includeSystem)

    fun observePermissionHistory(packageName: String): Flow<List<PermissionHistoryEntity>> =
        permissionDao.observeHistory(packageName)

    fun observeVersionHistory(packageName: String): Flow<List<AppVersionHistoryEntity>> =
        applicationDao.observeVersionHistory(packageName)

    fun observeLatestRisk(packageName: String): Flow<RiskAssessmentEntity?> = riskDao.observeLatest(packageName)

    suspend fun setMonitored(packageName: String, monitored: Boolean): Result<Unit> = runCatching {
        val updated = applicationDao.setMonitored(packageName, monitored)
        check(updated == 1) { "Application $packageName is not in the database" }
        auditLogger.log(
            AuditActor.USER,
            if (monitored) "APP_MONITORING_ENABLED" else "APP_MONITORING_DISABLED",
            targetPackage = packageName
        )
    }
}

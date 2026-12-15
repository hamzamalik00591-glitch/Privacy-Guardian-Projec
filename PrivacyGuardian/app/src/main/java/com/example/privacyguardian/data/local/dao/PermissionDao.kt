package com.example.privacyguardian.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.data.local.entities.PermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionHistoryEntity
import kotlinx.coroutines.flow.Flow

/** An app's permission row joined with the catalogue entry that classifies it. */
data class AppPermissionWithInfo(
    @Embedded val permission: AppPermissionEntity,
    val category: PermissionCategory?,
    val isDangerous: Boolean?,
    val protectionLevel: Int?,
    val label: String?
)

/** Number of installed apps holding a granted runtime permission in [category]. */
data class PermissionCategoryCount(
    val category: PermissionCategory,
    val allApps: Int,
    val userApps: Int
)

/** An installed app that declares at least one applicable permission of a category. */
data class CategoryApp(
    val packageName: String,
    val appLabel: String,
    val isSystemApp: Boolean,
    val isMonitored: Boolean,
    val granted: Boolean
)

/** A permission change joined with the app label, for dashboard lists. */
data class PermissionChangeWithApp(
    @Embedded val change: PermissionHistoryEntity,
    val appLabel: String?
)

@Dao
interface PermissionDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCatalogue(permissions: List<PermissionEntity>)

    /** Refreshes classification (e.g. after an OS update defines a permission that was unknown). */
    @Update
    suspend fun updateCatalogue(permissions: List<PermissionEntity>)

    @Query("SELECT * FROM permissions")
    suspend fun getCatalogue(): List<PermissionEntity>

    @Query("SELECT * FROM permissions WHERE permissionName = :name")
    suspend fun getCatalogueEntry(name: String): PermissionEntity?

    @Upsert
    suspend fun upsertAppPermissions(rows: List<AppPermissionEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAppPermissions(rows: List<AppPermissionEntity>)

    @Update
    suspend fun updateAppPermissions(rows: List<AppPermissionEntity>)

    /** Marks every still-declared permission of installed apps as confirmed by the scan at [now]. */
    @Query(
        """
        UPDATE app_permissions SET lastObservedAt = :now
        WHERE isDeclared = 1 AND packageName IN (SELECT packageName FROM applications WHERE isInstalled = 1)
        """
    )
    suspend fun touchObserved(now: Long)

    @Query("SELECT * FROM app_permissions WHERE packageName = :packageName")
    suspend fun getAppPermissions(packageName: String): List<AppPermissionEntity>

    @Query("SELECT * FROM app_permissions")
    suspend fun getAllAppPermissions(): List<AppPermissionEntity>

    @Query("SELECT COUNT(*) FROM app_permissions")
    suspend fun countAppPermissions(): Int

    @Query("SELECT * FROM app_permissions WHERE packageName = :packageName ORDER BY permissionName")
    fun observeAppPermissions(packageName: String): Flow<List<AppPermissionEntity>>

    @Query(
        """
        SELECT ap.*, p.category AS category, p.isDangerous AS isDangerous,
               p.protectionLevel AS protectionLevel, p.label AS label
        FROM app_permissions ap
        LEFT JOIN permissions p ON p.permissionName = ap.permissionName
        WHERE ap.packageName = :packageName
        ORDER BY ap.permissionName
        """
    )
    fun observeAppPermissionsWithInfo(packageName: String): Flow<List<AppPermissionWithInfo>>

    @Query(
        """
        SELECT p.category AS category,
               COUNT(DISTINCT ap.packageName) AS allApps,
               COUNT(DISTINCT CASE WHEN a.isSystemApp = 0 THEN ap.packageName END) AS userApps
        FROM app_permissions ap
        JOIN permissions p ON p.permissionName = ap.permissionName
        JOIN applications a ON a.packageName = ap.packageName
        WHERE ap.isDeclared = 1 AND ap.isGranted = 1 AND ap.isApplicable = 1
              AND p.isDangerous = 1 AND a.isInstalled = 1
        GROUP BY p.category
        """
    )
    fun observeGrantedCategoryCounts(): Flow<List<PermissionCategoryCount>>

    @Query(
        """
        SELECT a.packageName AS packageName, a.appLabel AS appLabel, a.isSystemApp AS isSystemApp,
               a.isMonitored AS isMonitored, MAX(ap.isGranted) AS granted
        FROM app_permissions ap
        JOIN permissions p ON p.permissionName = ap.permissionName
        JOIN applications a ON a.packageName = ap.packageName
        WHERE p.category = :category AND ap.isDeclared = 1 AND ap.isApplicable = 1 AND a.isInstalled = 1
        GROUP BY a.packageName
        ORDER BY granted DESC, a.isSystemApp ASC, a.appLabel COLLATE NOCASE
        """
    )
    fun observeAppsInCategory(category: PermissionCategory): Flow<List<CategoryApp>>

    /** Granted, applicable runtime permissions per installed app (for list badges). */
    @Query(
        """
        SELECT ap.packageName AS packageName, COUNT(*) AS count
        FROM app_permissions ap
        JOIN permissions p ON p.permissionName = ap.permissionName
        WHERE ap.isDeclared = 1 AND ap.isGranted = 1 AND ap.isApplicable = 1 AND p.isDangerous = 1
        GROUP BY ap.packageName
        """
    )
    fun observeGrantedRuntimeCounts(): Flow<List<PackageCount>>

    @Query(
        """
        SELECT ap.packageName AS packageName, COUNT(*) AS count
        FROM app_permissions ap
        JOIN permissions p ON p.permissionName = ap.permissionName
        WHERE ap.isDeclared = 1 AND ap.isGranted = 1 AND ap.isApplicable = 1 AND p.isDangerous = 1
        GROUP BY ap.packageName
        """
    )
    suspend fun getGrantedRuntimeCounts(): List<PackageCount>

    @Query(
        """
        SELECT packageName AS packageName, COUNT(*) AS count FROM permission_history
        WHERE detectedAt >= :from AND detectedAt < :to GROUP BY packageName
        """
    )
    suspend fun countHistoryBetween(from: Long, to: Long): List<PackageCount>

    @Query("SELECT * FROM permission_history WHERE detectedAt >= :since")
    suspend fun getHistorySince(since: Long): List<PermissionHistoryEntity>

    @Query("SELECT * FROM permission_history WHERE packageName = :packageName AND detectedAt >= :since ORDER BY detectedAt DESC, id DESC")
    suspend fun getHistoryForApp(packageName: String, since: Long): List<PermissionHistoryEntity>

    @Insert
    suspend fun insertHistory(rows: List<PermissionHistoryEntity>)

    @Query("SELECT * FROM permission_history WHERE packageName = :packageName ORDER BY detectedAt DESC")
    fun observeHistory(packageName: String): Flow<List<PermissionHistoryEntity>>

    @Query("SELECT * FROM permission_history ORDER BY detectedAt DESC LIMIT :limit")
    fun observeRecentHistory(limit: Int): Flow<List<PermissionHistoryEntity>>

    @Query(
        """
        SELECT h.*, a.appLabel AS appLabel FROM permission_history h
        LEFT JOIN applications a ON a.packageName = h.packageName
        ORDER BY h.detectedAt DESC LIMIT :limit
        """
    )
    fun observeRecentHistoryWithApp(limit: Int): Flow<List<PermissionChangeWithApp>>

    @Query(
        """
        SELECT h.*, a.appLabel AS appLabel FROM permission_history h
        LEFT JOIN applications a ON a.packageName = h.packageName
        WHERE h.detectedAt >= :from AND h.detectedAt < :to ORDER BY h.detectedAt DESC
        """
    )
    suspend fun getHistoryWithAppBetween(from: Long, to: Long): List<PermissionChangeWithApp>

    @Query("SELECT COUNT(*) FROM permission_history WHERE detectedAt >= :since")
    fun observeChangeCountSince(since: Long): Flow<Int>

    @Query("DELETE FROM permission_history")
    suspend fun deleteAllHistory()
}

data class PackageCount(val packageName: String, val count: Int)

package com.example.privacyguardian.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.example.privacyguardian.data.local.entities.AppVersionHistoryEntity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import kotlinx.coroutines.flow.Flow

/** An installed app that has not been used for a while but keeps granted runtime permissions. */
data class InactiveApp(
    val packageName: String,
    val appLabel: String,
    /** 0 = no use recorded by Android. */
    val lastUsedAt: Long,
    val firstInstallTime: Long,
    val isSystemApp: Boolean,
    val isMonitored: Boolean,
    val grantedRuntime: Int
)

data class VersionEventWithApp(@androidx.room.Embedded val event: AppVersionHistoryEntity, val appLabel: String?)

@Dao
interface ApplicationDao {

    @Upsert
    suspend fun upsert(app: ApplicationEntity)

    @Upsert
    suspend fun upsertAll(apps: List<ApplicationEntity>)

    @Query("SELECT * FROM applications WHERE packageName = :packageName")
    suspend fun get(packageName: String): ApplicationEntity?

    @Query("SELECT * FROM applications WHERE packageName = :packageName")
    fun observe(packageName: String): Flow<ApplicationEntity?>

    @Query("SELECT * FROM applications WHERE isInstalled = 1 ORDER BY appLabel COLLATE NOCASE")
    fun observeInstalled(): Flow<List<ApplicationEntity>>

    /** Installed and removed apps; removed apps keep their history. */
    @Query("SELECT * FROM applications ORDER BY appLabel COLLATE NOCASE")
    fun observeAll(): Flow<List<ApplicationEntity>>

    /** Every package ever recorded, used as the "previous state" of an inventory scan. */
    @Query("SELECT * FROM applications")
    suspend fun getAll(): List<ApplicationEntity>

    @Query("SELECT * FROM applications WHERE isInstalled = 1 AND isMonitored = 1")
    suspend fun getMonitored(): List<ApplicationEntity>

    @Query("SELECT COUNT(*) FROM applications WHERE isInstalled = 1")
    fun observeInstalledCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM applications WHERE isInstalled = 1 AND isMonitored = 1")
    fun observeMonitoredCount(): Flow<Int>

    @Query("UPDATE applications SET isMonitored = :monitored WHERE packageName = :packageName")
    suspend fun setMonitored(packageName: String, monitored: Boolean): Int

    @Query("UPDATE applications SET isInstalled = 0 WHERE packageName = :packageName")
    suspend fun markRemoved(packageName: String): Int

    /** [at] = UsageStats.lastTimeUsed, or 0 when Android recorded no use. */
    @Query("UPDATE applications SET lastUsedAt = :at WHERE packageName = :packageName")
    suspend fun setLastUsed(packageName: String, at: Long): Int

    @Query("SELECT * FROM applications WHERE isInstalled = 1")
    suspend fun getInstalled(): List<ApplicationEntity>

    /**
     * Installed apps not used since [cutoff] (or with no recorded use and installed before it) that
     * still hold granted runtime permissions. Only apps whose usage was actually checked are included.
     */
    @Query(
        """
        SELECT a.packageName AS packageName, a.appLabel AS appLabel, a.lastUsedAt AS lastUsedAt,
               a.firstInstallTime AS firstInstallTime, a.isSystemApp AS isSystemApp, a.isMonitored AS isMonitored,
               COUNT(ap.id) AS grantedRuntime
        FROM applications a
        JOIN app_permissions ap ON ap.packageName = a.packageName
        JOIN permissions p ON p.permissionName = ap.permissionName
        WHERE a.isInstalled = 1 AND a.lastUsedAt IS NOT NULL
              AND (a.isSystemApp = 0 OR :includeSystem = 1)
              AND a.firstInstallTime < :cutoff
              AND (CASE WHEN a.lastUsedAt = 0 THEN a.firstInstallTime ELSE a.lastUsedAt END) < :cutoff
              AND ap.isDeclared = 1 AND ap.isGranted = 1 AND ap.isApplicable = 1 AND p.isDangerous = 1
        GROUP BY a.packageName
        ORDER BY a.lastUsedAt ASC, a.appLabel COLLATE NOCASE
        """
    )
    fun observeInactiveWithGrants(cutoff: Long, includeSystem: Boolean): Flow<List<InactiveApp>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVersionEvent(event: AppVersionHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVersionEvents(events: List<AppVersionHistoryEntity>)

    /** Packages installed or updated in [from, to). */
    @Query(
        """
        SELECT DISTINCT packageName FROM app_version_history
        WHERE observedAt >= :from AND observedAt < :to AND eventType IN ('INSTALLED', 'UPDATED')
        """
    )
    suspend fun versionChangesBetween(from: Long, to: Long): List<String>

    @Query("SELECT * FROM app_version_history WHERE packageName = :packageName ORDER BY observedAt DESC")
    fun observeVersionHistory(packageName: String): Flow<List<AppVersionHistoryEntity>>

    @Query("SELECT * FROM app_version_history WHERE packageName = :packageName ORDER BY observedAt DESC, id DESC")
    suspend fun getVersionHistory(packageName: String): List<AppVersionHistoryEntity>

    /** Install / update / removal events in [from, to) with app labels (first-scan baselines excluded). */
    @Query(
        """
        SELECT v.*, a.appLabel AS appLabel FROM app_version_history v
        LEFT JOIN applications a ON a.packageName = v.packageName
        WHERE v.observedAt >= :from AND v.observedAt < :to AND v.eventType != 'FIRST_SEEN'
        ORDER BY v.observedAt DESC
        """
    )
    suspend fun getVersionEventsBetween(from: Long, to: Long): List<VersionEventWithApp>
}

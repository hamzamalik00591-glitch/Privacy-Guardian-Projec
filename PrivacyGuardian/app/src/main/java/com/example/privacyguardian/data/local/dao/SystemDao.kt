package com.example.privacyguardian.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.AuditLogEntity
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AlertDao {
    /** Returns -1 when an alert with the same dedupKey already exists (no duplicate notification). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(alert: SecurityAlertEntity): Long

    @Query("SELECT * FROM security_alerts WHERE id = :id")
    fun observe(id: Long): Flow<SecurityAlertEntity?>

    @Query("SELECT * FROM security_alerts WHERE id = :id")
    suspend fun get(id: Long): SecurityAlertEntity?

    /** New (unreviewed) alerts about an app created at or after [since], oldest first. */
    @Query("SELECT * FROM security_alerts WHERE status = 'NEW' AND packageName IS NOT NULL AND createdAt >= :since ORDER BY createdAt ASC, id ASC")
    suspend fun getNewAppAlertsSince(since: Long): List<SecurityAlertEntity>

    @Query("SELECT * FROM security_alerts WHERE status != 'DISMISSED' ORDER BY createdAt DESC")
    fun observeActive(): Flow<List<SecurityAlertEntity>>

    @Query("SELECT * FROM security_alerts WHERE status != 'DISMISSED' ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<SecurityAlertEntity>>

    @Query("SELECT * FROM security_alerts WHERE packageName = :packageName ORDER BY createdAt DESC")
    fun observeForApp(packageName: String): Flow<List<SecurityAlertEntity>>

    @Query("SELECT COUNT(*) FROM security_alerts WHERE status = 'NEW'")
    fun observeUnreviewedCount(): Flow<Int>

    /** Every alert including dismissed ones, newest first (alert management). */
    @Query("SELECT * FROM security_alerts ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<SecurityAlertEntity>>

    @Query("UPDATE security_alerts SET status = 'REVIEWED', updatedAt = :now WHERE status = 'NEW'")
    suspend fun markAllNewReviewed(now: Long): Int

    @Query("SELECT * FROM security_alerts WHERE createdAt >= :from AND createdAt < :to ORDER BY createdAt DESC, id DESC")
    suspend fun getBetween(from: Long, to: Long): List<SecurityAlertEntity>

    @Query("SELECT * FROM security_alerts WHERE packageName = :packageName AND createdAt >= :from AND createdAt < :to ORDER BY createdAt DESC")
    suspend fun getForAppBetween(packageName: String, from: Long, to: Long): List<SecurityAlertEntity>

    @Query("UPDATE security_alerts SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun updateStatus(id: Long, status: AlertStatus, now: Long): Int

    @Query("DELETE FROM security_alerts")
    suspend fun deleteAll()
}

@Dao
interface SettingsDao {
    @Query("SELECT * FROM monitoring_settings WHERE id = 1")
    fun observe(): Flow<MonitoringSettingsEntity?>

    @Query("SELECT * FROM monitoring_settings WHERE id = 1")
    suspend fun get(): MonitoringSettingsEntity?

    @Upsert
    suspend fun upsert(settings: MonitoringSettingsEntity)

    /** Creates the defaults row if it does not exist yet; never overwrites user choices. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(settings: MonitoringSettingsEntity)

    /** Touches only the scan timestamp so a background scan cannot overwrite a concurrent user change. */
    @Query("UPDATE monitoring_settings SET lastFullScanAt = :at WHERE id = 1")
    suspend fun setLastFullScanAt(at: Long): Int

    /** Reflects whether the network monitor (local VPN) is running; written by the VPN service only. */
    @Query("UPDATE monitoring_settings SET networkMonitoringEnabled = :enabled WHERE id = 1")
    suspend fun setNetworkMonitoring(enabled: Boolean): Int
}

@Dao
interface AuditLogDao {
    @Insert
    suspend fun insert(entry: AuditLogEntity): Long

    @Query("SELECT * FROM audit_log ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AuditLogEntity>>

    @Query("DELETE FROM audit_log WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long)
}

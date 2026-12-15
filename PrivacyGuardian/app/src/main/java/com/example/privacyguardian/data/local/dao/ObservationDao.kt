package com.example.privacyguardian.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.data.local.entities.NetworkAttribution
import com.example.privacyguardian.data.local.entities.NetworkObservationEntity
import com.example.privacyguardian.data.local.entities.VpnSessionEntity
import com.example.privacyguardian.data.local.entities.SensitiveOperationEntity
import kotlinx.coroutines.flow.Flow

/** Foreground time per app over a period, for "most used" lists. */
data class UsageTotal(
    val packageName: String,
    val appLabel: String,
    val foregroundMs: Long,
    val opens: Int,
    val foregroundServiceMs: Long
)

/** A package with one numeric value (timestamp or total). */
data class PackageLong(val packageName: String, val value: Long)

data class NetworkWindowStats(val packageName: String, val connections: Int, val destinations: Int, val bytesOut: Long)

@Dao
interface UsageDao {
    @Upsert
    suspend fun upsert(rows: List<AppUsageEntity>)

    @Insert
    suspend fun insert(rows: List<AppUsageEntity>)

    @Update
    suspend fun update(rows: List<AppUsageEntity>)

    @Query("SELECT * FROM app_usage WHERE periodStart >= :from")
    suspend fun getFrom(from: Long): List<AppUsageEntity>

    @Query("SELECT COUNT(*) FROM app_usage")
    suspend fun count(): Int

    @Query("SELECT * FROM app_usage WHERE packageName = :packageName ORDER BY periodEnd DESC LIMIT :limit")
    fun observeForApp(packageName: String, limit: Int): Flow<List<AppUsageEntity>>

    @Query(
        """
        SELECT u.packageName AS packageName, a.appLabel AS appLabel,
               SUM(u.totalForegroundMs) AS foregroundMs,
               COALESCE(SUM(u.foregroundEventCount), 0) AS opens,
               COALESCE(SUM(u.foregroundServiceMs), 0) AS foregroundServiceMs
        FROM app_usage u JOIN applications a ON a.packageName = u.packageName
        WHERE u.periodStart >= :since AND a.isInstalled = 1
        GROUP BY u.packageName
        HAVING SUM(u.totalForegroundMs) > 0
        ORDER BY foregroundMs DESC
        LIMIT :limit
        """
    )
    fun observeTopForeground(since: Long, limit: Int): Flow<List<UsageTotal>>

    @Query("SELECT * FROM app_usage WHERE packageName = :packageName AND periodStart >= :since ORDER BY periodStart DESC")
    suspend fun getForAppSince(packageName: String, since: Long): List<AppUsageEntity>

    @Query("SELECT MAX(lastTimeUsed) FROM app_usage WHERE packageName = :packageName")
    suspend fun lastTimeUsed(packageName: String): Long?

    @Query("SELECT * FROM app_usage WHERE periodStart = :dayStart")
    suspend fun getForDay(dayStart: Long): List<AppUsageEntity>

    /** Latest recorded foreground use per app before [end]. */
    @Query(
        """
        SELECT packageName AS packageName, MAX(lastTimeUsed) AS value FROM app_usage
        WHERE periodStart < :end AND lastTimeUsed > 0 AND lastTimeUsed <= :end
        GROUP BY packageName
        """
    )
    suspend fun lastUseBefore(end: Long): List<PackageLong>

    @Query("SELECT MIN(periodStart) FROM app_usage")
    suspend fun earliestRecordedPeriod(): Long?

    @Query("DELETE FROM app_usage WHERE periodEnd < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM app_usage")
    suspend fun deleteAll()
}

@Dao
interface SensitiveOperationDao {
    @Insert
    suspend fun insert(rows: List<SensitiveOperationEntity>)

    @Query("SELECT * FROM sensitive_operations WHERE packageName = :packageName ORDER BY observedAt DESC LIMIT :limit")
    fun observeForApp(packageName: String, limit: Int): Flow<List<SensitiveOperationEntity>>

    /** The most recent AppOps mode recorded for every (app, operation) pair. */
    @Query(
        """
        SELECT s.* FROM sensitive_operations s
        JOIN (SELECT MAX(id) AS mid FROM sensitive_operations WHERE source = 'APP_OPS_MODE_CHECK'
              GROUP BY packageName, operation) m ON s.id = m.mid
        """
    )
    suspend fun getLatestModes(): List<SensitiveOperationEntity>

    @Query(
        """
        SELECT s.* FROM sensitive_operations s
        JOIN (SELECT MAX(id) AS mid FROM sensitive_operations
              WHERE source = 'APP_OPS_MODE_CHECK' AND packageName = :packageName
              GROUP BY operation) m ON s.id = m.mid
        """
    )
    fun observeLatestModesForApp(packageName: String): Flow<List<SensitiveOperationEntity>>

    @Query(
        """
        SELECT s.* FROM sensitive_operations s
        JOIN (SELECT MAX(id) AS mid FROM sensitive_operations
              WHERE source = 'APP_OPS_MODE_CHECK' AND packageName = :packageName
              GROUP BY operation) m ON s.id = m.mid
        """
    )
    suspend fun getLatestModesForApp(packageName: String): List<SensitiveOperationEntity>

    /** Mode changes per app in [from, to): rows that have an earlier row for the same (app, op), so first readings do not count. */
    @Query(
        """
        SELECT s.packageName AS packageName, COUNT(*) AS count FROM sensitive_operations s
        WHERE s.observedAt >= :from AND s.observedAt < :to AND s.source = 'APP_OPS_MODE_CHECK'
              AND EXISTS (SELECT 1 FROM sensitive_operations e
                          WHERE e.packageName = s.packageName AND e.operation = s.operation AND e.id < s.id)
        GROUP BY s.packageName
        """
    )
    suspend fun countModeChanges(from: Long, to: Long): List<PackageCount>

    /** Deletes old observations but keeps the latest mode of each (app, operation) as the comparison baseline. */
    @Query(
        """
        DELETE FROM sensitive_operations WHERE observedAt < :before AND id NOT IN
            (SELECT MAX(id) FROM sensitive_operations GROUP BY packageName, operation)
        """
    )
    suspend fun deleteOlderThanKeepingLatest(before: Long)

    @Query("DELETE FROM sensitive_operations WHERE observedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM sensitive_operations")
    suspend fun deleteAll()
}

@Dao
interface NetworkObservationDao {
    @Insert
    suspend fun insert(rows: List<NetworkObservationEntity>)

    @Query("SELECT * FROM network_observations ORDER BY startedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<NetworkObservationEntity>>

    @Query("SELECT * FROM network_observations WHERE packageName = :packageName ORDER BY startedAt DESC LIMIT :limit")
    fun observeForApp(packageName: String, limit: Int): Flow<List<NetworkObservationEntity>>

    @Query("SELECT COUNT(*) FROM network_observations WHERE startedAt >= :since")
    fun observeCountSince(since: Long): Flow<Int>

    /** Per-app connection metadata in [from, to); only exactly attributed connections count. */
    @Query(
        """
        SELECT packageName AS packageName, COUNT(*) AS connections,
               COUNT(DISTINCT destinationAddress) AS destinations, SUM(bytesOut) AS bytesOut
        FROM network_observations
        WHERE startedAt >= :from AND startedAt < :to AND packageName IS NOT NULL AND attribution = 'EXACT_UID'
              AND COALESCE(destinationPort, 0) != 53
        GROUP BY packageName
        """
    )
    suspend fun windowStats(from: Long, to: Long): List<NetworkWindowStats>

    @Query("DELETE FROM network_observations WHERE startedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM network_observations")
    suspend fun deleteAll()

    /** One app's exactly attributed connections in [from, to). */
    @Query(
        """
        SELECT :packageName AS packageName, COUNT(*) AS connections,
               COUNT(DISTINCT destinationAddress) AS destinations, COALESCE(SUM(bytesOut), 0) AS bytesOut
        FROM network_observations
        WHERE packageName = :packageName AND attribution = 'EXACT_UID' AND startedAt >= :from AND startedAt < :to
              AND COALESCE(destinationPort, 0) != 53
        """
    )
    suspend fun appStats(packageName: String, from: Long, to: Long): NetworkWindowStats

    /** Busiest destinations of one app (by bytes), with one stored (encrypted) DNS name per address. */
    @Query(
        """
        SELECT destinationAddress AS address, MAX(dnsName) AS encryptedDnsName, COUNT(*) AS connections,
               COALESCE(SUM(bytesOut), 0) AS bytesOut, COALESCE(SUM(bytesIn), 0) AS bytesIn
        FROM network_observations
        WHERE packageName = :packageName AND attribution = 'EXACT_UID' AND startedAt >= :from AND startedAt < :to
              AND COALESCE(destinationPort, 0) != 53
        GROUP BY destinationAddress ORDER BY SUM(bytesOut + bytesIn) DESC, COUNT(*) DESC LIMIT :limit
        """
    )
    suspend fun topDestinations(packageName: String, from: Long, to: Long, limit: Int): List<DestinationTotal>

    @Query("SELECT attribution AS attribution, COUNT(*) AS count FROM network_observations WHERE startedAt >= :from AND startedAt < :to GROUP BY attribution")
    suspend fun attributionCountsBetween(from: Long, to: Long): List<AttributionCount>

    /** Connections per attribution level since [since] (device-wide overview). */
    @Query("SELECT attribution AS attribution, COUNT(*) AS count FROM network_observations WHERE startedAt >= :since GROUP BY attribution")
    fun observeAttributionCounts(since: Long): Flow<List<AttributionCount>>
}

data class DestinationTotal(val address: String, val encryptedDnsName: String?, val connections: Int, val bytesOut: Long, val bytesIn: Long)

data class AttributionCount(val attribution: NetworkAttribution, val count: Int)

@Dao
interface VpnSessionDao {
    @Insert
    suspend fun insert(session: VpnSessionEntity): Long

    @Query("UPDATE vpn_sessions SET lastSeenAt = :at WHERE id = :id AND endedAt IS NULL")
    suspend fun heartbeat(id: Long, at: Long)

    @Query("UPDATE vpn_sessions SET endedAt = :at, lastSeenAt = :at, endReason = :reason WHERE id = :id AND endedAt IS NULL")
    suspend fun end(id: Long, at: Long, reason: String)

    /** Sessions left open by a process that died: they ended at their last heartbeat. */
    @Query("UPDATE vpn_sessions SET endedAt = lastSeenAt, endReason = 'PROCESS_ENDED' WHERE endedAt IS NULL AND id != :exceptId")
    suspend fun closeDangling(exceptId: Long = -1): Int

    /** Sessions that overlap [from, to). */
    @Query("SELECT * FROM vpn_sessions WHERE startedAt < :to AND COALESCE(endedAt, lastSeenAt) >= :from ORDER BY startedAt")
    suspend fun overlapping(from: Long, to: Long): List<VpnSessionEntity>

    @Query("SELECT * FROM vpn_sessions ORDER BY startedAt DESC LIMIT 1")
    fun observeLatest(): Flow<VpnSessionEntity?>

    @Query("DELETE FROM vpn_sessions WHERE endedAt IS NOT NULL AND endedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM vpn_sessions WHERE endedAt IS NOT NULL")
    suspend fun deleteEnded()
}

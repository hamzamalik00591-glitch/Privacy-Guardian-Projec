package com.example.privacyguardian.data.repository

import com.example.privacyguardian.data.local.dao.AttributionCount
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.NetworkObservationEntity
import com.example.privacyguardian.data.local.entities.VpnSessionEntity
import com.example.privacyguardian.security.encryption.KeystoreCipher
import com.example.privacyguardian.services.vpn.CoveragePeriod
import com.example.privacyguardian.services.vpn.FlowAttribution
import com.example.privacyguardian.services.vpn.FlowRecord
import com.example.privacyguardian.services.vpn.VpnCoverage
import com.example.privacyguardian.services.vpn.packet.Proto
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** A destination of one app, with its DNS name decrypted for display. */
data class DestinationSummary(val address: String, val dnsName: String?, val connections: Int, val bytesOut: Long, val bytesIn: Long)

/** Storage for the network monitor: sessions (coverage) and per-connection metadata. */
@Singleton
class NetworkMonitorRepository @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val cipher: KeystoreCipher
) {
    private val sessions get() = database.vpnSessionDao()
    private val observations get() = database.networkObservationDao()

    /** Starts a session record; sessions left open by a killed process are closed at their last heartbeat first. */
    suspend fun startSession(now: Long): Long {
        sessions.closeDangling()
        return sessions.insert(VpnSessionEntity(startedAt = now, lastSeenAt = now, endedAt = null, endReason = null))
    }

    suspend fun heartbeat(sessionId: Long, now: Long) = sessions.heartbeat(sessionId, now)

    suspend fun endSession(sessionId: Long, now: Long, reason: String) = sessions.end(sessionId, now, reason)

    suspend fun closeDanglingSessions(exceptId: Long) = sessions.closeDangling(exceptId)

    suspend fun setMonitoringFlag(enabled: Boolean) = database.settingsDao().setNetworkMonitoring(enabled)

    /**
     * Stores finished connections. The DNS name is encrypted with the Keystore key; if the Keystore is not
     * available the name is dropped rather than stored in plain text.
     */
    suspend fun saveFlows(records: List<FlowRecord>, packagesForUid: (Int) -> List<String>): Int {
        if (records.isEmpty()) return 0
        val known = database.applicationDao().getAll().mapTo(HashSet()) { it.packageName }
        val uidCache = HashMap<Int, List<String>>()
        // One ciphertext per name per batch (Keystore operations are comparatively slow).
        val nameCache = HashMap<String, String?>()
        val rows = records.map { r ->
            val packages = r.uid?.takeIf { it >= 0 }?.let { uid -> uidCache.getOrPut(uid) { packagesForUid(uid) } }.orEmpty()
            val attribution = FlowAttribution.resolve(r.uid, packages, known)
            NetworkObservationEntity(
                packageName = attribution.packageName,
                attribution = attribution.level,
                protocol = if (r.key.protocol == Proto.TCP) "TCP" else "UDP",
                destinationAddress = r.key.dstIp,
                destinationPort = r.key.dstPort,
                dnsName = r.dnsName?.let { name -> nameCache.getOrPut(name) { cipher.encrypt(name) } },
                bytesOut = r.bytesOut,
                bytesIn = r.bytesIn,
                startedAt = r.startedAt,
                endedAt = r.endedAt,
                provenance = DataProvenance.OBSERVED
            )
        }
        observations.insert(rows)
        return rows.size
    }

    /** Monitoring periods overlapping [from, to). */
    suspend fun periods(from: Long, to: Long): List<CoveragePeriod> =
        sessions.overlapping(from, to).map { CoveragePeriod(it.startedAt, it.endedAt ?: it.lastSeenAt) }

    /** True when the monitor ran for the whole of [from, to). */
    suspend fun isCovered(from: Long, to: Long): Boolean = VpnCoverage.covers(periods(from, to), from, to)

    suspend fun coverageFraction(from: Long, to: Long): Float = VpnCoverage.fraction(periods(from, to), from, to)

    suspend fun topDestinations(packageName: String, from: Long, to: Long, limit: Int): List<DestinationSummary> =
        observations.topDestinations(packageName, from, to, limit).map {
            DestinationSummary(it.address, it.encryptedDnsName?.let { e -> cipher.decrypt(e) }, it.connections, it.bytesOut, it.bytesIn)
        }

    suspend fun appStats(packageName: String, from: Long, to: Long) = observations.appStats(packageName, from, to)

    fun observeLatestSession(): Flow<VpnSessionEntity?> = sessions.observeLatest()

    fun observeAttributionCounts(since: Long): Flow<List<AttributionCount>> = observations.observeAttributionCounts(since)

    suspend fun applyRetention(before: Long) {
        observations.deleteOlderThan(before)
        sessions.deleteOlderThan(before)
    }
}

package com.example.privacyguardian.services.vpn

import com.example.privacyguardian.data.local.entities.NetworkAttribution

/** Identifies one relayed connection (IPv4 5-tuple as seen from the app). */
data class FlowKey(val protocol: Int, val srcIp: String, val srcPort: Int, val dstIp: String, val dstPort: Int)

/** Metadata of one connection. Byte counts are payload bytes (application data), not packet headers. */
data class FlowRecord(
    val key: FlowKey,
    /** Owner UID from ConnectivityManager.getConnectionOwnerUid, null when Android could not tell. */
    val uid: Int?,
    val startedAt: Long,
    val dnsName: String?,
    val bytesOut: Long,
    val bytesIn: Long,
    val endedAt: Long?
)

/**
 * Thread-safe ledger of open and finished connections. The relay thread reports opens, byte counts and
 * closes; the service drains finished records into the database. Pure Kotlin (JVM-tested).
 */
class FlowRecorder(private val maxFinished: Int = 20_000) {
    private val open = HashMap<FlowKey, FlowRecord>()
    private val finished = ArrayList<FlowRecord>()
    /** Records dropped because the database writer fell behind (reported, never hidden). */
    var dropped: Long = 0
        private set

    @Synchronized
    fun open(key: FlowKey, uid: Int?, dnsName: String?, now: Long) {
        if (key !in open) open[key] = FlowRecord(key, uid, now, dnsName, 0, 0, null)
    }

    @Synchronized
    fun addOut(key: FlowKey, bytes: Int) {
        open[key]?.let { open[key] = it.copy(bytesOut = it.bytesOut + bytes) }
    }

    @Synchronized
    fun addIn(key: FlowKey, bytes: Int) {
        open[key]?.let { open[key] = it.copy(bytesIn = it.bytesIn + bytes) }
    }

    @Synchronized
    fun close(key: FlowKey, now: Long) {
        val r = open.remove(key) ?: return
        if (finished.size >= maxFinished) {
            dropped++; return
        }
        finished += r.copy(endedAt = now)
    }

    /** Closes every open connection (monitor stopping). */
    @Synchronized
    fun closeAll(now: Long) {
        open.keys.toList().forEach { close(it, now) }
    }

    @Synchronized
    fun drainFinished(): List<FlowRecord> {
        val out = ArrayList(finished)
        finished.clear()
        return out
    }

    @Synchronized
    fun openCount(): Int = open.size
}

/** Remembers which name each IPv4 address was returned for, from DNS answers relayed by the VPN. */
class DnsCache(private val capacity: Int = 4096) {
    private val map = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > capacity
    }

    @Synchronized
    fun put(address: String, name: String) {
        map[address] = name
    }

    @Synchronized
    fun nameFor(address: String): String? = map[address]
}

/** How a finished flow is stored: which app (if any) and how reliably it is attributed. */
data class Attribution(val packageName: String?, val level: NetworkAttribution)

object FlowAttribution {
    /**
     * @param uid owner UID reported by Android, or null (API < 29 or lookup failed).
     * @param packagesForUid packages sharing [uid] (PackageManager.getPackagesForUid).
     * @param knownPackages packages in Privacy Guardian's database (the foreign key target).
     */
    fun resolve(uid: Int?, packagesForUid: List<String>, knownPackages: Set<String>): Attribution = when {
        uid == null || uid < 0 -> Attribution(null, NetworkAttribution.DEVICE_WIDE)
        packagesForUid.size == 1 && packagesForUid[0] in knownPackages -> Attribution(packagesForUid[0], NetworkAttribution.EXACT_UID)
        // A shared UID (several packages) or a system component Privacy Guardian does not list: the UID is
        // known, but no single app can be named.
        else -> Attribution(null, NetworkAttribution.PARTIAL)
    }
}

/** A monitoring period: [start, end], end = endedAt or the last heartbeat. */
data class CoveragePeriod(val start: Long, val end: Long)

object VpnCoverage {
    /** Heartbeats are written every 30 s; a gap up to this long between periods still counts as continuous. */
    const val TOLERANCE_MS = 2 * 60_000L

    /** True when the periods cover all of [from, to) (allowing [TOLERANCE_MS] gaps and edges). */
    fun covers(periods: List<CoveragePeriod>, from: Long, to: Long): Boolean {
        var reached = from
        for (p in periods.sortedBy { it.start }) {
            if (p.start > reached + TOLERANCE_MS) return false
            if (p.end > reached) reached = p.end
            if (reached + TOLERANCE_MS >= to) return true
        }
        return reached + TOLERANCE_MS >= to
    }

    /** Fraction (0..1) of [from, to) covered by the periods. */
    fun fraction(periods: List<CoveragePeriod>, from: Long, to: Long): Float {
        if (to <= from) return 0f
        var covered = 0L
        var cursor = from
        for (p in periods.sortedBy { it.start }) {
            val s = maxOf(p.start, cursor)
            val e = minOf(p.end, to)
            if (e > s) {
                covered += e - s; cursor = e
            }
        }
        return (covered.toFloat() / (to - from)).coerceIn(0f, 1f)
    }
}

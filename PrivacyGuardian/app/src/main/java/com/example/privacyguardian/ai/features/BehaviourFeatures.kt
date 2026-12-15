package com.example.privacyguardian.ai.features

/**
 * Feature schema v1: one vector per app per completed local day. The order is fixed because the
 * Phase 6 autoencoder (12 inputs) depends on it. A null value means "unavailable on this device or in
 * this build" (e.g. network features while the VPN module does not exist); it is never replaced by 0.
 */
enum class BehaviourFeature(
    val label: String,
    val unit: String,
    /** Used by the statistical deviation check. Context features are kept for the ML model only. */
    val scored: Boolean,
    /** Smallest standard deviation used for z-scores, so a perfectly constant baseline cannot explode. */
    val stdFloor: Float,
    /** Smallest absolute increase that can count as unusual, so tiny changes never alert. */
    val minDelta: Float
) {
    FOREGROUND_MINUTES("Time on screen", "min", scored = true, stdFloor = 5f, minDelta = 30f),
    LAUNCHES("Opens", "", scored = true, stdFloor = 2f, minDelta = 10f),
    FOREGROUND_SERVICE_MINUTES("Background (foreground service) time", "min", scored = true, stdFloor = 5f, minDelta = 30f),
    HOURS_SINCE_LAST_USE("Hours since last use", "h", scored = false, stdFloor = 6f, minDelta = 24f),
    GRANTED_DANGEROUS_PERMISSIONS("Granted runtime permissions", "", scored = true, stdFloor = 0.5f, minDelta = 1f),
    PERMISSION_CHANGES("Permission changes", "", scored = true, stdFloor = 0.5f, minDelta = 1f),
    APPOPS_MODE_CHANGES("Special-access / location setting changes", "", scored = true, stdFloor = 0.5f, minDelta = 1f),
    NETWORK_CONNECTIONS("Network connections", "", scored = true, stdFloor = 5f, minDelta = 50f),
    DISTINCT_DESTINATIONS("Distinct network destinations", "", scored = true, stdFloor = 2f, minDelta = 10f),
    KILOBYTES_OUT("Data sent", "KB", scored = true, stdFloor = 100f, minDelta = 1024f),
    VERSION_CHANGED("App updated that day", "", scored = false, stdFloor = 0.5f, minDelta = 1f),
    PRIOR_ANOMALIES("Unusual days in the previous 30", "", scored = false, stdFloor = 0.5f, minDelta = 1f);

    companion object {
        const val SCHEMA_VERSION = 1
        /** Cap for HOURS_SINCE_LAST_USE when no use is recorded (30 days). */
        const val MAX_HOURS_SINCE_USE = 720f
    }
}

/** Everything needed to build one vector. All counts are for [windowStart, windowEnd) unless noted. */
data class FeatureInputs(
    val windowStart: Long,
    val windowEnd: Long,
    val foregroundMs: Long,
    val launches: Int,
    /** Null before Android 10, where foreground-service events do not exist. */
    val foregroundServiceMs: Long?,
    /** Latest known use at or before windowEnd; null if none recorded. */
    val lastUseAtOrBefore: Long?,
    /** Granted, applicable runtime permissions (state at extraction time). */
    val grantedDangerous: Int,
    val permissionChanges: Int,
    /** Null when App operations monitoring is off. */
    val appOpsModeChanges: Int?,
    /** All three null when network monitoring is not active. */
    val networkConnections: Int?,
    val distinctDestinations: Int?,
    val bytesOut: Long?,
    val versionChanged: Boolean,
    val priorAnomalies: Int
)

object BehaviourFeatures {

    /** Builds the vector in [BehaviourFeature] order. Pure function. */
    fun build(input: FeatureInputs): List<Float?> {
        val hoursSinceUse = input.lastUseAtOrBefore
            ?.let { ((input.windowEnd - it).coerceAtLeast(0) / 3_600_000f).coerceAtMost(BehaviourFeature.MAX_HOURS_SINCE_USE) }
            ?: BehaviourFeature.MAX_HOURS_SINCE_USE
        return listOf(
            input.foregroundMs / 60_000f,
            input.launches.toFloat(),
            input.foregroundServiceMs?.let { it / 60_000f },
            hoursSinceUse,
            input.grantedDangerous.toFloat(),
            input.permissionChanges.toFloat(),
            input.appOpsModeChanges?.toFloat(),
            input.networkConnections?.toFloat(),
            input.distinctDestinations?.toFloat(),
            input.bytesOut?.let { it / 1024f },
            if (input.versionChanged) 1f else 0f,
            input.priorAnomalies.toFloat()
        ).also { check(it.size == BehaviourFeature.entries.size) }
    }
}

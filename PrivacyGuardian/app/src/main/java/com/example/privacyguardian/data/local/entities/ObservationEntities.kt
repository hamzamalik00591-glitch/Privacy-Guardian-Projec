package com.example.privacyguardian.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Usage snapshot from UsageStatsManager for one app and one interval. */
@Entity(
    tableName = "app_usage",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["packageName", "periodStart", "periodEnd"], unique = true),
        Index("periodEnd")
    ]
)
data class AppUsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val periodStart: Long,
    val periodEnd: Long,
    val totalForegroundMs: Long,
    /** UsageStats.lastTimeUsed; 0 when Android reported none. */
    val lastTimeUsed: Long,
    /** Number of ACTIVITY_RESUMED events in the interval, null if events were not queried. */
    val foregroundEventCount: Int?,
    /** API 29+: UsageStats.totalTimeForegroundServiceUsed; null when not available. */
    val foregroundServiceMs: Long?,
    val provenance: DataProvenance,
    val collectedAt: Long
)

/** A sensitive-operation observation. Only stored when the source reliably identifies the app. */
@Entity(
    tableName = "sensitive_operations",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("packageName"), Index("observedAt")]
)
data class SensitiveOperationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    /** AppOps op string, e.g. "android:camera". */
    val operation: String,
    /** AppOps mode (MODE_ALLOWED, MODE_IGNORED, MODE_FOREGROUND...) when source is APP_OPS_MODE_CHECK. */
    val mode: Int?,
    /** Time of the access if Android exposed one, otherwise null (never fabricated). */
    val accessTime: Long?,
    val source: OperationSource,
    val provenance: DataProvenance,
    val observedAt: Long
)

/** Network metadata captured by the optional local VPN. Never payload content. */
@Entity(
    tableName = "network_observations",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.SET_NULL
    )],
    indices = [Index("packageName"), Index("startedAt"), Index("destinationAddress")]
)
data class NetworkObservationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Null when the connection could not be attributed to an app. */
    val packageName: String?,
    val attribution: NetworkAttribution,
    val protocol: String,
    val destinationAddress: String,
    val destinationPort: Int?,
    /**
     * DNS name seen for this destination (or the queried name for DNS lookups), encrypted with the Keystore
     * key (Base64), because names reveal browsing. Null when no DNS answer was observed.
     */
    val dnsName: String?,
    val bytesOut: Long,
    val bytesIn: Long,
    val startedAt: Long,
    val endedAt: Long?,
    val provenance: DataProvenance
)

/**
 * One period during which the user-started network monitor (local VPN) ran (schema v3, Phase 9).
 * Network features are used only for days fully inside such periods, so a day without monitoring
 * is "unavailable", never "no traffic".
 */
@Entity(tableName = "vpn_sessions", indices = [Index("startedAt")])
data class VpnSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    /** Heartbeat written while running; the effective end of a session that was killed without notice. */
    val lastSeenAt: Long,
    val endedAt: Long?,
    /** USER_STOPPED, REVOKED, ERROR, PROCESS_ENDED. */
    val endReason: String?
)

package com.example.privacyguardian.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row per package ever seen. Uninstalled apps are kept with [isInstalled] = false
 * so their permission and risk history survives.
 */
@Entity(
    tableName = "applications",
    indices = [Index("isMonitored"), Index("isInstalled")]
)
data class ApplicationEntity(
    @PrimaryKey val packageName: String,
    val appLabel: String,
    val uid: Int,
    val versionName: String?,
    val versionCode: Long,
    val targetSdk: Int,
    val minSdk: Int?,
    val isSystemApp: Boolean,
    val installerPackage: String?,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    val isInstalled: Boolean = true,
    val isMonitored: Boolean = false,
    val firstSeenAt: Long,
    val lastScannedAt: Long,
    /**
     * UsageStats.lastTimeUsed over Android's long-term usage history (schema v2).
     * null = never checked (no Usage Access yet); 0 = Android recorded no use in that history.
     */
    val lastUsedAt: Long? = null
)

/** Install / update / removal history (Feature 1). */
@Entity(
    tableName = "app_version_history",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("packageName"), Index("observedAt")]
)
data class AppVersionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val eventType: VersionEventType,
    val versionName: String?,
    val versionCode: Long,
    val previousVersionCode: Long?,
    val observedAt: Long
)

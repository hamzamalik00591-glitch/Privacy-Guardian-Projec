package com.example.privacyguardian.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "security_alerts",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index("packageName"),
        Index("createdAt"),
        Index("status"),
        // Prevents repeated alerts for the same underlying event.
        Index(value = ["dedupKey"], unique = true)
    ]
)
data class SecurityAlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String?,
    val appLabel: String?,
    val category: AlertCategory,
    val severity: AlertSeverity,
    val title: String,
    val evidenceSummary: String,
    val explanation: String,
    val recommendedAction: String,
    val status: AlertStatus = AlertStatus.NEW,
    val dedupKey: String,
    val createdAt: Long,
    val updatedAt: Long
)

/** Singleton settings row (id is always 1). */
@Entity(tableName = "monitoring_settings")
data class MonitoringSettingsEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val globalMonitoringEnabled: Boolean = true,
    val permissionMonitoringEnabled: Boolean = true,
    val usageMonitoringEnabled: Boolean = true,
    val appOpsMonitoringEnabled: Boolean = true,
    val networkMonitoringEnabled: Boolean = false,
    val notifyNewApps: Boolean = true,
    val autoMonitorNewApps: Boolean = false,
    val inactivityThresholdDays: Int = 7,
    val dataRetentionDays: Int = 90,
    val onDeviceAiEnabled: Boolean = true,
    val cloudAiEnabled: Boolean = false,
    /** Time the user accepted the cloud-AI disclosure, null if never. */
    val cloudAiConsentAt: Long? = null,
    val onboardingCompleted: Boolean = false,
    val lastFullScanAt: Long? = null,
    val updatedAt: Long = 0
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}

@Entity(tableName = "audit_log", indices = [Index("timestamp")])
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val actor: AuditActor,
    val action: String,
    val targetPackage: String?,
    /** Details encrypted with the Android Keystore AES-GCM key (Base64 of IV + ciphertext). */
    val encryptedDetails: String?,
    val timestamp: Long
)

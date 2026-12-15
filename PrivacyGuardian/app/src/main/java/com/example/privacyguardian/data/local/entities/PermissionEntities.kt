package com.example.privacyguardian.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Catalogue of permission names we have seen, with classification metadata. */
@Entity(tableName = "permissions", indices = [Index("category")])
data class PermissionEntity(
    @PrimaryKey val permissionName: String,
    val category: PermissionCategory,
    /** PermissionInfo protection level is "dangerous" (runtime permission). */
    val isDangerous: Boolean,
    val protectionLevel: Int,
    /** First API level on which the permission exists, if known. */
    val minApiLevel: Int?,
    val label: String?
)

/**
 * Current state of one permission for one app.
 * declared  = listed in the app manifest (PackageInfo.requestedPermissions)
 * granted   = REQUESTED_PERMISSION_GRANTED flag currently set by Android
 * These are NOT access events; see SensitiveOperationEntity for operations.
 */
@Entity(
    tableName = "app_permissions",
    foreignKeys = [
        ForeignKey(
            entity = ApplicationEntity::class,
            parentColumns = ["packageName"],
            childColumns = ["packageName"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = PermissionEntity::class,
            parentColumns = ["permissionName"],
            childColumns = ["permissionName"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["packageName", "permissionName"], unique = true),
        Index("permissionName")
    ]
)
data class AppPermissionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val permissionName: String,
    val isDeclared: Boolean,
    val isGranted: Boolean,
    /** False if the permission does not exist on this device's API level. */
    val isApplicable: Boolean,
    /** Raw PackageInfo.requestedPermissionsFlags value, kept for later analysis. */
    val requestFlags: Int,
    val firstObservedAt: Long,
    val lastObservedAt: Long,
    val lastChangedAt: Long
)

/** Append-only log of detected permission changes. Never deleted on app update. */
@Entity(
    tableName = "permission_history",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("packageName"), Index("detectedAt")]
)
data class PermissionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val permissionName: String,
    val changeType: PermissionChangeType,
    val previousDeclared: Boolean?,
    val newDeclared: Boolean,
    val previousGranted: Boolean?,
    val newGranted: Boolean,
    val appVersionCode: Long,
    val detectedAt: Long
)

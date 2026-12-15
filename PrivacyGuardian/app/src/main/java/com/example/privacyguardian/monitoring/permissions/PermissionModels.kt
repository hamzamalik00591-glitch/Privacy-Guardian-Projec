package com.example.privacyguardian.monitoring.permissions

/** One entry of PackageInfo.requestedPermissions with its flags, exactly as Android reported it. */
data class RequestedPermission(
    val name: String,
    /** REQUESTED_PERMISSION_GRANTED flag. For special-access permissions this is not the user's setting. */
    val granted: Boolean,
    /** Raw PackageInfo.requestedPermissionsFlags value. */
    val flags: Int
)

/** How the device defines a permission (PackageManager.getPermissionInfo). */
data class PermissionDefinition(
    val name: String,
    /** Base protection level is "dangerous", i.e. a runtime permission the user grants. */
    val isDangerous: Boolean,
    val protectionLevel: Int,
    val label: String?
)

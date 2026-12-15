package com.example.privacyguardian.domain.model

/** Honest status of a capability, shown in the UI exactly as computed. */
enum class FeatureStatus {
    /** Supported and enabled / granted. */
    AVAILABLE,
    /** Supported, but the user has not granted the required access yet. */
    NEEDS_USER_ACTION,
    /** Supported, but the user switched it off in Privacy Guardian. */
    DISABLED_BY_USER,
    /** Not possible on this device or Android version. */
    NOT_SUPPORTED,
    /** Not implemented in this build of Privacy Guardian yet. */
    NOT_IMPLEMENTED
}

data class CapabilityItem(
    val title: String,
    val status: FeatureStatus,
    val detail: String
)

data class DeviceCapabilities(
    val sdkInt: Int,
    val androidRelease: String,
    val usageAccess: CapabilityItem,
    val notifications: CapabilityItem,
    val packageVisibility: CapabilityItem,
    val appOps: CapabilityItem,
    val vpnMonitoring: CapabilityItem,
    val onDeviceGenAi: CapabilityItem,
    val litertModel: CapabilityItem
) {
    val all: List<CapabilityItem>
        get() = listOf(usageAccess, notifications, packageVisibility, appOps, vpnMonitoring, onDeviceGenAi, litertModel)
}

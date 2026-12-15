package com.example.privacyguardian.monitoring.permissions

import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.data.local.entities.PermissionChangeType

/** How much a permission matters for privacy when an app holds it. Used for alerts and ordering. */
enum class Sensitivity { NONE, LOW, MEDIUM, HIGH }

/** Static facts about a well-known Android permission (from the Android permission documentation). */
data class KnownPermission(
    val name: String,
    val label: String,
    val category: PermissionCategory,
    val sensitivity: Sensitivity,
    /** First Android API level that defines the permission. */
    val minApi: Int? = null
)

/**
 * Classification of platform permissions. Android 10+ no longer exposes reliable permission groups
 * to apps, so categories come from this table; unknown permissions fall back to PermissionInfo's
 * protection level ("dangerous" = runtime permission).
 */
object PermissionCatalog {
    private const val P = "android.permission."

    private val table: Map<String, KnownPermission> = listOf(
        // Camera / microphone
        k("CAMERA", "Camera", PermissionCategory.CAMERA, Sensitivity.MEDIUM),
        k("RECORD_AUDIO", "Microphone", PermissionCategory.MICROPHONE, Sensitivity.MEDIUM),
        // Location
        k("ACCESS_FINE_LOCATION", "Precise location", PermissionCategory.LOCATION, Sensitivity.MEDIUM),
        k("ACCESS_COARSE_LOCATION", "Approximate location", PermissionCategory.LOCATION, Sensitivity.MEDIUM),
        k("ACCESS_BACKGROUND_LOCATION", "Location all the time", PermissionCategory.BACKGROUND_LOCATION, Sensitivity.HIGH, 29),
        // Contacts
        k("READ_CONTACTS", "Read contacts", PermissionCategory.CONTACTS, Sensitivity.MEDIUM),
        k("WRITE_CONTACTS", "Change contacts", PermissionCategory.CONTACTS, Sensitivity.MEDIUM),
        k("GET_ACCOUNTS", "Find accounts on device", PermissionCategory.CONTACTS, Sensitivity.LOW),
        // Phone
        k("READ_PHONE_STATE", "Read phone status and identity", PermissionCategory.PHONE, Sensitivity.MEDIUM),
        k("READ_PHONE_NUMBERS", "Read phone numbers", PermissionCategory.PHONE, Sensitivity.MEDIUM, 26),
        k("CALL_PHONE", "Make phone calls", PermissionCategory.PHONE, Sensitivity.MEDIUM),
        k("ANSWER_PHONE_CALLS", "Answer phone calls", PermissionCategory.PHONE, Sensitivity.MEDIUM, 26),
        k("READ_CALL_LOG", "Read call history", PermissionCategory.PHONE, Sensitivity.HIGH),
        k("WRITE_CALL_LOG", "Change call history", PermissionCategory.PHONE, Sensitivity.MEDIUM),
        k("PROCESS_OUTGOING_CALLS", "Redirect outgoing calls", PermissionCategory.PHONE, Sensitivity.HIGH),
        k("ADD_VOICEMAIL", "Add voicemail", PermissionCategory.PHONE, Sensitivity.LOW),
        k("USE_SIP", "Use internet calling (SIP)", PermissionCategory.PHONE, Sensitivity.LOW),
        k("ACCEPT_HANDOVER", "Continue a call from another app", PermissionCategory.PHONE, Sensitivity.LOW, 28),
        // SMS
        k("SEND_SMS", "Send text messages", PermissionCategory.SMS, Sensitivity.HIGH),
        k("RECEIVE_SMS", "Receive text messages", PermissionCategory.SMS, Sensitivity.HIGH),
        k("READ_SMS", "Read text messages", PermissionCategory.SMS, Sensitivity.HIGH),
        k("RECEIVE_MMS", "Receive MMS messages", PermissionCategory.SMS, Sensitivity.MEDIUM),
        k("RECEIVE_WAP_PUSH", "Receive WAP push messages", PermissionCategory.SMS, Sensitivity.MEDIUM),
        // Calendar
        k("READ_CALENDAR", "Read calendar", PermissionCategory.CALENDAR, Sensitivity.LOW),
        k("WRITE_CALENDAR", "Change calendar", PermissionCategory.CALENDAR, Sensitivity.LOW),
        // Nearby devices
        k("BLUETOOTH_SCAN", "Find nearby Bluetooth devices", PermissionCategory.NEARBY_DEVICES, Sensitivity.LOW, 31),
        k("BLUETOOTH_CONNECT", "Connect to paired Bluetooth devices", PermissionCategory.NEARBY_DEVICES, Sensitivity.LOW, 31),
        k("BLUETOOTH_ADVERTISE", "Advertise to nearby Bluetooth devices", PermissionCategory.NEARBY_DEVICES, Sensitivity.LOW, 31),
        k("NEARBY_WIFI_DEVICES", "Find nearby Wi-Fi devices", PermissionCategory.NEARBY_DEVICES, Sensitivity.LOW, 33),
        k("UWB_RANGING", "Measure distance to nearby UWB devices", PermissionCategory.NEARBY_DEVICES, Sensitivity.LOW, 31),
        k("ACCESS_LOCAL_NETWORK", "Access devices on the local network", PermissionCategory.NEARBY_DEVICES, Sensitivity.LOW),
        // Files and media
        k("READ_EXTERNAL_STORAGE", "Read shared storage", PermissionCategory.FILES_AND_MEDIA, Sensitivity.MEDIUM),
        k("WRITE_EXTERNAL_STORAGE", "Write shared storage", PermissionCategory.FILES_AND_MEDIA, Sensitivity.LOW),
        k("READ_MEDIA_IMAGES", "Read photos", PermissionCategory.FILES_AND_MEDIA, Sensitivity.MEDIUM, 33),
        k("READ_MEDIA_VIDEO", "Read videos", PermissionCategory.FILES_AND_MEDIA, Sensitivity.MEDIUM, 33),
        k("READ_MEDIA_AUDIO", "Read music and audio", PermissionCategory.FILES_AND_MEDIA, Sensitivity.LOW, 33),
        k("READ_MEDIA_VISUAL_USER_SELECTED", "Read photos and videos you select", PermissionCategory.FILES_AND_MEDIA, Sensitivity.LOW, 34),
        k("ACCESS_MEDIA_LOCATION", "Read locations stored in photos", PermissionCategory.FILES_AND_MEDIA, Sensitivity.MEDIUM, 29),
        // Notifications, sensors, activity
        k("POST_NOTIFICATIONS", "Show notifications", PermissionCategory.NOTIFICATIONS, Sensitivity.NONE, 33),
        k("BODY_SENSORS", "Body sensors (heart rate)", PermissionCategory.BODY_SENSORS, Sensitivity.MEDIUM),
        k("BODY_SENSORS_BACKGROUND", "Body sensors in the background", PermissionCategory.BODY_SENSORS, Sensitivity.HIGH, 33),
        k("ACTIVITY_RECOGNITION", "Physical activity", PermissionCategory.ACTIVITY_RECOGNITION, Sensitivity.LOW, 29),
        // Network (install-time)
        k("INTERNET", "Full network access", PermissionCategory.NETWORK, Sensitivity.NONE),
        k("ACCESS_NETWORK_STATE", "View network connections", PermissionCategory.NETWORK, Sensitivity.NONE),
        k("ACCESS_WIFI_STATE", "View Wi-Fi connections", PermissionCategory.NETWORK, Sensitivity.NONE),
        k("CHANGE_WIFI_STATE", "Change Wi-Fi connectivity", PermissionCategory.NETWORK, Sensitivity.NONE),
        k("CHANGE_NETWORK_STATE", "Change network connectivity", PermissionCategory.NETWORK, Sensitivity.NONE),
        // Special access: granted by the user on a dedicated Settings page, not via a runtime prompt.
        k("SYSTEM_ALERT_WINDOW", "Display over other apps", PermissionCategory.SPECIAL_ACCESS, Sensitivity.HIGH),
        k("MANAGE_EXTERNAL_STORAGE", "All files access", PermissionCategory.SPECIAL_ACCESS, Sensitivity.HIGH, 30),
        k("REQUEST_INSTALL_PACKAGES", "Install unknown apps", PermissionCategory.SPECIAL_ACCESS, Sensitivity.HIGH, 26),
        k("PACKAGE_USAGE_STATS", "Usage access", PermissionCategory.SPECIAL_ACCESS, Sensitivity.MEDIUM),
        k("WRITE_SETTINGS", "Modify system settings", PermissionCategory.SPECIAL_ACCESS, Sensitivity.MEDIUM),
        k("SCHEDULE_EXACT_ALARM", "Alarms and reminders", PermissionCategory.SPECIAL_ACCESS, Sensitivity.LOW, 31),
        // Notable install-time permissions
        k("QUERY_ALL_PACKAGES", "See all installed apps", PermissionCategory.OTHER, Sensitivity.LOW, 30),
        k("READ_PRIVILEGED_PHONE_STATE", "Read privileged phone state", PermissionCategory.PHONE, Sensitivity.HIGH)
    ).associateBy { it.name }

    private fun k(short: String, label: String, category: PermissionCategory, sensitivity: Sensitivity, minApi: Int? = null) =
        KnownPermission(P + short, label, category, sensitivity, minApi)

    fun known(name: String): KnownPermission? = table[name]

    /** Every permission in the table (used to check that AI text mentions only permissions in the evidence). */
    fun all(): Collection<KnownPermission> = table.values

    fun category(name: String): PermissionCategory = table[name]?.category ?: PermissionCategory.OTHER

    fun sensitivity(name: String, isDangerous: Boolean): Sensitivity =
        table[name]?.sensitivity ?: if (isDangerous) Sensitivity.LOW else Sensitivity.NONE

    /** Special-access state is a per-app setting (AppOps), not the manifest grant flag, so it is not readable here. */
    fun isSpecialAccess(name: String): Boolean = table[name]?.category == PermissionCategory.SPECIAL_ACCESS

    /** Human-readable name: our label, else Android's label, else the last part of the name. */
    fun displayName(name: String, androidLabel: String? = null): String =
        table[name]?.label
            ?: androidLabel?.takeIf { it.isNotBlank() && it != name }?.replaceFirstChar { it.uppercase() }
            ?: name.substringAfterLast('.')

    /**
     * Why a declared permission has no effect on this device, or null if it applies.
     * @param definedOnDevice false when PackageManager does not know the permission at all.
     */
    fun notApplicableReason(name: String, definedOnDevice: Boolean, deviceSdk: Int, targetSdk: Int): String? = when {
        !definedOnDevice -> table[name]?.minApi?.takeIf { deviceSdk < it }
            ?.let { "Added in Android API $it; this device runs API $deviceSdk." }
            ?: "Not defined on this device (it may belong to an app that is not installed)."
        name == P + "WRITE_EXTERNAL_STORAGE" && deviceSdk >= 30 && targetSdk >= 30 ->
            "Has no effect for apps that target Android 11 or later (scoped storage)."
        name == P + "READ_EXTERNAL_STORAGE" && deviceSdk >= 33 && targetSdk >= 33 ->
            "Has no effect on Android 13+ for apps that target it; photo, video and audio permissions replace it."
        else -> null
    }

    fun categoryLabel(category: PermissionCategory): String = when (category) {
        PermissionCategory.CAMERA -> "Camera"
        PermissionCategory.MICROPHONE -> "Microphone"
        PermissionCategory.LOCATION -> "Location"
        PermissionCategory.BACKGROUND_LOCATION -> "Background location"
        PermissionCategory.CONTACTS -> "Contacts"
        PermissionCategory.PHONE -> "Phone and call logs"
        PermissionCategory.SMS -> "SMS"
        PermissionCategory.CALENDAR -> "Calendar"
        PermissionCategory.NEARBY_DEVICES -> "Nearby devices"
        PermissionCategory.FILES_AND_MEDIA -> "Files and media"
        PermissionCategory.NOTIFICATIONS -> "Notifications"
        PermissionCategory.BODY_SENSORS -> "Body sensors"
        PermissionCategory.ACTIVITY_RECOGNITION -> "Physical activity"
        PermissionCategory.NETWORK -> "Network"
        PermissionCategory.SPECIAL_ACCESS -> "Special access"
        PermissionCategory.OTHER -> "Other"
    }

    /** What holding a permission in this category allows. It describes capability, never actual use. */
    fun categoryDescription(category: PermissionCategory): String = when (category) {
        PermissionCategory.CAMERA -> "Can take photos and record video."
        PermissionCategory.MICROPHONE -> "Can record audio."
        PermissionCategory.LOCATION -> "Can get this device's location while the app is in use."
        PermissionCategory.BACKGROUND_LOCATION -> "Can get location at any time, even when the app is not in use."
        PermissionCategory.CONTACTS -> "Can read or change contacts and see accounts on the device."
        PermissionCategory.PHONE -> "Can read phone status, make or manage calls, or read call history."
        PermissionCategory.SMS -> "Can read, receive or send text messages."
        PermissionCategory.CALENDAR -> "Can read or change calendar events."
        PermissionCategory.NEARBY_DEVICES -> "Can find, connect to or locate nearby Bluetooth, Wi-Fi or UWB devices."
        PermissionCategory.FILES_AND_MEDIA -> "Can read or write shared photos, videos, audio or files."
        PermissionCategory.NOTIFICATIONS -> "Can show notifications."
        PermissionCategory.BODY_SENSORS -> "Can read heart rate and other body sensor data."
        PermissionCategory.ACTIVITY_RECOGNITION -> "Can detect physical activity such as walking or driving."
        PermissionCategory.NETWORK -> "Can use the network and see connection state."
        PermissionCategory.SPECIAL_ACCESS -> "Powerful access that you turn on separately in Android settings."
        PermissionCategory.OTHER -> "Other declared permissions."
    }

    fun changeLabel(type: PermissionChangeType): String = when (type) {
        PermissionChangeType.NEWLY_DECLARED -> "newly declared"
        PermissionChangeType.DECLARATION_REMOVED -> "no longer declared"
        PermissionChangeType.GRANTED -> "granted"
        PermissionChangeType.REVOKED -> "revoked"
        PermissionChangeType.BECAME_APPLICABLE -> "now applies"
        PermissionChangeType.BECAME_NOT_APPLICABLE -> "no longer applies"
    }

    /** Categories shown in the dashboard's "Sensitive access" overview, in display order. */
    val overviewCategories: List<PermissionCategory> = listOf(
        PermissionCategory.CAMERA, PermissionCategory.MICROPHONE, PermissionCategory.LOCATION,
        PermissionCategory.BACKGROUND_LOCATION, PermissionCategory.CONTACTS, PermissionCategory.SMS,
        PermissionCategory.PHONE, PermissionCategory.FILES_AND_MEDIA, PermissionCategory.CALENDAR,
        PermissionCategory.BODY_SENSORS, PermissionCategory.NEARBY_DEVICES, PermissionCategory.ACTIVITY_RECOGNITION
    )
}

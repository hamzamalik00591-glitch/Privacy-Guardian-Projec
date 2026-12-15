package com.example.privacyguardian.monitoring.usage

/** What an AppOps mode means for the user, combined with the permission grant flag. */
enum class OpAccess {
    /** Turned on (MODE_ALLOWED, or MODE_DEFAULT with the permission granted). */
    ALLOWED,
    /** MODE_FOREGROUND: allowed only while the app is in use (location on Android 10+). */
    WHILE_IN_USE,
    /** Turned off (MODE_IGNORED / MODE_ERRORED, or MODE_DEFAULT without the permission). */
    DENIED
}

/**
 * Maps permissions to the public AppOps operations whose *mode* we read. Only modes are readable by a
 * normal app; when or how often an operation happened is not (that history is system-only).
 * Values are the public AppOpsManager.OPSTR_* and MODE_* constants, copied so this stays JVM-testable.
 */
object AppOpsCatalog {
    const val MODE_ALLOWED = 0
    const val MODE_IGNORED = 1
    const val MODE_ERRORED = 2
    const val MODE_DEFAULT = 3
    const val MODE_FOREGROUND = 4

    private const val P = "android.permission."

    /** Special-access permissions: their on/off state lives in AppOps, not in the grant flag. */
    private val specialAccessOps: Map<String, Pair<String, Int>> = mapOf(
        P + "SYSTEM_ALERT_WINDOW" to ("android:system_alert_window" to 1),
        P + "WRITE_SETTINGS" to ("android:write_settings" to 1),
        P + "PACKAGE_USAGE_STATS" to ("android:get_usage_stats" to 1),
        P + "MANAGE_EXTERNAL_STORAGE" to ("android:manage_external_storage" to 30)
    )

    /** Location: the mode tells "while in use" apart from "all the time". */
    private val locationOps: Map<String, Pair<String, Int>> = mapOf(
        P + "ACCESS_FINE_LOCATION" to ("android:fine_location" to 1),
        P + "ACCESS_COARSE_LOCATION" to ("android:coarse_location" to 1)
    )

    /** AppOps op for [permission] on a device running [deviceSdk], or null if we do not check it. */
    fun opFor(permission: String, deviceSdk: Int): String? =
        (specialAccessOps[permission] ?: locationOps[permission])
            ?.takeIf { (_, minApi) -> deviceSdk >= minApi }?.first

    fun permissionFor(op: String): String? =
        (specialAccessOps + locationOps).entries.firstOrNull { it.value.first == op }?.key

    fun isSpecialAccessOp(op: String): Boolean = specialAccessOps.values.any { it.first == op }

    /** Combines the AppOps mode with the manifest grant flag, as Android itself does for MODE_DEFAULT. */
    fun access(mode: Int, permissionGranted: Boolean): OpAccess = when (mode) {
        MODE_ALLOWED -> OpAccess.ALLOWED
        MODE_FOREGROUND -> OpAccess.WHILE_IN_USE
        MODE_DEFAULT -> if (permissionGranted) OpAccess.ALLOWED else OpAccess.DENIED
        else -> OpAccess.DENIED
    }

    fun modeLabel(mode: Int): String = when (mode) {
        MODE_ALLOWED -> "allowed"
        MODE_IGNORED -> "ignored"
        MODE_ERRORED -> "errored"
        MODE_DEFAULT -> "default"
        MODE_FOREGROUND -> "foreground only"
        else -> "mode $mode"
    }
}

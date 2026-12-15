package com.example.privacyguardian.utils

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.privacyguardian.ai.litert.BehaviourAnomalyModel
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.ai.gemini.LanguageModelAvailability
import com.example.privacyguardian.ai.gemini.LanguageModelStatus
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.domain.model.CapabilityItem
import com.example.privacyguardian.domain.model.DeviceCapabilities
import com.example.privacyguardian.domain.model.FeatureStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Computes real, current capability status from the device. Never caches: call it whenever the
 * UI resumes, because the user can change special access in system settings at any time.
 */
@Singleton
class DeviceCapabilityChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val anomalyModel: BehaviourAnomalyModel,
    private val languageModel: OnDeviceLanguageModel,
    private val networkController: com.example.privacyguardian.services.vpn.NetworkMonitorController
) {

    companion object {
        /** Capability row for the investigation narrator, from the real AICore status. */
        fun genAiItem(status: LanguageModelStatus): CapabilityItem {
            val title = "Gemini Nano explanations (on device)"
            val fallback = " Investigations are explained by the built-in template instead."
            return when (status.availability) {
                LanguageModelAvailability.AVAILABLE -> CapabilityItem(
                    title, FeatureStatus.AVAILABLE,
                    "${status.detail} Words investigation summaries from the findings only; its text is checked against the evidence."
                )
                LanguageModelAvailability.NOT_CHECKED -> CapabilityItem(
                    title, FeatureStatus.NEEDS_USER_ACTION, "Not checked yet: open the AI Security tab to ask AICore." + fallback
                )
                LanguageModelAvailability.DOWNLOADABLE, LanguageModelAvailability.DOWNLOADING ->
                    CapabilityItem(title, FeatureStatus.NEEDS_USER_ACTION, status.detail + fallback)
                LanguageModelAvailability.NOT_SUPPORTED, LanguageModelAvailability.UNAVAILABLE, LanguageModelAvailability.ERROR ->
                    CapabilityItem(title, FeatureStatus.NOT_SUPPORTED, status.detail + fallback)
            }
        }
    }

    fun check(): DeviceCapabilities {
        val sdk = Build.VERSION.SDK_INT
        return DeviceCapabilities(
            sdkInt = sdk,
            androidRelease = Build.VERSION.RELEASE ?: "unknown",
            usageAccess = usageAccessItem(),
            notifications = notificationsItem(sdk),
            packageVisibility = packageVisibilityItem(sdk),
            appOps = CapabilityItem(
                title = "App operations (AppOps)",
                status = FeatureStatus.AVAILABLE,
                detail = "Reads the allowed/ignored mode of location and special-access operations for each app. " +
                    "When or how often another app used the camera, microphone or location is not exposed to normal apps."
            ),
            vpnMonitoring = if (networkController.isRunning) CapabilityItem(
                title = "Network monitoring (local VPN)",
                status = FeatureStatus.AVAILABLE,
                detail = "Running. Records connection metadata (IPv4 TCP/UDP) per app" +
                    (if (sdk >= Build.VERSION_CODES.Q) "" else " — on this Android version connections cannot be tied to apps") +
                    ". Content is never read."
            ) else CapabilityItem(
                title = "Network monitoring (local VPN)",
                status = FeatureStatus.DISABLED_BY_USER,
                detail = "Optional and off. Start it in Settings; Android asks for your approval first. Metadata only; content is never read."
            ),
            // Last AICore answer; the AI Security screen asks AICore again each time it opens.
            onDeviceGenAi = genAiItem(languageModel.lastStatus),
            litertModel = when (val s = anomalyModel.status) {
                is ModelStatus.Ready -> CapabilityItem(
                    title = "On-device anomaly model (LiteRT)",
                    status = FeatureStatus.AVAILABLE,
                    detail = "Model ${s.metadata.modelVersion} runs on this device; nothing is sent anywhere. " +
                        "Trained and evaluated on simulated data. The statistical baseline runs alongside it as a fallback."
                )
                is ModelStatus.Unavailable -> CapabilityItem(
                    title = "On-device anomaly model (LiteRT)",
                    status = FeatureStatus.NOT_SUPPORTED,
                    detail = "${s.reason} Behaviour is checked with the statistical baseline (z-score) instead, labelled as such."
                )
            }
        )
    }

    fun hasUsageAccess(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION") // Deprecated in API 37; still the public way to read our own op mode on 29+.
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            // MODE_DEFAULT means "fall back to the permission check".
            ContextCompat.checkSelfPermission(context, Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    /** True when notifications can actually be shown (runtime permission on 13+ and not blocked by the user). */
    fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun packageVisibilityItem(sdk: Int): CapabilityItem = when {
        sdk < Build.VERSION_CODES.R -> CapabilityItem(
            "Installed app discovery", FeatureStatus.AVAILABLE,
            "Android ${Build.VERSION.RELEASE} shows every installed app. Changes are detected on each scan."
        )
        ContextCompat.checkSelfPermission(context, Manifest.permission.QUERY_ALL_PACKAGES) ==
            PackageManager.PERMISSION_GRANTED -> CapabilityItem(
            "Installed app discovery", FeatureStatus.AVAILABLE,
            "All installed apps of this user profile are visible (QUERY_ALL_PACKAGES). " +
                "Apps in a work profile or other users are not."
        )
        else -> CapabilityItem(
            "Installed app discovery", FeatureStatus.NOT_SUPPORTED,
            "Android 11+ is showing only a filtered app list to Privacy Guardian, so some apps may be missing."
        )
    }

    private fun usageAccessItem(): CapabilityItem =
        if (hasUsageAccess()) {
            CapabilityItem("Usage access", FeatureStatus.AVAILABLE, "Granted. Usage history can be read.")
        } else {
            CapabilityItem(
                "Usage access",
                FeatureStatus.NEEDS_USER_ACTION,
                "Not granted. Usage and inactivity analysis are unavailable until you allow it in system settings."
            )
        }

    private fun notificationsItem(sdk: Int): CapabilityItem {
        val enabled = notificationsAllowed()
        return when {
            enabled -> CapabilityItem("Notifications", FeatureStatus.AVAILABLE, "Security alerts can be delivered.")
            sdk >= Build.VERSION_CODES.TIRAMISU -> CapabilityItem(
                "Notifications", FeatureStatus.NEEDS_USER_ACTION,
                "Not allowed. Alerts are still listed in the app."
            )
            else -> CapabilityItem(
                "Notifications", FeatureStatus.DISABLED_BY_USER,
                "Turned off in system settings. Alerts are still listed in the app."
            )
        }
    }
}

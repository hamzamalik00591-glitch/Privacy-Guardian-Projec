package com.example.privacyguardian.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.repository.HistoryRepository
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import android.content.Intent
import com.example.privacyguardian.data.local.entities.NetworkAttribution
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.services.vpn.NetworkMonitorController
import com.example.privacyguardian.services.vpn.NetworkMonitorState
import kotlinx.coroutines.flow.map
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val historyRepository: HistoryRepository,
    private val capabilityChecker: DeviceCapabilityChecker,
    private val networkController: NetworkMonitorController,
    networkRepository: NetworkMonitorRepository
) : ViewModel() {

    val networkState: StateFlow<NetworkMonitorState> = networkController.state

    /** Recorded connections in the last 24 hours, per attribution level. */
    val networkCounts: StateFlow<Map<NetworkAttribution, Int>> =
        networkRepository.observeAttributionCounts(System.currentTimeMillis() - 24 * 60 * 60_000L)
            .map { list -> list.associate { it.attribution to it.count } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Android's VPN consent dialog intent, or null if consent was already given. */
    fun vpnConsentIntent(): Intent? = runCatching { networkController.consentIntent() }.getOrNull()

    fun startNetworkMonitoring() = networkController.start()

    fun stopNetworkMonitoring() = networkController.stop()

    fun onVpnConsentResult(approved: Boolean) {
        if (approved) networkController.start()
        else _messages.tryEmit("Network monitoring was not started: the VPN request was not approved.")
    }

    val settings: StateFlow<MonitoringSettingsEntity?> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _usageAccessGranted = MutableStateFlow(capabilityChecker.hasUsageAccess())
    val usageAccessGranted: StateFlow<Boolean> = _usageAccessGranted.asStateFlow()

    private val _notificationsAllowed = MutableStateFlow(capabilityChecker.notificationsAllowed())
    val notificationsAllowed: StateFlow<Boolean> = _notificationsAllowed.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    fun refreshAccess() {
        _usageAccessGranted.value = capabilityChecker.hasUsageAccess()
        _notificationsAllowed.value = capabilityChecker.notificationsAllowed()
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        refreshAccess()
        if (!granted) {
            _messages.tryEmit("Notifications stay off. Alerts are still listed in the app; you can allow them later in Android settings.")
        }
    }

    private fun update(action: String, transform: (MonitoringSettingsEntity) -> MonitoringSettingsEntity) {
        viewModelScope.launch {
            settingsRepository.update(action, transform)
                .onFailure { _messages.tryEmit("Could not save setting: ${it.message}") }
        }
    }

    fun setGlobalMonitoring(on: Boolean) =
        update(if (on) "GLOBAL_MONITORING_RESUMED" else "GLOBAL_MONITORING_PAUSED") { it.copy(globalMonitoringEnabled = on) }

    fun setPermissionMonitoring(on: Boolean) =
        update("PERMISSION_MONITORING_${onOff(on)}") { it.copy(permissionMonitoringEnabled = on) }

    fun setUsageMonitoring(on: Boolean) =
        update("USAGE_MONITORING_${onOff(on)}") { it.copy(usageMonitoringEnabled = on) }

    fun setAppOpsMonitoring(on: Boolean) =
        update("APPOPS_MONITORING_${onOff(on)}") { it.copy(appOpsMonitoringEnabled = on) }

    fun setNotifyNewApps(on: Boolean) =
        update("NEW_APP_NOTIFICATIONS_${onOff(on)}") { it.copy(notifyNewApps = on) }

    fun setAutoMonitorNewApps(on: Boolean) =
        update("AUTO_MONITOR_NEW_APPS_${onOff(on)}") { it.copy(autoMonitorNewApps = on) }

    fun setOnDeviceAi(on: Boolean) =
        update("ON_DEVICE_AI_${onOff(on)}") { it.copy(onDeviceAiEnabled = on) }

    fun setInactivityDays(days: Int) {
        val value = days.coerceIn(MIN_INACTIVITY_DAYS, MAX_INACTIVITY_DAYS)
        update("INACTIVITY_THRESHOLD_SET_$value") { it.copy(inactivityThresholdDays = value) }
    }

    fun setRetentionDays(days: Int) {
        val value = days.coerceIn(MIN_RETENTION_DAYS, MAX_RETENTION_DAYS)
        update("DATA_RETENTION_SET_$value") { it.copy(dataRetentionDays = value) }
    }

    /** Cloud AI can only be enabled after the user has read and accepted the disclosure dialog. */
    fun acceptCloudAiConsent() =
        update("CLOUD_AI_CONSENT_GIVEN") { it.copy(cloudAiEnabled = true, cloudAiConsentAt = System.currentTimeMillis()) }

    fun disableCloudAi() =
        update("CLOUD_AI_DISABLED") { it.copy(cloudAiEnabled = false) }

    fun deleteAllHistory() {
        viewModelScope.launch {
            historyRepository.deleteAllMonitoringHistory()
                .onSuccess { _messages.tryEmit("Monitoring history deleted") }
                .onFailure { _messages.tryEmit("Could not delete history: ${it.message}") }
        }
    }

    private fun onOff(on: Boolean) = if (on) "ENABLED" else "DISABLED"

    companion object {
        const val MIN_INACTIVITY_DAYS = 1
        const val MAX_INACTIVITY_DAYS = 90
        const val MIN_RETENTION_DAYS = 7
        const val MAX_RETENTION_DAYS = 365
    }
}

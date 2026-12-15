package com.example.privacyguardian.services.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

sealed interface NetworkMonitorState {
    /** Not running. [message] explains the last stop if it was not the user's choice. */
    data class Off(val message: String? = null) : NetworkMonitorState
    data object Starting : NetworkMonitorState
    data class Active(
        val since: Long,
        val openConnections: Int,
        val recordedThisSession: Int,
        val unsupportedPackets: Long,
        /** False when Android refused the foreground-service type; the VPN itself still runs. */
        val foreground: Boolean
    ) : NetworkMonitorState
}

/**
 * Starts/stops the network monitor and exposes its live state. Monitoring only ever starts from a user
 * action (Settings) after Android's own VPN consent dialog, or when the user set Privacy Guardian as
 * Always-on VPN in Android settings.
 */
@Singleton
class NetworkMonitorController @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val _state = MutableStateFlow<NetworkMonitorState>(NetworkMonitorState.Off())
    val state: StateFlow<NetworkMonitorState> = _state.asStateFlow()

    /** Outlives the service, so final database writes finish after the service is destroyed. */
    val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val isRunning: Boolean get() = _state.value !is NetworkMonitorState.Off

    /** Android's VPN consent intent, or null when consent was already given. */
    fun consentIntent(): Intent? = VpnService.prepare(context)

    fun start() {
        _state.value = NetworkMonitorState.Starting
        context.startService(Intent(context, PrivacyVpnService::class.java).setAction(PrivacyVpnService.ACTION_START))
    }

    fun stop() {
        context.startService(Intent(context, PrivacyVpnService::class.java).setAction(PrivacyVpnService.ACTION_STOP))
    }

    internal fun update(state: NetworkMonitorState) {
        _state.value = state
    }
}

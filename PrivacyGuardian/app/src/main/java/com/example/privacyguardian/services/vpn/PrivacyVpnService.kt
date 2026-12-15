package com.example.privacyguardian.services.vpn

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.example.privacyguardian.MainActivity
import com.example.privacyguardian.R
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.notifications.NotificationChannels
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.services.vpn.packet.Proto
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject

/**
 * Optional, user-started network monitor (Phase 9). Android's VpnService routes IPv4 traffic of other apps
 * through this service; [PacketRelay] forwards it unchanged and records connection metadata only.
 * Privacy Guardian's own traffic is excluded from the VPN. Nothing is decrypted, blocked or modified.
 */
@AndroidEntryPoint
class PrivacyVpnService : VpnService() {

    @Inject lateinit var repository: NetworkMonitorRepository
    @Inject lateinit var controller: NetworkMonitorController
    @Inject lateinit var auditLogger: AuditLogger

    private var tun: ParcelFileDescriptor? = null
    private var relay: PacketRelay? = null
    private var recorder: FlowRecorder? = null
    private var flushJob: Job? = null
    @Volatile private var sessionId: Long = -1
    private var startedAt = 0L
    private var recorded = 0
    private var foreground = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopMonitoring(REASON_USER)
            // ACTION_START, or the system starting an Always-on VPN (action android.net.VpnService).
            else -> startMonitoring()
        }
        return START_NOT_STICKY
    }

    private fun startMonitoring() {
        if (relay != null) return
        foreground = startInForeground()
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .addAddress(VPN_ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .setMtu(PacketRelay.MTU)
            .setBlocking(true)
            .setConfigureIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
        // Keep using the DNS servers of the current network, so monitoring does not change the user's resolver.
        underlyingDnsServers().forEach { builder.addDnsServer(it) }
        runCatching { builder.addDisallowedApplication(packageName) }

        val fd = try {
            builder.establish()
        } catch (e: Exception) {
            Log.w(TAG, "establish failed", e)
            null
        }
        if (fd == null) {
            controller.update(NetworkMonitorState.Off("Android did not start the VPN. Allow it in the VPN dialog and try again."))
            stopForegroundCompat()
            stopSelf()
            return
        }
        tun = fd
        val rec = FlowRecorder()
        recorder = rec
        val r = PacketRelay(FileInputStream(fd.fileDescriptor), FileOutputStream(fd.fileDescriptor), environment(), rec, DnsCache())
        r.onFailure = { e ->
            Log.w(TAG, "Relay failed", e)
            controller.writeScope.launch(kotlinx.coroutines.Dispatchers.Main) { stopMonitoring(REASON_ERROR) }
        }
        relay = r
        r.start()
        startedAt = System.currentTimeMillis()
        recorded = 0
        publish()

        flushJob = controller.writeScope.launch {
            val id = repository.startSession(startedAt)
            sessionId = id
            repository.setMonitoringFlag(true)
            auditLogger.log(AuditActor.SYSTEM, "NETWORK_MONITORING_STARTED", details = "session=$id foreground=$foreground")
            while (isActive) {
                delay(FLUSH_INTERVAL_MS)
                flush()
                repository.heartbeat(id, System.currentTimeMillis())
                publish()
            }
        }
    }

    private fun stopMonitoring(reason: String) {
        val r = relay
        if (r == null) {
            controller.update(NetworkMonitorState.Off())
            stopForegroundCompat()
            stopSelf()
            return
        }
        relay = null
        flushJob?.cancel()
        r.stop()
        runCatching { tun?.close() }
        tun = null
        val now = System.currentTimeMillis()
        val id = sessionId
        controller.writeScope.launch {
            flush()
            if (id >= 0) repository.endSession(id, now, reason)
            repository.setMonitoringFlag(false)
            auditLogger.log(
                if (reason == REASON_USER) AuditActor.USER else AuditActor.SYSTEM, "NETWORK_MONITORING_STOPPED",
                details = "session=$id reason=$reason recorded=$recorded unsupported=${r.unsupportedPackets}"
            )
        }
        sessionId = -1
        controller.update(
            NetworkMonitorState.Off(
                when (reason) {
                    REASON_REVOKED -> "Stopped because another VPN was started or the VPN permission was removed."
                    REASON_ERROR -> "Stopped because the VPN interface failed. You can start it again."
                    else -> null
                }
            )
        )
        stopForegroundCompat()
        stopSelf()
    }

    /** Writes finished connections; called every [FLUSH_INTERVAL_MS] and when stopping. */
    private suspend fun flush() {
        val rec = recorder ?: return
        val done = rec.drainFinished()
        if (done.isEmpty()) return
        runCatching {
            recorded += repository.saveFlows(done) { uid -> packageManager.getPackagesForUid(uid)?.toList().orEmpty() }
        }.onFailure { Log.w(TAG, "Saving network observations failed", it) }
    }

    private fun publish() {
        val r = relay ?: return
        controller.update(
            NetworkMonitorState.Active(startedAt, r.activeConnections, recorded, r.unsupportedPackets, foreground)
        )
    }

    override fun onRevoke() {
        stopMonitoring(REASON_REVOKED)
        super.onRevoke()
    }

    override fun onDestroy() {
        if (relay != null) stopMonitoring(REASON_PROCESS)
        super.onDestroy()
    }

    private fun environment() = object : RelayEnvironment {
        private val connectivity = getSystemService(ConnectivityManager::class.java)
        override fun protect(socket: Socket): Boolean = this@PrivacyVpnService.protect(socket)
        override fun protect(socket: DatagramSocket): Boolean = this@PrivacyVpnService.protect(socket)
        override fun ownerUid(protocol: Int, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): Int? {
            // ConnectivityManager.getConnectionOwnerUid exists from Android 10 and answers only the active VPN app.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || connectivity == null) return null
            return runCatching {
                connectivity.getConnectionOwnerUid(
                    if (protocol == Proto.TCP) OsConstants.IPPROTO_TCP else OsConstants.IPPROTO_UDP,
                    InetSocketAddress(srcIp, srcPort), InetSocketAddress(dstIp, dstPort)
                )
            }.getOrNull()?.takeIf { it != Process.INVALID_UID }
        }
    }

    private fun underlyingDnsServers(): List<java.net.InetAddress> {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return runCatching {
            val network = cm.activeNetwork ?: return emptyList()
            val caps = cm.getNetworkCapabilities(network)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return emptyList()
            cm.getLinkProperties(network)?.dnsServers.orEmpty()
        }.getOrDefault(emptyList())
    }

    /**
     * Shows the ongoing notification. On Android 14+ a foreground service needs a type; VPN apps the user
     * approved qualify for "systemExempted". If Android refuses, the VPN keeps running (the system binds VPN
     * services itself) and a normal notification is shown instead.
     */
    private fun startInForeground(): Boolean {
        val notification = NotificationCompat.Builder(this, NotificationChannels.NETWORK_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle("Network monitoring is on")
            .setContentText("Recording connection metadata only. Content is never read.")
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(
                0, "Stop",
                PendingIntent.getService(this, 1, Intent(this, PrivacyVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
            )
            .build()
        return try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else 0
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "Foreground start refused; continuing as a bound VPN service", e)
            runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
            false
        }
    }

    private fun stopForegroundCompat() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
    }

    companion object {
        const val ACTION_START = "com.example.privacyguardian.vpn.START"
        const val ACTION_STOP = "com.example.privacyguardian.vpn.STOP"
        private const val VPN_ADDRESS = "10.111.0.1"
        private const val NOTIFICATION_ID = 9001
        private const val FLUSH_INTERVAL_MS = 30_000L
        private const val REASON_USER = "USER_STOPPED"
        private const val REASON_REVOKED = "REVOKED"
        private const val REASON_ERROR = "ERROR"
        private const val REASON_PROCESS = "PROCESS_ENDED"
        private const val TAG = "PrivacyVpnService"
    }
}

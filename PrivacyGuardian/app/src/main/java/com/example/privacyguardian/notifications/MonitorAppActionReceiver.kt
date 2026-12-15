package com.example.privacyguardian.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.ui.navigation.DeepLinks
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles the "Monitor this app" notification button. Runs only when the user taps it:
 * the receiver is not exported and is reached only through our own immutable PendingIntent.
 * The change is written to the audit log as a USER action by ApplicationRepository.
 */
@AndroidEntryPoint
class MonitorAppActionReceiver : BroadcastReceiver() {

    @Inject lateinit var applicationRepository: ApplicationRepository
    @Inject lateinit var notifier: AndroidAppEventNotifier

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MONITOR_APP) return
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)?.takeIf(DeepLinks::isValidPackageName) ?: return

        val pending = goAsync()
        scope.launch {
            try {
                val result = applicationRepository.setMonitored(packageName, monitored = true)
                val label = applicationRepository.observeApp(packageName).first()?.appLabel ?: packageName
                notifier.cancelNewApp(packageName)
                notifier.notifyMonitoringResult(packageName, label, result.isSuccess)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MONITOR_APP = "com.example.privacyguardian.action.MONITOR_APP"
        const val EXTRA_PACKAGE = "com.example.privacyguardian.extra.PACKAGE"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

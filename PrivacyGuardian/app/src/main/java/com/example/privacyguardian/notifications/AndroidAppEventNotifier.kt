package com.example.privacyguardian.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.privacyguardian.R
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.ui.navigation.DeepLinks
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidAppEventNotifier @Inject constructor(
    @ApplicationContext private val context: Context
) : AppEventNotifier {

    override fun notifyNewApp(packageName: String, appLabel: String, alreadyMonitored: Boolean) {
        if (!canPostNotifications()) return // The alert is still stored and listed in the app.

        val openProfile = PendingIntent.getActivity(
            context,
            requestCode(packageName, ACTION_OPEN),
            DeepLinks.openApp(context, packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, NotificationChannels.NEW_APPS)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle("New app installed: $appLabel")
            .setContentText(
                if (alreadyMonitored) "Monitoring is on (your automatic setting)."
                else "Tap to review it. Monitoring is off until you turn it on."
            )
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "$packageName was installed. " +
                        if (alreadyMonitored) "Monitoring was turned on because 'Monitor new apps automatically' is enabled."
                        else "Privacy Guardian will not monitor it unless you choose to."
                )
            )
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openProfile)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)

        if (!alreadyMonitored) {
            // Explicit intent to a non-exported receiver with an immutable PendingIntent:
            // no other app can trigger or alter this action.
            val monitorIntent = Intent(context, MonitorAppActionReceiver::class.java)
                .setAction(MonitorAppActionReceiver.ACTION_MONITOR_APP)
                .putExtra(MonitorAppActionReceiver.EXTRA_PACKAGE, packageName)
            val monitor = PendingIntent.getBroadcast(
                context,
                requestCode(packageName, ACTION_MONITOR),
                monitorIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, "Monitor this app", monitor)
        }

        postSafely(notificationId(packageName), builder)
    }

    override fun notifySecurityAlert(alertId: Long, alert: SecurityAlertEntity) {
        if (!canPostNotifications()) return
        val pkg = alert.packageName
        val builder = NotificationCompat.Builder(context, NotificationChannels.SECURITY_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(alert.title)
            .setContentText(alert.recommendedAction)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${alert.evidenceSummary}\n\n${alert.recommendedAction}"))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(
                if (alert.severity >= AlertSeverity.HIGH) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT
            )
            .setAutoCancel(true)
        if (pkg != null) {
            builder.setContentIntent(
                PendingIntent.getActivity(
                    context, requestCode(pkg, ACTION_ALERT), DeepLinks.openApp(context, pkg),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(context).notify(TAG_ALERT, alertId.toInt(), builder.build())
        } catch (e: SecurityException) {
            // Permission revoked between the check and the call; the alert remains in the app.
        }
    }

    override fun cancelNewApp(packageName: String) {
        NotificationManagerCompat.from(context).cancel(TAG_NEW_APP, notificationId(packageName))
    }

    /** Confirms the result of the notification action so the user knows it was applied. */
    fun notifyMonitoringResult(packageName: String, appLabel: String, success: Boolean) {
        if (!canPostNotifications()) return
        val builder = NotificationCompat.Builder(context, NotificationChannels.NEW_APPS)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(if (success) "Monitoring $appLabel" else "Could not turn on monitoring")
            .setContentText(
                if (success) "You turned on monitoring for this app. You can turn it off in Applications."
                else "$packageName is no longer in Privacy Guardian's records."
            )
            .setContentIntent(
                PendingIntent.getActivity(
                    context, requestCode(packageName, ACTION_OPEN), DeepLinks.openApp(context, packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .setAutoCancel(true)
            .setTimeoutAfter(RESULT_TIMEOUT_MS)
        postSafely(notificationId(packageName), builder)
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun postSafely(id: Int, builder: NotificationCompat.Builder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(context).notify(TAG_NEW_APP, id, builder.build())
        } catch (e: SecurityException) {
            // Permission revoked between the check and the call; the alert remains in the app.
        }
    }

    private fun notificationId(packageName: String) = packageName.hashCode()

    private fun requestCode(packageName: String, action: Int) = packageName.hashCode() * 31 + action

    private companion object {
        const val TAG_NEW_APP = "new_app"
        const val TAG_ALERT = "alert"
        const val ACTION_OPEN = 1
        const val ACTION_MONITOR = 2
        const val ACTION_ALERT = 3
        const val RESULT_TIMEOUT_MS = 10_000L
    }
}

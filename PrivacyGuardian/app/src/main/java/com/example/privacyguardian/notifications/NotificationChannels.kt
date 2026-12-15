package com.example.privacyguardian.notifications

import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat

/** Notification channels. Users can mute each channel separately in Android settings. */
object NotificationChannels {
    const val NEW_APPS = "new_apps"
    const val SECURITY_ALERTS = "security_alerts"
    const val NETWORK_MONITOR = "network_monitor"

    fun create(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(NEW_APPS, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("New apps")
                    .setDescription("An app was installed. Lets you choose whether to monitor it.")
                    .build(),
                NotificationChannelCompat.Builder(SECURITY_ALERTS, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName("Security alerts")
                    .setDescription("Evidence-based findings about monitored apps.")
                    .build(),
                NotificationChannelCompat.Builder(NETWORK_MONITOR, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Network monitoring")
                    .setDescription("Shown while the optional network monitor (local VPN) is running.")
                    .build()
            )
        )
    }
}

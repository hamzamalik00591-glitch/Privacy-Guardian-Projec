package com.example.privacyguardian.notifications

import com.example.privacyguardian.data.local.entities.SecurityAlertEntity

/** Delivers user-facing notifications about inventory events. Separate interface so scans can be tested. */
interface AppEventNotifier {
    /**
     * Shows "new app installed". When [alreadyMonitored] is false the notification offers a
     * "Monitor this app" action; nothing is enabled unless the user taps it.
     */
    fun notifyNewApp(packageName: String, appLabel: String, alreadyMonitored: Boolean)

    /** Removes the new-app notification for [packageName], e.g. after the user acted on it. */
    fun cancelNewApp(packageName: String)

    /** Shows a stored security alert (MEDIUM severity or higher). Tapping it opens the app's profile. */
    fun notifySecurityAlert(alertId: Long, alert: SecurityAlertEntity)
}

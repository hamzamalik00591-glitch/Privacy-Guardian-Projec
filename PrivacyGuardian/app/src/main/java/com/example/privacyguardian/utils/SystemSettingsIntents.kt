package com.example.privacyguardian.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Deep links into Android settings. Privacy Guardian never changes another app's permissions
 * itself; it only opens the screen where the user can.
 */
object SystemSettingsIntents {

    fun usageAccess(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    fun appDetails(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

    fun appNotifications(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            appDetails(context.packageName)
        }

    /**
     * Starts [intent]; if the device has no matching screen (some OEM builds), falls back to the
     * app's details page. Returns false only if nothing could be opened.
     */
    fun open(context: Context, intent: Intent): Boolean {
        val flagged = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(flagged)
            true
        } catch (e: ActivityNotFoundException) {
            try {
                context.startActivity(appDetails(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (e2: ActivityNotFoundException) {
                false
            }
        }
    }
}

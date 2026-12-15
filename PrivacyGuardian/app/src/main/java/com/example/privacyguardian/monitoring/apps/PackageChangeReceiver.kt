package com.example.privacyguardian.monitoring.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.example.privacyguardian.monitoring.work.ScanScheduler
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Turns Android's package broadcasts into an inventory scan. The receiver never trusts the
 * broadcast's content: it only queues a full scan, which reads the real state from PackageManager.
 *
 * Delivery rules (Android 8+):
 *  - PACKAGE_ADDED / PACKAGE_REPLACED / PACKAGE_REMOVED reach us only through [register], i.e. while
 *    the Privacy Guardian process is alive. Manifest receivers cannot get them.
 *  - PACKAGE_FULLY_REMOVED is exempt from that limit and is also declared in the manifest.
 *  - Anything missed while the process is dead is caught by the periodic scan.
 */
@AndroidEntryPoint
class PackageChangeReceiver : BroadcastReceiver() {

    @Inject lateinit var scanScheduler: ScanScheduler

    override fun onReceive(context: Context, intent: Intent) {
        val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        val relevant = when (intent.action) {
            // During an update Android sends REMOVED(replacing) + ADDED(replacing) + REPLACED: scan once.
            Intent.ACTION_PACKAGE_ADDED -> !replacing
            Intent.ACTION_PACKAGE_REMOVED -> !replacing
            Intent.ACTION_PACKAGE_REPLACED -> true
            Intent.ACTION_PACKAGE_FULLY_REMOVED -> true
            else -> false
        }
        if (relevant) scanScheduler.requestScan(requestedByUser = false)
    }

    companion object {
        /** Registers for package broadcasts for the lifetime of the process. Call once from Application.onCreate. */
        fun register(context: Context) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
                addDataScheme("package")
            }
            // These are protected system broadcasts; NOT_EXPORTED still receives them but blocks spoofing by other apps.
            ContextCompat.registerReceiver(context, PackageChangeReceiver(), filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }
}

package com.example.privacyguardian.monitoring.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScanScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    /**
     * Periodic safety-net scan. Since Android 8, apps cannot receive install/update broadcasts while
     * their process is not running, so this catches changes made while Privacy Guardian was closed.
     */
    fun ensurePeriodicScan() {
        val request = PeriodicWorkRequestBuilder<AppScanWorker>(PERIODIC_INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /**
     * Queues one scan. Requests that arrive while a scan runs are appended so the latest change is
     * always seen; scans are idempotent, so a repeated scan only refreshes timestamps.
     */
    fun requestScan(requestedByUser: Boolean) {
        val request = OneTimeWorkRequestBuilder<AppScanWorker>()
            .setInputData(workDataOf(AppScanWorker.KEY_REQUESTED_BY_USER to requestedByUser))
            .build()
        workManager.enqueueUniqueWork(ONE_TIME_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    @Volatile private var lastRefreshRequestAt = 0L

    /**
     * Requests a background scan when a screen showing permission state becomes visible, at most once
     * per [REFRESH_THROTTLE_MS]. Android does not tell other apps when a permission is granted or
     * revoked, so this is how changes made in Android settings appear without waiting for the hourly scan.
     */
    fun requestRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastRefreshRequestAt < REFRESH_THROTTLE_MS) return
        lastRefreshRequestAt = now
        requestScan(requestedByUser = false)
    }

    /** True while a one-time scan is queued or running. The scan's results come from [com.example.privacyguardian.monitoring.apps.AppInventoryScanner.lastReport]. */
    fun observeScanRunning(): Flow<Boolean> =
        workManager.getWorkInfosForUniqueWorkFlow(ONE_TIME_WORK)
            .map { infos ->
                infos.any {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED ||
                        it.state == WorkInfo.State.BLOCKED
                }
            }
            .distinctUntilChanged()

    companion object {
        const val PERIODIC_WORK = "app_inventory_periodic"
        const val ONE_TIME_WORK = "app_inventory_now"
        const val PERIODIC_INTERVAL_HOURS = 1L
        const val REFRESH_THROTTLE_MS = 30_000L
    }
}

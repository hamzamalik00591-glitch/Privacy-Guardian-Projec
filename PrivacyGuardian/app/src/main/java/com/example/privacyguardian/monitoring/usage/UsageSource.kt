package com.example.privacyguardian.monitoring.usage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** One raw UsageEvents.Event, copied as Android reported it. */
data class UsageEventRecord(
    val packageName: String,
    /** Activity or service class; null if Android did not report one. */
    val className: String?,
    val type: Int,
    val timestamp: Long
)

/**
 * Event type values from android.app.usage.UsageEvents.Event (public constants).
 * Kept here so the aggregation logic can be unit tested on the JVM.
 */
object UsageEventTypes {
    /** ACTIVITY_RESUMED (API 29 name of MOVE_TO_FOREGROUND, same value since API 21). */
    const val ACTIVITY_RESUMED = 1
    /** ACTIVITY_PAUSED (API 29 name of MOVE_TO_BACKGROUND). */
    const val ACTIVITY_PAUSED = 2
    /** API 29+. */
    const val FOREGROUND_SERVICE_START = 19
    /** API 29+. */
    const val FOREGROUND_SERVICE_STOP = 20
    /** API 29+. */
    const val ACTIVITY_STOPPED = 23
    /** API 29+. */
    const val DEVICE_SHUTDOWN = 26
}

/** Abstraction over UsageStatsManager and AppOpsManager so collection can be tested with fixtures. */
interface UsageSource {
    /** True when the user has granted Usage Access to Privacy Guardian. */
    fun hasUsageAccess(): Boolean

    /** Raw events in [start, end). Android keeps detailed events for a limited number of days. */
    fun events(start: Long, end: Long): List<UsageEventRecord>

    /** packageName -> UsageStats.lastTimeUsed over Android's aggregated history in [start, end). */
    fun lastTimeUsed(start: Long, end: Long): Map<String, Long>

    /**
     * Current AppOps mode of [op] for another app, or null if Android refused or does not know the op.
     * This is the allowed/ignored setting, never a record of access.
     */
    fun opMode(op: String, uid: Int, packageName: String): Int?

    val deviceSdk: Int
}

@Singleton
class AndroidUsageSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val capabilityChecker: DeviceCapabilityChecker
) : UsageSource {

    private val usageStats: UsageStatsManager? get() = context.getSystemService(UsageStatsManager::class.java)
    private val appOps: AppOpsManager? get() = context.getSystemService(AppOpsManager::class.java)

    override val deviceSdk: Int get() = Build.VERSION.SDK_INT

    override fun hasUsageAccess(): Boolean = capabilityChecker.hasUsageAccess()

    override fun events(start: Long, end: Long): List<UsageEventRecord> {
        val manager = usageStats ?: return emptyList()
        val events = manager.queryEvents(start, end) ?: return emptyList()
        val out = ArrayList<UsageEventRecord>(4096)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEventTypes.ACTIVITY_RESUMED, UsageEventTypes.ACTIVITY_PAUSED, UsageEventTypes.ACTIVITY_STOPPED,
                UsageEventTypes.FOREGROUND_SERVICE_START, UsageEventTypes.FOREGROUND_SERVICE_STOP,
                UsageEventTypes.DEVICE_SHUTDOWN -> out += UsageEventRecord(
                    packageName = event.packageName ?: continue,
                    className = event.className,
                    type = event.eventType,
                    timestamp = event.timeStamp
                )
            }
        }
        return out
    }

    override fun lastTimeUsed(start: Long, end: Long): Map<String, Long> {
        val manager = usageStats ?: return emptyMap()
        return manager.queryAndAggregateUsageStats(start, end)
            .mapValues { (_, stats) -> stats.lastTimeUsed }
            .filterValues { it > 0 }
    }

    override fun opMode(op: String, uid: Int, packageName: String): Int? {
        val manager = appOps ?: return null
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // The *raw* mode is the user's setting. unsafeCheckOpNoThrow would evaluate MODE_FOREGROUND
                // against the app's current state and report "ignored" whenever the app is not on screen.
                @Suppress("DEPRECATION") // Deprecated in API 37; still the public way to read another app's op mode.
                manager.unsafeCheckOpRawNoThrow(op, uid, packageName)
            } else {
                // MODE_FOREGROUND does not exist before API 29, so the evaluated mode equals the raw mode.
                @Suppress("DEPRECATION")
                manager.checkOpNoThrow(op, uid, packageName)
            }
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null // Op unknown on this Android version.
        }
    }
}

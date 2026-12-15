package com.example.privacyguardian.monitoring.usage

import java.util.Calendar
import java.util.TimeZone

/** Usage of one app during one local calendar day, computed from raw events. */
data class DayUsage(
    val foregroundMs: Long = 0,
    /** Number of ACTIVITY_RESUMED events ("opens" of a screen of the app). */
    val resumeCount: Int = 0,
    /** Time with at least one foreground service running (work the app does while not on screen). */
    val foregroundServiceMs: Long = 0,
    /** Latest foreground event of that day, 0 if none. */
    val lastUsed: Long = 0
) {
    val hasActivity: Boolean get() = foregroundMs > 0 || resumeCount > 0 || foregroundServiceMs > 0
}

data class UsageKey(val packageName: String, val dayStart: Long)

/**
 * Pure aggregation of UsageEvents into per-app, per-day totals. No Android code, no shared state.
 *
 * Rules (all from Android's event semantics, nothing estimated):
 *  - An app is in the foreground while at least one of its activities is resumed.
 *  - If the first event of an app in the window is a pause, the activity was already resumed when the
 *    window started, so it is counted from the window start. The same applies to foreground services.
 *  - Intervals still open at the end are closed at [windowEnd]; DEVICE_SHUTDOWN closes everything.
 *  - Intervals that cross midnight are split between the two local days.
 */
object UsageAggregator {

    private class Tracker {
        val open = HashSet<String>()
        var since: Long? = null
        var seen = false
    }

    fun aggregate(
        events: List<UsageEventRecord>,
        windowStart: Long,
        windowEnd: Long,
        timeZone: TimeZone
    ): Map<UsageKey, DayUsage> {
        val result = HashMap<UsageKey, DayUsage>()
        val activities = HashMap<String, Tracker>()
        val services = HashMap<String, Tracker>()

        fun update(pkg: String, day: Long, block: (DayUsage) -> DayUsage) {
            val key = UsageKey(pkg, day)
            result[key] = block(result[key] ?: DayUsage())
        }

        fun addInterval(pkg: String, from: Long, to: Long, service: Boolean) {
            var start = from.coerceAtLeast(windowStart)
            val end = to.coerceAtMost(windowEnd)
            while (start < end) {
                val day = startOfDay(start, timeZone)
                val sliceEnd = minOf(end, nextDay(day, timeZone))
                val length = sliceEnd - start
                update(pkg, day) {
                    if (service) it.copy(foregroundServiceMs = it.foregroundServiceMs + length)
                    else it.copy(foregroundMs = it.foregroundMs + length)
                }
                start = sliceEnd
            }
        }

        fun markUsed(pkg: String, t: Long) =
            update(pkg, startOfDay(t, timeZone)) { if (t > it.lastUsed) it.copy(lastUsed = t) else it }

        /** Start of an activity or service. */
        fun start(tracker: Tracker, cls: String, t: Long) {
            if (tracker.open.isEmpty()) tracker.since = t
            tracker.open += cls
            tracker.seen = true
        }

        /** End of an activity or service; adds the interval when the last one closes. Returns true if it did. */
        fun stop(pkg: String, tracker: Tracker, cls: String, t: Long, service: Boolean, countsFromWindowStart: Boolean): Boolean {
            var closed = false
            if (tracker.open.isNotEmpty()) {
                tracker.open -= cls
                if (tracker.open.isEmpty()) {
                    tracker.since?.let { addInterval(pkg, it, t, service) }
                    tracker.since = null
                    closed = true
                }
            } else if (!tracker.seen && countsFromWindowStart) {
                addInterval(pkg, windowStart, t, service)
                closed = true
            }
            tracker.seen = true
            return closed
        }

        for (e in events.sortedBy { it.timestamp }) {
            if (e.timestamp < windowStart || e.timestamp > windowEnd) continue
            val pkg = e.packageName
            val cls = e.className ?: ""
            when (e.type) {
                UsageEventTypes.ACTIVITY_RESUMED -> {
                    start(activities.getOrPut(pkg) { Tracker() }, cls, e.timestamp)
                    update(pkg, startOfDay(e.timestamp, timeZone)) { it.copy(resumeCount = it.resumeCount + 1) }
                    markUsed(pkg, e.timestamp)
                }
                // Only a pause proves the activity was on screen; a stop always follows a pause.
                UsageEventTypes.ACTIVITY_PAUSED, UsageEventTypes.ACTIVITY_STOPPED -> {
                    val closed = stop(
                        pkg, activities.getOrPut(pkg) { Tracker() }, cls, e.timestamp, service = false,
                        countsFromWindowStart = e.type == UsageEventTypes.ACTIVITY_PAUSED
                    )
                    if (closed) markUsed(pkg, e.timestamp)
                }
                UsageEventTypes.FOREGROUND_SERVICE_START -> start(services.getOrPut(pkg) { Tracker() }, cls, e.timestamp)
                UsageEventTypes.FOREGROUND_SERVICE_STOP ->
                    stop(pkg, services.getOrPut(pkg) { Tracker() }, cls, e.timestamp, service = true, countsFromWindowStart = true)
                UsageEventTypes.DEVICE_SHUTDOWN -> {
                    activities.forEach { (p, tr) -> tr.since?.let { addInterval(p, it, e.timestamp, false) }; tr.open.clear(); tr.since = null; tr.seen = true }
                    services.forEach { (p, tr) -> tr.since?.let { addInterval(p, it, e.timestamp, true) }; tr.open.clear(); tr.since = null; tr.seen = true }
                }
            }
        }
        activities.forEach { (p, tr) -> tr.since?.let { addInterval(p, it, windowEnd, false) } }
        services.forEach { (p, tr) -> tr.since?.let { addInterval(p, it, windowEnd, true) } }
        return result.filterValues { it.hasActivity }
    }

    /** Local midnight at or before [t]. */
    fun startOfDay(t: Long, timeZone: TimeZone): Long = Calendar.getInstance(timeZone).run {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /** Next local midnight after [dayStart] (handles 23/25-hour daylight-saving days). */
    fun nextDay(dayStart: Long, timeZone: TimeZone): Long = Calendar.getInstance(timeZone).run {
        timeInMillis = dayStart
        add(Calendar.DAY_OF_MONTH, 1)
        timeInMillis
    }
}

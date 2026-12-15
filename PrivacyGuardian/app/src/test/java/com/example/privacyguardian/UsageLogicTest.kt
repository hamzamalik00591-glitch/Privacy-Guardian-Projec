package com.example.privacyguardian

import com.example.privacyguardian.data.local.dao.AppPermissionWithInfo
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.monitoring.permissions.PermissionPresentation
import com.example.privacyguardian.monitoring.permissions.PermissionState
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.monitoring.usage.OpAccess
import com.example.privacyguardian.monitoring.usage.UsageAggregator
import com.example.privacyguardian.monitoring.usage.UsageEventRecord
import com.example.privacyguardian.monitoring.usage.UsageEventTypes.ACTIVITY_PAUSED
import com.example.privacyguardian.monitoring.usage.UsageEventTypes.ACTIVITY_RESUMED
import com.example.privacyguardian.monitoring.usage.UsageEventTypes.ACTIVITY_STOPPED
import com.example.privacyguardian.monitoring.usage.UsageEventTypes.DEVICE_SHUTDOWN
import com.example.privacyguardian.monitoring.usage.UsageEventTypes.FOREGROUND_SERVICE_START
import com.example.privacyguardian.monitoring.usage.UsageEventTypes.FOREGROUND_SERVICE_STOP
import com.example.privacyguardian.monitoring.usage.UsageKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Pure JVM tests of usage aggregation and AppOps interpretation. All events are fixtures. */
class UsageLogicTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val min = 60_000L
    private val day = 24 * 60 * min
    private val d0 = 1_000L * day // a UTC midnight

    private fun ev(type: Int, t: Long, pkg: String = "test.a", cls: String? = "Main") = UsageEventRecord(pkg, cls, type, t)

    private fun agg(events: List<UsageEventRecord>, start: Long = d0, end: Long = d0 + 2 * day) =
        UsageAggregator.aggregate(events, start, end, utc)

    @Test
    fun resumePause_countsForegroundTimeOpensAndLastUsed() {
        val r = agg(listOf(ev(ACTIVITY_RESUMED, d0 + 60 * min), ev(ACTIVITY_PAUSED, d0 + 90 * min), ev(ACTIVITY_STOPPED, d0 + 91 * min)))
        val u = r.getValue(UsageKey("test.a", d0))
        assertEquals(30 * min, u.foregroundMs)
        assertEquals(1, u.resumeCount)
        assertEquals(d0 + 90 * min, u.lastUsed)
    }

    @Test
    fun switchingActivitiesInsideApp_isOneContinuousForegroundPeriod() {
        val r = agg(
            listOf(
                ev(ACTIVITY_RESUMED, d0 + 10 * min, cls = "A"),
                ev(ACTIVITY_PAUSED, d0 + 20 * min, cls = "A"),
                ev(ACTIVITY_RESUMED, d0 + 20 * min, cls = "B"),
                ev(ACTIVITY_PAUSED, d0 + 30 * min, cls = "B")
            )
        )
        val u = r.getValue(UsageKey("test.a", d0))
        assertEquals(20 * min, u.foregroundMs)
        assertEquals(2, u.resumeCount)
    }

    @Test
    fun intervalAcrossMidnight_isSplitBetweenDays() {
        val r = agg(listOf(ev(ACTIVITY_RESUMED, d0 + day - 10 * min), ev(ACTIVITY_PAUSED, d0 + day + 5 * min)))
        assertEquals(10 * min, r.getValue(UsageKey("test.a", d0)).foregroundMs)
        assertEquals(5 * min, r.getValue(UsageKey("test.a", d0 + day)).foregroundMs)
    }

    @Test
    fun pauseWithoutResumeInWindow_countsFromWindowStart_butStopAloneDoesNot() {
        val paused = agg(listOf(ev(ACTIVITY_PAUSED, d0 + 15 * min), ev(ACTIVITY_STOPPED, d0 + 16 * min)))
        assertEquals(15 * min, paused.getValue(UsageKey("test.a", d0)).foregroundMs)

        val stoppedOnly = agg(listOf(ev(ACTIVITY_STOPPED, d0 + 15 * min)))
        assertTrue(stoppedOnly.isEmpty())
    }

    @Test
    fun stillOpenAtWindowEnd_isClosedAtWindowEnd() {
        val r = agg(listOf(ev(ACTIVITY_RESUMED, d0 + 100 * min)), end = d0 + 130 * min)
        assertEquals(30 * min, r.getValue(UsageKey("test.a", d0)).foregroundMs)
    }

    @Test
    fun foregroundService_isTrackedSeparately() {
        val r = agg(listOf(ev(FOREGROUND_SERVICE_START, d0 + 0, cls = "Sync"), ev(FOREGROUND_SERVICE_STOP, d0 + 120 * min, cls = "Sync")))
        val u = r.getValue(UsageKey("test.a", d0))
        assertEquals(0, u.foregroundMs)
        assertEquals(120 * min, u.foregroundServiceMs)
        assertEquals(0, u.resumeCount)
    }

    @Test
    fun deviceShutdown_closesOpenIntervals() {
        val r = agg(listOf(ev(ACTIVITY_RESUMED, d0 + 10 * min), ev(DEVICE_SHUTDOWN, d0 + 40 * min, pkg = "android", cls = null),
            ev(ACTIVITY_PAUSED, d0 + 300 * min)))
        assertEquals(30 * min, r.getValue(UsageKey("test.a", d0)).foregroundMs)
    }

    @Test
    fun eventsOutsideWindow_areIgnored_andAppsAreSeparate() {
        val r = agg(
            listOf(
                ev(ACTIVITY_RESUMED, d0 - 50 * min, pkg = "test.old"),
                ev(ACTIVITY_RESUMED, d0 + 1 * min, pkg = "test.a"), ev(ACTIVITY_PAUSED, d0 + 2 * min, pkg = "test.a"),
                ev(ACTIVITY_RESUMED, d0 + 3 * min, pkg = "test.b"), ev(ACTIVITY_PAUSED, d0 + 6 * min, pkg = "test.b")
            )
        )
        assertEquals(setOf("test.a", "test.b"), r.keys.map { it.packageName }.toSet())
        assertEquals(3 * min, r.getValue(UsageKey("test.b", d0)).foregroundMs)
    }

    @Test
    fun localDayBoundaries_followTheTimeZone() {
        val karachi = TimeZone.getTimeZone("Asia/Karachi") // UTC+5, no daylight saving
        val t = d0 + 3 * 60 * min // 03:00 UTC = 08:00 local
        assertEquals(d0 - 5 * 60 * min, UsageAggregator.startOfDay(t, karachi))
        assertEquals(day, UsageAggregator.nextDay(d0, utc) - d0)
    }

    @Test
    fun appOpsModes_areCombinedWithTheGrantFlag() {
        assertEquals(OpAccess.ALLOWED, AppOpsCatalog.access(AppOpsCatalog.MODE_ALLOWED, permissionGranted = false))
        assertEquals(OpAccess.DENIED, AppOpsCatalog.access(AppOpsCatalog.MODE_IGNORED, permissionGranted = true))
        assertEquals(OpAccess.ALLOWED, AppOpsCatalog.access(AppOpsCatalog.MODE_DEFAULT, permissionGranted = true))
        assertEquals(OpAccess.DENIED, AppOpsCatalog.access(AppOpsCatalog.MODE_DEFAULT, permissionGranted = false))
        assertEquals(OpAccess.WHILE_IN_USE, AppOpsCatalog.access(AppOpsCatalog.MODE_FOREGROUND, permissionGranted = true))
        assertEquals("android:system_alert_window", AppOpsCatalog.opFor("android.permission.SYSTEM_ALERT_WINDOW", 34))
        assertNull("all-files access op needs API 30", AppOpsCatalog.opFor("android.permission.MANAGE_EXTERNAL_STORAGE", 29))
        assertNull(AppOpsCatalog.opFor("android.permission.CAMERA", 34))
        assertEquals("android.permission.ACCESS_FINE_LOCATION", AppOpsCatalog.permissionFor("android:fine_location"))
    }

    @Test
    fun presentation_usesObservedModes_forSpecialAccessAndLocation() {
        fun info(name: String, granted: Boolean, category: PermissionCategory, dangerous: Boolean) = AppPermissionWithInfo(
            AppPermissionEntity(1, "test.a", name, true, granted, true, 0, 1, 1, 1), category, dangerous, if (dangerous) 1 else 0x1002, null
        )
        val overlay = "android.permission.SYSTEM_ALERT_WINDOW"
        val fine = "android.permission.ACCESS_FINE_LOCATION"
        val rows = listOf(info(overlay, false, PermissionCategory.SPECIAL_ACCESS, false), info(fine, true, PermissionCategory.LOCATION, true))

        val on = PermissionPresentation.group(rows, 34, 34, mapOf(overlay to AppOpsCatalog.MODE_ALLOWED, fine to AppOpsCatalog.MODE_FOREGROUND))
            .sensitive.associateBy { it.name }
        assertEquals(PermissionState.SPECIAL_ACCESS_ON, on.getValue(overlay).state)
        assertEquals(PermissionState.GRANTED, on.getValue(fine).state)
        assertTrue(on.getValue(fine).modeNote!!.contains("while the app is in use"))

        val off = PermissionPresentation.group(rows, 34, 34, mapOf(overlay to AppOpsCatalog.MODE_DEFAULT, fine to AppOpsCatalog.MODE_IGNORED))
            .sensitive.associateBy { it.name }
        assertEquals(PermissionState.SPECIAL_ACCESS_OFF, off.getValue(overlay).state)
        assertEquals(PermissionState.NOT_GRANTED, off.getValue(fine).state) // flag set but op ignored
        assertTrue(off.getValue(fine).modeNote!!.contains("blocked"))

        val unknown = PermissionPresentation.group(rows, 34, 34).sensitive.associateBy { it.name }
        assertEquals(PermissionState.SPECIAL_ACCESS, unknown.getValue(overlay).state)
    }
}

package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.OperationSource
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.monitoring.usage.UsageEventRecord
import com.example.privacyguardian.monitoring.usage.UsageEventTypes
import com.example.privacyguardian.monitoring.usage.UsageMonitor
import com.example.privacyguardian.monitoring.usage.UsageSource
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** Usage/AppOps pass on an in-memory database. Events and modes are SIMULATED fixtures. */
@RunWith(AndroidJUnit4::class)
class UsageMonitorTest {

    private class FakeUsageSource : UsageSource {
        var access = true
        var events: List<UsageEventRecord> = emptyList()
        var lastUsed: Map<String, Long> = emptyMap()
        var modes: MutableMap<Pair<String, String>, Int> = mutableMapOf()
        override fun hasUsageAccess() = access
        override fun events(start: Long, end: Long) = events.filter { it.timestamp in start until end }
        override fun lastTimeUsed(start: Long, end: Long) = lastUsed
        override fun opMode(op: String, uid: Int, packageName: String) = modes[packageName to op]
        override val deviceSdk = 34
    }

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var appSource: FakeAppSource
    private lateinit var usageSource: FakeUsageSource
    private lateinit var notifier: FakeNotifier
    private lateinit var scanner: AppInventoryScanner
    private lateinit var monitor: UsageMonitor
    private val utc = TimeZone.getTimeZone("UTC")
    private val day = TimeUnit.DAYS.toMillis(1)
    private val settings = MonitoringSettingsEntity(inactivityThresholdDays = 7)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        appSource = FakeAppSource()
        usageSource = FakeUsageSource()
        notifier = FakeNotifier()
        scanner = testScanner(db, appSource, notifier)
        val audit = AuditLogger(db.auditLogDao(), KeystoreCipher())
        monitor = UsageMonitor(db, usageSource, AlertRepository(db.alertDao(), audit), notifier, audit)
    }

    @After
    fun tearDown() = db.close()

    private fun now() = System.currentTimeMillis()

    @Test
    fun withoutUsageAccess_nothingIsCollected_andLastUsedStaysUnknown() = runTest {
        appSource.apps = listOf(testSnapshot("test.a"))
        scanner.scan()
        usageSource.access = false

        val report = monitor.run(settings, utc)
        assertFalse(report.usageCollected)
        assertEquals(0, db.usageDao().count())
        assertNull(db.applicationDao().get("test.a")!!.lastUsedAt)
    }

    @Test
    fun usageEvents_becomeDailyRows_andRecollectionUpdatesInsteadOfDuplicating() = runTest {
        appSource.apps = listOf(testSnapshot("test.a"))
        scanner.scan()
        val start = now() - TimeUnit.HOURS.toMillis(2)
        usageSource.events = listOf(
            UsageEventRecord("test.a", "Main", UsageEventTypes.ACTIVITY_RESUMED, start),
            UsageEventRecord("test.a", "Main", UsageEventTypes.ACTIVITY_PAUSED, start + TimeUnit.MINUTES.toMillis(20)),
            UsageEventRecord("test.unknown", "X", UsageEventTypes.ACTIVITY_RESUMED, start) // not in inventory: ignored
        )
        usageSource.lastUsed = mapOf("test.a" to start + TimeUnit.MINUTES.toMillis(20))

        val report = monitor.run(settings, utc)
        assertTrue(report.usageCollected)
        val rows = db.usageDao().getFrom(0)
        assertEquals(listOf("test.a"), rows.map { it.packageName }.distinct())
        assertEquals(TimeUnit.MINUTES.toMillis(20), rows.sumOf { it.totalForegroundMs })
        assertEquals(start + TimeUnit.MINUTES.toMillis(20), db.applicationDao().get("test.a")!!.lastUsedAt)

        monitor.run(settings, utc)
        assertEquals(rows.size, db.usageDao().count())

        // A later scan must keep lastUsedAt (it is not part of the PackageManager snapshot).
        scanner.scan()
        assertEquals(start + TimeUnit.MINUTES.toMillis(20), db.applicationDao().get("test.a")!!.lastUsedAt)
    }

    @Test
    fun inactiveMonitoredAppWithSensitiveGrant_isAlertedOnce() = runTest {
        val longAgo = now() - 60 * day
        appSource.apps = listOf(
            testSnapshot("test.idle", installed = longAgo, permissions = listOf(perm("CAMERA", true))),
            testSnapshot("test.idle.nogrant", installed = longAgo, permissions = listOf(perm("CAMERA", false))),
            testSnapshot("test.fresh", installed = now() - day, permissions = listOf(perm("CAMERA", true)))
        )
        scanner.scan()
        listOf("test.idle", "test.idle.nogrant", "test.fresh").forEach { db.applicationDao().setMonitored(it, true) }
        usageSource.lastUsed = mapOf("test.idle" to now() - 30 * day)

        assertEquals(1, monitor.run(settings, utc).inactiveAlerts)
        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.INACTIVE_APP }
        assertEquals("test.idle", alert.packageName)

        monitor.run(settings, utc)
        assertEquals(1, db.alertDao().observeActive().first().count { it.category == AlertCategory.INACTIVE_APP })
        assertEquals(0L, db.applicationDao().get("test.fresh")!!.lastUsedAt) // no recorded use, but too new to be inactive
    }

    @Test
    fun appOpsModes_areStoredOnChangeOnly_andSpecialAccessTurnedOnAlerts() = runTest {
        appSource.apps = listOf(
            testSnapshot("test.overlay", permissions = listOf(perm("SYSTEM_ALERT_WINDOW", false), perm("ACCESS_FINE_LOCATION", true)))
        )
        appSource.definitions = FakeAppSource.DEFAULT_DEFINITIONS +
            ("android.permission.SYSTEM_ALERT_WINDOW" to com.example.privacyguardian.monitoring.permissions.PermissionDefinition(
                "android.permission.SYSTEM_ALERT_WINDOW", false, 0x1002, "display over other apps"))
        scanner.scan()
        db.applicationDao().setMonitored("test.overlay", true)
        val overlayOp = "android:system_alert_window"
        usageSource.modes[("test.overlay" to overlayOp)] = AppOpsCatalog.MODE_DEFAULT
        usageSource.modes[("test.overlay" to "android:fine_location")] = AppOpsCatalog.MODE_FOREGROUND

        val first = monitor.run(settings, utc)
        assertEquals(2, first.modesChecked)
        assertEquals(0, first.modeChanges) // first observation is the baseline
        assertEquals(2, db.sensitiveOperationDao().getLatestModes().size)

        monitor.run(settings, utc)
        assertEquals(2, db.sensitiveOperationDao().observeForApp("test.overlay", 50).first().size) // unchanged: no new rows

        usageSource.modes[("test.overlay" to overlayOp)] = AppOpsCatalog.MODE_ALLOWED
        val changed = monitor.run(settings, utc)
        assertEquals(1, changed.modeChanges)
        val rows = db.sensitiveOperationDao().observeForApp("test.overlay", 50).first()
        assertTrue(rows.all { it.source == OperationSource.APP_OPS_MODE_CHECK && it.accessTime == null })
        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.PERMISSION_STATE_CHANGED }
        assertTrue(alert.title.contains("Display over other apps"))
        assertEquals(listOf(alert.title), notifier.alerts.map { it.title }) // MEDIUM: notified
    }

    @Test
    fun retention_deletesOldUsage_butKeepsLatestModeBaseline() = runTest {
        appSource.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("ACCESS_FINE_LOCATION", true))))
        scanner.scan()
        usageSource.modes[("test.a" to "android:fine_location")] = AppOpsCatalog.MODE_ALLOWED
        monitor.run(settings, utc)

        // Retention of 0 days: everything older than "now" goes, except the latest mode per (app, op).
        monitor.run(settings.copy(dataRetentionDays = 0), utc)
        assertEquals(1, db.sensitiveOperationDao().getLatestModes().size)
    }
}

package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.VersionEventType
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end scan behaviour on an in-memory database. The app list is a SIMULATED test fixture
 * supplied by [FakeSource]; nothing here reads or changes the real device inventory.
 */
@RunWith(AndroidJUnit4::class)
class AppInventoryScannerTest {

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var source: FakeAppSource
    private lateinit var notifier: FakeNotifier
    private lateinit var scanner: AppInventoryScanner

    private fun snap(pkg: String, code: Long = 1, installed: Long = 100, updated: Long = installed) =
        testSnapshot(pkg, code, installed, updated)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        source = FakeAppSource()
        notifier = FakeNotifier()
        scanner = testScanner(db, source, notifier)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun firstScan_recordsBaseline_withoutAlertsOrNotifications() = runTest {
        source.apps = listOf(snap("test.a"), snap("test.b"))
        val report = scanner.scan()

        assertTrue(report.isBaseline)
        assertEquals(2, report.visibleApps)
        assertEquals(0, report.newApps)
        assertEquals(2, db.applicationDao().observeInstalledCount().first())
        assertTrue(db.alertDao().observeActive().first().isEmpty())
        assertTrue(notifier.newApps.isEmpty())
        assertEquals(VersionEventType.FIRST_SEEN, db.applicationDao().observeVersionHistory("test.a").first().single().eventType)
        assertNotNull(db.settingsDao().get()?.lastFullScanAt)
    }

    @Test
    fun newInstall_afterBaseline_alertsAndNotifiesOnce() = runTest {
        source.apps = listOf(snap("test.a"))
        scanner.scan()

        source.apps = listOf(snap("test.a"), snap("test.new", installed = 200))
        val report = scanner.scan()
        assertEquals(1, report.newApps)
        val alert = db.alertDao().observeActive().first().single()
        assertEquals(AlertCategory.NEW_APP_INSTALLED, alert.category)
        assertEquals("test.new", alert.packageName)
        assertEquals(listOf("test.new" to false), notifier.newApps)
        assertFalse(db.applicationDao().get("test.new")!!.isMonitored) // user decides

        // Scanning again sees no change and must not alert or notify a second time.
        scanner.scan()
        assertEquals(1, db.alertDao().observeActive().first().size)
        assertEquals(1, notifier.newApps.size)
    }

    @Test
    fun autoMonitorSetting_appliesOnlyToNewApps() = runTest {
        db.settingsDao().upsert(MonitoringSettingsEntity(autoMonitorNewApps = true))
        source.apps = listOf(snap("test.a"))
        scanner.scan()
        assertFalse("baseline apps are not auto-monitored", db.applicationDao().get("test.a")!!.isMonitored)

        source.apps = listOf(snap("test.a"), snap("test.new", installed = 200))
        scanner.scan()
        assertTrue(db.applicationDao().get("test.new")!!.isMonitored)
        assertEquals(listOf("test.new" to true), notifier.newApps)
    }

    @Test
    fun update_ofMonitoredApp_recordsHistoryAndAlerts_unmonitoredOnlyHistory() = runTest {
        source.apps = listOf(snap("test.mon"), snap("test.plain"))
        scanner.scan()
        db.applicationDao().setMonitored("test.mon", true)

        source.apps = listOf(snap("test.mon", code = 2, updated = 300), snap("test.plain", code = 2, updated = 300))
        val report = scanner.scan()
        assertEquals(2, report.updatedApps)

        val update = db.applicationDao().observeVersionHistory("test.plain").first()
            .single { it.eventType == VersionEventType.UPDATED }
        assertEquals(2L, update.versionCode)
        assertEquals(1L, update.previousVersionCode)

        val alerts = db.alertDao().observeActive().first()
        assertEquals(listOf("test.mon"), alerts.map { it.packageName })
        assertEquals(AlertCategory.APP_UPDATED, alerts.single().category)
        assertTrue(db.applicationDao().get("test.mon")!!.isMonitored) // choice survives the update
    }

    @Test
    fun removal_keepsRowAndHistory_reinstallContinuesIt() = runTest {
        source.apps = listOf(snap("test.a"))
        scanner.scan()
        db.applicationDao().setMonitored("test.a", true)

        source.apps = emptyList()
        assertEquals(1, scanner.scan().removedApps)
        val removed = db.applicationDao().get("test.a")!!
        assertFalse(removed.isInstalled)
        assertEquals(0, db.applicationDao().observeInstalledCount().first())

        source.apps = listOf(snap("test.a", installed = 700))
        val report = scanner.scan()
        assertEquals(1, report.newApps)
        val back = db.applicationDao().get("test.a")!!
        assertTrue(back.isInstalled)
        assertTrue("monitoring choice is remembered", back.isMonitored)
        val events = db.applicationDao().observeVersionHistory("test.a").first().map { it.eventType }.toSet()
        assertEquals(setOf(VersionEventType.FIRST_SEEN, VersionEventType.REMOVED, VersionEventType.INSTALLED), events)
    }

    @Test
    fun notifyNewAppsOff_storesAlertButDoesNotNotify() = runTest {
        db.settingsDao().upsert(MonitoringSettingsEntity(notifyNewApps = false))
        source.apps = listOf(snap("test.a"))
        scanner.scan()
        source.apps = listOf(snap("test.a"), snap("test.new", installed = 200))
        scanner.scan()
        assertEquals(1, db.alertDao().observeActive().first().size)
        assertTrue(notifier.newApps.isEmpty())
    }
}

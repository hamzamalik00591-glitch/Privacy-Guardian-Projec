package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Permission pass of the inventory scan on an in-memory database with SIMULATED fixture apps. */
@RunWith(AndroidJUnit4::class)
class PermissionScanTest {

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var source: FakeAppSource
    private lateinit var notifier: FakeNotifier
    private lateinit var scanner: AppInventoryScanner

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

    private suspend fun history(pkg: String) = db.permissionDao().observeHistory(pkg).first()

    @Test
    fun firstScan_storesPermissionState_andCatalogue_withoutHistory() = runTest {
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", true), perm("INTERNET", true))))
        val report = scanner.scan()

        assertTrue(report.permissionsScanned)
        assertEquals(0, report.permissionChanges)
        val rows = db.permissionDao().getAppPermissions("test.a").associateBy { it.permissionName }
        assertTrue(rows.getValue("android.permission.CAMERA").isGranted)
        assertTrue(history("test.a").isEmpty())
        val camera = db.permissionDao().getCatalogueEntry("android.permission.CAMERA")!!
        assertEquals(PermissionCategory.CAMERA, camera.category)
        assertTrue(camera.isDangerous)
    }

    @Test
    fun update_addingSensitivePermission_toMonitoredApp_recordsHistoryAlertsAndNotifies() = runTest {
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("INTERNET", true))))
        scanner.scan()
        db.applicationDao().setMonitored("test.a", true)

        source.apps = listOf(
            testSnapshot("test.a", code = 2, updated = 200,
                permissions = listOf(perm("INTERNET", true), perm("ACCESS_BACKGROUND_LOCATION"), perm("CAMERA")))
        )
        val report = scanner.scan()

        assertEquals(2, report.permissionChanges)
        val changes = history("test.a")
        assertTrue(changes.all { it.changeType == PermissionChangeType.NEWLY_DECLARED && it.appVersionCode == 2L })

        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.NEW_SENSITIVE_PERMISSION }
        assertEquals(AlertSeverity.HIGH, alert.severity) // background location is HIGH sensitivity
        assertTrue(alert.evidenceSummary.contains("android.permission.ACCESS_BACKGROUND_LOCATION"))
        assertEquals(listOf(alert.title), notifier.alerts.map { it.title })

        // Same state on the next scan: no new history, no duplicate alert.
        scanner.scan()
        assertEquals(2, history("test.a").size)
        assertEquals(1, notifier.alerts.size)
    }

    @Test
    fun unmonitoredApp_getsHistoryButNoAlerts() = runTest {
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("INTERNET", true))))
        scanner.scan()
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("INTERNET", true), perm("RECORD_AUDIO"))))
        scanner.scan()

        assertEquals(PermissionChangeType.NEWLY_DECLARED, history("test.a").single().changeType)
        assertTrue(db.alertDao().observeActive().first().none { it.category == AlertCategory.NEW_SENSITIVE_PERMISSION })
    }

    @Test
    fun grantAndRevoke_areRecorded_grantAlertsOnlyForMonitored() = runTest {
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", false))))
        scanner.scan()
        db.applicationDao().setMonitored("test.a", true)

        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", true))))
        scanner.scan()
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", false))))
        scanner.scan()

        val types = history("test.a").map { it.changeType }.toSet()
        assertEquals(setOf(PermissionChangeType.GRANTED, PermissionChangeType.REVOKED), types)
        val alerts = db.alertDao().observeActive().first().filter { it.category == AlertCategory.PERMISSION_STATE_CHANGED }
        assertEquals(1, alerts.size) // grant alerts only; revocations are history
        assertEquals(AlertSeverity.LOW, alerts.single().severity)
    }

    @Test
    fun newInstallAfterBaseline_isPermissionBaseline_andAlertListsSensitivePermissions() = runTest {
        source.apps = listOf(testSnapshot("test.a"))
        scanner.scan()
        source.apps = listOf(
            testSnapshot("test.a"),
            testSnapshot("test.new", installed = 300, permissions = listOf(perm("READ_CONTACTS"), perm("INTERNET", true)))
        )
        scanner.scan()

        assertTrue("a fresh install's permissions are its baseline", history("test.new").isEmpty())
        val install = db.alertDao().observeActive().first().single { it.category == AlertCategory.NEW_APP_INSTALLED }
        assertTrue(install.evidenceSummary.contains("Read contacts"))
    }

    @Test
    fun upgradeFromPhase2_existingAppsWithoutPermissionRows_areBaselinedNotReported() = runTest {
        // Phase 2 scanned apps but stored no permissions.
        db.settingsDao().upsert(MonitoringSettingsEntity(permissionMonitoringEnabled = false))
        source.apps = listOf(testSnapshot("test.a", permissions = listOf(perm("CAMERA", true))))
        val off = scanner.scan()
        assertFalse(off.permissionsScanned)
        assertEquals(0, db.permissionDao().countAppPermissions())

        db.settingsDao().upsert(MonitoringSettingsEntity(permissionMonitoringEnabled = true))
        scanner.scan()
        assertEquals(1, db.permissionDao().countAppPermissions())
        assertTrue(history("test.a").isEmpty())
    }

    @Test
    fun undefinedPermission_isStoredAsNotApplicable_andOverviewCountsOnlyGrantedRuntime() = runTest {
        source.apps = listOf(
            testSnapshot("test.a", permissions = listOf(perm("CAMERA", true), perm("POST_NOTIFICATIONS", false), perm("INTERNET", true))),
            testSnapshot("test.b", permissions = listOf(perm("CAMERA", false)))
        )
        source.definitions = FakeAppSource.DEFAULT_DEFINITIONS // POST_NOTIFICATIONS deliberately undefined
        scanner.scan()

        val rows = db.permissionDao().getAppPermissions("test.a").associateBy { it.permissionName }
        assertFalse(rows.getValue("android.permission.POST_NOTIFICATIONS").isApplicable)
        val counts = db.permissionDao().observeGrantedCategoryCounts().first().associateBy { it.category }
        assertEquals(1, counts.getValue(PermissionCategory.CAMERA).allApps)
        assertFalse(counts.containsKey(PermissionCategory.NETWORK)) // INTERNET is not a runtime permission

        val inCamera = db.permissionDao().observeAppsInCategory(PermissionCategory.CAMERA).first()
        assertEquals(listOf("test.a" to true, "test.b" to false), inCamera.map { it.packageName to it.granted })
    }
}

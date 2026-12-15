package com.example.privacyguardian

import com.example.privacyguardian.monitoring.apps.AppChange
import com.example.privacyguardian.monitoring.apps.AppInventoryDiff
import com.example.privacyguardian.monitoring.apps.InstalledAppSnapshot
import com.example.privacyguardian.ui.navigation.DeepLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests of the inventory comparison. All packages are test fixtures. */
class AppInventoryDiffTest {

    private fun snap(pkg: String, code: Long = 1, installed: Long = 100, updated: Long = 100) = InstalledAppSnapshot(
        packageName = pkg, appLabel = pkg, uid = 10_000, versionName = "v$code", versionCode = code,
        targetSdk = 34, minSdk = 24, isSystemApp = false, installerPackage = null,
        firstInstallTime = installed, lastUpdateTime = updated
    )

    private fun stored(s: InstalledAppSnapshot, isInstalled: Boolean = true, monitored: Boolean = false) =
        s.toEntity(previous = null, monitoredIfNew = monitored, now = 50).copy(isInstalled = isInstalled)

    private inline fun <reified T : AppChange> List<AppChange>.only(): T = filterIsInstance<T>().single()

    @Test
    fun baseline_marksEverythingFirstSeen() {
        val changes = AppInventoryDiff.compute(emptyList(), listOf(snap("test.a"), snap("test.b")), isBaseline = true)
        assertEquals(2, changes.size)
        assertTrue(changes.all { it is AppChange.FirstSeen })
    }

    @Test
    fun afterBaseline_unknownPackageIsInstalled() {
        val a = snap("test.a")
        val changes = AppInventoryDiff.compute(listOf(stored(a)), listOf(a, snap("test.new")), isBaseline = false)
        val installed = changes.only<AppChange.Installed>()
        assertEquals("test.new", installed.packageName)
        assertFalse(installed.isReinstall)
        assertEquals("test.a", changes.only<AppChange.Unchanged>().packageName)
    }

    @Test
    fun versionCodeChange_isUpdate_andDowngradeIsFlagged() {
        val old = snap("test.a", code = 5)
        val up = AppInventoryDiff.compute(listOf(stored(old)), listOf(snap("test.a", code = 6, updated = 200)), false)
        val update = up.only<AppChange.Updated>()
        assertEquals(5, update.previous.versionCode)
        assertFalse(update.isDowngrade)

        val down = AppInventoryDiff.compute(listOf(stored(old)), listOf(snap("test.a", code = 4, updated = 200)), false)
        assertTrue(down.only<AppChange.Updated>().isDowngrade)
    }

    @Test
    fun sameVersionReinstalledOverItself_isUpdate() {
        val old = snap("test.a")
        val changes = AppInventoryDiff.compute(listOf(stored(old)), listOf(snap("test.a", updated = 300)), false)
        assertEquals("test.a", changes.only<AppChange.Updated>().packageName)
    }

    @Test
    fun missingPackage_isRemoved_onlyOnce() {
        val a = snap("test.a")
        val first = AppInventoryDiff.compute(listOf(stored(a)), emptyList(), false)
        assertEquals("test.a", first.only<AppChange.Removed>().packageName)

        // Already recorded as removed: no second removal event.
        val second = AppInventoryDiff.compute(listOf(stored(a, isInstalled = false)), emptyList(), false)
        assertTrue(second.isEmpty())
    }

    @Test
    fun removedThenBack_isReinstall_keepingMonitoringChoice() {
        val a = snap("test.a")
        val changes = AppInventoryDiff.compute(
            listOf(stored(a, isInstalled = false, monitored = true)), listOf(snap("test.a", installed = 500, updated = 500)), false
        )
        val installed = changes.only<AppChange.Installed>()
        assertTrue(installed.isReinstall)
        val row = installed.app.toEntity(installed.previous, monitoredIfNew = false, now = 600)
        assertTrue(row.isMonitored)
        assertEquals(50, row.firstSeenAt) // history continues from the first sighting
    }

    @Test
    fun uninstallAndReinstallBetweenScans_isDetectedByInstallTime() {
        val a = snap("test.a", installed = 100)
        val changes = AppInventoryDiff.compute(listOf(stored(a)), listOf(snap("test.a", installed = 900, updated = 900)), false)
        assertTrue(changes.only<AppChange.Installed>().isReinstall)
    }

    @Test
    fun deepLinkPackageValidation() {
        assertTrue(DeepLinks.isValidPackageName("com.example.app"))
        assertTrue(DeepLinks.isValidPackageName("a.b_c.D9"))
        assertFalse(DeepLinks.isValidPackageName("nodots"))
        assertFalse(DeepLinks.isValidPackageName("com..double"))
        assertFalse(DeepLinks.isValidPackageName("com.example/../evil"))
        assertFalse(DeepLinks.isValidPackageName("1com.example"))
    }
}

package com.example.privacyguardian

import com.example.privacyguardian.data.local.dao.AppPermissionWithInfo
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.monitoring.permissions.ObservedPermission
import com.example.privacyguardian.monitoring.permissions.PermissionAnalyzer
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.PermissionDiff
import com.example.privacyguardian.monitoring.permissions.PermissionPresentation
import com.example.privacyguardian.monitoring.permissions.PermissionState
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests of permission comparison, classification and presentation. Fixture data only. */
class PermissionLogicTest {

    private val cam = "android.permission.CAMERA"
    private val mic = "android.permission.RECORD_AUDIO"
    private val net = "android.permission.INTERNET"
    private val overlay = "android.permission.SYSTEM_ALERT_WINDOW"

    private fun obs(name: String, granted: Boolean = false, applicable: Boolean = true) =
        ObservedPermission(name, granted, applicable, flags = if (granted) 2 else 0, specialAccess = PermissionCatalog.isSpecialAccess(name))

    private fun row(name: String, granted: Boolean = false, declared: Boolean = true, applicable: Boolean = true, id: Long = 1) =
        AppPermissionEntity(
            id = id, packageName = "test.a", permissionName = name, isDeclared = declared, isGranted = granted,
            isApplicable = applicable, requestFlags = if (granted) 2 else 0,
            firstObservedAt = 10, lastObservedAt = 10, lastChangedAt = 10
        )

    @Test
    fun baseline_storesRows_withoutHistory() {
        val r = PermissionDiff.compute("test.a", emptyList(), listOf(obs(cam), obs(net, true)), recordChanges = false, now = 100)
        assertEquals(2, r.rows.size)
        assertTrue(r.rows.all { it.id == 0L && it.firstObservedAt == 100L })
        assertTrue(r.deltas.isEmpty())
    }

    @Test
    fun newDeclaration_grant_revoke_andRemoval_areDetected() {
        val prior = listOf(row(cam, granted = false, id = 1), row(mic, granted = true, id = 2), row(net, granted = true, id = 3))
        val current = listOf(obs(cam, granted = true), obs(net, granted = true), obs("android.permission.READ_CONTACTS"))
        val r = PermissionDiff.compute("test.a", prior, current, recordChanges = true, now = 100)
        val byName = r.deltas.associateBy { it.name }

        assertEquals(PermissionChangeType.GRANTED, byName[cam]!!.type)
        assertEquals(PermissionChangeType.NEWLY_DECLARED, byName["android.permission.READ_CONTACTS"]!!.type)
        assertEquals(PermissionChangeType.DECLARATION_REMOVED, byName[mic]!!.type)
        assertNull("unchanged permission produces no change", byName[net])

        // Only new or changed rows are written; existing ids are kept for @Update.
        val rows = r.rows.associateBy { it.permissionName }
        assertEquals(1L, rows[cam]!!.id)
        assertEquals(0L, rows["android.permission.READ_CONTACTS"]!!.id)
        assertEquals(false, rows[mic]!!.isDeclared)
        assertNull(rows[net])
    }

    @Test
    fun revoked_isRecorded() {
        val r = PermissionDiff.compute("test.a", listOf(row(cam, granted = true)), listOf(obs(cam, granted = false)), true, 100)
        assertEquals(PermissionChangeType.REVOKED, r.deltas.single().type)
    }

    @Test
    fun specialAccessGrantFlag_isNotReportedAsGrantOrRevoke() {
        val r = PermissionDiff.compute("test.a", listOf(row(overlay, granted = false)), listOf(obs(overlay, granted = true)), true, 100)
        assertTrue(r.deltas.isEmpty())
    }

    @Test
    fun applicabilityChange_isRecorded() {
        val r = PermissionDiff.compute("test.a", listOf(row(cam, applicable = false)), listOf(obs(cam, applicable = true)), true, 100)
        assertEquals(PermissionChangeType.BECAME_APPLICABLE, r.deltas.single().type)
    }

    @Test
    fun redeclaredAfterRemoval_isNewlyDeclaredAgain() {
        val r = PermissionDiff.compute("test.a", listOf(row(cam, declared = false)), listOf(obs(cam)), true, 100)
        assertEquals(PermissionChangeType.NEWLY_DECLARED, r.deltas.single().type)
        assertEquals(1L, r.rows.single().id)
    }

    @Test
    fun catalogue_classifiesKnownAndUnknownPermissions() {
        assertEquals(PermissionCategory.MICROPHONE, PermissionCatalog.category(mic))
        assertEquals(Sensitivity.HIGH, PermissionCatalog.sensitivity("android.permission.ACCESS_BACKGROUND_LOCATION", true))
        assertEquals(Sensitivity.NONE, PermissionCatalog.sensitivity(net, false))
        assertEquals(Sensitivity.LOW, PermissionCatalog.sensitivity("com.vendor.permission.X", isDangerous = true))
        assertEquals(PermissionCategory.OTHER, PermissionCatalog.category("com.vendor.permission.X"))
        assertEquals("Camera", PermissionCatalog.displayName(cam))
        assertEquals("X", PermissionCatalog.displayName("com.vendor.permission.X"))
        assertTrue(PermissionCatalog.isSpecialAccess(overlay))
    }

    @Test
    fun notApplicableRules() {
        val write = "android.permission.WRITE_EXTERNAL_STORAGE"
        val read = "android.permission.READ_EXTERNAL_STORAGE"
        assertNotNull(PermissionCatalog.notApplicableReason(write, true, deviceSdk = 34, targetSdk = 30))
        assertNull(PermissionCatalog.notApplicableReason(write, true, deviceSdk = 34, targetSdk = 29))
        assertNotNull(PermissionCatalog.notApplicableReason(read, true, deviceSdk = 33, targetSdk = 33))
        assertNull(PermissionCatalog.notApplicableReason(read, true, deviceSdk = 32, targetSdk = 33))
        val undefined = PermissionCatalog.notApplicableReason("android.permission.POST_NOTIFICATIONS", false, deviceSdk = 30, targetSdk = 34)
        assertTrue(undefined!!.contains("33"))
        assertNull(PermissionCatalog.notApplicableReason(cam, true, 34, 34))
    }

    @Test
    fun presentation_groupsAndLabelsHonestly() {
        fun info(r: AppPermissionEntity, dangerous: Boolean, protection: Int = 1) =
            AppPermissionWithInfo(r, PermissionCatalog.category(r.permissionName), dangerous, protection, null)
        val groups = PermissionPresentation.group(
            listOf(
                info(row(cam, granted = true, id = 1), true),
                info(row(mic, granted = false, id = 2), true),
                info(row(overlay, granted = false, id = 3), false, protection = 0x1002),
                info(row(net, granted = true, id = 4), false, protection = 0),
                info(row("android.permission.READ_SMS", declared = false, id = 5), true),
                info(row("android.permission.POST_NOTIFICATIONS", applicable = false, id = 6), false, PermissionAnalyzer.UNDEFINED_PROTECTION)
            ),
            deviceSdk = 30, targetSdk = 34
        )
        val states = groups.sensitive.associate { it.name to it.state }
        assertEquals(PermissionState.GRANTED, states[cam])
        assertEquals(PermissionState.NOT_GRANTED, states[mic])
        assertEquals(PermissionState.SPECIAL_ACCESS, states[overlay])
        assertEquals(overlay, groups.sensitive.first().name) // HIGH sensitivity sorts first
        assertEquals(setOf(net, "android.permission.POST_NOTIFICATIONS"), groups.other.map { it.name }.toSet())
        assertEquals(PermissionState.NOT_APPLICABLE, groups.other.first { it.name.endsWith("POST_NOTIFICATIONS") }.state)
        assertEquals(PermissionState.NO_LONGER_DECLARED, groups.noLongerDeclared.single().state)
        assertEquals(1, groups.sensitiveGranted)
    }
}

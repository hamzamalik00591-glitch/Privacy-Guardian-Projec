package com.example.privacyguardian

import com.example.privacyguardian.ai.risk.BehaviourSignal
import com.example.privacyguardian.ai.risk.NetworkDay
import com.example.privacyguardian.ai.risk.RiskEngine
import com.example.privacyguardian.ai.risk.RiskInputs
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.RiskCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests of the explainable risk rules. All inputs are fixtures. */
class RiskEngineTest {

    private val p = "android.permission."

    private fun inputs(
        system: Boolean = false, target: Int = 34, installer: String? = "com.android.vending",
        granted: List<String> = emptyList(), special: List<String> = emptyList(),
        declared: List<String> = emptyList(), recentGrants: List<String> = emptyList(),
        inactiveDays: Int? = 0, bg: Float? = 0f, fg: Float? = 30f,
        behaviour: BehaviourSignal? = null, network: NetworkDay? = null
    ) = RiskInputs(system, target, installer, granted, special, declared, recentGrants, inactiveDays, 7, bg, fg, behaviour, network)

    @Test
    fun networkFactor_onlyOnMonitoredDays_whenDataSentWithoutUse() {
        val mb = 1_048_576L
        assertTrue(RiskEngine.assess(inputs()).unassessed.any { it.id == "NETWORK" })
        val sent = RiskEngine.assess(inputs(fg = 2f, network = NetworkDay(40, 6, 12 * mb)))
        assertEquals(8, sent.factors.single { it.id == "NETWORK_WITHOUT_USE" }.points)
        assertEquals(DataProvenance.OBSERVED, sent.factors.single().provenance)
        assertTrue(sent.unassessed.none { it.id == "NETWORK" })
        assertTrue(RiskEngine.assess(inputs(fg = 30f, network = NetworkDay(40, 6, 12 * mb))).factors.isEmpty()) // used normally
        assertTrue(RiskEngine.assess(inputs(fg = 2f, network = NetworkDay(3, 1, mb))).factors.isEmpty()) // little data
        assertTrue(RiskEngine.assess(inputs(fg = null, network = NetworkDay(40, 6, 12 * mb))).factors.isEmpty()) // usage unknown
    }

    private fun ids(input: RiskInputs) = RiskEngine.assess(input).factors.associate { it.id to it.points }

    @Test
    fun cleanStoreApp_scoresZero_andListsWhatWasNotAssessed() {
        val r = RiskEngine.assess(inputs(inactiveDays = null))
        assertEquals(0, r.score)
        assertEquals(RiskCategory.LOW, r.category)
        assertTrue(r.factors.isEmpty())
        assertEquals(setOf("NETWORK", "INACTIVE_WITH_ACCESS"), r.unassessed.map { it.id }.toSet())
        assertNull(r.mlContribution)
    }

    @Test
    fun permissionFactors_haveCaps() {
        val high = listOf("READ_SMS", "SEND_SMS", "READ_CALL_LOG").map { p + it }   // 3 x 10, cap 25
        val medium = listOf("CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "ACCESS_FINE_LOCATION", "READ_PHONE_STATE").map { p + it } // 5 x 4, cap 16
        val f = ids(inputs(granted = high + medium))
        assertEquals(25, f["HIGH_SENSITIVITY_GRANTED"])
        assertEquals(16, f["SENSITIVE_GRANTED"])
        assertEquals(41, RiskEngine.assess(inputs(granted = high + medium)).score)
    }

    @Test
    fun specialAccess_newPermissions_andRecentGrants() {
        val f = ids(
            inputs(
                special = listOf(p + "SYSTEM_ALERT_WINDOW", p + "PACKAGE_USAGE_STATS"),
                declared = listOf(p + "CAMERA", p + "RECORD_AUDIO", p + "READ_CONTACTS"),
                recentGrants = listOf(p + "CAMERA")
            )
        )
        assertEquals(20, f["SPECIAL_ACCESS_ON"])
        assertEquals(16, f["NEW_SENSITIVE_PERMISSION"]) // 3 x 8, cap 16
        assertEquals(4, f["RECENTLY_GRANTED"])
    }

    @Test
    fun installSource_onlyCountsForUserApps() {
        assertEquals(6, ids(inputs(installer = null))["UNKNOWN_SOURCE"])
        assertEquals(6, ids(inputs(installer = "com.google.android.packageinstaller"))["SIDELOADED"])
        assertEquals(6, ids(inputs(installer = "com.android.shell"))["SIDELOADED"])
        assertTrue(ids(inputs(installer = "com.android.vending")).isEmpty())
        assertTrue("other installers make no claim", ids(inputs(installer = "com.example.mdm")).isEmpty())
        assertTrue("system apps come with the device", ids(inputs(system = true, installer = null)).isEmpty())
    }

    @Test
    fun targetSdk_inactivity_andBackgroundWithoutUse() {
        assertEquals(15, ids(inputs(target = 22))["LEGACY_TARGET_SDK"])
        assertEquals(6, ids(inputs(target = 28))["OLD_TARGET_SDK"])
        assertTrue(ids(inputs(target = 29)).isEmpty())

        assertEquals(10, ids(inputs(inactiveDays = 30, granted = listOf(p + "CAMERA")))["INACTIVE_WITH_ACCESS"])
        assertNull("inactive but no sensitive access", ids(inputs(inactiveDays = 30))["INACTIVE_WITH_ACCESS"])

        assertEquals(8, ids(inputs(bg = 120f, fg = 2f))["BACKGROUND_WITHOUT_USE"])
        assertNull("music app used on screen", ids(inputs(bg = 120f, fg = 40f))["BACKGROUND_WITHOUT_USE"])
    }

    @Test
    fun mlPoints_areBounded_soTheModelAloneCannotExceedMedium() {
        fun ml(score: Float, flagged: Boolean, age: Int = 1) = BehaviourSignal(AnomalyMethod.ML_LITERT, score, flagged, age, "ae-test")
        val maxed = RiskEngine.assess(inputs(behaviour = ml(1f, true)))
        assertEquals(RiskEngine.MAX_ML_POINTS, maxed.mlContribution)
        assertEquals(30, maxed.score)
        assertEquals(RiskCategory.MEDIUM, maxed.category)
        assertEquals(0, maxed.ruleScore)
        assertEquals(DataProvenance.INFERRED, maxed.factors.single().provenance)

        assertEquals(10, RiskEngine.assess(inputs(behaviour = ml(1f, false))).mlContribution) // unflagged: max a third
        assertEquals(0, RiskEngine.assess(inputs(behaviour = ml(0.2f, false))).mlContribution)
        assertTrue(RiskEngine.assess(inputs(behaviour = ml(0.2f, false))).factors.isEmpty())
        assertNull("stale results are ignored", RiskEngine.assess(inputs(behaviour = ml(1f, true, age = 8))).mlContribution)
    }

    @Test
    fun statisticalFlag_isARuleFactor_notMlPoints() {
        val stat = BehaviourSignal(AnomalyMethod.STATISTICAL_FALLBACK, 0.9f, true, 1, "zscore-v1")
        val r = RiskEngine.assess(inputs(behaviour = stat))
        assertNull(r.mlContribution)
        assertEquals(10, r.ruleScore)
        assertEquals("STATISTICAL_ANOMALY", r.factors.single().id)
    }

    @Test
    fun totalIsCappedAt100_categoriesFollowThresholds_andSignatureTracksFactors() {
        val worst = inputs(
            target = 22, installer = null,
            granted = listOf("READ_SMS", "SEND_SMS", "READ_CALL_LOG", "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "ACCESS_FINE_LOCATION").map { p + it },
            special = listOf(p + "SYSTEM_ALERT_WINDOW", p + "MANAGE_EXTERNAL_STORAGE"),
            declared = listOf(p + "CAMERA", p + "READ_SMS"), inactiveDays = 30, bg = 200f, fg = 0f,
            behaviour = BehaviourSignal(AnomalyMethod.ML_LITERT, 1f, true, 0, "ae-test")
        )
        val r = RiskEngine.assess(worst)
        assertEquals(100, r.score)
        assertEquals(RiskCategory.CRITICAL, r.category)
        assertTrue(r.ruleScore > 100) // rules alone exceed the cap; the total does not
        assertEquals(r.factors.sortedByDescending { it.points }, r.factors)

        // Category boundaries: 2 high (20) + 1 medium (4) = 24 Low; + 2 medium (8) = 28 Medium.
        val sms = listOf(p + "READ_SMS", p + "SEND_SMS")
        assertEquals(RiskCategory.LOW, RiskEngine.assess(inputs(granted = sms + (p + "CAMERA"))).category)
        assertEquals(24, RiskEngine.assess(inputs(granted = sms + (p + "CAMERA"))).score)
        assertEquals(RiskCategory.MEDIUM, RiskEngine.assess(inputs(granted = sms + listOf(p + "CAMERA", p + "RECORD_AUDIO"))).category)
        assertNotEquals(
            RiskEngine.assess(inputs(granted = listOf(p + "CAMERA"))).signature,
            RiskEngine.assess(inputs(granted = listOf(p + "CAMERA", p + "RECORD_AUDIO"))).signature
        )
    }
}

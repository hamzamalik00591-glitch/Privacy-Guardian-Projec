package com.example.privacyguardian

import com.example.privacyguardian.ai.anomaly.StatisticalBaseline
import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.ai.features.BehaviourFeatures
import com.example.privacyguardian.ai.features.FeatureInputs
import com.example.privacyguardian.data.local.entities.BaselineStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests of feature building and the statistical detector. All values are fixtures. */
class BehaviourLogicTest {

    private val hour = 3_600_000L

    private fun inputs(
        fgMin: Long = 30, launches: Int = 5, fgsMin: Long? = 0, lastUse: Long? = 20 * hour,
        network: Boolean = false, appOps: Int? = 0
    ) = FeatureInputs(
        windowStart = 0, windowEnd = 24 * hour,
        foregroundMs = fgMin * 60_000, launches = launches,
        foregroundServiceMs = fgsMin?.let { it * 60_000 }, lastUseAtOrBefore = lastUse,
        grantedDangerous = 3, permissionChanges = 0, appOpsModeChanges = appOps,
        networkConnections = if (network) 10 else null, distinctDestinations = if (network) 2 else null,
        bytesOut = if (network) 2048 else null, versionChanged = false, priorAnomalies = 0
    )

    private fun vector(fgMin: Long = 30, launches: Int = 5, fgsMin: Long? = 0) =
        BehaviourFeatures.build(inputs(fgMin, launches, fgsMin))

    @Test
    fun featureVector_hasTwelveValuesInSchemaOrder_andNullForUnavailable() {
        val v = BehaviourFeatures.build(inputs())
        assertEquals(12, v.size)
        assertEquals(30f, v[BehaviourFeature.FOREGROUND_MINUTES.ordinal])
        assertEquals(5f, v[BehaviourFeature.LAUNCHES.ordinal])
        assertEquals(4f, v[BehaviourFeature.HOURS_SINCE_LAST_USE.ordinal])
        assertEquals(3f, v[BehaviourFeature.GRANTED_DANGEROUS_PERMISSIONS.ordinal])
        assertNull("network monitoring off -> unavailable, not 0", v[BehaviourFeature.NETWORK_CONNECTIONS.ordinal])
        assertNull(v[BehaviourFeature.KILOBYTES_OUT.ordinal])

        val withNet = BehaviourFeatures.build(inputs(network = true, fgsMin = null, appOps = null, lastUse = null))
        assertEquals(2f, withNet[BehaviourFeature.KILOBYTES_OUT.ordinal])
        assertNull("pre-Android 10", withNet[BehaviourFeature.FOREGROUND_SERVICE_MINUTES.ordinal])
        assertNull(withNet[BehaviourFeature.APPOPS_MODE_CHANGES.ordinal])
        assertEquals(BehaviourFeature.MAX_HOURS_SINCE_USE, withNet[BehaviourFeature.HOURS_SINCE_LAST_USE.ordinal])
    }

    @Test
    fun baseline_isLearningUntilSevenDays_andNotScoredBefore() {
        val six = StatisticalBaseline.profile(List(6) { vector() })
        assertEquals(BaselineStatus.LEARNING, six.status)
        assertNull(StatisticalBaseline.score(vector(fgsMin = 500), six))

        val seven = StatisticalBaseline.profile(List(7) { vector() })
        assertEquals(BaselineStatus.ESTABLISHED, seven.status)
        assertEquals(BaselineStatus.INSUFFICIENT_DATA, StatisticalBaseline.profile(emptyList()).status)
    }

    @Test
    fun stats_ignoreUnavailableValues() {
        val p = StatisticalBaseline.profile(listOf(vector(fgMin = 10), vector(fgMin = 30)))
        val fg = p.stats[BehaviourFeature.FOREGROUND_MINUTES.ordinal]!!
        assertEquals(20f, fg.mean, 0.001f)
        assertEquals(14.142f, fg.std, 0.01f)
        assertNull(p.stats[BehaviourFeature.NETWORK_CONNECTIONS.ordinal])
    }

    @Test
    fun suddenBackgroundActivity_isFlagged_withEvidence() {
        val baseline = StatisticalBaseline.profile(List(10) { vector(fgsMin = 0) })
        val result = StatisticalBaseline.score(vector(fgsMin = 120), baseline)
        assertNotNull(result)
        assertTrue(result!!.isAnomalous)
        assertEquals(BehaviourFeature.FOREGROUND_SERVICE_MINUTES, result.deviations.first().feature)
        assertEquals(24f, result.maxZ, 0.01f) // (120 - 0) / stdFloor 5
        assertTrue(result.score > 0.8f && result.score < 1f)
    }

    @Test
    fun normalVariation_lessActivity_andTinyChanges_areNotFlagged() {
        val history = listOf(20L, 30L, 40L, 25L, 35L, 30L, 30L).map { vector(fgMin = it) }
        val baseline = StatisticalBaseline.profile(history)
        assertFalse(StatisticalBaseline.score(vector(fgMin = 45), baseline)!!.isAnomalous)
        assertFalse("less use is not risky", StatisticalBaseline.score(vector(fgMin = 0, launches = 0), baseline)!!.isAnomalous)

        // High z but below the absolute minimum change: 5 extra minutes of background time.
        val flat = StatisticalBaseline.profile(List(7) { vector(fgsMin = 0) })
        val small = StatisticalBaseline.score(vector(fgsMin = 25), flat)!!
        assertTrue(small.maxZ >= StatisticalBaseline.Z_THRESHOLD)
        assertFalse(small.isAnomalous)
    }

    @Test
    fun contextFeatures_areNeverScored() {
        val baseline = StatisticalBaseline.profile(List(7) { vector() })
        val updatedDay = BehaviourFeatures.build(inputs()).toMutableList().apply {
            this[BehaviourFeature.VERSION_CHANGED.ordinal] = 1f
            this[BehaviourFeature.HOURS_SINCE_LAST_USE.ordinal] = 700f
        }
        val r = StatisticalBaseline.score(updatedDay, baseline)!!
        assertFalse(r.isAnomalous)
        assertTrue(r.deviations.none { !it.feature.scored })
    }
}

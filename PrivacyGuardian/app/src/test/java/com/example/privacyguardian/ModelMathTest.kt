package com.example.privacyguardian

import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.anomaly.DeviationResult
import com.example.privacyguardian.ai.anomaly.FeatureStats
import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.ai.litert.MlResult
import com.example.privacyguardian.ai.litert.ModelInput
import com.example.privacyguardian.ai.litert.ModelMath
import com.example.privacyguardian.ai.profile.ScoredDay
import com.example.privacyguardian.data.local.entities.BaselineStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests of the model input maths (must equal ml/simulate.py) and the decision rule. */
class ModelMathTest {

    private val n = BehaviourFeature.entries.size

    /** Baseline with mean 10, std 2 for every feature except the network ones (unavailable). */
    private val baseline = BaselineProfile(
        stats = BehaviourFeature.entries.map { f ->
            if (f.name.startsWith("NETWORK") || f == BehaviourFeature.DISTINCT_DESTINATIONS || f == BehaviourFeature.KILOBYTES_OUT) null
            else FeatureStats(10f, 2f, 10)
        },
        sampleCount = 10,
        status = BaselineStatus.ESTABLISHED
    )

    private fun vector(value: Float): MutableList<Float?> = MutableList(n) { value }

    @Test
    fun normalise_usesStdFloor_clips_scales_andMasksUnavailable() {
        val v = vector(10f)
        v[BehaviourFeature.FOREGROUND_MINUTES.ordinal] = 30f  // (30-10)/max(2, 5) = 4 -> 0.8
        v[BehaviourFeature.LAUNCHES.ordinal] = 1000f          // z huge -> clipped to 10 -> 2.0
        v[BehaviourFeature.FOREGROUND_SERVICE_MINUTES.ordinal] = -100f // clipped to -5 -> -1.0
        v[BehaviourFeature.GRANTED_DANGEROUS_PERMISSIONS.ordinal] = null // unavailable in this vector
        val input = ModelMath.normalise(v, baseline)

        assertEquals(0.8f, input.values[BehaviourFeature.FOREGROUND_MINUTES.ordinal], 1e-6f)
        assertEquals(2.0f, input.values[BehaviourFeature.LAUNCHES.ordinal], 1e-6f)
        assertEquals(-1.0f, input.values[BehaviourFeature.FOREGROUND_SERVICE_MINUTES.ordinal], 1e-6f)
        assertEquals(0f, input.mask[BehaviourFeature.GRANTED_DANGEROUS_PERMISSIONS.ordinal])
        assertEquals(0f, input.mask[BehaviourFeature.NETWORK_CONNECTIONS.ordinal])
        assertEquals(0f, input.values[BehaviourFeature.NETWORK_CONNECTIONS.ordinal])
        assertEquals(8f, input.mask.sum())
    }

    @Test
    fun maskedError_ignoresUnavailableFeatures() {
        val values = FloatArray(n); val mask = FloatArray(n)
        values[0] = 1f; mask[0] = 1f
        values[1] = 0f; mask[1] = 1f
        values[2] = 50f // masked out: must not count
        val recon = FloatArray(n); recon[1] = 1f
        // ((1-0)^2 + (0-1)^2) / 2 = 1
        assertEquals(1f, ModelMath.maskedError(ModelInput(values, mask), recon), 1e-6f)
        assertEquals(0f, ModelMath.maskedError(ModelInput(FloatArray(n), FloatArray(n)), FloatArray(n)), 0f)
    }

    @Test
    fun guard_requiresMeaningfulAbsoluteIncreaseOnScoredFeature() {
        val small = vector(10f).apply { this[BehaviourFeature.FOREGROUND_SERVICE_MINUTES.ordinal] = 25f } // +15 < 30
        assertFalse(ModelMath.meaningfulIncrease(small, baseline))
        val big = vector(10f).apply { this[BehaviourFeature.FOREGROUND_SERVICE_MINUTES.ordinal] = 45f }   // +35 >= 30
        assertTrue(ModelMath.meaningfulIncrease(big, baseline))
        val contextOnly = vector(10f).apply { this[BehaviourFeature.HOURS_SINCE_LAST_USE.ordinal] = 700f } // not scored
        assertFalse(ModelMath.meaningfulIncrease(contextOnly, baseline))
    }

    @Test
    fun score_isHalfAtThreshold() {
        assertEquals(0.5f, ModelMath.score(0.03f, 0.03f), 1e-6f)
        assertTrue(ModelMath.score(0.3f, 0.03f) > 0.9f)
        assertEquals(0f, ModelMath.score(0.1f, 0f), 0f)
    }

    @Test
    fun decision_mlDecidesWhenPresent_otherwiseStatistical() {
        val statFlag = DeviationResult(0.9f, 20f, true, emptyList())
        val statOk = DeviationResult(0.1f, 0.5f, false, emptyList())
        fun ml(anomalous: Boolean) = MlResult("test", 0.1f, 0.03f, 0.7f, anomalous, anomalous, emptyList(), 0)

        assertTrue(ScoredDay(statFlag, null).isFlagged)
        assertFalse(ScoredDay(statOk, null).isFlagged)
        assertFalse("ML overrides a statistical flag", ScoredDay(statFlag, ml(false)).isFlagged)
        assertTrue(ScoredDay(statOk, ml(true)).isFlagged)
        assertFalse(ScoredDay(null, null).isScored)
        assertArrayEquals(floatArrayOf(0f), floatArrayOf(ModelMath.score(0f, 1f)), 0f)
    }
}

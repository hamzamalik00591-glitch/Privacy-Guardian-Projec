package com.example.privacyguardian.ai.anomaly

import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.data.local.entities.BaselineStatus
import kotlin.math.sqrt

/** Mean and sample standard deviation of one feature over the baseline days where it was available. */
data class FeatureStats(val mean: Float, val std: Float, val count: Int)

data class BaselineProfile(
    /** Indexed by [BehaviourFeature.ordinal]; null when the feature was never available. */
    val stats: List<FeatureStats?>,
    val sampleCount: Int,
    val status: BaselineStatus
)

/** How far one feature is above its baseline. */
data class FeatureDeviation(
    val feature: BehaviourFeature,
    val value: Float,
    val mean: Float,
    val std: Float,
    val z: Float
)

data class DeviationResult(
    /** 0.0 (like the baseline) .. 1.0 (far above it). */
    val score: Float,
    val maxZ: Float,
    val isAnomalous: Boolean,
    /** Scored features sorted by z, largest first (only those above the baseline). */
    val deviations: List<FeatureDeviation>
)

/**
 * The statistical fallback detector from the architecture: per-feature z-score against the app's own
 * baseline. Labelled STATISTICAL_FALLBACK everywhere; it is not machine learning. Pure, no Android code.
 *
 * Only increases are scored: an app doing *less* than usual is not a privacy risk. A feature counts as
 * unusual only if it is both [Z_THRESHOLD] standard deviations above the mean and at least
 * [BehaviourFeature.minDelta] above it in absolute terms.
 */
object StatisticalBaseline {
    const val ALGORITHM_VERSION = "zscore-v1"
    /** Days of history needed before a baseline is trusted. */
    const val MIN_BASELINE_DAYS = 7
    /** Most recent days used for the baseline. */
    const val MAX_BASELINE_DAYS = 28
    const val Z_THRESHOLD = 4f

    fun profile(vectors: List<List<Float?>>): BaselineProfile {
        val featureCount = BehaviourFeature.entries.size
        val stats = (0 until featureCount).map { i ->
            val values = vectors.mapNotNull { it.getOrNull(i) }
            if (values.isEmpty()) null else {
                val mean = values.average().toFloat()
                val variance = if (values.size > 1) values.sumOf { ((it - mean) * (it - mean)).toDouble() } / (values.size - 1) else 0.0
                FeatureStats(mean, sqrt(variance).toFloat(), values.size)
            }
        }
        val usable = vectors.count { v -> v.any { it != null } }
        val status = when {
            usable == 0 -> BaselineStatus.INSUFFICIENT_DATA
            usable < MIN_BASELINE_DAYS -> BaselineStatus.LEARNING
            else -> BaselineStatus.ESTABLISHED
        }
        return BaselineProfile(stats, usable, status)
    }

    /** Scores [vector] against [baseline]. Returns null unless the baseline is ESTABLISHED. */
    fun score(vector: List<Float?>, baseline: BaselineProfile): DeviationResult? {
        if (baseline.status != BaselineStatus.ESTABLISHED) return null
        val deviations = BehaviourFeature.entries.filter { it.scored }.mapNotNull { f ->
            val value = vector.getOrNull(f.ordinal) ?: return@mapNotNull null
            val s = baseline.stats.getOrNull(f.ordinal) ?: return@mapNotNull null
            if (value <= s.mean) return@mapNotNull null
            val z = (value - s.mean) / maxOf(s.std, f.stdFloor)
            FeatureDeviation(f, value, s.mean, s.std, z)
        }.sortedByDescending { it.z }
        val maxZ = deviations.firstOrNull()?.z ?: 0f
        val anomalous = deviations.any { it.z >= Z_THRESHOLD && it.value - it.mean >= it.feature.minDelta }
        return DeviationResult(score = maxZ / (maxZ + 3f), maxZ = maxZ, isAnomalous = anomalous, deviations = deviations)
    }
}

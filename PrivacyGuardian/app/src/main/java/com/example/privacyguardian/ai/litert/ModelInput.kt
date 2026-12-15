package com.example.privacyguardian.ai.litert

import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.features.BehaviourFeature

/** Normalisation constants shared with ml/feature_spec.py; checked against the model metadata at load time. */
object ModelInputSpec {
    const val CLIP_LOW = -5f
    const val CLIP_HIGH = 10f
    const val INPUT_SCALE = 5f
}

/** Model input: per-feature deviation from the app's own baseline, and which features were available. */
class ModelInput(val values: FloatArray, val mask: FloatArray)

/** How much one feature contributed to the reconstruction error. */
data class FeatureContribution(
    val feature: BehaviourFeature,
    val value: Float,
    val mean: Float,
    /** Clipped z-score fed to the model. */
    val z: Float,
    /** Squared reconstruction error of this feature (0 when unavailable). */
    val error: Float
)

/** Pure functions, identical to normalise() and masked_errors() in ml/simulate.py and ml/train_autoencoder.py. */
object ModelMath {

    fun normalise(vector: List<Float?>, baseline: BaselineProfile): ModelInput {
        val n = BehaviourFeature.entries.size
        val values = FloatArray(n)
        val mask = FloatArray(n)
        for (f in BehaviourFeature.entries) {
            val x = vector.getOrNull(f.ordinal) ?: continue
            val s = baseline.stats.getOrNull(f.ordinal) ?: continue
            val z = (x - s.mean) / maxOf(s.std, f.stdFloor)
            values[f.ordinal] = z.coerceIn(ModelInputSpec.CLIP_LOW, ModelInputSpec.CLIP_HIGH) / ModelInputSpec.INPUT_SCALE
            mask[f.ordinal] = 1f
        }
        return ModelInput(values, mask)
    }

    /** Mean squared reconstruction error over available features only. */
    fun maskedError(input: ModelInput, reconstruction: FloatArray): Float {
        var sum = 0.0
        var count = 0.0
        for (i in input.values.indices) {
            if (input.mask[i] == 0f) continue
            val d = (input.values[i] - reconstruction[i]).toDouble()
            sum += d * d
            count += 1.0
        }
        return (sum / maxOf(count, 1.0)).toFloat()
    }

    fun contributions(vector: List<Float?>, baseline: BaselineProfile, input: ModelInput, reconstruction: FloatArray): List<FeatureContribution> =
        BehaviourFeature.entries.mapNotNull { f ->
            if (input.mask[f.ordinal] == 0f) return@mapNotNull null
            val d = input.values[f.ordinal] - reconstruction[f.ordinal]
            FeatureContribution(
                feature = f,
                value = vector[f.ordinal] ?: return@mapNotNull null,
                mean = baseline.stats[f.ordinal]?.mean ?: return@mapNotNull null,
                z = input.values[f.ordinal] * ModelInputSpec.INPUT_SCALE,
                error = d * d
            )
        }.sortedByDescending { it.error }

    /**
     * The app's guard (also used in the Python evaluation): an alert needs at least one scored feature
     * to have risen by its minimum absolute amount, so tiny changes never alert even if they look odd.
     */
    fun meaningfulIncrease(vector: List<Float?>, baseline: BaselineProfile): Boolean =
        BehaviourFeature.entries.any { f ->
            if (!f.scored) return@any false
            val x = vector.getOrNull(f.ordinal) ?: return@any false
            val mean = baseline.stats.getOrNull(f.ordinal)?.mean ?: return@any false
            x - mean >= f.minDelta
        }

    /** 0..1, 0.5 at the threshold. */
    fun score(error: Float, threshold: Float): Float = if (threshold <= 0f) 0f else error / (error + threshold)
}

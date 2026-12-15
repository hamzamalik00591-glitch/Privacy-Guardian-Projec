package com.example.privacyguardian.ai.litert

import com.example.privacyguardian.ai.features.BehaviourFeature
import org.json.JSONObject
import kotlin.math.abs

/** Evaluation numbers measured by the training script on SIMULATED data (never on real device data). */
data class ModelEvaluation(
    val dataset: String,
    val cases: Int,
    val precision: Float,
    val recall: Float,
    val f1: Float,
    val falsePositiveRate: Float,
    val statisticalF1: Float,
    val heavyUseFalsePositives: Int,
    val heavyUseCases: Int
)

data class ModelMetadata(
    val modelVersion: String,
    val architecture: String,
    val featureSchemaVersion: Int,
    val featureNames: List<String>,
    val stdFloors: List<Float>,
    val clipLow: Float,
    val clipHigh: Float,
    val inputScale: Float,
    val threshold: Float,
    val trainingData: String,
    val trainedOn: String,
    val evaluation: ModelEvaluation?
) {
    /**
     * Null if this metadata matches the app's feature schema and normalisation exactly, otherwise the reason
     * it does not. A model trained for different features must never be used.
     */
    fun incompatibility(): String? {
        if (featureSchemaVersion != BehaviourFeature.SCHEMA_VERSION) return "feature schema $featureSchemaVersion, app uses ${BehaviourFeature.SCHEMA_VERSION}"
        if (featureNames != BehaviourFeature.entries.map { it.name }) return "feature names differ from the app's schema"
        if (stdFloors.size != BehaviourFeature.entries.size ||
            BehaviourFeature.entries.any { abs(it.stdFloor - stdFloors[it.ordinal]) > 1e-6f }
        ) return "standard-deviation floors differ from the app's schema"
        if (clipLow != ModelInputSpec.CLIP_LOW || clipHigh != ModelInputSpec.CLIP_HIGH || inputScale != ModelInputSpec.INPUT_SCALE)
            return "input normalisation differs from the app's"
        if (threshold <= 0f || threshold.isNaN()) return "invalid threshold"
        return null
    }

    companion object {
        fun parse(json: String): ModelMetadata {
            val o = JSONObject(json)
            fun floats(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getDouble(it).toFloat() } }
            val names = o.getJSONArray("feature_names").let { a -> (0 until a.length()).map { a.getString(it) } }
            val training = o.optJSONObject("training")
            val evaluation = o.optJSONObject("evaluation")?.let { e ->
                val app = e.optJSONObject("ml_app_rule") ?: e.getJSONObject("ml_autoencoder")
                ModelEvaluation(
                    dataset = e.optString("dataset"),
                    cases = e.optInt("cases"),
                    precision = app.getDouble("precision").toFloat(),
                    recall = app.getDouble("recall").toFloat(),
                    f1 = app.getDouble("f1").toFloat(),
                    falsePositiveRate = app.getDouble("false_positive_rate").toFloat(),
                    statisticalF1 = e.optJSONObject("statistical_zscore")?.optDouble("f1")?.toFloat() ?: Float.NaN,
                    heavyUseFalsePositives = e.optJSONObject("app_rule_false_positives_by_benign_kind")?.optInt("heavy_use") ?: 0,
                    heavyUseCases = e.optJSONObject("benign_case_counts")?.optInt("heavy_use") ?: 0
                )
            }
            return ModelMetadata(
                modelVersion = o.getString("model_version"),
                architecture = o.optString("architecture"),
                featureSchemaVersion = o.getInt("feature_schema_version"),
                featureNames = names,
                stdFloors = floats("std_floors"),
                clipLow = o.getDouble("clip_low").toFloat(),
                clipHigh = o.getDouble("clip_high").toFloat(),
                inputScale = o.getDouble("input_scale").toFloat(),
                threshold = o.getDouble("threshold").toFloat(),
                trainingData = training?.optString("data") ?: "unknown",
                trainedOn = training?.optString("trained_on") ?: "unknown",
                evaluation = evaluation
            )
        }
    }
}

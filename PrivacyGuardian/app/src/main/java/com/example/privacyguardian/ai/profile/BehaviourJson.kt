package com.example.privacyguardian.ai.profile

import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.anomaly.DeviationResult
import com.example.privacyguardian.ai.anomaly.FeatureStats
import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.ai.litert.MlResult
import com.example.privacyguardian.data.local.entities.BaselineStatus
import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON formats stored in the behaviour tables (org.json, part of Android).
 *  - feature vector: JSON array in [BehaviourFeature] order, null for unavailable features
 *  - baseline stats: {"schema":1,"features":{"FOREGROUND_MINUTES":{"mean":..,"std":..,"n":..},...}}
 *  - anomaly evidence: [{"feature":..,"label":..,"value":..,"mean":..,"std":..,"z":..},...]
 */
object BehaviourJson {

    fun encodeVector(vector: List<Float?>): String =
        JSONArray().apply { vector.forEach { put(it?.toDouble() ?: JSONObject.NULL) } }.toString()

    fun decodeVector(json: String): List<Float?> {
        val array = JSONArray(json)
        return (0 until array.length()).map { i -> if (array.isNull(i)) null else array.getDouble(i).toFloat() }
    }

    fun encodeBaseline(profile: BaselineProfile): String {
        val features = JSONObject()
        BehaviourFeature.entries.forEach { f ->
            profile.stats.getOrNull(f.ordinal)?.let { s ->
                features.put(f.name, JSONObject().put("mean", s.mean.toDouble()).put("std", s.std.toDouble()).put("n", s.count))
            }
        }
        return JSONObject().put("schema", BehaviourFeature.SCHEMA_VERSION).put("features", features).toString()
    }

    fun decodeBaseline(json: String, sampleCount: Int, status: BaselineStatus): BaselineProfile {
        val features = JSONObject(json).optJSONObject("features") ?: JSONObject()
        val stats = BehaviourFeature.entries.map { f ->
            features.optJSONObject(f.name)?.let {
                FeatureStats(it.getDouble("mean").toFloat(), it.getDouble("std").toFloat(), it.getInt("n"))
            }
        }
        return BaselineProfile(stats, sampleCount, status)
    }

    /** The top deviations (max 4) as evidence for the anomaly record and the alert. */
    fun encodeEvidence(result: DeviationResult): String =
        JSONArray().apply {
            result.deviations.take(4).forEach { d ->
                put(
                    JSONObject()
                        .put("feature", d.feature.name)
                        .put("label", d.feature.label)
                        .put("value", d.value.toDouble())
                        .put("mean", d.mean.toDouble())
                        .put("std", d.std.toDouble())
                        .put("z", d.z.toDouble())
                )
            }
        }.toString()

    /** Top features by reconstruction error (max 4), same item format as the statistical evidence. */
    fun encodeMlEvidence(result: MlResult): String =
        JSONArray().apply {
            result.contributions.take(4).forEach { c ->
                put(
                    JSONObject()
                        .put("feature", c.feature.name)
                        .put("label", c.feature.label)
                        .put("value", c.value.toDouble())
                        .put("mean", c.mean.toDouble())
                        .put("z", c.z.toDouble())
                        .put("reconstructionError", c.error.toDouble())
                )
            }
        }.toString()

    data class EvidenceItem(val feature: BehaviourFeature?, val label: String, val value: Float, val mean: Float, val z: Float)

    fun decodeEvidence(json: String): List<EvidenceItem> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            EvidenceItem(
                feature = BehaviourFeature.entries.firstOrNull { it.name == o.optString("feature") },
                label = o.optString("label"),
                value = o.optDouble("value").toFloat(),
                mean = o.optDouble("mean").toFloat(),
                z = o.optDouble("z").toFloat()
            )
        }
    }.getOrDefault(emptyList())
}

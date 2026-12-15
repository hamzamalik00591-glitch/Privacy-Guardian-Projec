package com.example.privacyguardian.ai.risk

import com.example.privacyguardian.data.local.entities.DataProvenance
import org.json.JSONArray
import org.json.JSONObject

/**
 * risk_assessments.factorsJson format:
 * {"factors":[{"id","title","points","reason","evidenceSource","provenance"}], "unassessed":[{"id","title","reason"}]}
 */
object RiskJson {

    fun encode(result: RiskResult): String {
        val factors = JSONArray()
        result.factors.forEach { f ->
            factors.put(
                JSONObject().put("id", f.id).put("title", f.title).put("points", f.points).put("reason", f.reason)
                    .put("evidenceSource", f.evidenceSource).put("provenance", f.provenance.name)
            )
        }
        val unassessed = JSONArray()
        result.unassessed.forEach { u -> unassessed.put(JSONObject().put("id", u.id).put("title", u.title).put("reason", u.reason)) }
        return JSONObject().put("factors", factors).put("unassessed", unassessed).toString()
    }

    data class Decoded(val factors: List<RiskFactor>, val unassessed: List<UnassessedFactor>)

    fun decode(json: String): Decoded = runCatching {
        val o = JSONObject(json)
        val f = o.optJSONArray("factors") ?: JSONArray()
        val u = o.optJSONArray("unassessed") ?: JSONArray()
        Decoded(
            factors = (0 until f.length()).map { i ->
                val x = f.getJSONObject(i)
                RiskFactor(
                    id = x.getString("id"), title = x.getString("title"), points = x.getInt("points"),
                    reason = x.getString("reason"), evidenceSource = x.optString("evidenceSource"),
                    provenance = runCatching { DataProvenance.valueOf(x.optString("provenance")) }.getOrDefault(DataProvenance.OBSERVED)
                )
            },
            unassessed = (0 until u.length()).map { i ->
                val x = u.getJSONObject(i)
                UnassessedFactor(x.getString("id"), x.getString("title"), x.getString("reason"))
            }
        )
    }.getOrDefault(Decoded(emptyList(), emptyList()))
}

package com.example.privacyguardian.ai.privacy

import org.json.JSONArray
import org.json.JSONObject

/**
 * Stored formats in privacy_policies:
 *  - extractedStatementsJson (encrypted): {"version","wordCount","sentenceCount","looksLikePolicy","engine","note",
 *    "statements":[{"i","text","topics":[..],"practices":[..]}]}
 *  - mentionedPermissionsJson (plain, no policy text): {"version","topics":[..],"practices":[..],"looksLikePolicy","wordCount"}
 */
object PolicyJson {

    data class Meta(val version: String, val topics: Set<DataTopic>, val practices: Set<Practice>, val looksLikePolicy: Boolean, val wordCount: Int)

    data class Stored(val analysis: PolicyAnalysis, val engine: String?, val note: String?)

    fun encodeAnalysis(a: PolicyAnalysis, engine: String, note: String?): String {
        val statements = JSONArray()
        a.statements.forEach { s ->
            statements.put(
                JSONObject().put("i", s.index).put("text", s.text)
                    .put("topics", JSONArray(s.topics.map { it.name }))
                    .put("practices", JSONArray(s.practices.map { it.name }))
            )
        }
        return JSONObject()
            .put("version", a.version).put("wordCount", a.wordCount).put("sentenceCount", a.sentenceCount)
            .put("looksLikePolicy", a.looksLikePolicy).put("engine", engine).put("note", note ?: JSONObject.NULL)
            .put("statements", statements)
            .toString()
    }

    fun decodeAnalysis(json: String): Stored? = runCatching {
        val o = JSONObject(json)
        val arr = o.optJSONArray("statements") ?: JSONArray()
        val statements = (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i)
            PolicyStatement(
                index = s.getInt("i"),
                text = s.getString("text"),
                topics = names(s.optJSONArray("topics")).mapNotNullTo(LinkedHashSet()) { n -> DataTopic.entries.firstOrNull { it.name == n } },
                practices = names(s.optJSONArray("practices")).mapNotNullTo(LinkedHashSet()) { n -> Practice.entries.firstOrNull { it.name == n } }
            )
        }
        Stored(
            PolicyAnalysis(o.getString("version"), o.getInt("wordCount"), o.getInt("sentenceCount"), statements, o.getBoolean("looksLikePolicy")),
            o.optString("engine").takeIf { it.isNotEmpty() },
            if (o.isNull("note")) null else o.optString("note")
        )
    }.getOrNull()

    fun encodeMeta(a: PolicyAnalysis): String =
        JSONObject().put("version", a.version)
            .put("topics", JSONArray(a.topics.map { it.name }))
            .put("practices", JSONArray(a.practices.map { it.name }))
            .put("looksLikePolicy", a.looksLikePolicy).put("wordCount", a.wordCount)
            .toString()

    fun decodeMeta(json: String?): Meta? = json?.let {
        runCatching {
            val o = JSONObject(it)
            Meta(
                version = o.optString("version"),
                topics = names(o.optJSONArray("topics")).mapNotNullTo(LinkedHashSet()) { n -> DataTopic.entries.firstOrNull { t -> t.name == n } },
                practices = names(o.optJSONArray("practices")).mapNotNullTo(LinkedHashSet()) { n -> Practice.entries.firstOrNull { p -> p.name == n } },
                looksLikePolicy = o.optBoolean("looksLikePolicy"),
                wordCount = o.optInt("wordCount")
            )
        }.getOrNull()
    }

    private fun names(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }
}

package com.example.privacyguardian.ai.investigation

import com.example.privacyguardian.data.local.entities.DataProvenance
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stored formats of ai_investigations (org.json):
 *  - findingsJson: {"version":1,"planner":"plan-v1","plan":[tool..],"steps":[{tool,ok,durationMs,note}],
 *                   "attention":..,"narration":{"engine":..,"note":..},"findings":[{id,title,detail,severity,evidenceSource,
 *                   evidenceTable,evidenceIds,provenance,confidence,permissions,tool}]}
 *  - recommendationsJson: [{"text":..,"action":..}]
 *  - unavailableEvidenceJson: [{"item":..,"reason":..}]
 */
object InvestigationJson {
    const val FORMAT_VERSION = 1

    data class Narration(val engine: String?, val note: String?)

    data class Decoded(
        val plan: List<AgentTool>,
        val steps: List<ToolStep>,
        val findings: List<Finding>,
        val attention: AttentionLevel?,
        val narration: Narration
    )

    fun encodeFindings(outcome: InvestigationOutcome, narration: Narration): String {
        val findings = JSONArray()
        outcome.findings.forEach { f ->
            findings.put(
                JSONObject()
                    .put("id", f.id).put("title", f.title).put("detail", f.detail).put("severity", f.severity.name)
                    .put("evidenceSource", f.evidenceSource).put("evidenceTable", f.evidenceTable)
                    .put("evidenceIds", JSONArray().apply { f.evidenceIds.forEach { put(it) } })
                    .put("provenance", f.provenance.name).put("confidence", f.confidence.name)
                    .put("permissions", JSONArray().apply { f.permissions.forEach { put(it) } })
                    .put("tool", f.tool?.name ?: JSONObject.NULL)
            )
        }
        val steps = JSONArray()
        outcome.steps.forEach { s ->
            steps.put(JSONObject().put("tool", s.tool.name).put("ok", s.ok).put("durationMs", s.durationMs).put("note", s.note ?: JSONObject.NULL))
        }
        return JSONObject()
            .put("version", FORMAT_VERSION)
            .put("planner", InvestigationPlanner.PLANNER_VERSION)
            .put("plan", JSONArray().apply { outcome.plan.forEach { put(it.name) } })
            .put("steps", steps)
            .put("attention", outcome.attention.name)
            .put("narration", JSONObject().put("engine", narration.engine ?: JSONObject.NULL).put("note", narration.note ?: JSONObject.NULL))
            .put("findings", findings)
            .toString()
    }

    fun decodeFindings(json: String): Decoded = runCatching {
        val o = JSONObject(json)
        val f = o.optJSONArray("findings") ?: JSONArray()
        val s = o.optJSONArray("steps") ?: JSONArray()
        val p = o.optJSONArray("plan") ?: JSONArray()
        val n = o.optJSONObject("narration")
        Decoded(
            plan = (0 until p.length()).mapNotNull { i -> enumOrNull<AgentTool>(p.getString(i)) },
            steps = (0 until s.length()).mapNotNull { i ->
                val x = s.getJSONObject(i)
                val tool = enumOrNull<AgentTool>(x.optString("tool")) ?: return@mapNotNull null
                ToolStep(tool, x.optBoolean("ok"), x.optLong("durationMs"), x.optStringOrNull("note"))
            },
            findings = (0 until f.length()).map { i ->
                val x = f.getJSONObject(i)
                Finding(
                    id = x.getString("id"),
                    title = x.getString("title"),
                    detail = x.getString("detail"),
                    severity = enumOrNull<FindingSeverity>(x.optString("severity")) ?: FindingSeverity.INFO,
                    evidenceSource = x.optString("evidenceSource"),
                    evidenceTable = x.optString("evidenceTable"),
                    evidenceIds = x.optJSONArray("evidenceIds")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty(),
                    // Unknown provenance is shown as inferred, never upgraded to observed.
                    provenance = enumOrNull<DataProvenance>(x.optString("provenance")) ?: DataProvenance.INFERRED,
                    confidence = enumOrNull<Confidence>(x.optString("confidence")) ?: Confidence.LOW,
                    permissions = x.optJSONArray("permissions")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
                    tool = enumOrNull<AgentTool>(x.optString("tool"))
                )
            },
            attention = enumOrNull<AttentionLevel>(o.optString("attention")),
            narration = Narration(n?.optStringOrNull("engine"), n?.optStringOrNull("note"))
        )
    }.getOrDefault(Decoded(emptyList(), emptyList(), emptyList(), null, Narration(null, null)))

    fun encodeRecommendations(list: List<Recommendation>): String =
        JSONArray().apply { list.forEach { put(JSONObject().put("text", it.text).put("action", it.action.name)) } }.toString()

    fun decodeRecommendations(json: String): List<Recommendation> = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { i ->
            val x = a.getJSONObject(i)
            Recommendation(x.getString("text"), enumOrNull<RecommendationAction>(x.optString("action")) ?: RecommendationAction.NONE)
        }
    }.getOrDefault(emptyList())

    fun encodeUnavailable(list: List<UnavailableEvidence>): String =
        JSONArray().apply { list.forEach { put(JSONObject().put("item", it.item).put("reason", it.reason)) } }.toString()

    fun decodeUnavailable(json: String): List<UnavailableEvidence> = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { i -> a.getJSONObject(i).let { UnavailableEvidence(it.getString("item"), it.getString("reason")) } }
    }.getOrDefault(emptyList())

    private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
        enumValues<T>().firstOrNull { it.name == name }

    private fun JSONObject.optStringOrNull(key: String): String? = if (isNull(key)) null else optString(key).takeIf { has(key) }
}

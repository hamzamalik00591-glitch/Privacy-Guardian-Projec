package com.example.privacyguardian.ai.investigation

import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog

/**
 * Plain-language summary built only from the structured outcome. Deterministic: the same findings
 * always give the same text. Used when Gemini Nano is unavailable or its output is rejected.
 */
object TemplateNarrator {

    fun narrate(appLabel: String, outcome: InvestigationOutcome): String {
        val parts = ArrayList<String>()
        val concerns = outcome.findings.filter { it.severity == FindingSeverity.CONCERN }
        val notices = outcome.findings.filter { it.severity == FindingSeverity.NOTICE }
        parts += when (outcome.attention) {
            AttentionLevel.NEEDS_ATTENTION ->
                "Privacy Guardian found ${count(concerns.size, "point")} about $appLabel that need${if (concerns.size == 1) "s" else ""} your attention."
            AttentionLevel.WORTH_REVIEWING ->
                "Privacy Guardian found nothing urgent about $appLabel, but ${count(notices.size, "point")} ${if (notices.size == 1) "is" else "are"} worth reviewing."
            AttentionLevel.NOTHING_CONCERNING ->
                "Privacy Guardian found nothing concerning about $appLabel in the recorded evidence."
        }
        val main = (concerns + notices).take(3)
        if (main.isNotEmpty()) parts += "Main points: " + main.joinToString("; ") { it.title.replaceFirstChar { c -> c.lowercase() } } + "."
        if (main.any { it.provenance == DataProvenance.INFERRED }) {
            parts += "Some points are inferred by analysing recorded data, not observed directly" +
                if (main.any { it.confidence == Confidence.LOW }) "; the ML model was trained on simulated data, so treat its result with caution." else "."
        }
        if (outcome.unavailable.isNotEmpty()) {
            parts += "${count(outcome.unavailable.size, "item")} could not be checked because Android or this build does not provide " +
                "${if (outcome.unavailable.size == 1) "it" else "them"}, for example: ${outcome.unavailable.first().item.lowercase()}."
        }
        parts += "Privacy Guardian has not changed anything; any change is your decision."
        return parts.joinToString(" ")
    }

    private fun count(n: Int, noun: String): String = if (n == 1) "1 $noun" else "$n ${noun}s"
}

/**
 * Builds the language-model prompt. The prompt contains only the structured findings (as JSON), the
 * unavailable items and the instructions; no raw usage timelines or other records.
 */
object NarrationPrompt {

    const val MAX_FINDINGS = 8

    /** The evidence block (JSON). The guard compares model output against exactly this text. */
    fun evidenceJson(appLabel: String, outcome: InvestigationOutcome): String {
        val findings = outcome.findings.take(MAX_FINDINGS).joinToString(",") { f ->
            "{" + listOf(
                "title" to f.title, "detail" to f.detail, "severity" to f.severity.name.lowercase(),
                "kind" to if (f.provenance == DataProvenance.INFERRED) "inferred" else "observed",
                "confidence" to f.confidence.name.lowercase()
            ).joinToString(",") { (k, v) -> "\"$k\":${quote(v)}" } + "}"
        }
        val unavailable = outcome.unavailable.joinToString(",") { "{\"item\":${quote(it.item)},\"reason\":${quote(it.reason)}}" }
        return "{\"app\":${quote(appLabel)},\"overall\":${quote(outcome.attention.name.lowercase().replace('_', ' '))}," +
            "\"findings\":[$findings],\"not_available\":[$unavailable]}"
    }

    fun prompt(evidenceJson: String): String =
        "You explain a privacy investigation to a phone user.\n" +
            "Rules: Use only the facts in the JSON. Do not add any fact, number, permission or behaviour that is not in it. " +
            "Mention that inferred items are inferences. Mention at most one item that was not available. " +
            "Never call the app malicious or say it spied: the risk score is exposure, not intent. " +
            "Never say that anything was changed, blocked or removed; Privacy Guardian only explains and the user decides. " +
            "Write 3 to 5 short sentences in plain English, no lists, no headings.\n" +
            "JSON:\n$evidenceJson"

    /** The findings' titles and details (the same findings as [evidenceJson]), for the guard's permission check. */
    fun findingsText(outcome: InvestigationOutcome): String =
        outcome.findings.take(MAX_FINDINGS).joinToString("\n") { "${it.title}. ${it.detail}" }

    /** JSON string literal with the required escapes. */
    fun quote(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                else -> if (c < ' ') b.append("\\u%04x".format(c.code)) else b.append(c)
            }
        }
        return b.append('"').toString()
    }
}

/**
 * Post-check for language-model output. The text is rejected if it mentions a permission, or uses a
 * number, that does not appear in the evidence; claims that something was changed on the device; or
 * attributes intent (malware, spying) that no evidence here can show.
 */
object NarrationGuard {

    const val MAX_LENGTH = 1_500

    data class Verdict(val accepted: Boolean, val problems: List<String>)

    private val actionClaim = Regex(
        "\\b(i|we|privacy guardian)\\s+(have\\s+|has\\s+|had\\s+)?(revoked|removed|uninstalled|blocked|disabled|deleted|turned off|changed|stopped)\\b",
        RegexOption.IGNORE_CASE
    )
    private val intentClaim = Regex("\\b(malware|malicious|spyware|virus|trojan|hacked|stealing|steals|spying|spies)\\b", RegexOption.IGNORE_CASE)
    private val number = Regex("\\d+(?:[.,]\\d+)?")

    /**
     * @param evidence the full evidence block given to the model (numbers must come from it).
     * @param findingsText titles and details of the findings only; a permission may be mentioned only if a
     *   finding names it (an explanation of what Android does not expose is not evidence about this app).
     */
    fun check(output: String, evidence: String, findingsText: String = evidence): Verdict {
        val problems = ArrayList<String>()
        val text = output.trim()
        if (text.isEmpty()) return Verdict(false, listOf("empty output"))
        if (text.length > MAX_LENGTH) problems += "longer than $MAX_LENGTH characters"

        for (p in PermissionCatalog.all()) {
            val short = p.name.substringAfterLast('.')
            val mentioned = containsPhrase(text, p.label, ignoreCase = true) || containsPhrase(text, short, ignoreCase = false)
            if (!mentioned) continue
            val inFindings = containsPhrase(findingsText, p.label, ignoreCase = true) || containsPhrase(findingsText, short, ignoreCase = false)
            if (!inFindings) problems += "mentions \"${p.label}\", which no finding names"
        }

        val evidenceNumbers = number.findAll(evidence).map { normalise(it.value) }.toSet()
        number.findAll(text).map { normalise(it.value) }.distinct()
            .filter { it !in evidenceNumbers }
            .forEach { problems += "uses the number $it, which is not in the evidence" }

        actionClaim.find(text)?.let { problems += "claims an action was taken (\"${it.value}\")" }
        intentClaim.find(text)?.let { if (!intentClaim.containsMatchIn(evidence)) problems += "attributes intent (\"${it.value}\")" }

        return Verdict(problems.isEmpty(), problems)
    }

    private fun normalise(n: String) = n.replace(',', '.')

    private fun containsPhrase(haystack: String, phrase: String, ignoreCase: Boolean): Boolean {
        if (phrase.isBlank()) return false
        val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        return Regex("(?<![\\w])" + Regex.escape(phrase) + "(?![\\w])", options).containsMatchIn(haystack)
    }
}

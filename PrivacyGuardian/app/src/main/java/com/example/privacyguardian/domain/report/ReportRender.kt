package com.example.privacyguardian.domain.report

import com.example.privacyguardian.ai.investigation.NarrationPrompt
import com.example.privacyguardian.data.local.entities.DataProvenance
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Plain-text and JSON forms of a [Report] (pure). */
object ReportRender {

    private fun stamp(t: Long, tz: TimeZone): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm z", Locale.US).apply { timeZone = tz }.format(Date(t))

    private fun tag(p: DataProvenance?): String = when (p) {
        DataProvenance.OBSERVED -> " [observed]"
        DataProvenance.INFERRED -> " [inferred]"
        DataProvenance.SIMULATED_TEST -> " [simulated test data]"
        DataProvenance.UNAVAILABLE -> " [unavailable]"
        null -> ""
    }

    fun text(r: Report, tz: TimeZone = TimeZone.getDefault()): String = buildString {
        appendLine(r.title)
        appendLine("=".repeat(r.title.length.coerceAtMost(60)))
        appendLine(r.subtitle)
        appendLine("Generated ${stamp(r.generatedAt, tz)} by ${r.generator}. Built only from records stored on the phone.")
        appendLine("[observed] = read from Android; [inferred] = result of analysis.")
        for (s in r.sections) {
            appendLine()
            appendLine(s.title)
            appendLine("-".repeat(s.title.length.coerceAtMost(60)))
            s.lines.forEach { appendLine("${it.label}: ${it.value}${tag(it.provenance)}") }
            s.items.forEach { appendLine("- $it") }
            s.note?.let { appendLine("Note: $it") }
        }
        appendLine()
        appendLine("Not available to Privacy Guardian")
        appendLine("-".repeat(33))
        r.unavailable.forEach { appendLine("- $it") }
    }.trimEnd() + "\n"

    fun json(r: Report): String {
        fun q(s: String) = NarrationPrompt.quote(s)
        val sections = r.sections.joinToString(",") { s ->
            "{\"title\":${q(s.title)}," +
                "\"lines\":[" + s.lines.joinToString(",") { l ->
                    "{\"label\":${q(l.label)},\"value\":${q(l.value)}" + (l.provenance?.let { ",\"provenance\":${q(it.name)}" } ?: "") + "}"
                } + "]," +
                "\"items\":[" + s.items.joinToString(",") { q(it) } + "]" +
                (s.note?.let { ",\"note\":${q(it)}" } ?: "") + "}"
        }
        return "{\"format\":\"privacy-guardian-report\",\"version\":1,\"kind\":${q(r.kind)},\"title\":${q(r.title)}," +
            "\"subtitle\":${q(r.subtitle)},\"generatedAt\":${r.generatedAt},\"periodStart\":${r.periodStart},\"periodEnd\":${r.periodEnd}," +
            "\"generator\":${q(r.generator)},\"sections\":[$sections],\"unavailable\":[${r.unavailable.joinToString(",") { q(it) }}]}"
    }
}

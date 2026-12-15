package com.example.privacyguardian.ai.privacy

/**
 * Turns a fetched HTML page or pasted text into plain text and sentences. Pure Kotlin (JVM-tested).
 * This is a reader for policy documents, not a general HTML parser: scripts, styles and markup are removed,
 * block elements become line breaks, and common entities are decoded.
 */
object PolicyText {
    const val MIN_CHARS = 200
    const val MAX_CHARS = 300_000
    const val MAX_SENTENCES = 3_000

    private val dropBlocks = Regex("(?is)<(script|style|noscript|svg|head|template)\\b[^>]*>.*?</\\1\\s*>")
    private val comments = Regex("(?s)<!--.*?-->")
    private val blockTags = Regex("(?i)</?(p|div|br|li|ul|ol|h[1-6]|tr|td|th|table|section|article|header|footer|blockquote|dd|dt)\\b[^>]*>")
    private val anyTag = Regex("(?s)<[^>]+>")
    private val numericEntity = Regex("&#(x?)([0-9a-fA-F]+);")
    private val spaces = Regex("[ \\t\\x0B\\f\\u00A0]+")
    private val blankLines = Regex("\\n\\s*\\n+")
    private val sentenceEnd = Regex("(?<=[.!?])\\s+(?=[\"'(\\[]?[A-Z0-9])")
    private val namedEntities = mapOf(
        "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&apos;" to "'", "&#39;" to "'",
        "&nbsp;" to " ", "&rsquo;" to "'", "&lsquo;" to "'", "&ldquo;" to "\"", "&rdquo;" to "\"",
        "&ndash;" to "-", "&mdash;" to "-", "&hellip;" to "...", "&copy;" to "(c)", "&reg;" to "(R)"
    )

    fun looksLikeHtml(s: String): Boolean = Regex("(?i)<(html|body|p|div|br)\\b").containsMatchIn(s.take(5_000))

    fun htmlToText(html: String): String {
        var s = dropBlocks.replace(html, " ")
        s = comments.replace(s, " ")
        s = blockTags.replace(s, "\n")
        s = anyTag.replace(s, " ")
        s = decodeEntities(s)
        return normalise(s)
    }

    fun decodeEntities(s: String): String {
        var out = numericEntity.replace(s) { m ->
            val code = runCatching { m.groupValues[2].toInt(if (m.groupValues[1].isNotEmpty()) 16 else 10) }.getOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else " "
        }
        namedEntities.forEach { (k, v) -> out = out.replace(k, v, ignoreCase = true) }
        return out
    }

    fun normalise(s: String): String =
        s.replace("\r\n", "\n").replace('\r', '\n')
            .split('\n').joinToString("\n") { spaces.replace(it, " ").trim() }
            .replace(blankLines, "\n\n")
            .trim()

    /** Plain text from pasted or fetched content, cut to [MAX_CHARS]. */
    fun toPlainText(raw: String): String = (if (looksLikeHtml(raw)) htmlToText(raw) else normalise(raw)).take(MAX_CHARS)

    /** Sentences and list items, each at least four words long. */
    fun sentences(text: String): List<String> =
        text.split('\n')
            .flatMap { line -> line.split(sentenceEnd) }
            .map { it.trim() }
            .filter { it.split(' ').count { w -> w.isNotBlank() } >= 4 }
            .take(MAX_SENTENCES)

    fun wordCount(text: String): Int = text.split(Regex("\\s+")).count { it.any(Char::isLetterOrDigit) }
}

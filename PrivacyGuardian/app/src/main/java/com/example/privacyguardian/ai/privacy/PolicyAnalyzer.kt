package com.example.privacyguardian.ai.privacy

import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.Sensitivity

/**
 * A kind of personal data a policy can mention. [categories] links it to Android permission categories, so the
 * policy can be compared with what the app is allowed to access. Keywords are whole-word, case-insensitive.
 */
enum class DataTopic(val label: String, val categories: Set<PermissionCategory>, keywords: List<String>) {
    LOCATION("Location", setOf(PermissionCategory.LOCATION, PermissionCategory.BACKGROUND_LOCATION),
        listOf("location", "locations", "geolocation", "gps", "geographic", "latitude", "longitude", "whereabouts")),
    CAMERA("Camera, photos and video", setOf(PermissionCategory.CAMERA),
        listOf("camera", "photo", "photos", "photograph", "photographs", "picture", "pictures", "video", "videos", "image", "images")),
    MICROPHONE("Microphone and audio", setOf(PermissionCategory.MICROPHONE),
        listOf("microphone", "audio", "voice", "voice recording", "voice recordings", "sound recording")),
    CONTACTS("Contacts", setOf(PermissionCategory.CONTACTS),
        listOf("contacts", "contact list", "address book", "phonebook", "phone book")),
    MESSAGES("Text messages", setOf(PermissionCategory.SMS),
        listOf("sms", "mms", "text message", "text messages", "sms messages")),
    CALLS("Phone, calls and call logs", setOf(PermissionCategory.PHONE),
        listOf("call log", "call logs", "call history", "phone calls", "phone number", "phone numbers", "telephone number", "telephony")),
    CALENDAR("Calendar", setOf(PermissionCategory.CALENDAR), listOf("calendar", "calendars", "calendar events")),
    FILES("Files and media", setOf(PermissionCategory.FILES_AND_MEDIA),
        listOf("files", "storage", "documents", "media files", "photo library", "gallery", "music")),
    HEALTH("Health and body sensors", setOf(PermissionCategory.BODY_SENSORS),
        listOf("health", "heart rate", "biometric", "biometrics", "body sensors", "fitness")),
    ACTIVITY("Physical activity", setOf(PermissionCategory.ACTIVITY_RECOGNITION),
        listOf("physical activity", "steps", "step count", "motion", "activity recognition")),
    NEARBY("Nearby devices (Bluetooth, Wi-Fi)", setOf(PermissionCategory.NEARBY_DEVICES),
        listOf("bluetooth", "nearby devices", "wi-fi", "wifi", "wireless networks", "beacons")),
    DEVICE_IDS("Device identifiers", emptySet(),
        listOf("device identifier", "device identifiers", "device id", "advertising id", "advertising identifier", "android id", "imei", "ip address", "ip addresses")),
    USAGE("App usage and activity data", emptySet(),
        listOf("usage data", "usage information", "app usage", "browsing history", "interactions", "log data", "analytics"));

    internal val patterns: List<Regex> = keywords.map { Regex("(?<![\\w-])" + Regex.escape(it) + "(?![\\w-])", RegexOption.IGNORE_CASE) }

    companion object {
        fun forCategory(category: PermissionCategory): DataTopic? = entries.firstOrNull { category in it.categories }
    }
}

/** What a policy says it does with data. */
enum class Practice(val label: String, keywords: List<String>) {
    SHARING("Sharing with others", listOf("share", "shares", "shared", "sharing", "disclose", "discloses", "disclosed", "third party", "third parties", "third-party", "partners")),
    // Only phrases about data: "sale of assets" (mergers) and "devices sold by" (products) are not selling data.
    SELLING("Selling data", listOf(
        "sell your", "sells your", "selling your", "sell personal", "selling personal", "sell data", "sell the data",
        "sell information", "sell user", "sell or share", "sale of your", "sale of personal", "sale of data"
    )),
    ADVERTISING("Advertising", listOf("advertising", "advertisers", "advertisements", "ads", "targeted", "personalized ads", "marketing")),
    RETENTION("How long data is kept", listOf("retain", "retains", "retained", "retention", "kept for", "stored for", "store your data", "store your information", "delete it after")),
    USER_RIGHTS("Your choices and rights", listOf("opt out", "opt-out", "delete your", "deletion", "access your", "right to", "rights", "withdraw consent", "correct your")),
    CHILDREN("Children", listOf("children", "child", "under 13", "under the age", "minors", "coppa")),
    SECURITY("Security", listOf("encrypt", "encrypted", "encryption", "security measures", "safeguards", "secure")),
    TRANSFER("International transfer", listOf(
        "transferred to", "data transfers", "international transfers", "outside your country", "outside of your country",
        "outside of the country", "outside the country", "other countries", "around the world", "cross-border",
        "transfer your data", "transfer your information"
    ));

    internal val patterns: List<Regex> = keywords.map { Regex("(?<![\\w-])" + Regex.escape(it) + "(?![\\w-])", RegexOption.IGNORE_CASE) }
}

/** One sentence of the policy that mentions at least one topic or practice. [index] is its position in the policy. */
data class PolicyStatement(val index: Int, val text: String, val topics: Set<DataTopic>, val practices: Set<Practice>)

data class PolicyAnalysis(
    val version: String,
    val wordCount: Int,
    val sentenceCount: Int,
    /** Only sentences that mention something. */
    val statements: List<PolicyStatement>,
    /** False when the text does not read like a privacy policy (too short, or no privacy wording at all). */
    val looksLikePolicy: Boolean
) {
    val topics: Set<DataTopic> get() = statements.flatMapTo(LinkedHashSet()) { it.topics }
    val practices: Set<Practice> get() = statements.flatMapTo(LinkedHashSet()) { it.practices }
    fun firstStatement(topic: DataTopic): PolicyStatement? = statements.firstOrNull { topic in it.topics }
    fun firstStatement(practice: Practice): PolicyStatement? = statements.firstOrNull { practice in it.practices }
    fun count(practice: Practice): Int = statements.count { practice in it.practices }
}

/** A permission the app declares, for the comparison. */
data class DeclaredPermission(val name: String, val granted: Boolean, val category: PermissionCategory, val sensitivity: Sensitivity)

/** How one of the app's sensitive permissions relates to the policy text. */
data class PermissionCoverage(
    val permission: String,
    val granted: Boolean,
    val topic: DataTopic,
    /** First policy sentence mentioning the topic, or null if no sentence did. */
    val evidence: PolicyStatement?
) {
    val mentioned: Boolean get() = evidence != null
}

data class PolicyComparison(
    val coverage: List<PermissionCoverage>,
    /** Topics the policy mentions although the app declares no permission for them (may be collected another way). */
    val mentionedWithoutPermission: List<DataTopic>
) {
    val gaps: List<PermissionCoverage> get() = coverage.filter { !it.mentioned }
}

/**
 * Keyword analysis of a privacy policy ("policy-v1"). Deterministic and explainable: every result points at the
 * sentence it came from. It finds what a policy *mentions*; it cannot judge whether the policy is true, complete
 * or lawful, and wording outside the keyword lists is missed.
 */
object PolicyAnalyzer {
    const val VERSION = "policy-v1"
    private const val MIN_POLICY_WORDS = 150
    /** Full policies are rarely this short; below it the result is flagged as possibly partial. */
    const val SHORT_POLICY_WORDS = 400

    fun isShort(analysis: PolicyAnalysis): Boolean = analysis.wordCount < SHORT_POLICY_WORDS
    private val privacyWords = Regex("(?i)\\b(privacy|personal (data|information)|data protection|collect|collects|collected)\\b")

    fun analyze(text: String): PolicyAnalysis {
        val sentences = PolicyText.sentences(text)
        val statements = sentences.mapIndexedNotNull { i, s ->
            val topics = DataTopic.entries.filterTo(LinkedHashSet()) { t -> t.patterns.any { it.containsMatchIn(s) } }
            val practices = Practice.entries.filterTo(LinkedHashSet()) { p -> p.patterns.any { it.containsMatchIn(s) } }
            if (topics.isEmpty() && practices.isEmpty()) null else PolicyStatement(i, s, topics, practices)
        }
        val words = PolicyText.wordCount(text)
        return PolicyAnalysis(
            version = VERSION,
            wordCount = words,
            sentenceCount = sentences.size,
            statements = statements,
            looksLikePolicy = words >= MIN_POLICY_WORDS && privacyWords.containsMatchIn(text)
        )
    }

    /**
     * Compares the app's declared sensitive permissions (medium or high sensitivity, with a matching topic) with
     * the topics the policy mentions. A "gap" means no sentence matched the topic's keywords, not that the app
     * hides anything.
     */
    fun compare(analysis: PolicyAnalysis?, topicsMentioned: Set<DataTopic>, permissions: List<DeclaredPermission>): PolicyComparison {
        val relevant = permissions.filter { it.sensitivity >= Sensitivity.MEDIUM }
            .mapNotNull { p -> DataTopic.forCategory(p.category)?.let { p to it } }
        val coverage = relevant.map { (p, topic) ->
            val evidence = analysis?.firstStatement(topic)
                ?: if (topic in topicsMentioned) PolicyStatement(-1, "", setOf(topic), emptySet()) else null
            PermissionCoverage(p.name, p.granted, topic, evidence)
        }.sortedWith(compareBy<PermissionCoverage> { it.mentioned }.thenByDescending { it.granted })
        val withPermission = relevant.mapTo(HashSet()) { it.second }
        val mentionedOnly = topicsMentioned.filter { it.categories.isNotEmpty() && it !in withPermission }
        return PolicyComparison(coverage, mentionedOnly)
    }

    /** Deterministic summary used when Gemini Nano is not available or its text is rejected. */
    fun templateSummary(appLabel: String, analysis: PolicyAnalysis, comparison: PolicyComparison): String {
        val parts = ArrayList<String>()
        if (!analysis.looksLikePolicy) {
            parts += "This text does not read like a privacy policy (${analysis.wordCount} words, little privacy wording), " +
                "so the results below may not mean much."
        } else if (isShort(analysis)) {
            parts += "The text is short (${analysis.wordCount} words): it may be an overview page or a page that loads its content " +
                "with JavaScript, so data types can be missing below. If so, paste the full policy text instead."
        }
        val topics = analysis.topics
        parts += if (topics.isEmpty()) "The policy for $appLabel mentions none of the data types Privacy Guardian looks for."
        else "The policy for $appLabel mentions ${topics.joinToString(", ") { it.label.lowercase() }}."
        val practices = analysis.practices
        if (practices.isNotEmpty()) parts += "It talks about ${practices.joinToString(", ") { it.label.lowercase() }}."
        if (Practice.SELLING in practices) parts += "At least one sentence mentions selling data; read it in context below."
        val gaps = comparison.gaps
        when {
            comparison.coverage.isEmpty() -> parts += "The app declares no sensitive permission that maps to a data type, so there is nothing to compare."
            gaps.isEmpty() -> parts += "Every sensitive permission the app declares has a matching mention in the policy."
            else -> parts += "No sentence mentions ${gaps.map { it.topic.label.lowercase() }.distinct().joinToString(", ")}, " +
                "although the app declares ${gaps.map { PermissionCatalog.displayName(it.permission) }.distinct().joinToString(", ")}."
        }
        parts += "This is a keyword analysis, not legal advice: different wording can be missed."
        return parts.joinToString(" ")
    }
}

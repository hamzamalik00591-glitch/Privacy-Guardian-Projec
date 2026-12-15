package com.example.privacyguardian

import com.example.privacyguardian.ai.investigation.FindingRules
import com.example.privacyguardian.ai.investigation.FindingSeverity
import com.example.privacyguardian.ai.investigation.PolicyEvidence
import com.example.privacyguardian.ai.investigation.PolicyGap
import com.example.privacyguardian.ai.privacy.DataTopic
import com.example.privacyguardian.ai.privacy.DeclaredPermission
import com.example.privacyguardian.ai.privacy.HttpsPolicyFetcher
import com.example.privacyguardian.ai.privacy.PolicyAnalyzer
import com.example.privacyguardian.ai.privacy.PolicyText
import com.example.privacyguardian.ai.privacy.Practice
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.monitoring.permissions.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Privacy-policy text handling and keyword analysis. The policy below is a SIMULATED fixture written for this test. */
class PolicyLogicTest {

    companion object {
        /** SIMULATED policy text (not any real company's policy). */
        val SAMPLE_POLICY = """
            Example Notes Privacy Policy. This privacy policy explains how Example Notes collects and uses personal information.
            We collect your precise location when you choose to tag a note with a place.
            We may read your contacts so that you can share a note with a friend.
            We collect your device identifier and IP address to keep your account secure.
            We share usage data with analytics partners who help us improve the app.
            We do not sell your personal information to anyone.
            We retain notes for as long as your account exists and delete them within 30 days after you close it.
            You have the right to access your data and to request deletion at any time.
            Our app is not directed at children under 13.
            We may send you messages about new features and post updates on social media.
            Data is encrypted in transit and at rest, and we apply further security measures to protect it.
            Some data may be transferred to servers outside your country.
            If you have questions about this policy, contact the privacy team through the support page in the app settings menu.
            This policy may change over time and we will tell you about important changes before they apply to your notes.
        """.trimIndent()
    }

    @Test
    fun html_isReducedToReadableText() {
        val html = """
            <html><head><title>x</title><style>p{color:red}</style></head><body>
            <script>var tracking = "location contacts";</script><!-- hidden comment about camera -->
            <h1>Privacy&nbsp;Policy</h1><p>We collect your <b>location</b> &amp; contacts.</p><ul><li>Item one is here</li></ul>
            <p>Caf&#233; &#x263A; done</p></body></html>
        """.trimIndent()
        val text = PolicyText.toPlainText(html)
        assertFalse(text.contains("tracking") || text.contains("camera") || text.contains("color:red") || text.contains("<"))
        assertTrue(text.contains("Privacy Policy"))
        assertTrue(text.contains("We collect your location & contacts."))
        assertTrue(text.contains("Café ☺ done"))
        assertTrue(text.lines().size >= 3)
    }

    @Test
    fun sentences_splitOnPunctuationAndLines_andDropFragments() {
        val s = PolicyText.sentences("First sentence has five words. Second one also has words!\nShort.\nA list item with four words")
        assertEquals(listOf("First sentence has five words.", "Second one also has words!", "A list item with four words"), s)
    }

    @Test
    fun analysis_findsTopicsAndPractices_withoutCommonFalsePositives() {
        val a = PolicyAnalyzer.analyze(SAMPLE_POLICY)
        assertTrue(a.looksLikePolicy)
        assertEquals(PolicyAnalyzer.VERSION, a.version)
        assertTrue(a.topics.containsAll(listOf(DataTopic.LOCATION, DataTopic.CONTACTS, DataTopic.DEVICE_IDS, DataTopic.USAGE)))
        assertFalse("'messages about features' is not SMS", DataTopic.MESSAGES in a.topics)
        assertFalse("'social media' is not files", DataTopic.FILES in a.topics)
        assertFalse(DataTopic.CAMERA in a.topics)
        assertTrue(a.practices.containsAll(listOf(Practice.SHARING, Practice.SELLING, Practice.RETENTION, Practice.USER_RIGHTS,
            Practice.CHILDREN, Practice.SECURITY, Practice.TRANSFER)))
        assertEquals("We collect your precise location when you choose to tag a note with a place.", a.firstStatement(DataTopic.LOCATION)!!.text)
        assertTrue(a.firstStatement(Practice.SELLING)!!.text.contains("do not sell"))
    }

    @Test
    fun practices_ignoreFalsePositivesSeenOnARealPolicy() {
        // Paraphrased patterns (written for this test) that matched wrongly before the keyword fix.
        val merger = PolicyAnalyzer.analyze("If the company takes part in a merger or a sale of assets, your details may move to the new owner.")
        assertFalse(Practice.SELLING in merger.practices)
        assertFalse(Practice.TRANSFER in merger.practices)
        assertFalse(Practice.SELLING in PolicyAnalyzer.analyze("Our phones and watches are sold by the company and its retail partners.").practices)
        val incognito = PolicyAnalyzer.analyze("A private browsing mode can keep your browsing hidden from other people who share the device.")
        assertFalse(Practice.RETENTION in incognito.practices)
        // The intended meanings still match.
        val real = PolicyAnalyzer.analyze("We never sell your data. Your data may be transferred to servers in other countries. We retain logs for a year.")
        assertTrue(real.practices.containsAll(listOf(Practice.SELLING, Practice.TRANSFER, Practice.RETENTION)))
        assertTrue(Practice.TRANSFER in PolicyAnalyzer.analyze("Your information may be processed on servers outside of the country where you live.").practices)
    }

    @Test
    fun shortOrUnrelatedText_isNotTreatedAsAPolicy() {
        val a = PolicyAnalyzer.analyze("Welcome to our shop. We have great prices on shoes and hats this week only.")
        assertFalse(a.looksLikePolicy)
    }

    private fun dp(short: String, granted: Boolean, category: PermissionCategory, s: Sensitivity) =
        DeclaredPermission("android.permission.$short", granted, category, s)

    @Test
    fun comparison_reportsGaps_coverage_andTopicsWithoutPermission() {
        val a = PolicyAnalyzer.analyze(SAMPLE_POLICY)
        val c = PolicyAnalyzer.compare(
            a, a.topics, listOf(
                dp("CAMERA", true, PermissionCategory.CAMERA, Sensitivity.MEDIUM),
                dp("ACCESS_FINE_LOCATION", true, PermissionCategory.LOCATION, Sensitivity.MEDIUM),
                dp("READ_CALENDAR", true, PermissionCategory.CALENDAR, Sensitivity.LOW), // low: not compared
                dp("RECORD_AUDIO", false, PermissionCategory.MICROPHONE, Sensitivity.MEDIUM)
            )
        )
        assertEquals(listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"), c.gaps.map { it.permission })
        assertTrue(c.gaps.first().granted) // allowed gaps listed first
        val location = c.coverage.single { it.topic == DataTopic.LOCATION }
        assertTrue(location.mentioned)
        assertTrue(location.evidence!!.text.contains("precise location"))
        assertEquals(listOf(DataTopic.CONTACTS), c.mentionedWithoutPermission)

        // From stored topics only (no sentences): the agent's path.
        val fromMeta = PolicyAnalyzer.compare(null, setOf(DataTopic.LOCATION), listOf(dp("ACCESS_FINE_LOCATION", true, PermissionCategory.LOCATION, Sensitivity.MEDIUM)))
        assertTrue(fromMeta.coverage.single().mentioned)
    }

    @Test
    fun templateSummary_statesGapsAndThatItIsKeywordBased() {
        val a = PolicyAnalyzer.analyze(SAMPLE_POLICY)
        val c = PolicyAnalyzer.compare(a, a.topics, listOf(dp("CAMERA", true, PermissionCategory.CAMERA, Sensitivity.MEDIUM)))
        val s = PolicyAnalyzer.templateSummary("Example Notes", a, c)
        assertTrue(s.contains("The policy for Example Notes mentions location"))
        assertTrue(s.contains("No sentence mentions camera, photos and video, although the app declares Camera."))
        assertTrue(s.contains("selling"))
        assertTrue("the fixture is under 400 words", s.startsWith("The text is short ("))
        assertTrue(s.endsWith("not legal advice: different wording can be missed."))
    }

    @Test
    fun fetcher_acceptsOnlyHttpsAndTextPages() {
        assertNotNull(HttpsPolicyFetcher.validate("https://example.com/privacy"))
        assertNull(HttpsPolicyFetcher.validate("http://example.com/privacy"))
        assertNull(HttpsPolicyFetcher.validate("https://user:pass@example.com/"))
        assertNull(HttpsPolicyFetcher.validate("file:///sdcard/x.html"))
        assertNull(HttpsPolicyFetcher.validate("not a url"))
        assertTrue(HttpsPolicyFetcher.isTextType("text/html; charset=UTF-8"))
        assertFalse(HttpsPolicyFetcher.isTextType("application/pdf"))
        assertEquals(Charsets.ISO_8859_1, HttpsPolicyFetcher.charsetOf("text/html; charset=ISO-8859-1"))
        assertEquals(Charsets.UTF_8, HttpsPolicyFetcher.charsetOf("text/html"))
    }

    @Test
    fun policyFindings_absentGapsAndSelling() {
        val now = 100L * 86_400_000L
        val none = FindingRules.policy(PolicyEvidence(present = false), now)
        assertTrue(none.findings.isEmpty())
        assertEquals("Privacy policy", none.unavailable.single().item)

        val r = FindingRules.policy(
            PolicyEvidence(
                present = true, fetched = true, retrievedAt = now - 2 * 86_400_000L, looksLikePolicy = true, wordCount = 900,
                mentionsSelling = true, gaps = listOf(PolicyGap("android.permission.CAMERA", "Camera, photos and video", true)), covered = 1
            ), now
        )
        val gap = r.findings.single { it.id == "POLICY_GAPS" }
        assertEquals(FindingSeverity.NOTICE, gap.severity)
        assertEquals(DataProvenance.INFERRED, gap.provenance)
        assertEquals(listOf("android.permission.CAMERA"), gap.permissions)
        assertTrue(gap.detail.contains("Camera (allowed)"))
        assertTrue(gap.evidenceSource.contains("fetched 2 days ago"))
        assertTrue(r.findings.any { it.id == "POLICY_SELLING" })

        val covered = FindingRules.policy(PolicyEvidence(present = true, looksLikePolicy = true, wordCount = 900, covered = 2), now)
        assertEquals("POLICY_COVERS", covered.findings.single().id)
        val short = FindingRules.policy(PolicyEvidence(present = true, looksLikePolicy = true, wordCount = 163, covered = 0), now)
        assertEquals("POLICY_SHORT", short.findings.single().id)
    }
}

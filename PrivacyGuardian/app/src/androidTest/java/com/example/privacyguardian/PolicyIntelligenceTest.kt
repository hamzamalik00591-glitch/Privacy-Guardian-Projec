package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.ai.agent.InvestigationAgent
import com.example.privacyguardian.ai.agent.InvestigationTools
import com.example.privacyguardian.ai.agent.RescanRequester
import com.example.privacyguardian.ai.agent.UsageAccessProbe
import com.example.privacyguardian.ai.gemini.LanguageModelAvailability
import com.example.privacyguardian.ai.investigation.InvestigationJson
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.ai.privacy.DataTopic
import com.example.privacyguardian.ai.privacy.FetchResult
import com.example.privacyguardian.ai.privacy.PolicyFetcher
import com.example.privacyguardian.ai.privacy.PolicyIntelligence
import com.example.privacyguardian.ai.privacy.PolicyJson
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.PolicySource
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Stands in for the network: returns a fixed page. SIMULATED, nothing is downloaded. */
class FakePolicyFetcher(var result: FetchResult) : PolicyFetcher {
    val requested = mutableListOf<String>()
    override suspend fun fetch(url: String): FetchResult {
        requested += url
        return result
    }
}

/** Privacy policy storage, encryption, summary and agent integration on an in-memory database (SIMULATED fixtures). */
@RunWith(AndroidJUnit4::class)
class PolicyIntelligenceTest {

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var cipher: KeystoreCipher
    private lateinit var fetcher: FakePolicyFetcher
    private lateinit var model: FakeLanguageModel
    private lateinit var intelligence: PolicyIntelligence
    private lateinit var audit: AuditLogger

    private val html = "<html><body><h1>Privacy</h1>" +
        PolicyFixtures.SAMPLE_POLICY.lines().joinToString("") { "<p>$it</p>" } + "<script>var x='camera';</script></body></html>"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        cipher = KeystoreCipher()
        audit = AuditLogger(db.auditLogDao(), cipher)
        fetcher = FakePolicyFetcher(FetchResult.Success(html, "https://example.test/privacy", "text/html"))
        model = FakeLanguageModel()
        intelligence = PolicyIntelligence(db, cipher, fetcher, model, SettingsRepository(db.settingsDao(), audit), audit)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seed() {
        val source = FakeAppSource().apply {
            apps = listOf(testSnapshot("test.notes", permissions = listOf(perm("CAMERA", true), perm("ACCESS_FINE_LOCATION", true), perm("READ_CONTACTS"))))
        }
        testScanner(db, source, FakeNotifier()).scan()
    }

    @Test
    fun fetchedPolicy_isStoredEncrypted_analysed_andSummarisedByTemplate() = runTest {
        seed()
        assertTrue(intelligence.saveFromUrl("test.notes", "https://example.test/privacy").isSuccess)
        assertEquals(listOf("https://example.test/privacy"), fetcher.requested)

        val e = db.privacyPolicyDao().get("test.notes")!!
        assertEquals(PolicySource.FETCHED_URL, e.source)
        assertEquals("https://example.test/privacy", e.policyUrl)
        assertFalse("text stored encrypted", e.encryptedPolicyText!!.contains("precise location"))
        assertFalse("sentences stored encrypted", e.extractedStatementsJson!!.contains("precise location"))
        assertTrue(cipher.decrypt(e.encryptedPolicyText!!)!!.contains("We collect your precise location"))
        assertFalse("scripts are not part of the text", cipher.decrypt(e.encryptedPolicyText!!)!!.contains("var x"))

        val meta = PolicyJson.decodeMeta(e.mentionedPermissionsJson)!!
        assertTrue(meta.topics.containsAll(listOf(DataTopic.LOCATION, DataTopic.CONTACTS)))
        assertFalse(DataTopic.CAMERA in meta.topics)

        val stored = intelligence.observe("test.notes").first()!!
        assertNotNull(stored.analysis)
        assertEquals(PolicyIntelligence.ENGINE_TEMPLATE, stored.summaryEngine)
        assertTrue(stored.summaryNote!!.contains("not available"))
        assertTrue(e.aiSummary!!.contains("No sentence mentions camera"))
        val log = db.auditLogDao().observeRecent(20).first()
        assertTrue(log.any { it.actor == AuditActor.USER && it.action == "PRIVACY_POLICY_FETCH_REQUESTED" })
        assertTrue(log.any { it.action == "PRIVACY_POLICY_SAVED" })
    }

    @Test
    fun nonHttpsAddress_isRefusedWithoutAnyRequest_andFetchFailureStoresNothing() = runTest {
        seed()
        assertTrue(intelligence.saveFromUrl("test.notes", "http://example.test/privacy").isFailure)
        assertTrue(fetcher.requested.isEmpty())
        fetcher.result = FetchResult.Failure("The website answered with HTTP 404.")
        val failed = intelligence.saveFromUrl("test.notes", "https://example.test/missing")
        assertEquals("The website answered with HTTP 404.", failed.exceptionOrNull()?.message)
        assertTrue(intelligence.saveFromText("test.notes", "Too short to be a policy.").isFailure)
        assertNull(db.privacyPolicyDao().get("test.notes"))
    }

    @Test
    fun nanoSummary_usedOnlyWhenItPassesTheGuard() = runTest {
        seed()
        model.availability = LanguageModelAvailability.AVAILABLE
        model.reply = "This is a summary of the policy text for Label test.notes. It mentions location and contacts. " +
            "It does not mention camera, photos and video. The text does not prove what the app actually does."
        intelligence.saveFromText("test.notes", PolicyFixtures.SAMPLE_POLICY).getOrThrow()
        var stored = intelligence.observe("test.notes").first()!!
        assertEquals(PolicyIntelligence.ENGINE_NANO, stored.summaryEngine)
        assertEquals(model.reply, stored.entity.aiSummary)
        assertFalse("the prompt never holds the whole policy", model.prompts.single().contains("support page in the app settings menu"))

        model.reply = "Label test.notes records your microphone and sells data to 400 companies."
        intelligence.saveFromText("test.notes", PolicyFixtures.SAMPLE_POLICY).getOrThrow()
        stored = intelligence.observe("test.notes").first()!!
        assertEquals(PolicyIntelligence.ENGINE_TEMPLATE, stored.summaryEngine)
        assertTrue(stored.summaryNote!!.contains("rejected"))
    }

    @Test
    fun investigation_includesPolicyGap_andDeleteRemovesPolicy() = runTest {
        seed()
        val tools = InvestigationTools(db, NetworkMonitorRepository(db, cipher), UsageAccessProbe { false }, RescanRequester { })
        val agent = InvestigationAgent(db, tools, model, SettingsRepository(db.settingsDao(), audit), audit)

        var inv = db.investigationDao().get(agent.investigate("test.notes", InvestigationTrigger.user(), useLanguageModel = false))!!
        assertTrue(InvestigationJson.decodeUnavailable(inv.unavailableEvidenceJson).any { it.item == "Privacy policy" })

        intelligence.saveFromText("test.notes", PolicyFixtures.SAMPLE_POLICY).getOrThrow()
        inv = db.investigationDao().get(agent.investigate("test.notes", InvestigationTrigger.user(), useLanguageModel = false))!!
        val gap = InvestigationJson.decodeFindings(inv.findingsJson).findings.single { it.id == "POLICY_GAPS" }
        assertEquals(listOf("android.permission.CAMERA"), gap.permissions)
        assertTrue(InvestigationJson.decodeFindings(inv.findingsJson).findings.any { it.id == "POLICY_SELLING" })
        assertTrue(InvestigationJson.decodeRecommendations(inv.recommendationsJson).any { it.text.contains("privacy policy for Camera") })

        intelligence.delete("test.notes").getOrThrow()
        assertNull(db.privacyPolicyDao().get("test.notes"))
    }
}

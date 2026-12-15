package com.example.privacyguardian.ai.privacy

import com.example.privacyguardian.ai.gemini.LanguageModelAvailability
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.ai.investigation.NarrationGuard
import com.example.privacyguardian.ai.investigation.NarrationPrompt
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.PolicySource
import com.example.privacyguardian.data.local.entities.PrivacyPolicyEntity
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** The app's declared, applicable permissions in the form the policy comparison needs. */
suspend fun loadDeclaredPermissions(database: PrivacyGuardianDatabase, packageName: String): List<DeclaredPermission> {
    val catalogue = database.permissionDao().getCatalogue().associateBy { it.permissionName }
    return database.permissionDao().getAppPermissions(packageName)
        .filter { it.isDeclared && it.isApplicable }
        .map {
            val dangerous = catalogue[it.permissionName]?.isDangerous == true
            DeclaredPermission(
                it.permissionName, it.isGranted && dangerous,
                PermissionCatalog.category(it.permissionName),
                PermissionCatalog.sensitivity(it.permissionName, dangerous)
            )
        }
}

/** A stored policy with its analysis decrypted for display. */
data class StoredPolicy(
    val entity: PrivacyPolicyEntity,
    /** Null if it could not be decrypted (e.g. the Keystore key was lost after app data was cleared). */
    val analysis: PolicyAnalysis?,
    val summaryEngine: String?,
    val summaryNote: String?,
    val meta: PolicyJson.Meta?
)

/**
 * Privacy intelligence (Phase 10): stores a privacy policy the user provided (pasted or fetched from a URL they
 * entered), analyses it with [PolicyAnalyzer], and writes a short summary — by Gemini Nano on the device when
 * available and accepted by [NarrationGuard], otherwise by the deterministic template. The policy text and its
 * extracted sentences are encrypted with the Keystore key; only the list of topics/practices is stored in clear.
 */
@Singleton
class PolicyIntelligence @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val cipher: KeystoreCipher,
    private val fetcher: PolicyFetcher,
    private val languageModel: OnDeviceLanguageModel,
    private val settingsRepository: SettingsRepository,
    private val auditLogger: AuditLogger
) {
    private val dao get() = database.privacyPolicyDao()

    fun observe(packageName: String): Flow<StoredPolicy?> =
        dao.observe(packageName).map { e -> e?.let { decode(it) } }.flowOn(Dispatchers.IO)

    /** Topics and practices only (no policy text); used by the investigation agent. */
    suspend fun meta(packageName: String): Pair<PrivacyPolicyEntity, PolicyJson.Meta?>? =
        dao.get(packageName)?.let { it to PolicyJson.decodeMeta(it.mentionedPermissionsJson) }

    suspend fun saveFromText(packageName: String, raw: String, useLanguageModel: Boolean = true): Result<Unit> = runCatching {
        store(packageName, raw, PolicySource.USER_PROVIDED, null, useLanguageModel)
    }

    /** Fetches [url] (HTTPS only) and stores the page text. Called only from the user's "Fetch" button. */
    suspend fun saveFromUrl(packageName: String, url: String, useLanguageModel: Boolean = true): Result<Unit> = runCatching {
        val host = HttpsPolicyFetcher.validate(url)?.host ?: throw IllegalArgumentException("Enter a full https:// address.")
        auditLogger.log(AuditActor.USER, "PRIVACY_POLICY_FETCH_REQUESTED", packageName, "host=$host")
        when (val r = fetcher.fetch(url)) {
            is FetchResult.Failure -> throw IllegalStateException(r.message)
            is FetchResult.Success -> store(packageName, r.body, PolicySource.FETCHED_URL, r.finalUrl, useLanguageModel)
        }
    }

    suspend fun delete(packageName: String): Result<Unit> = runCatching {
        dao.delete(packageName)
        auditLogger.log(AuditActor.USER, "PRIVACY_POLICY_DELETED", packageName)
    }

    private suspend fun store(packageName: String, raw: String, source: PolicySource, url: String?, useLanguageModel: Boolean) {
        val app = database.applicationDao().get(packageName) ?: throw IllegalArgumentException("$packageName is not in Privacy Guardian's records.")
        val text = PolicyText.toPlainText(raw)
        require(text.length >= PolicyText.MIN_CHARS) { "The text is too short to be a privacy policy (${text.length} characters)." }
        val analysis = withContext(Dispatchers.Default) { PolicyAnalyzer.analyze(text) }
        val comparison = PolicyAnalyzer.compare(analysis, analysis.topics, declaredPermissions(packageName))
        val template = PolicyAnalyzer.templateSummary(app.appLabel, analysis, comparison)
        val aiEnabled = settingsRepository.current().onDeviceAiEnabled
        val (summary, engine, note) = summarise(app.appLabel, analysis, comparison, template, useLanguageModel && aiEnabled, aiEnabled)

        val encryptedText = cipher.encrypt(text) ?: error("The Android Keystore is not available, so the policy was not stored.")
        val encryptedStatements = cipher.encrypt(PolicyJson.encodeAnalysis(analysis, engine, note))
            ?: error("The Android Keystore is not available, so the policy was not stored.")
        val now = System.currentTimeMillis()
        dao.upsert(
            PrivacyPolicyEntity(
                packageName = packageName,
                policyUrl = url,
                source = source,
                retrievedAt = now,
                encryptedPolicyText = encryptedText,
                extractedStatementsJson = encryptedStatements,
                mentionedPermissionsJson = PolicyJson.encodeMeta(analysis),
                aiSummary = summary,
                lastAnalyzedAt = now
            )
        )
        auditLogger.log(
            AuditActor.USER, "PRIVACY_POLICY_SAVED", packageName,
            "source=$source words=${analysis.wordCount} topics=${analysis.topics.size} gaps=${comparison.gaps.size} engine=$engine"
        )
    }

    suspend fun declaredPermissions(packageName: String): List<DeclaredPermission> = loadDeclaredPermissions(database, packageName)

    private data class Summary(val text: String, val engine: String, val note: String?)

    private suspend fun summarise(
        label: String, analysis: PolicyAnalysis, comparison: PolicyComparison, template: String, allowModel: Boolean, aiEnabled: Boolean
    ): Summary {
        if (!allowModel) return Summary(
            template, ENGINE_TEMPLATE,
            if (!aiEnabled) "On-device AI is turned off in Settings, so the template summary is used." else null
        )
        val status = languageModel.checkStatus()
        if (status.availability != LanguageModelAvailability.AVAILABLE) {
            return Summary(template, ENGINE_TEMPLATE, "Gemini Nano is not available (${status.detail}) The template summary is used.")
        }
        val evidence = evidenceFor(label, analysis, comparison, template)
        return try {
            val text = languageModel.generate(prompt(evidence)).trim()
            val verdict = NarrationGuard.check(text, evidence, evidence)
            if (verdict.accepted) Summary(text, ENGINE_NANO, "Written by Gemini Nano on this device from the analysis below, and checked against it.")
            else Summary(template, ENGINE_TEMPLATE, "Gemini Nano's text was rejected by the evidence check (${verdict.problems.first()}), so the template summary is used.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Summary(template, ENGINE_TEMPLATE, "Gemini Nano could not produce text (${e.message ?: e.javaClass.simpleName}), so the template summary is used.")
        }
    }

    /** Facts plus at most one quoted sentence per topic/practice; never the whole policy. */
    private fun evidenceFor(label: String, a: PolicyAnalysis, c: PolicyComparison, template: String): String {
        val quotes = (a.topics.mapNotNull { a.firstStatement(it) } + a.practices.mapNotNull { a.firstStatement(it) })
            .distinctBy { it.index }.take(MAX_QUOTES)
            .joinToString(",") { NarrationPrompt.quote(it.text.take(MAX_QUOTE_CHARS)) }
        return "{\"app\":${NarrationPrompt.quote(label)},\"facts\":${NarrationPrompt.quote(template)}," +
            "\"not_mentioned\":${NarrationPrompt.quote(c.gaps.joinToString(", ") { it.topic.label })}," +
            "\"quotes\":[$quotes]}"
    }

    private fun prompt(evidence: String): String =
        "You summarise a privacy policy for a phone user.\n" +
            "Rules: Use only the facts and quoted sentences in the JSON. Do not add any fact, number, permission or claim. " +
            "Say it is a summary of the policy text, which does not prove what the app actually does. " +
            "Mention the data types the policy does not mention, if any. Never call the app malicious or say it spies. " +
            "Write 3 to 5 short sentences in plain English, no lists.\nJSON:\n$evidence"

    private fun decode(e: PrivacyPolicyEntity): StoredPolicy {
        val stored = e.extractedStatementsJson?.let { cipher.decrypt(it) }?.let { PolicyJson.decodeAnalysis(it) }
        return StoredPolicy(e, stored?.analysis, stored?.engine, stored?.note, PolicyJson.decodeMeta(e.mentionedPermissionsJson))
    }

    companion object {
        const val ENGINE_NANO = "GEMINI_NANO"
        const val ENGINE_TEMPLATE = "LOCAL_TEMPLATE"
        private const val MAX_QUOTES = 8
        private const val MAX_QUOTE_CHARS = 300
    }
}

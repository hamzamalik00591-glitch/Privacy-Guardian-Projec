package com.example.privacyguardian.ai.agent

import com.example.privacyguardian.ai.investigation.AnomalyEvidence
import com.example.privacyguardian.ai.investigation.AnomalyFact
import com.example.privacyguardian.ai.investigation.AppDetailsEvidence
import com.example.privacyguardian.ai.investigation.AppFacts
import com.example.privacyguardian.ai.investigation.BehaviourDayFact
import com.example.privacyguardian.ai.investigation.EvidenceLine
import com.example.privacyguardian.ai.investigation.GrantedPermissionFact
import com.example.privacyguardian.ai.investigation.NetworkEvidence
import com.example.privacyguardian.ai.investigation.PermissionChangeFact
import com.example.privacyguardian.ai.investigation.PermissionEvidence
import com.example.privacyguardian.ai.investigation.PolicyEvidence
import com.example.privacyguardian.ai.investigation.PolicyGap
import com.example.privacyguardian.ai.privacy.PolicyAnalyzer
import com.example.privacyguardian.ai.privacy.PolicyJson
import com.example.privacyguardian.ai.privacy.Practice
import com.example.privacyguardian.ai.privacy.loadDeclaredPermissions
import com.example.privacyguardian.data.local.entities.PolicySource
import com.example.privacyguardian.ai.investigation.RiskEvidence
import com.example.privacyguardian.ai.investigation.SpecialAccessFact
import com.example.privacyguardian.ai.investigation.UsageDayFact
import com.example.privacyguardian.ai.investigation.UsageEvidence
import com.example.privacyguardian.ai.investigation.VersionEventFact
import com.example.privacyguardian.ai.profile.BehaviourJson
import com.example.privacyguardian.ai.risk.RiskJson
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.monitoring.usage.OpAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Whether Privacy Guardian currently holds Usage Access (a live system check). */
fun interface UsageAccessProbe {
    fun hasUsageAccess(): Boolean
}

/** Queues a background scan. The only side effect any agent tool has. */
fun interface RescanRequester {
    fun requestRescan()
}

/**
 * The agent's typed tools. Every GET tool only reads Privacy Guardian's own database (records the monitors
 * already collected through public Android APIs); none can reach the OS, the shell or another app.
 * REQUEST_RESCAN only enqueues the normal WorkManager scan.
 */
@Singleton
class InvestigationTools @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val network: com.example.privacyguardian.data.repository.NetworkMonitorRepository,
    private val usageAccess: UsageAccessProbe,
    private val rescanRequester: RescanRequester
) {

    suspend fun getAppDetails(packageName: String): AppDetailsEvidence? = io {
        val app = database.applicationDao().get(packageName) ?: return@io null
        AppDetailsEvidence(
            app = AppFacts(
                packageName = app.packageName, label = app.appLabel, isSystemApp = app.isSystemApp,
                isInstalled = app.isInstalled, isMonitored = app.isMonitored, versionName = app.versionName,
                versionCode = app.versionCode, targetSdk = app.targetSdk, installerPackage = app.installerPackage,
                firstInstallTime = app.firstInstallTime, lastUpdateTime = app.lastUpdateTime,
                lastScannedAt = app.lastScannedAt, lastUsedAt = app.lastUsedAt
            ),
            versionEvents = database.applicationDao().getVersionHistory(packageName).map {
                VersionEventFact(it.id, it.eventType, it.versionName, it.versionCode, it.observedAt)
            }
        )
    }

    /** Current grants (same rules as the risk engine), special-access modes and recent sensitive changes. */
    suspend fun getPermissionHistory(packageName: String, now: Long): PermissionEvidence = io {
        val dao = database.permissionDao()
        val rows = dao.getAppPermissions(packageName)
        val declared = rows.filter { it.isDeclared }
        val catalogue = dao.getCatalogue().associateBy { it.permissionName }
        fun dangerous(name: String) = catalogue[name]?.isDangerous == true
        val granted = declared
            .filter { it.isGranted && it.isApplicable && dangerous(it.permissionName) && !PermissionCatalog.isSpecialAccess(it.permissionName) }
            .map { GrantedPermissionFact(it.id, it.permissionName, PermissionCatalog.sensitivity(it.permissionName, true)) }
        val modes = database.sensitiveOperationDao().getLatestModesForApp(packageName)
        val specialModes = modes.filter { row ->
            AppOpsCatalog.permissionFor(row.operation)?.let { PermissionCatalog.isSpecialAccess(it) } == true
        }
        val specialOn = specialModes.mapNotNull { row ->
            val permission = AppOpsCatalog.permissionFor(row.operation) ?: return@mapNotNull null
            val grantFlag = declared.firstOrNull { it.permissionName == permission }?.isGranted ?: false
            if (row.mode != null && declared.any { it.permissionName == permission } &&
                AppOpsCatalog.access(row.mode, grantFlag) != OpAccess.DENIED
            ) SpecialAccessFact(row.id, permission) else null
        }
        val since = now - TimeUnit.DAYS.toMillis(RECENT_DAYS)
        PermissionEvidence(
            scanned = rows.isNotEmpty(),
            granted = granted,
            specialAccessOn = specialOn,
            specialAccessRead = specialModes.isNotEmpty(),
            recentChanges = dao.getHistoryForApp(packageName, since).map {
                PermissionChangeFact(it.id, it.permissionName, it.changeType,
                    PermissionCatalog.sensitivity(it.permissionName, dangerous(it.permissionName)), it.detectedAt)
            }
        )
    }

    suspend fun getUsage(packageName: String, settings: MonitoringSettingsEntity, now: Long): UsageEvidence = io {
        val since = now - TimeUnit.DAYS.toMillis(USAGE_LOOKBACK_DAYS)
        UsageEvidence(
            usageAccess = usageAccess.hasUsageAccess(),
            usageMonitoringEnabled = settings.usageMonitoringEnabled,
            days = database.usageDao().getForAppSince(packageName, since).map {
                UsageDayFact(it.id, it.periodStart, it.totalForegroundMs, it.foregroundEventCount, it.foregroundServiceMs)
            },
            inactivityThresholdDays = settings.inactivityThresholdDays
        )
    }

    /** Recent profiled days with the decisive result (ML when it scored the day) and the other method for comparison. */
    suspend fun getAnomalies(packageName: String, settings: MonitoringSettingsEntity, now: Long): AnomalyEvidence = io {
        val profile = database.behaviourDao().getProfile(packageName)
        val since = now - TimeUnit.DAYS.toMillis(ANOMALY_LOOKBACK_DAYS)
        val days = database.anomalyDao().getForAppSince(packageName, since)
            .groupBy { it.anomaly.observationId }
            .mapNotNull { (_, results) ->
                val ml = results.firstOrNull { it.anomaly.method == AnomalyMethod.ML_LITERT }
                val stat = results.firstOrNull { it.anomaly.method == AnomalyMethod.STATISTICAL_FALLBACK }
                val decisive = ml ?: stat ?: return@mapNotNull null
                BehaviourDayFact(
                    windowStart = decisive.windowStart,
                    decisive = fact(decisive.anomaly),
                    comparison = if (ml != null) stat?.let { fact(it.anomaly) } else null
                )
            }
            .sortedByDescending { it.windowStart }
        AnomalyEvidence(settings.onDeviceAiEnabled, profile?.status, profile?.sampleCount ?: 0, days)
    }

    /** Exactly attributed connections in the last 7 days, the monitor's coverage of that window, top destinations. */
    suspend fun getNetworkMetadata(packageName: String, settings: MonitoringSettingsEntity, now: Long): NetworkEvidence = io {
        val from = now - TimeUnit.DAYS.toMillis(7)
        val coverage = network.coverageFraction(from, now)
        if (!settings.networkMonitoringEnabled && coverage <= 0f) return@io NetworkEvidence(false, 0, 0, 0L, 0f)
        val stats = network.appStats(packageName, from, now + 1)
        val top = network.topDestinations(packageName, from, now + 1, 8).map { it.dnsName ?: it.address }.distinct().take(5)
        NetworkEvidence(true, stats.connections, stats.destinations, stats.bytesOut, coverage, top)
    }

    suspend fun getRiskScore(packageName: String): RiskEvidence? = io {
        val recent = database.riskDao().getRecent(packageName, 2)
        val latest = recent.firstOrNull() ?: return@io null
        val decoded = RiskJson.decode(latest.factorsJson)
        RiskEvidence(
            id = latest.id, score = latest.score, category = latest.category, ruleScore = latest.ruleScore,
            mlContribution = latest.mlContribution, engineVersion = latest.engineVersion,
            factors = decoded.factors, unassessed = decoded.unassessed, assessedAt = latest.assessedAt,
            previousScore = recent.getOrNull(1)?.score
        )
    }

    /** Topics/practices of the stored policy (never the policy text) compared with the app's declared permissions. */
    suspend fun getPrivacyPolicy(packageName: String): PolicyEvidence = io {
        val entity = database.privacyPolicyDao().get(packageName) ?: return@io PolicyEvidence(present = false)
        val meta = PolicyJson.decodeMeta(entity.mentionedPermissionsJson)
            ?: return@io PolicyEvidence(present = true, fetched = entity.source == PolicySource.FETCHED_URL, retrievedAt = entity.retrievedAt)
        val comparison = PolicyAnalyzer.compare(null, meta.topics, loadDeclaredPermissions(database, packageName))
        PolicyEvidence(
            present = true,
            fetched = entity.source == PolicySource.FETCHED_URL,
            retrievedAt = entity.retrievedAt,
            looksLikePolicy = meta.looksLikePolicy,
            wordCount = meta.wordCount,
            topics = meta.topics.map { it.label },
            mentionsSelling = Practice.SELLING in meta.practices,
            mentionsSharing = Practice.SHARING in meta.practices,
            gaps = comparison.gaps.map { PolicyGap(it.permission, it.topic.label, it.granted) },
            covered = comparison.coverage.count { it.mentioned }
        )
    }

    fun requestRescan() = rescanRequester.requestRescan()

    private fun fact(a: com.example.privacyguardian.data.local.entities.AnomalyEntity) = AnomalyFact(
        id = a.id, method = a.method, score = a.anomalyScore, flagged = a.isAnomalous, modelVersion = a.modelVersion,
        evidence = BehaviourJson.decodeEvidence(a.evidenceJson).map { EvidenceLine(it.label, it.value, it.mean, it.z) }
    )

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    companion object {
        const val RECENT_DAYS = 30L
        const val USAGE_LOOKBACK_DAYS = 8L
        const val ANOMALY_LOOKBACK_DAYS = 15L
    }
}

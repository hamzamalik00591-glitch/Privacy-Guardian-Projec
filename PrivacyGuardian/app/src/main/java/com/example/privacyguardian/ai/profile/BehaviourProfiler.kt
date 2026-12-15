package com.example.privacyguardian.ai.profile

import androidx.room.withTransaction
import com.example.privacyguardian.ai.anomaly.DeviationResult
import com.example.privacyguardian.ai.anomaly.StatisticalBaseline
import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.ai.features.BehaviourFeatures
import com.example.privacyguardian.ai.features.FeatureInputs
import com.example.privacyguardian.data.local.dao.NetworkWindowStats
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.monitoring.usage.UsageSource
import com.example.privacyguardian.ai.litert.BehaviourAnomalyModel
import com.example.privacyguardian.ai.litert.MlResult
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.AnomalyEntity
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.BehaviourObservationEntity
import com.example.privacyguardian.data.local.entities.BehaviourProfileEntity
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.usage.UsageAggregator
import com.example.privacyguardian.notifications.AppEventNotifier
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.utils.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class ProfilingReport(
    val ranAt: Long,
    /** Why profiling did not run, or null if it ran. */
    val skippedReason: String?,
    val windowsExtracted: Int = 0,
    val windowsScored: Int = 0,
    val flagged: Int = 0,
    /** Days scored by the LiteRT model (0 when the model is unavailable). */
    val mlScored: Int = 0,
    /** Why the ML model was not used, or null if it was. */
    val mlUnavailableReason: String? = null
)

/** Both detectors' results for one day. [isFlagged] is the decision the app acts on. */
data class ScoredDay(val statistical: DeviationResult?, val ml: MlResult?) {
    /** The ML model decides when it ran; otherwise the statistical fallback decides. */
    val isFlagged: Boolean get() = ml?.isAnomalous ?: (statistical?.isAnomalous == true)
    val isScored: Boolean get() = statistical != null || ml != null
}

/**
 * Builds one feature vector per installed app per completed local day, keeps each app's baseline
 * profile up to date and scores new days against it.
 *
 * Scoring: the on-device LiteRT autoencoder (method ML_LITERT) decides when it is available; the
 * statistical z-score detector (STATISTICAL_FALLBACK) always runs as well, is stored for comparison,
 * and decides on its own when the model cannot be used. Both results are INFERRED.
 * Today's partial day is never profiled.
 */
@Singleton
class BehaviourProfiler @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val usageSource: UsageSource,
    private val anomalyModel: BehaviourAnomalyModel,
    private val alertRepository: AlertRepository,
    private val notifier: AppEventNotifier,
    private val auditLogger: AuditLogger
) {
    private val lock = Mutex()
    private val _lastReport = MutableStateFlow<ProfilingReport?>(null)
    val lastReport: StateFlow<ProfilingReport?> = _lastReport.asStateFlow()

    suspend fun run(
        settings: MonitoringSettingsEntity,
        usageCollected: Boolean,
        timeZone: TimeZone = TimeZone.getDefault(),
        now: Long = System.currentTimeMillis()
    ): ProfilingReport = lock.withLock {
        withContext(Dispatchers.IO) { runInternal(settings, usageCollected, timeZone, now) }.also { _lastReport.value = it }
    }

    private suspend fun runInternal(settings: MonitoringSettingsEntity, usageCollected: Boolean, tz: TimeZone, now: Long): ProfilingReport {
        if (!settings.onDeviceAiEnabled) return ProfilingReport(now, "On-device AI analysis is turned off in Settings.")
        if (!usageCollected) return ProfilingReport(now, "Behaviour profiles need Usage Access and usage monitoring.")
        val earliestUsage = database.usageDao().earliestRecordedPeriod()
            ?: return ProfilingReport(now, "No usage has been collected yet.")

        val todayStart = UsageAggregator.startOfDay(now, tz)
        val backfillStart = UsageAggregator.startOfDay(todayStart - TimeUnit.DAYS.toMillis(MAX_BACKFILL_DAYS.toLong()), tz)
        var day = maxOf(UsageAggregator.startOfDay(earliestUsage, tz), backfillStart)
        val installed = database.applicationDao().getInstalled()
        val done = database.behaviourDao().extractedWindowsSince(day).map { it.packageName to it.value }.toHashSet()

        var extracted = 0
        var scored = 0
        var mlScored = 0
        val mlUnavailable = (anomalyModel.status as? ModelStatus.Unavailable)?.reason
        val alerts = ArrayList<SecurityAlertEntity>()
        while (day < todayStart) { // completed days only, oldest first so baselines grow in order
            val dayEnd = UsageAggregator.nextDay(day, tz)
            val inputs = collectInputs(day, dayEnd, settings)
            database.withTransaction {
                for (app in installed) {
                    if (app.firstInstallTime >= dayEnd || (app.packageName to day) in done) continue
                    val vector = BehaviourFeatures.build(inputs.forApp(app.packageName))
                    val observationId = database.behaviourDao().insertObservation(
                        BehaviourObservationEntity(
                            packageName = app.packageName, windowStart = day, windowEnd = dayEnd,
                            featureSchemaVersion = BehaviourFeature.SCHEMA_VERSION,
                            featureVectorJson = BehaviourJson.encodeVector(vector),
                            provenance = DataProvenance.OBSERVED, testLabelAnomalous = null, createdAt = now
                        )
                    )
                    extracted++
                    val result = scoreAndUpdateProfile(app, day, vector, observationId, now)
                    if (result.isScored) {
                        scored++
                        if (result.ml != null) mlScored++
                        val recent = todayStart - day <= TimeUnit.DAYS.toMillis(ALERT_RECENT_DAYS.toLong())
                        if (result.isFlagged && app.isMonitored && recent) alerts += anomalyAlert(app, day, result, now)
                    }
                }
            }
            day = dayEnd
        }

        val retentionCutoff = now - TimeUnit.DAYS.toMillis(settings.dataRetentionDays.toLong())
        database.behaviourDao().deleteObservationsOlderThan(retentionCutoff)
        database.anomalyDao().deleteOlderThan(retentionCutoff)

        for (alert in alerts) {
            val id = alertRepository.raise(alert)
            if (id != null && alert.severity >= AlertSeverity.MEDIUM) notifier.notifySecurityAlert(id, alert)
        }
        val report = ProfilingReport(now, null, extracted, scored, alerts.size, mlScored, mlUnavailable)
        val modelText = (anomalyModel.status as? ModelStatus.Ready)?.metadata?.modelVersion ?: "unavailable"
        auditLogger.log(
            AuditActor.SYSTEM, "BEHAVIOUR_PROFILING",
            details = "windows=$extracted scored=$scored mlScored=$mlScored flaggedMonitored=${alerts.size} " +
                "model=$modelText fallback=${StatisticalBaseline.ALGORITHM_VERSION}"
        )
        return report
    }

    /** Scores [vector] against the baseline of the days before [day], then refreshes the stored profile. */
    private suspend fun scoreAndUpdateProfile(
        app: ApplicationEntity, day: Long, vector: List<Float?>, observationId: Long, now: Long
    ): ScoredDay {
        val dao = database.behaviourDao()
        val history = dao.baselineCandidates(app.packageName, day, BehaviourFeature.SCHEMA_VERSION, StatisticalBaseline.MAX_BASELINE_DAYS)
            .map { BehaviourJson.decodeVector(it.featureVectorJson) }
        val started = System.nanoTime()
        val baseline = StatisticalBaseline.profile(history)
        val statistical = StatisticalBaseline.score(vector, baseline)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        // Same baseline requirement as the statistical detector: no ML score without an established profile.
        val ml = if (statistical != null) anomalyModel.score(vector, baseline) else null

        if (statistical != null) {
            database.anomalyDao().insert(
                AnomalyEntity(
                    packageName = app.packageName, observationId = observationId,
                    anomalyScore = statistical.score, isAnomalous = statistical.isAnomalous,
                    method = AnomalyMethod.STATISTICAL_FALLBACK, modelVersion = StatisticalBaseline.ALGORITHM_VERSION,
                    evidenceJson = BehaviourJson.encodeEvidence(statistical), inferenceTimeMs = elapsedMs, detectedAt = now
                )
            )
        }
        if (ml != null) {
            database.anomalyDao().insert(
                AnomalyEntity(
                    packageName = app.packageName, observationId = observationId,
                    anomalyScore = ml.score, isAnomalous = ml.isAnomalous,
                    method = AnomalyMethod.ML_LITERT, modelVersion = ml.modelVersion,
                    evidenceJson = BehaviourJson.encodeMlEvidence(ml), inferenceTimeMs = ml.inferenceTimeMs, detectedAt = now
                )
            )
        }
        val result = ScoredDay(statistical, ml)
        // The stored profile describes "normal": include today only if it was not flagged.
        val profileInput = if (result.isFlagged) history else listOf(vector) + history
        val profile = StatisticalBaseline.profile(profileInput.take(StatisticalBaseline.MAX_BASELINE_DAYS))
        val existing = dao.getProfile(app.packageName)
        dao.upsertProfile(
            BehaviourProfileEntity(
                packageName = app.packageName,
                featureSchemaVersion = BehaviourFeature.SCHEMA_VERSION,
                baselineStatsJson = BehaviourJson.encodeBaseline(profile),
                sampleCount = profile.sampleCount,
                status = profile.status,
                baselineStartedAt = existing?.baselineStartedAt ?: day,
                updatedAt = now
            )
        )
        return result
    }

    /** Per-day lookups shared by all apps: one grouped query per data source. */
    private inner class DayInputs(
        val day: Long,
        val dayEnd: Long,
        val usage: Map<String, AppUsageEntity>,
        val lastUse: Map<String, Long>,
        val granted: Map<String, Int>,
        val permissionChanges: Map<String, Int>,
        val modeChanges: Map<String, Int>?,
        val network: Map<String, NetworkWindowStats>?,
        val versionChanged: Set<String>,
        val priorAnomalies: Map<String, Int>,
        val fgsAvailable: Boolean
    ) {
        fun forApp(pkg: String): FeatureInputs {
            val u = usage[pkg]
            val net = network?.get(pkg)
            return FeatureInputs(
                windowStart = day, windowEnd = dayEnd,
                foregroundMs = u?.totalForegroundMs ?: 0,
                launches = u?.foregroundEventCount ?: 0,
                foregroundServiceMs = if (fgsAvailable) (u?.foregroundServiceMs ?: 0) else null,
                lastUseAtOrBefore = lastUse[pkg],
                grantedDangerous = granted[pkg] ?: 0,
                permissionChanges = permissionChanges[pkg] ?: 0,
                appOpsModeChanges = modeChanges?.let { it[pkg] ?: 0 },
                networkConnections = network?.let { net?.connections ?: 0 },
                distinctDestinations = network?.let { net?.destinations ?: 0 },
                bytesOut = network?.let { net?.bytesOut ?: 0 },
                versionChanged = pkg in versionChanged,
                priorAnomalies = priorAnomalies[pkg] ?: 0
            )
        }
    }

    private suspend fun networkCovered(from: Long, to: Long): Boolean {
        val periods = database.vpnSessionDao().overlapping(from, to).map {
            com.example.privacyguardian.services.vpn.CoveragePeriod(it.startedAt, it.endedAt ?: it.lastSeenAt)
        }
        return com.example.privacyguardian.services.vpn.VpnCoverage.covers(periods, from, to)
    }

    private suspend fun collectInputs(day: Long, dayEnd: Long, settings: MonitoringSettingsEntity): DayInputs {
        val usageRows = database.usageDao().getForDay(day)
        return DayInputs(
            day = day,
            dayEnd = dayEnd,
            usage = usageRows.associateBy { it.packageName },
            lastUse = database.usageDao().lastUseBefore(dayEnd).associate { it.packageName to it.value },
            granted = database.permissionDao().getGrantedRuntimeCounts().associate { it.packageName to it.count },
            permissionChanges = database.permissionDao().countHistoryBetween(day, dayEnd).associate { it.packageName to it.count },
            modeChanges = if (settings.appOpsMonitoringEnabled)
                database.sensitiveOperationDao().countModeChanges(day, dayEnd).associate { it.packageName to it.count } else null,
            // Network features exist only for days the user-started monitor covered completely; on any other day
            // they stay unavailable (null), never 0, because "not monitored" is not "no traffic".
            network = if (networkCovered(day, dayEnd))
                database.networkObservationDao().windowStats(day, dayEnd).associateBy { it.packageName } else null,
            versionChanged = database.applicationDao().versionChangesBetween(day, dayEnd).toSet(),
            priorAnomalies = database.anomalyDao().countFlaggedBetween(day - TimeUnit.DAYS.toMillis(30), day)
                .associate { it.packageName to it.count },
            // FOREGROUND_SERVICE_START/STOP events exist from Android 10; before that the feature is unavailable.
            fgsAvailable = usageSource.deviceSdk >= 29
        )
    }

    private fun anomalyAlert(app: ApplicationEntity, day: Long, result: ScoredDay, now: Long): SecurityAlertEntity {
        fun fmt(v: Float) = if (v >= 10 || v == v.toInt().toFloat()) "%.0f".format(v) else "%.1f".format(v)
        fun unit(f: BehaviourFeature) = if (f.unit.isEmpty()) "" else " ${f.unit}"
        val ml = result.ml
        // Features to report: for ML the ones it reconstructed worst *that also increased meaningfully*,
        // for the statistical detector the ones above its z threshold.
        val reported: List<Triple<BehaviourFeature, Float, Float>> = if (ml != null) {
            ml.contributions.filter { it.feature.scored && it.value - it.mean >= it.feature.minDelta }.take(3)
                .map { Triple(it.feature, it.value, it.mean) }
                .ifEmpty { ml.contributions.take(2).map { Triple(it.feature, it.value, it.mean) } }
        } else {
            result.statistical!!.deviations.filter { it.z >= StatisticalBaseline.Z_THRESHOLD && it.value - it.mean >= it.feature.minDelta }
                .map { Triple(it.feature, it.value, it.mean) }
        }
        val serious = reported.any { it.first in SERIOUS_FEATURES }
        val method = if (ml != null) {
            "Method: on-device ML model ${ml.modelVersion} (autoencoder; reconstruction error ${"%.3f".format(ml.error)} vs threshold " +
                "${"%.3f".format(ml.threshold)}; trained and evaluated on simulated data). Statistical check: " +
                if (result.statistical?.isAnomalous == true) "also unusual." else "within range."
        } else {
            "Method: statistical baseline (z-score), not machine learning."
        }
        return SecurityAlertEntity(
            packageName = app.packageName,
            appLabel = app.appLabel,
            category = AlertCategory.BEHAVIOUR_ANOMALY,
            severity = if (serious) AlertSeverity.MEDIUM else AlertSeverity.LOW,
            title = "Unusual activity: ${app.appLabel} on ${TimeFormat.day(day)}",
            evidenceSummary = "Compared with its own baseline: " + reported.joinToString("; ") { (f, value, mean) ->
                "${f.label} ${fmt(value)}${unit(f)} (usual ${fmt(mean)}${unit(f)})"
            } + ". $method",
            explanation = "Privacy Guardian learns each app's normal daily pattern from recorded usage, permission and setting " +
                "changes. This day did not fit that pattern. Unusual is not the same as harmful: an update, a new feature or " +
                "your own heavier use can cause it.",
            recommendedAction = "Open the app's profile to compare the day with its baseline. If you did not expect this activity, " +
                "review its permissions in Android settings.",
            dedupKey = "ANOMALY:${app.packageName}:$day",
            createdAt = now,
            updatedAt = now
        )
    }

    companion object {
        /** Completed days extracted on the first run (the usage collector keeps at least this much). */
        const val MAX_BACKFILL_DAYS = 7
        /** Only days this recent can raise alerts, so a long-delayed run does not flood the user. */
        const val ALERT_RECENT_DAYS = 3
        private val SERIOUS_FEATURES = setOf(
            BehaviourFeature.FOREGROUND_SERVICE_MINUTES, BehaviourFeature.PERMISSION_CHANGES, BehaviourFeature.APPOPS_MODE_CHANGES,
            BehaviourFeature.NETWORK_CONNECTIONS, BehaviourFeature.DISTINCT_DESTINATIONS, BehaviourFeature.KILOBYTES_OUT
        )
    }
}

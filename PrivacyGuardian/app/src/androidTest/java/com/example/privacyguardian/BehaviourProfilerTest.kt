package com.example.privacyguardian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.ai.anomaly.StatisticalBaseline
import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.litert.BehaviourAnomalyModel
import com.example.privacyguardian.ai.litert.LiteRtBehaviourModel
import com.example.privacyguardian.ai.litert.MlResult
import com.example.privacyguardian.ai.litert.ModelMetadata
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.ai.features.BehaviourFeature
import com.example.privacyguardian.ai.profile.BehaviourJson
import com.example.privacyguardian.ai.profile.BehaviourProfiler
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.monitoring.usage.UsageAggregator
import com.example.privacyguardian.monitoring.usage.UsageEventRecord
import com.example.privacyguardian.monitoring.usage.UsageSource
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
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Behaviour profiling on an in-memory database. Usage rows are SIMULATED fixtures written directly,
 * with a fixed "now" so the day boundaries are deterministic.
 */
@RunWith(AndroidJUnit4::class)
class BehaviourProfilerTest {

    private object Sdk34Source : UsageSource {
        override fun hasUsageAccess() = true
        override fun events(start: Long, end: Long) = emptyList<UsageEventRecord>()
        override fun lastTimeUsed(start: Long, end: Long) = emptyMap<String, Long>()
        override fun opMode(op: String, uid: Int, packageName: String): Int? = null
        override val deviceSdk = 34
    }

    /** Stands in for a device where the model cannot be used, so the statistical detector decides. */
    private object NoModel : BehaviourAnomalyModel {
        override val status: ModelStatus = ModelStatus.Unavailable("test: no model")
        override fun score(vector: List<Float?>, baseline: BaselineProfile): MlResult? = null
    }

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var notifier: FakeNotifier
    private lateinit var profiler: BehaviourProfiler
    private lateinit var audit: AuditLogger

    private fun profilerWith(model: BehaviourAnomalyModel) =
        BehaviourProfiler(db, Sdk34Source, model, AlertRepository(db.alertDao(), audit), notifier, audit)
    private val utc = TimeZone.getTimeZone("UTC")
    private val dayMs = TimeUnit.DAYS.toMillis(1)
    private val today = 20_000L * dayMs // a UTC midnight
    private val now = today + TimeUnit.HOURS.toMillis(10)
    private val settings = MonitoringSettingsEntity()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        notifier = FakeNotifier()
        audit = AuditLogger(db.auditLogDao(), KeystoreCipher())
        profiler = profilerWith(NoModel)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun addApp(pkg: String, monitored: Boolean = true) {
        db.applicationDao().upsert(
            testSnapshot(pkg, installed = today - 400 * dayMs).toEntity(null, monitoredIfNew = monitored, now = today - 30 * dayMs)
        )
    }

    /** One usage row for [pkg] on the day [daysAgo] days before today. */
    private suspend fun usage(pkg: String, daysAgo: Int, fgMin: Long, fgsMin: Long = 0) {
        val start = today - daysAgo * dayMs
        db.usageDao().insert(
            listOf(
                AppUsageEntity(
                    packageName = pkg, periodStart = start, periodEnd = start + dayMs,
                    totalForegroundMs = TimeUnit.MINUTES.toMillis(fgMin), lastTimeUsed = start + TimeUnit.HOURS.toMillis(12),
                    foregroundEventCount = 4, foregroundServiceMs = TimeUnit.MINUTES.toMillis(fgsMin),
                    provenance = DataProvenance.OBSERVED, collectedAt = start + dayMs
                )
            )
        )
    }

    @Test
    fun skipsWithoutUsage_orWhenOnDeviceAiIsOff() = runTest {
        addApp("test.a")
        assertNotNull(profiler.run(settings, usageCollected = false, timeZone = utc, now = now).skippedReason)
        assertNotNull(profiler.run(settings.copy(onDeviceAiEnabled = false), true, utc, now).skippedReason)
        usage("test.a", 1, 30)
        assertNull(profiler.run(settings, true, utc, now).skippedReason)
    }

    @Test
    fun firstRun_backfillsCompletedDaysOnly_andProfileIsLearning() = runTest {
        addApp("test.a")
        (1..5).forEach { usage("test.a", it, fgMin = 30) }
        usage("test.a", 0, fgMin = 99) // today: partial, must not be profiled

        val report = profiler.run(settings, true, utc, now)
        assertEquals(5, report.windowsExtracted)
        assertEquals(0, report.windowsScored)
        val profile = db.behaviourDao().getProfile("test.a")!!
        assertEquals(BaselineStatus.LEARNING, profile.status)
        assertEquals(5, profile.sampleCount)
        val latest = db.behaviourDao().observeLatestObservation("test.a").first()!!
        assertEquals(today - dayMs, latest.windowStart)
        assertEquals(30f, BehaviourJson.decodeVector(latest.featureVectorJson)[BehaviourFeature.FOREGROUND_MINUTES.ordinal])

        // Running again creates no duplicate vectors.
        assertEquals(0, profiler.run(settings, true, utc, now).windowsExtracted)
    }

    @Test
    fun establishedBaseline_flagsBackgroundSpike_alertsMonitoredApp_andKeepsItOutOfBaseline() = runTest {
        addApp("test.mon", monitored = true)
        addApp("test.quiet", monitored = false)
        // 7 normal days (8..2 days ago), then yesterday with 3 hours of foreground-service time.
        (2..8).forEach { usage("test.mon", it, fgMin = 30); usage("test.quiet", it, fgMin = 30) }
        usage("test.mon", 1, fgMin = 30, fgsMin = 180)
        usage("test.quiet", 1, fgMin = 30, fgsMin = 180)

        // Backfill covers 7 days (7..1); give the profiler the 8th day of history first via an earlier "now".
        profiler.run(settings, true, utc, now - dayMs)
        val report = profiler.run(settings, true, utc, now)
        assertEquals(2, report.windowsScored) // yesterday for both apps
        assertEquals(1, report.flagged) // alerts only for the monitored app

        val anomaly = db.anomalyDao().observeLatestForApp("test.mon").first()!!
        assertTrue(anomaly.isAnomalous)
        assertEquals(AnomalyMethod.STATISTICAL_FALLBACK, anomaly.method)
        assertEquals(StatisticalBaseline.ALGORITHM_VERSION, anomaly.modelVersion)
        assertEquals("FOREGROUND_SERVICE_MINUTES", BehaviourJson.decodeEvidence(anomaly.evidenceJson).first().feature?.name)

        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.BEHAVIOUR_ANOMALY }
        assertEquals("test.mon", alert.packageName)
        assertTrue(alert.evidenceSummary.contains("not machine learning"))
        assertEquals(1, notifier.alerts.size) // background spike = MEDIUM -> notified

        // The flagged day is not part of the stored "normal" profile.
        val profile = db.behaviourDao().getProfile("test.mon")!!
        val stats = BehaviourJson.decodeBaseline(profile.baselineStatsJson, profile.sampleCount, profile.status)
        assertEquals(0f, stats.stats[BehaviourFeature.FOREGROUND_SERVICE_MINUTES.ordinal]!!.mean)
        assertEquals(BaselineStatus.ESTABLISHED, profile.status)
    }

    @Test
    fun normalDay_isScoredButNotFlagged() = runTest {
        addApp("test.a")
        (1..8).forEach { usage("test.a", it, fgMin = 30L + (it % 3) * 5) }
        profiler.run(settings, true, utc, now - dayMs)
        val report = profiler.run(settings, true, utc, now)
        assertEquals(1, report.windowsScored)
        assertEquals(0, report.flagged)
        assertFalse(db.anomalyDao().observeLatestForApp("test.a").first()!!.isAnomalous)
    }

    @Test
    fun realShippedModel_scoresBackgroundSpike_andDecides() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model = LiteRtBehaviourModel(context)
        assertTrue("model must load", model.status is ModelStatus.Ready)
        profiler = profilerWith(model)
        addApp("test.mon", monitored = true)
        (2..8).forEach { usage("test.mon", it, fgMin = 30L + (it % 3) * 5) }
        usage("test.mon", 1, fgMin = 32, fgsMin = 180)

        profiler.run(settings, true, utc, now - dayMs)
        val report = profiler.run(settings, true, utc, now)
        assertEquals(1, report.mlScored)
        assertNull(report.mlUnavailableReason)

        val results = db.anomalyDao().observeLatestDayResults("test.mon").first()
        val ml = results.single { it.method == AnomalyMethod.ML_LITERT }
        assertTrue("background spike flagged by the model", ml.isAnomalous)
        assertTrue(ml.anomalyScore > 0.5f)
        assertTrue(ml.modelVersion.startsWith("ae-"))
        assertTrue(results.any { it.method == AnomalyMethod.STATISTICAL_FALLBACK }) // stored for comparison

        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.BEHAVIOUR_ANOMALY }
        assertTrue(alert.evidenceSummary.contains("on-device ML model"))
        assertTrue(alert.evidenceSummary.contains("simulated data"))
        assertEquals(1, db.anomalyDao().observeAnomalousCount().first()) // one decisive flag, not two rows
    }

    @Test
    fun mlDecision_overridesStatisticalFlag_andDayStaysInBaseline() = runTest {
        // A model that always says "normal": the statistical spike must not alert or leave the baseline.
        val calm = object : BehaviourAnomalyModel {
            override val status: ModelStatus = ModelStatus.Ready(
                ModelMetadata.parse(
                    ApplicationProvider.getApplicationContext<Context>().assets
                        .open(LiteRtBehaviourModel.METADATA_ASSET).bufferedReader().use { it.readText() }
                )
            )
            override fun score(vector: List<Float?>, baseline: BaselineProfile) =
                MlResult("test-calm", 0.001f, 0.03f, 0.03f, false, false, emptyList(), 0)
        }
        profiler = profilerWith(calm)
        addApp("test.mon", monitored = true)
        (2..8).forEach { usage("test.mon", it, fgMin = 30) }
        usage("test.mon", 1, fgMin = 30, fgsMin = 180)
        profiler.run(settings, true, utc, now - dayMs)
        val report = profiler.run(settings, true, utc, now)

        assertEquals(0, report.flagged)
        val stat = db.anomalyDao().observeLatestDayResults("test.mon").first().single { it.method == AnomalyMethod.STATISTICAL_FALLBACK }
        assertTrue("statistical row still records its own opinion", stat.isAnomalous)
        assertEquals(0, db.anomalyDao().observeAnomalousCount().first())
        assertEquals(8, db.behaviourDao().getProfile("test.mon")!!.sampleCount) // day kept as normal
    }

    @Test
    fun jsonFormats_roundTrip() {
        val vector = listOf(1.5f, null, 3f, 4f, 5f, 6f, null, null, null, null, 0f, 2f)
        assertEquals(vector, BehaviourJson.decodeVector(BehaviourJson.encodeVector(vector)))
        val profile = StatisticalBaseline.profile(List(7) { vector })
        val back = BehaviourJson.decodeBaseline(BehaviourJson.encodeBaseline(profile), profile.sampleCount, profile.status)
        assertEquals(profile.stats, back.stats)
        assertEquals(UsageAggregator.startOfDay(now, utc), today)
    }
}

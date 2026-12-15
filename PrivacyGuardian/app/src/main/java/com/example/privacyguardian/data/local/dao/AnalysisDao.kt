package com.example.privacyguardian.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import com.example.privacyguardian.data.local.entities.BaselineStatus
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.AnomalyEntity
import com.example.privacyguardian.data.local.entities.BehaviourObservationEntity
import com.example.privacyguardian.data.local.entities.BehaviourProfileEntity
import com.example.privacyguardian.data.local.entities.PrivacyPolicyEntity
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.data.local.entities.RiskCategory
import kotlinx.coroutines.flow.Flow

/** Result row for "how many apps are currently in each risk category". */
data class RiskCategoryCount(val category: RiskCategory, val count: Int)

data class BaselineStatusCount(val status: BaselineStatus, val count: Int)

/*
 * "Decisive" anomaly row for a day: the ML_LITERT result when the model scored that day, otherwise the
 * STATISTICAL_FALLBACK result. Used everywhere a day is called flagged, so lists, counts and baselines agree.
 */
private const val DECISIVE_AN =
    "(an.method = 'ML_LITERT' OR NOT EXISTS (SELECT 1 FROM anomalies m WHERE m.observationId = an.observationId AND m.method = 'ML_LITERT'))"
private const val DECISIVE_A =
    "(a.method = 'ML_LITERT' OR NOT EXISTS (SELECT 1 FROM anomalies m WHERE m.observationId = a.observationId AND m.method = 'ML_LITERT'))"

data class RiskWithApp(@Embedded val risk: RiskAssessmentEntity, val appLabel: String?)

/** The decisive behaviour result of an app's most recent profiled day. */
data class LatestBehaviourResult(@Embedded val anomaly: AnomalyEntity, val windowStart: Long)

/** An anomaly result joined with the app label, for lists. */
data class AnomalyWithApp(
    @Embedded val anomaly: AnomalyEntity,
    val appLabel: String?
)

@Dao
interface BehaviourDao {
    @Upsert
    suspend fun upsertProfile(profile: BehaviourProfileEntity)

    @Query("SELECT * FROM behaviour_profiles WHERE packageName = :packageName")
    fun observeProfile(packageName: String): Flow<BehaviourProfileEntity?>

    @Query("SELECT * FROM behaviour_profiles WHERE packageName = :packageName")
    suspend fun getProfile(packageName: String): BehaviourProfileEntity?

    @Query(
        """
        SELECT p.status AS status, COUNT(*) AS count FROM behaviour_profiles p
        JOIN applications a ON a.packageName = p.packageName AND a.isInstalled = 1
        GROUP BY p.status
        """
    )
    fun observeStatusCounts(): Flow<List<BaselineStatusCount>>

    @Insert
    suspend fun insertObservation(observation: BehaviourObservationEntity): Long

    /** Windows already extracted since [from], so a run never creates a second vector for the same day. */
    @Query(
        """
        SELECT packageName AS packageName, windowStart AS value FROM behaviour_observations
        WHERE windowStart >= :from AND provenance = 'OBSERVED'
        """
    )
    suspend fun extractedWindowsSince(from: Long): List<PackageLong>

    @Query(
        "SELECT * FROM behaviour_observations WHERE packageName = :packageName " +
            "AND provenance = 'OBSERVED' ORDER BY windowEnd DESC LIMIT :limit"
    )
    suspend fun recentObserved(packageName: String, limit: Int): List<BehaviourObservationEntity>

    /**
     * Baseline candidates: observed windows that ended before [before] and were not themselves flagged
     * as anomalous, so one unusual day cannot quietly become the new normal.
     */
    @Query(
        """
        SELECT o.* FROM behaviour_observations o
        WHERE o.packageName = :packageName AND o.provenance = 'OBSERVED' AND o.windowEnd <= :before
              AND o.featureSchemaVersion = :schemaVersion
              AND NOT EXISTS (SELECT 1 FROM anomalies a WHERE a.observationId = o.id AND a.isAnomalous = 1 AND $DECISIVE_A)
        ORDER BY o.windowEnd DESC LIMIT :limit
        """
    )
    suspend fun baselineCandidates(packageName: String, before: Long, schemaVersion: Int, limit: Int): List<BehaviourObservationEntity>

    @Query(
        "SELECT * FROM behaviour_observations WHERE packageName = :packageName " +
            "AND provenance = 'OBSERVED' ORDER BY windowEnd DESC LIMIT 1"
    )
    fun observeLatestObservation(packageName: String): Flow<BehaviourObservationEntity?>

    @Query("DELETE FROM behaviour_observations WHERE windowEnd < :before AND provenance = 'OBSERVED'")
    suspend fun deleteObservationsOlderThan(before: Long)

    @Query("DELETE FROM behaviour_observations")
    suspend fun deleteAllObservations()

    @Query("DELETE FROM behaviour_profiles")
    suspend fun deleteAllProfiles()
}

@Dao
interface AnomalyDao {
    @Insert
    suspend fun insert(anomaly: AnomalyEntity): Long

    @Query("SELECT * FROM anomalies ORDER BY detectedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AnomalyEntity>>

    /** Flagged days (decisive result only: ML when it ran, otherwise statistical), newest first, with app labels. */
    @Query(
        """
        SELECT an.*, a.appLabel AS appLabel FROM anomalies an
        LEFT JOIN applications a ON a.packageName = an.packageName
        WHERE an.isAnomalous = 1 AND $DECISIVE_AN ORDER BY an.detectedAt DESC LIMIT :limit
        """
    )
    fun observeRecentFlagged(limit: Int): Flow<List<AnomalyWithApp>>

    @Query("SELECT * FROM anomalies WHERE packageName = :packageName ORDER BY detectedAt DESC LIMIT 1")
    fun observeLatestForApp(packageName: String): Flow<AnomalyEntity?>

    /** Every result (ML and statistical) for the app's most recent profiled day. */
    @Query(
        """
        SELECT * FROM anomalies WHERE observationId =
            (SELECT id FROM behaviour_observations WHERE packageName = :packageName AND provenance = 'OBSERVED'
             ORDER BY windowEnd DESC LIMIT 1)
        """
    )
    fun observeLatestDayResults(packageName: String): Flow<List<AnomalyEntity>>

    /** Flagged days per app whose observation window started in [from, to). */
    @Query(
        """
        SELECT an.packageName AS packageName, COUNT(DISTINCT an.observationId) AS count FROM anomalies an
        JOIN behaviour_observations o ON o.id = an.observationId
        WHERE an.isAnomalous = 1 AND $DECISIVE_AN AND o.windowStart >= :from AND o.windowStart < :to
        GROUP BY an.packageName
        """
    )
    suspend fun countFlaggedBetween(from: Long, to: Long): List<PackageCount>

    /** Decisive result (ML if it ran, else statistical) for every app's most recent profiled day. */
    @Query(
        """
        SELECT an.*, o.windowStart AS windowStart FROM anomalies an
        JOIN behaviour_observations o ON o.id = an.observationId
        WHERE $DECISIVE_AN AND o.id IN
            (SELECT MAX(id) FROM behaviour_observations WHERE provenance = 'OBSERVED' GROUP BY packageName)
        """
    )
    suspend fun getLatestDecisiveResults(): List<LatestBehaviourResult>

    /** Distinct days scored (by either method). */
    @Query("SELECT COUNT(DISTINCT observationId) FROM anomalies")
    fun observeScoredDays(): Flow<Int>

    @Query("SELECT COUNT(*) FROM anomalies")
    fun observeTotalCount(): Flow<Int>

    @Query("DELETE FROM anomalies WHERE detectedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("SELECT * FROM anomalies WHERE packageName = :packageName ORDER BY detectedAt DESC")
    fun observeForApp(packageName: String): Flow<List<AnomalyEntity>>

    /** Every result (both methods) for the app's observed days that started at or after [since], with the day start. */
    @Query(
        """
        SELECT an.*, o.windowStart AS windowStart FROM anomalies an
        JOIN behaviour_observations o ON o.id = an.observationId
        WHERE an.packageName = :packageName AND o.provenance = 'OBSERVED' AND o.windowStart >= :since
        ORDER BY o.windowStart DESC, an.id DESC
        """
    )
    suspend fun getForAppSince(packageName: String, since: Long): List<LatestBehaviourResult>

    @Query("SELECT COUNT(*) FROM anomalies an WHERE an.isAnomalous = 1 AND $DECISIVE_AN")
    fun observeAnomalousCount(): Flow<Int>

    @Query("DELETE FROM anomalies")
    suspend fun deleteAll()
}

@Dao
interface RiskDao {
    @Insert
    suspend fun insert(assessment: RiskAssessmentEntity): Long

    @Query("SELECT * FROM risk_assessments WHERE packageName = :packageName ORDER BY assessedAt DESC LIMIT 1")
    fun observeLatest(packageName: String): Flow<RiskAssessmentEntity?>

    @Query("SELECT * FROM risk_assessments WHERE packageName = :packageName ORDER BY assessedAt DESC, id DESC")
    fun observeHistory(packageName: String): Flow<List<RiskAssessmentEntity>>

    @Query("SELECT * FROM risk_assessments WHERE packageName = :packageName ORDER BY assessedAt DESC, id DESC LIMIT :limit")
    suspend fun getRecent(packageName: String, limit: Int): List<RiskAssessmentEntity>

    @Query(
        """
        SELECT r.*, a.appLabel AS appLabel FROM risk_assessments r LEFT JOIN applications a ON a.packageName = r.packageName
        WHERE r.assessedAt >= :from AND r.assessedAt < :to ORDER BY r.assessedAt DESC
        """
    )
    suspend fun getWithAppBetween(from: Long, to: Long): List<RiskWithApp>

    /** Latest assessment of each currently assessed app (installed user apps and monitored system apps), with labels. */
    @Query(
        """
        SELECT r.*, a.appLabel AS appLabel FROM risk_assessments r
        INNER JOIN applications a ON a.packageName = r.packageName AND a.isInstalled = 1 AND (a.isSystemApp = 0 OR a.isMonitored = 1)
        WHERE r.id IN (SELECT MAX(id) FROM risk_assessments GROUP BY packageName)
        ORDER BY r.score DESC, a.appLabel COLLATE NOCASE
        """
    )
    suspend fun getLatestAssessedWithApp(): List<RiskWithApp>

    /** Latest assessment of every package. */
    @Query("SELECT * FROM risk_assessments WHERE id IN (SELECT MAX(id) FROM risk_assessments GROUP BY packageName)")
    suspend fun getLatestAll(): List<RiskAssessmentEntity>

    /**
     * Latest assessment per currently assessed app (installed user apps and monitored system apps),
     * grouped by category.
     */
    @Query(
        """
        SELECT r.category AS category, COUNT(*) AS count
        FROM risk_assessments r
        INNER JOIN applications a ON a.packageName = r.packageName AND a.isInstalled = 1
              AND (a.isSystemApp = 0 OR a.isMonitored = 1)
        WHERE r.id IN (SELECT MAX(id) FROM risk_assessments GROUP BY packageName)
        GROUP BY r.category
        """
    )
    fun observeLatestCategoryCounts(): Flow<List<RiskCategoryCount>>

    /** Highest current scores among assessed apps, with labels. */
    @Query(
        """
        SELECT r.*, a.appLabel AS appLabel FROM risk_assessments r
        INNER JOIN applications a ON a.packageName = r.packageName AND a.isInstalled = 1
              AND (a.isSystemApp = 0 OR a.isMonitored = 1)
        WHERE r.id IN (SELECT MAX(id) FROM risk_assessments GROUP BY packageName)
        ORDER BY r.score DESC, a.appLabel COLLATE NOCASE LIMIT :limit
        """
    )
    fun observeTopRisks(limit: Int): Flow<List<RiskWithApp>>

    /** packageName -> latest assessment, for list badges. */
    @Query("SELECT * FROM risk_assessments WHERE id IN (SELECT MAX(id) FROM risk_assessments GROUP BY packageName)")
    fun observeLatestAll(): Flow<List<RiskAssessmentEntity>>

    @Query("DELETE FROM risk_assessments")
    suspend fun deleteAll()
}

/** An investigation joined with the app label, for lists. */
data class InvestigationWithApp(@Embedded val investigation: AIInvestigationEntity, val appLabel: String?)

@Dao
interface InvestigationDao {
    @Insert
    suspend fun insert(investigation: AIInvestigationEntity): Long

    @Update
    suspend fun update(investigation: AIInvestigationEntity)

    @Query("SELECT * FROM ai_investigations WHERE id = :id")
    suspend fun get(id: Long): AIInvestigationEntity?

    @Query("SELECT * FROM ai_investigations WHERE id = :id")
    fun observe(id: Long): Flow<AIInvestigationEntity?>

    @Query(
        """
        SELECT i.*, a.appLabel AS appLabel FROM ai_investigations i
        LEFT JOIN applications a ON a.packageName = i.packageName WHERE i.id = :id
        """
    )
    fun observeWithApp(id: Long): Flow<InvestigationWithApp?>

    @Query("SELECT * FROM ai_investigations ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AIInvestigationEntity>>

    @Query(
        """
        SELECT i.*, a.appLabel AS appLabel FROM ai_investigations i
        LEFT JOIN applications a ON a.packageName = i.packageName
        ORDER BY i.createdAt DESC, i.id DESC LIMIT :limit
        """
    )
    fun observeRecentWithApp(limit: Int): Flow<List<InvestigationWithApp>>

    @Query("SELECT * FROM ai_investigations WHERE packageName = :packageName ORDER BY createdAt DESC, id DESC")
    fun observeForApp(packageName: String): Flow<List<AIInvestigationEntity>>

    /** The investigation already started for one alert (automatic or from the alert card), if any. */
    @Query("SELECT * FROM ai_investigations WHERE triggerType = :triggerType AND triggerRefId = :refId ORDER BY id DESC LIMIT 1")
    suspend fun findForTrigger(triggerType: String, refId: Long): AIInvestigationEntity?

    @Query("SELECT * FROM ai_investigations WHERE triggerType = :triggerType AND triggerRefId = :refId ORDER BY id DESC LIMIT 1")
    fun observeForTrigger(triggerType: String, refId: Long): Flow<AIInvestigationEntity?>

    /** Investigations left PENDING/RUNNING by a process that was killed; they can never finish. */
    @Query(
        """
        UPDATE ai_investigations SET status = 'FAILED', completedAt = :now,
            summary = 'Interrupted before it finished (the app was closed). Run it again.'
        WHERE status IN ('PENDING', 'RUNNING') AND createdAt < :startedBefore
        """
    )
    suspend fun failInterrupted(startedBefore: Long, now: Long): Int

    @Query("DELETE FROM ai_investigations WHERE createdAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query(
        """
        SELECT i.*, a.appLabel AS appLabel FROM ai_investigations i LEFT JOIN applications a ON a.packageName = i.packageName
        WHERE i.createdAt >= :from AND i.createdAt < :to ORDER BY i.createdAt DESC
        """
    )
    suspend fun getWithAppBetween(from: Long, to: Long): List<InvestigationWithApp>

    @Query("DELETE FROM ai_investigations")
    suspend fun deleteAll()
}

@Dao
interface PrivacyPolicyDao {
    @Upsert
    suspend fun upsert(policy: PrivacyPolicyEntity)

    @Query("SELECT * FROM privacy_policies WHERE packageName = :packageName")
    fun observe(packageName: String): Flow<PrivacyPolicyEntity?>

    @Query("SELECT * FROM privacy_policies WHERE packageName = :packageName")
    suspend fun get(packageName: String): PrivacyPolicyEntity?

    @Query("DELETE FROM privacy_policies WHERE packageName = :packageName")
    suspend fun delete(packageName: String): Int

    @Query("SELECT * FROM privacy_policies")
    suspend fun getAll(): List<PrivacyPolicyEntity>

    @Query("DELETE FROM privacy_policies")
    suspend fun deleteAll()
}

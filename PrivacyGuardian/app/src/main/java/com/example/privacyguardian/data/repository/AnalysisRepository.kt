package com.example.privacyguardian.data.repository

import com.example.privacyguardian.data.local.dao.AnomalyDao
import com.example.privacyguardian.data.local.dao.AnomalyWithApp
import com.example.privacyguardian.data.local.dao.RiskWithApp
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import kotlinx.coroutines.flow.map
import com.example.privacyguardian.data.local.dao.BaselineStatusCount
import com.example.privacyguardian.data.local.dao.BehaviourDao
import com.example.privacyguardian.data.local.entities.BehaviourObservationEntity
import com.example.privacyguardian.data.local.entities.BehaviourProfileEntity
import com.example.privacyguardian.data.local.dao.InvestigationDao
import com.example.privacyguardian.data.local.dao.NetworkObservationDao
import com.example.privacyguardian.data.local.dao.PermissionDao
import com.example.privacyguardian.data.local.dao.RiskCategoryCount
import com.example.privacyguardian.data.local.dao.RiskDao
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.AnomalyEntity
import com.example.privacyguardian.data.local.dao.PermissionChangeWithApp
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** Read access to analysis results (risk, anomalies, investigations, recent changes). */
@Singleton
class AnalysisRepository @Inject constructor(
    private val riskDao: RiskDao,
    private val anomalyDao: AnomalyDao,
    private val behaviourDao: BehaviourDao,
    private val investigationDao: InvestigationDao,
    private val permissionDao: PermissionDao,
    private val networkObservationDao: NetworkObservationDao
) {
    fun observeRiskDistribution(): Flow<List<RiskCategoryCount>> = riskDao.observeLatestCategoryCounts()

    fun observeTopRisks(limit: Int): Flow<List<RiskWithApp>> = riskDao.observeTopRisks(limit)

    fun observeRiskHistory(packageName: String): Flow<List<RiskAssessmentEntity>> = riskDao.observeHistory(packageName)

    /** packageName -> latest assessment. */
    fun observeLatestRisks(): Flow<Map<String, RiskAssessmentEntity>> =
        riskDao.observeLatestAll().map { list -> list.associateBy { it.packageName } }

    fun observeRecentAnomalies(limit: Int): Flow<List<AnomalyEntity>> = anomalyDao.observeRecent(limit)

    fun observeRecentFlagged(limit: Int): Flow<List<AnomalyWithApp>> = anomalyDao.observeRecentFlagged(limit)

    fun observeScoredCount(): Flow<Int> = anomalyDao.observeScoredDays()

    /** ML and statistical results for the app's most recent profiled day. */
    fun observeLatestDayResults(packageName: String): Flow<List<AnomalyEntity>> = anomalyDao.observeLatestDayResults(packageName)

    fun observeProfileStatusCounts(): Flow<List<BaselineStatusCount>> = behaviourDao.observeStatusCounts()

    fun observeProfile(packageName: String): Flow<BehaviourProfileEntity?> = behaviourDao.observeProfile(packageName)

    fun observeLatestObservation(packageName: String): Flow<BehaviourObservationEntity?> =
        behaviourDao.observeLatestObservation(packageName)

    fun observeLatestAnomaly(packageName: String): Flow<AnomalyEntity?> = anomalyDao.observeLatestForApp(packageName)

    fun observeAnomalousCount(): Flow<Int> = anomalyDao.observeAnomalousCount()

    fun observeRecentInvestigations(limit: Int): Flow<List<AIInvestigationEntity>> =
        investigationDao.observeRecent(limit)

    fun observeRecentPermissionChanges(limit: Int): Flow<List<PermissionChangeWithApp>> =
        permissionDao.observeRecentHistoryWithApp(limit)

    fun observeNetworkObservationCountSince(since: Long): Flow<Int> =
        networkObservationDao.observeCountSince(since)
}

package com.example.privacyguardian.data.repository

import com.example.privacyguardian.data.local.dao.InvestigationDao
import com.example.privacyguardian.data.local.dao.InvestigationWithApp
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** Read access to stored investigations. Starting one goes through the agent (ai/agent). */
@Singleton
class InvestigationRepository @Inject constructor(
    private val investigationDao: InvestigationDao
) {
    fun observe(id: Long): Flow<InvestigationWithApp?> = investigationDao.observeWithApp(id)

    /** Newest first. */
    fun observeForApp(packageName: String): Flow<List<AIInvestigationEntity>> = investigationDao.observeForApp(packageName)

    fun observeRecent(limit: Int): Flow<List<InvestigationWithApp>> = investigationDao.observeRecentWithApp(limit)

    /** The investigation started for one alert, if any. */
    fun observeForAlert(category: String, alertId: Long): Flow<AIInvestigationEntity?> = investigationDao.observeForTrigger(category, alertId)
}

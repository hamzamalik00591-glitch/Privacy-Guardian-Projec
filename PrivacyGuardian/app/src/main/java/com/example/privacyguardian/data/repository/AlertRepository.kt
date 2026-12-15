package com.example.privacyguardian.data.repository

import com.example.privacyguardian.data.local.dao.AlertDao
import com.example.privacyguardian.data.local.entities.AlertStatus
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.security.audit.AuditLogger
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AlertRepository @Inject constructor(
    private val alertDao: AlertDao,
    private val auditLogger: AuditLogger
) {
    fun observeActive(): Flow<List<SecurityAlertEntity>> = alertDao.observeActive()

    fun observeRecent(limit: Int): Flow<List<SecurityAlertEntity>> = alertDao.observeRecent(limit)

    fun observeUnreviewedCount(): Flow<Int> = alertDao.observeUnreviewedCount()

    fun observeForApp(packageName: String): Flow<List<SecurityAlertEntity>> = alertDao.observeForApp(packageName)

    /** All alerts, including dismissed ones. */
    fun observeAll(): Flow<List<SecurityAlertEntity>> = alertDao.observeAll()

    fun observe(alertId: Long): Flow<SecurityAlertEntity?> = alertDao.observe(alertId)

    /** Marks every NEW alert as reviewed; returns how many changed. */
    suspend fun markAllReviewed(): Result<Int> = runCatching {
        val n = alertDao.markAllNewReviewed(System.currentTimeMillis())
        auditLogger.log(AuditActor.USER, "ALERTS_ALL_REVIEWED", details = "count=$n")
        n
    }

    /**
     * Inserts an alert unless one with the same dedupKey exists.
     * Returns the new id, or null for a duplicate (callers must not notify again).
     */
    suspend fun raise(alert: SecurityAlertEntity): Long? {
        val id = alertDao.insertIfNew(alert)
        return if (id == -1L) null else id
    }

    suspend fun setStatus(alertId: Long, status: AlertStatus): Result<Unit> = runCatching {
        val updated = alertDao.updateStatus(alertId, status, System.currentTimeMillis())
        check(updated == 1) { "Alert $alertId not found" }
        auditLogger.log(AuditActor.USER, "ALERT_${status.name}", details = "alertId=$alertId")
    }
}

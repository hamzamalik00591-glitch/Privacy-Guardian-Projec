package com.example.privacyguardian.data.repository

import androidx.room.withTransaction
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.security.audit.AuditLogger
import javax.inject.Inject
import javax.inject.Singleton

/** User-controlled deletion of collected monitoring history (Feature 22). */
@Singleton
class HistoryRepository @Inject constructor(
    private val db: PrivacyGuardianDatabase,
    private val auditLogger: AuditLogger
) {
    /**
     * Deletes all collected observations and analysis results. Keeps: the app list and monitoring
     * toggles, current permission state, settings, and the audit log (which records this deletion).
     */
    suspend fun deleteAllMonitoringHistory(): Result<Unit> = runCatching {
        db.withTransaction {
            db.permissionDao().deleteAllHistory()
            db.usageDao().deleteAll()
            db.sensitiveOperationDao().deleteAll()
            db.networkObservationDao().deleteAll()
            db.vpnSessionDao().deleteEnded() // a running session's own record is kept
            db.anomalyDao().deleteAll()
            db.behaviourDao().deleteAllObservations()
            db.behaviourDao().deleteAllProfiles()
            db.riskDao().deleteAll()
            db.investigationDao().deleteAll()
            db.privacyPolicyDao().deleteAll()
            db.alertDao().deleteAll()
        }
        auditLogger.log(AuditActor.USER, "MONITORING_HISTORY_DELETED")
    }
}

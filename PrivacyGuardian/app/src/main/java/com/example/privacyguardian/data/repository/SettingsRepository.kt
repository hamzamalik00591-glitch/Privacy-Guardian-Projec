package com.example.privacyguardian.data.repository

import com.example.privacyguardian.data.local.dao.SettingsDao
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.security.audit.AuditLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepository @Inject constructor(
    private val settingsDao: SettingsDao,
    private val auditLogger: AuditLogger
) {
    private val writeLock = Mutex()

    /** Emits defaults until the first row is written, so the UI never waits on an empty table. */
    val settings: Flow<MonitoringSettingsEntity> =
        settingsDao.observe().map { it ?: MonitoringSettingsEntity() }

    suspend fun current(): MonitoringSettingsEntity = settingsDao.get() ?: MonitoringSettingsEntity()

    /**
     * Applies [transform] atomically and records the change in the audit log.
     * [auditAction] describes the change in a few words, e.g. "GLOBAL_MONITORING_DISABLED".
     */
    suspend fun update(
        auditAction: String,
        transform: (MonitoringSettingsEntity) -> MonitoringSettingsEntity
    ): Result<Unit> = runCatching {
        writeLock.withLock {
            val before = current()
            val after = transform(before).copy(
                id = MonitoringSettingsEntity.SINGLETON_ID,
                updatedAt = System.currentTimeMillis()
            )
            settingsDao.upsert(after)
        }
        auditLogger.log(AuditActor.USER, auditAction)
    }
}

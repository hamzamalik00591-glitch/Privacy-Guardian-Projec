package com.example.privacyguardian.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.example.privacyguardian.data.local.dao.AlertDao
import com.example.privacyguardian.data.local.dao.AnomalyDao
import com.example.privacyguardian.data.local.dao.ApplicationDao
import com.example.privacyguardian.data.local.dao.AuditLogDao
import com.example.privacyguardian.data.local.dao.BehaviourDao
import com.example.privacyguardian.data.local.dao.InvestigationDao
import com.example.privacyguardian.data.local.dao.NetworkObservationDao
import com.example.privacyguardian.data.local.dao.PermissionDao
import com.example.privacyguardian.data.local.dao.PrivacyPolicyDao
import com.example.privacyguardian.data.local.dao.RiskDao
import com.example.privacyguardian.data.local.dao.SensitiveOperationDao
import com.example.privacyguardian.data.local.dao.SettingsDao
import com.example.privacyguardian.data.local.dao.UsageDao
import com.example.privacyguardian.data.local.dao.VpnSessionDao
import com.example.privacyguardian.data.local.entities.VpnSessionEntity
import com.example.privacyguardian.data.local.entities.AIInvestigationEntity
import com.example.privacyguardian.data.local.entities.AnomalyEntity
import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.data.local.entities.AppVersionHistoryEntity
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.local.entities.AuditLogEntity
import com.example.privacyguardian.data.local.entities.BehaviourObservationEntity
import com.example.privacyguardian.data.local.entities.BehaviourProfileEntity
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.NetworkObservationEntity
import com.example.privacyguardian.data.local.entities.PermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionHistoryEntity
import com.example.privacyguardian.data.local.entities.PrivacyPolicyEntity
import com.example.privacyguardian.data.local.entities.RiskAssessmentEntity
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.local.entities.SensitiveOperationEntity

@Database(
    entities = [
        ApplicationEntity::class,
        AppVersionHistoryEntity::class,
        PermissionEntity::class,
        AppPermissionEntity::class,
        PermissionHistoryEntity::class,
        AppUsageEntity::class,
        SensitiveOperationEntity::class,
        BehaviourProfileEntity::class,
        BehaviourObservationEntity::class,
        AnomalyEntity::class,
        RiskAssessmentEntity::class,
        SecurityAlertEntity::class,
        NetworkObservationEntity::class,
        PrivacyPolicyEntity::class,
        AIInvestigationEntity::class,
        MonitoringSettingsEntity::class,
        AuditLogEntity::class,
        VpnSessionEntity::class
    ],
    version = PrivacyGuardianDatabase.VERSION,
    exportSchema = true
)
abstract class PrivacyGuardianDatabase : RoomDatabase() {
    abstract fun applicationDao(): ApplicationDao
    abstract fun permissionDao(): PermissionDao
    abstract fun usageDao(): UsageDao
    abstract fun sensitiveOperationDao(): SensitiveOperationDao
    abstract fun networkObservationDao(): NetworkObservationDao
    abstract fun behaviourDao(): BehaviourDao
    abstract fun anomalyDao(): AnomalyDao
    abstract fun riskDao(): RiskDao
    abstract fun investigationDao(): InvestigationDao
    abstract fun privacyPolicyDao(): PrivacyPolicyDao
    abstract fun alertDao(): AlertDao
    abstract fun settingsDao(): SettingsDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun vpnSessionDao(): VpnSessionDao

    companion object {
        const val NAME = "privacy_guardian.db"
        /** v1: Phases 1-3. v2: applications.lastUsedAt (Phase 4). v3: vpn_sessions (Phase 9). */
        const val VERSION = 3
    }
}

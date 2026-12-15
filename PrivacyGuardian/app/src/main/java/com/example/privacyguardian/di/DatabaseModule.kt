package com.example.privacyguardian.di

import android.content.Context
import androidx.room.Room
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
import com.example.privacyguardian.data.local.database.Migrations
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PrivacyGuardianDatabase =
        Room.databaseBuilder(context, PrivacyGuardianDatabase::class.java, PrivacyGuardianDatabase.NAME)
            .addMigrations(*Migrations.ALL)
            .build()

    @Provides fun applicationDao(db: PrivacyGuardianDatabase): ApplicationDao = db.applicationDao()
    @Provides fun permissionDao(db: PrivacyGuardianDatabase): PermissionDao = db.permissionDao()
    @Provides fun usageDao(db: PrivacyGuardianDatabase): UsageDao = db.usageDao()
    @Provides fun sensitiveOperationDao(db: PrivacyGuardianDatabase): SensitiveOperationDao = db.sensitiveOperationDao()
    @Provides fun networkObservationDao(db: PrivacyGuardianDatabase): NetworkObservationDao = db.networkObservationDao()
    @Provides fun behaviourDao(db: PrivacyGuardianDatabase): BehaviourDao = db.behaviourDao()
    @Provides fun anomalyDao(db: PrivacyGuardianDatabase): AnomalyDao = db.anomalyDao()
    @Provides fun riskDao(db: PrivacyGuardianDatabase): RiskDao = db.riskDao()
    @Provides fun investigationDao(db: PrivacyGuardianDatabase): InvestigationDao = db.investigationDao()
    @Provides fun privacyPolicyDao(db: PrivacyGuardianDatabase): PrivacyPolicyDao = db.privacyPolicyDao()
    @Provides fun alertDao(db: PrivacyGuardianDatabase): AlertDao = db.alertDao()
    @Provides fun settingsDao(db: PrivacyGuardianDatabase): SettingsDao = db.settingsDao()
    @Provides fun auditLogDao(db: PrivacyGuardianDatabase): AuditLogDao = db.auditLogDao()
    @Provides fun vpnSessionDao(db: PrivacyGuardianDatabase): com.example.privacyguardian.data.local.dao.VpnSessionDao = db.vpnSessionDao()
}

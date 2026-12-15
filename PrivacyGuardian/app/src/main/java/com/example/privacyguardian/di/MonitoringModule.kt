package com.example.privacyguardian.di

import com.example.privacyguardian.monitoring.apps.InstalledAppSource
import com.example.privacyguardian.monitoring.apps.PackageManagerAppSource
import com.example.privacyguardian.notifications.AndroidAppEventNotifier
import com.example.privacyguardian.notifications.AppEventNotifier
import com.example.privacyguardian.monitoring.usage.AndroidUsageSource
import com.example.privacyguardian.monitoring.usage.UsageSource
import com.example.privacyguardian.ai.litert.BehaviourAnomalyModel
import com.example.privacyguardian.ai.litert.LiteRtBehaviourModel
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class MonitoringModule {

    @Binds
    abstract fun bindInstalledAppSource(impl: PackageManagerAppSource): InstalledAppSource

    @Binds
    abstract fun bindAppEventNotifier(impl: AndroidAppEventNotifier): AppEventNotifier

    @Binds
    abstract fun bindUsageSource(impl: AndroidUsageSource): UsageSource

    @Binds
    abstract fun bindBehaviourAnomalyModel(impl: LiteRtBehaviourModel): BehaviourAnomalyModel
}

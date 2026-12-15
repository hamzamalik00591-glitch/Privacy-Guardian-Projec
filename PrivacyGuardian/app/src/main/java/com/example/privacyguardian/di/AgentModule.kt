package com.example.privacyguardian.di

import com.example.privacyguardian.ai.agent.RescanRequester
import com.example.privacyguardian.ai.agent.UsageAccessProbe
import com.example.privacyguardian.ai.gemini.GeminiNanoModel
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.monitoring.work.ScanScheduler
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Phase 8: dependencies of the investigation agent. */
@Module
@InstallIn(SingletonComponent::class)
abstract class AgentModule {

    @Binds
    abstract fun bindLanguageModel(impl: GeminiNanoModel): OnDeviceLanguageModel

    @Binds
    abstract fun bindPolicyFetcher(impl: com.example.privacyguardian.ai.privacy.HttpsPolicyFetcher): com.example.privacyguardian.ai.privacy.PolicyFetcher

    companion object {
        @Provides
        fun provideUsageAccessProbe(checker: DeviceCapabilityChecker): UsageAccessProbe =
            UsageAccessProbe { checker.hasUsageAccess() }

        /** The agent's rescan uses the normal (non-user) scan, so a paused monitor stays paused. */
        @Provides
        fun provideRescanRequester(scheduler: ScanScheduler): RescanRequester =
            RescanRequester { scheduler.requestScan(requestedByUser = false) }
    }
}

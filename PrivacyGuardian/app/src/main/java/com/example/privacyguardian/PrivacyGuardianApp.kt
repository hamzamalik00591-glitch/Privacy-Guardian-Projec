package com.example.privacyguardian

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.example.privacyguardian.monitoring.apps.PackageChangeReceiver
import com.example.privacyguardian.notifications.NotificationChannels
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PrivacyGuardianApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(android.util.Log.WARN)
            .build()

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.create(this)
        // Live install/update/remove detection while the process runs. The worker it triggers checks
        // onboarding and the global monitoring switch before scanning.
        PackageChangeReceiver.register(this)
    }
}

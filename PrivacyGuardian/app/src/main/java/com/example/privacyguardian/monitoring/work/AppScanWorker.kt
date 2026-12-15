package com.example.privacyguardian.monitoring.work

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.privacyguardian.data.repository.SettingsRepository
import com.example.privacyguardian.monitoring.apps.AppInventoryScanner
import com.example.privacyguardian.monitoring.usage.UsageMonitor
import com.example.privacyguardian.ai.profile.BehaviourProfiler
import com.example.privacyguardian.ai.risk.RiskAssessor
import com.example.privacyguardian.ai.agent.InvestigationAgent
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one installed-app inventory scan. Scheduled scans are skipped while monitoring is paused
 * or before onboarding is finished; a scan the user requested ("Scan now") ignores the pause.
 */
@HiltWorker
class AppScanWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val scanner: AppInventoryScanner,
    private val usageMonitor: UsageMonitor,
    private val behaviourProfiler: BehaviourProfiler,
    private val riskAssessor: RiskAssessor,
    private val investigationAgent: InvestigationAgent,
    private val networkAnalyzer: com.example.privacyguardian.monitoring.network.NetworkAnalyzer,
    private val settingsRepository: SettingsRepository
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = settingsRepository.current()
        val requestedByUser = inputData.getBoolean(KEY_REQUESTED_BY_USER, false)
        if (!settings.onboardingCompleted || (!settings.globalMonitoringEnabled && !requestedByUser)) {
            return Result.success(workDataOf(KEY_SKIPPED to true))
        }
        return try {
            val report = scanner.scan()
            // Usage and AppOps run after the inventory so new apps already exist. A failure here
            // must not undo or retry a successful inventory scan.
            try {
                val current = settingsRepository.current()
                val usage = usageMonitor.run(current)
                // Behaviour profiles build on the usage just collected (and skip themselves without it).
                behaviourProfiler.run(current, usageCollected = usage.usageCollected)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Usage collection or behaviour profiling failed", e)
            }
            // Network records (Phase 9): session clean-up, retention and network alerts.
            try {
                networkAnalyzer.run(settingsRepository.current())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Network analysis failed", e)
            }
            // Risk uses everything above but needs none of it to run (rule factors work without usage).
            try {
                riskAssessor.run(settingsRepository.current())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Risk assessment failed", e)
            }
            // Investigations read everything above, so they run last and can never undo a scan.
            try {
                investigationAgent.runAutomatic(settingsRepository.current())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Automatic investigations failed", e)
            }
            Result.success(
                workDataOf(
                    KEY_SKIPPED to false,
                    KEY_VISIBLE to report.visibleApps,
                    KEY_NEW to report.newApps,
                    KEY_UPDATED to report.updatedApps,
                    KEY_REMOVED to report.removedApps,
                    KEY_BASELINE to report.isBaseline
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Inventory scan failed (attempt ${runAttemptCount + 1})", e)
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName)))
        }
    }

    companion object {
        const val KEY_REQUESTED_BY_USER = "requested_by_user"
        const val KEY_SKIPPED = "skipped"
        const val KEY_VISIBLE = "visible"
        const val KEY_NEW = "new"
        const val KEY_UPDATED = "updated"
        const val KEY_REMOVED = "removed"
        const val KEY_BASELINE = "baseline"
        const val KEY_ERROR = "error"
        private const val MAX_RETRIES = 2
        private const val TAG = "AppScanWorker"
    }
}

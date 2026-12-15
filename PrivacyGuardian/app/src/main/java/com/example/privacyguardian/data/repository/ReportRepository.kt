package com.example.privacyguardian.data.repository

import com.example.privacyguardian.ai.agent.InvestigationTools
import com.example.privacyguardian.ai.gemini.OnDeviceLanguageModel
import com.example.privacyguardian.ai.privacy.PolicyAnalyzer
import com.example.privacyguardian.ai.privacy.PolicyJson
import com.example.privacyguardian.ai.privacy.loadDeclaredPermissions
import com.example.privacyguardian.ai.risk.RiskJson
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.InvestigationStatus
import com.example.privacyguardian.data.local.entities.NetworkAttribution
import com.example.privacyguardian.data.local.entities.PolicySource
import com.example.privacyguardian.data.local.entities.SecurityAlertEntity
import com.example.privacyguardian.data.local.entities.VersionEventType
import com.example.privacyguardian.domain.report.AlertRow
import com.example.privacyguardian.domain.report.AppReportData
import com.example.privacyguardian.domain.report.CategoryRow
import com.example.privacyguardian.domain.report.DeviceReportData
import com.example.privacyguardian.domain.report.NetworkAppRow
import com.example.privacyguardian.domain.report.RiskRow
import com.example.privacyguardian.domain.report.TimelineEvent
import com.example.privacyguardian.domain.report.TimelineKind
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.services.vpn.NetworkMonitorController
import com.example.privacyguardian.utils.DeviceCapabilityChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Collects report snapshots from the database. Read-only; reports are never stored. */
@Singleton
class ReportRepository @Inject constructor(
    private val database: PrivacyGuardianDatabase,
    private val tools: InvestigationTools,
    private val network: NetworkMonitorRepository,
    private val capabilityChecker: DeviceCapabilityChecker,
    private val languageModel: OnDeviceLanguageModel,
    private val networkController: NetworkMonitorController,
    private val settingsRepository: SettingsRepository
) {

    suspend fun deviceData(from: Long, to: Long): DeviceReportData = withContext(Dispatchers.IO) {
        val apps = database.applicationDao().getInstalled()
        val labels = database.applicationDao().getAll().associate { it.packageName to it.appLabel }
        val settings = settingsRepository.current()
        val latestRisks = database.riskDao().getLatestAssessedWithApp()
        val versions = database.applicationDao().getVersionEventsBetween(from, to)
        val perms = database.permissionDao().getHistoryWithAppBetween(from, to)
        val alerts = database.alertDao().getBetween(from, to)
        val stats = database.networkObservationDao().windowStats(from, to)
        val attribution = database.networkObservationDao().attributionCountsBetween(from, to).associate { it.attribution to it.count }
        val policies = database.privacyPolicyDao().getAll()
        // Ask AICore now (a local call) rather than reporting a possibly stale or never-checked status.
        val nano = runCatching { languageModel.checkStatus() }.getOrElse { languageModel.lastStatus }
        DeviceReportData(
            installedApps = apps.size,
            userApps = apps.count { !it.isSystemApp },
            monitoredApps = apps.count { it.isMonitored },
            lastScanAt = settings.lastFullScanAt,
            usageAccess = capabilityChecker.hasUsageAccess(),
            onDeviceAi = settings.onDeviceAiEnabled,
            geminiNano = "${nano.availability.name.lowercase().replace('_', ' ')} - ${nano.detail}",
            networkCoverage = network.coverageFraction(from, to),
            networkRunning = networkController.isRunning,
            riskCounts = latestRisks.groupingBy { it.risk.category }.eachCount(),
            topRisks = latestRisks.take(5).map { r ->
                RiskRow(r.appLabel ?: r.risk.packageName, r.risk.score, r.risk.category, RiskJson.decode(r.risk.factorsJson).factors.firstOrNull()?.title)
            },
            sensitiveCategories = database.permissionDao().observeGrantedCategoryCounts().first()
                .filter { it.category in PermissionCatalog.overviewCategories }
                .sortedBy { PermissionCatalog.overviewCategories.indexOf(it.category) }
                .map { CategoryRow(PermissionCatalog.categoryLabel(it.category), it.userApps, it.allApps) },
            installs = versions.count { it.event.eventType == VersionEventType.INSTALLED },
            updates = versions.count { it.event.eventType == VersionEventType.UPDATED },
            removals = versions.count { it.event.eventType == VersionEventType.REMOVED },
            permissionChanges = perms.groupingBy { PermissionCatalog.changeLabel(it.change.changeType) }.eachCount(),
            alerts = alerts.map { it.toRow() },
            flaggedDays = database.anomalyDao().countFlaggedBetween(from, to)
                .sortedByDescending { it.count }.map { (labels[it.packageName] ?: it.packageName) to it.count },
            networkConnections = attribution.values.sum(),
            networkExact = attribution[NetworkAttribution.EXACT_UID] ?: 0,
            networkTopApps = stats.sortedByDescending { it.bytesOut }.take(5).map {
                NetworkAppRow(labels[it.packageName] ?: it.packageName, it.connections, it.destinations, it.bytesOut)
            },
            investigations = database.investigationDao().getWithAppBetween(from, to).size,
            policies = policies.size,
            policyGaps = policies.mapNotNull { p ->
                val meta = PolicyJson.decodeMeta(p.mentionedPermissionsJson) ?: return@mapNotNull null
                val gaps = PolicyAnalyzer.compare(null, meta.topics, loadDeclaredPermissions(database, p.packageName)).gaps
                if (gaps.isEmpty()) null else (labels[p.packageName] ?: p.packageName) to gaps.map { it.topic.label.lowercase() }.distinct()
            },
            timeline = timeline(from, to, null)
        )
    }

    suspend fun appData(packageName: String, from: Long, to: Long, now: Long): AppReportData? = withContext(Dispatchers.IO) {
        val details = tools.getAppDetails(packageName) ?: return@withContext null
        val settings = settingsRepository.current()
        val latestInvestigation = database.investigationDao().observeForApp(packageName).first()
            .firstOrNull { it.status == InvestigationStatus.COMPLETED }
        AppReportData(
            details = details,
            permissions = tools.getPermissionHistory(packageName, now),
            usage = tools.getUsage(packageName, settings, now),
            anomalies = tools.getAnomalies(packageName, settings, now),
            network = tools.getNetworkMetadata(packageName, settings, now),
            risk = tools.getRiskScore(packageName),
            policy = tools.getPrivacyPolicy(packageName),
            alerts = database.alertDao().getForAppBetween(packageName, from, to).map { it.toRow() },
            latestInvestigation = latestInvestigation?.let { (it.completedAt ?: it.createdAt) to it.summary },
            timeline = timeline(from, to, packageName)
        )
    }

    /** Recorded events in [from, to), optionally for one app, newest first. */
    suspend fun timeline(from: Long, to: Long, packageName: String?): List<TimelineEvent> = withContext(Dispatchers.IO) {
        fun keep(pkg: String?) = packageName == null || pkg == packageName
        val events = ArrayList<TimelineEvent>()
        database.applicationDao().getVersionEventsBetween(from, to).filter { keep(it.event.packageName) }.forEach {
            val kind = when (it.event.eventType) {
                VersionEventType.INSTALLED -> TimelineKind.INSTALLED
                VersionEventType.REMOVED -> TimelineKind.REMOVED
                else -> TimelineKind.UPDATED
            }
            events += TimelineEvent(it.event.observedAt, kind, it.appLabel, "version ${it.event.versionName ?: it.event.versionCode}")
        }
        database.permissionDao().getHistoryWithAppBetween(from, to).filter { keep(it.change.packageName) }.forEach {
            events += TimelineEvent(it.change.detectedAt, TimelineKind.PERMISSION, it.appLabel,
                "${PermissionCatalog.displayName(it.change.permissionName)} ${PermissionCatalog.changeLabel(it.change.changeType)}")
        }
        database.alertDao().getBetween(from, to).filter { keep(it.packageName) }.forEach {
            events += TimelineEvent(it.createdAt, TimelineKind.ALERT, it.appLabel, "${it.title} (${it.severity.name.lowercase()})")
        }
        database.riskDao().getWithAppBetween(from, to).filter { keep(it.risk.packageName) }.forEach {
            events += TimelineEvent(it.risk.assessedAt, TimelineKind.RISK, it.appLabel, "score ${it.risk.score}/100 (${it.risk.category.name.lowercase()})")
        }
        database.investigationDao().getWithAppBetween(from, to).filter { keep(it.investigation.packageName) }.forEach {
            events += TimelineEvent(it.investigation.createdAt, TimelineKind.INVESTIGATION, it.appLabel, it.investigation.status.name.lowercase())
        }
        database.privacyPolicyDao().getAll().filter { keep(it.packageName) && it.retrievedAt in from until to }.forEach {
            events += TimelineEvent(it.retrievedAt, TimelineKind.POLICY, database.applicationDao().get(it.packageName)?.appLabel,
                if (it.source == PolicySource.FETCHED_URL) "fetched and analysed" else "pasted and analysed")
        }
        if (packageName == null) database.vpnSessionDao().overlapping(from, to).forEach { s ->
            if (s.startedAt >= from) events += TimelineEvent(s.startedAt, TimelineKind.NETWORK, null, "monitoring started")
            s.endedAt?.takeIf { it < to }?.let { events += TimelineEvent(it, TimelineKind.NETWORK, null, "monitoring stopped (${s.endReason?.lowercase()?.replace('_', ' ') ?: "unknown"})") }
        }
        events.sortedByDescending { it.at }
    }

    private fun SecurityAlertEntity.toRow() = AlertRow(createdAt, appLabel, title, severity, status)
}

package com.example.privacyguardian.ai.investigation

import com.example.privacyguardian.ai.investigation.AgentTool.GET_ANOMALIES
import com.example.privacyguardian.ai.investigation.AgentTool.GET_APP_DETAILS
import com.example.privacyguardian.ai.investigation.AgentTool.GET_NETWORK_METADATA
import com.example.privacyguardian.ai.investigation.AgentTool.GET_PERMISSION_HISTORY
import com.example.privacyguardian.ai.investigation.AgentTool.GET_PRIVACY_POLICY
import com.example.privacyguardian.ai.investigation.AgentTool.GET_RISK_SCORE
import com.example.privacyguardian.ai.investigation.AgentTool.GET_USAGE
import com.example.privacyguardian.data.local.entities.AlertCategory

/**
 * Deterministic planner ("plan-v1"): the trigger type alone decides which read-only tools run and in
 * which order. No language model takes part in planning, so the same trigger always gathers the same
 * evidence. Every plan starts with app details and ends with the risk score; permissions run before
 * usage because the inactivity finding needs the granted permissions.
 */
object InvestigationPlanner {
    const val PLANNER_VERSION = "plan-v1"

    /** Evidence older than this makes a user-requested investigation ask for a fresh scan. */
    const val STALE_EVIDENCE_MS = 60 * 60 * 1000L

    private val FULL = listOf(
        GET_APP_DETAILS, GET_PERMISSION_HISTORY, GET_USAGE, GET_ANOMALIES, GET_NETWORK_METADATA, GET_PRIVACY_POLICY, GET_RISK_SCORE
    )

    fun plan(trigger: InvestigationTrigger): List<AgentTool> {
        if (trigger.isUserRequest) return FULL
        return when (trigger.alertCategory) {
            AlertCategory.NEW_SENSITIVE_PERMISSION,
            AlertCategory.PERMISSION_STATE_CHANGED,
            AlertCategory.PERMISSION_OPERATION ->
                listOf(GET_APP_DETAILS, GET_PERMISSION_HISTORY, GET_USAGE, GET_PRIVACY_POLICY, GET_RISK_SCORE)
            AlertCategory.BEHAVIOUR_ANOMALY,
            AlertCategory.BACKGROUND_BEHAVIOUR ->
                listOf(GET_APP_DETAILS, GET_PERMISSION_HISTORY, GET_USAGE, GET_ANOMALIES, GET_NETWORK_METADATA, GET_RISK_SCORE)
            AlertCategory.NETWORK_PATTERN ->
                listOf(GET_APP_DETAILS, GET_NETWORK_METADATA, GET_ANOMALIES, GET_RISK_SCORE)
            AlertCategory.HIGH_RISK_SCORE -> FULL
            AlertCategory.INACTIVE_APP ->
                listOf(GET_APP_DETAILS, GET_PERMISSION_HISTORY, GET_USAGE, GET_RISK_SCORE)
            AlertCategory.NEW_APP_INSTALLED,
            AlertCategory.APP_UPDATED ->
                listOf(GET_APP_DETAILS, GET_PERMISSION_HISTORY, GET_PRIVACY_POLICY, GET_RISK_SCORE)
            AlertCategory.MONITORING_CHANGED ->
                listOf(GET_APP_DETAILS, GET_RISK_SCORE)
            null -> FULL // Unknown trigger type: gather everything rather than guess.
        }
    }

    /**
     * A rescan is requested only for investigations the user started, and only when the app's records
     * are older than [STALE_EVIDENCE_MS]. Automatic investigations run right after a scan, so they never
     * ask for one (which also rules out a scan → investigation → scan loop).
     */
    fun shouldRequestRescan(trigger: InvestigationTrigger, lastScannedAt: Long, now: Long): Boolean =
        trigger.isUserRequest && now - lastScannedAt > STALE_EVIDENCE_MS
}

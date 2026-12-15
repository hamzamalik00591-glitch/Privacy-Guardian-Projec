package com.example.privacyguardian.ai.investigation

import com.example.privacyguardian.data.local.entities.PermissionChangeType
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog

/**
 * Deterministic recommendations derived from the findings. They only ever suggest something the user
 * can do in Android settings or in Privacy Guardian; the agent performs none of them.
 */
object Recommender {

    fun recommend(findings: List<Finding>, ctx: InvestigationContext): List<Recommendation> {
        val byId = findings.associateBy { it.id }
        val app = ctx.app?.app
        val label = app?.label ?: "this app"
        val out = ArrayList<Recommendation>()

        if ("INACTIVE_WITH_ACCESS" in byId) out += Recommendation(
            "You have not used $label for a while. If you no longer need it, remove its access or uninstall it from Android settings.",
            RecommendationAction.OPEN_APP_SETTINGS
        )
        byId["SENSITIVE_GRANTED"]?.let { f ->
            val shown = f.permissions.take(3).joinToString(", ") { PermissionCatalog.displayName(it) }
            out += Recommendation(
                "Check whether $label really needs $shown. You can turn off any permission in Android settings › Apps › $label › Permissions.",
                RecommendationAction.OPEN_APP_SETTINGS
            )
        }
        byId["SPECIAL_ACCESS_ON"]?.let { f ->
            out += Recommendation(
                "${f.permissions.joinToString(", ") { PermissionCatalog.displayName(it) }} can only be turned off in Android settings › " +
                    "Special app access. Keep it on only if $label needs it.",
                RecommendationAction.OPEN_APP_SETTINGS
            )
        }
        val newlyDeclared = ctx.permissions?.recentChanges.orEmpty().any { c ->
            c.changeType == PermissionChangeType.NEWLY_DECLARED && byId["RECENT_PERMISSION_CHANGES"]?.evidenceIds?.contains(c.id) == true
        }
        if (newlyDeclared) out += Recommendation(
            "A recent update asked for new permissions. Android asks you before granting runtime permissions: say no to any the app does not need."
        )
        if ("BACKGROUND_WITHOUT_USE" in byId) out += Recommendation(
            "If you did not expect $label to keep working in the background, check its battery and notification settings in Android settings.",
            RecommendationAction.OPEN_APP_SETTINGS
        )
        if ("UNUSUAL_DAYS" in byId) out += Recommendation(
            "Think about what was different on the unusual days (an update, a new feature, much heavier use). Unusual is not harmful; " +
                "review the app's access only if you do not recognise the activity."
        )
        byId["POLICY_GAPS"]?.let { f ->
            out += Recommendation(
                "Read $label's privacy policy for ${f.permissions.take(3).joinToString(", ") { PermissionCatalog.displayName(it) }}. " +
                    "If it never explains why the app needs that access, consider turning the permission off in Android settings.",
                RecommendationAction.OPEN_APP_SETTINGS
            )
        }
        if (ctx.usage?.usageAccess == false) out += Recommendation(
            "Allow Usage Access for Privacy Guardian so usage and inactivity can be part of future investigations.",
            RecommendationAction.OPEN_USAGE_ACCESS
        )
        if (app != null && app.isInstalled && !app.isMonitored) out += Recommendation(
            "Turn on monitoring for $label in its profile to get alerts about future changes."
        )
        if (out.isEmpty()) out += Recommendation("No action needed. Privacy Guardian keeps recording this app's evidence.")
        return out
    }
}

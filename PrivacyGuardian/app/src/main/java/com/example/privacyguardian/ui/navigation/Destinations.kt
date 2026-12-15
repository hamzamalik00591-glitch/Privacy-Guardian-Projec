package com.example.privacyguardian.ui.navigation

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.privacyguardian.data.local.entities.PermissionCategory

enum class TopLevelDestination(val route: String, val label: String, val icon: ImageVector) {
    DASHBOARD("dashboard", "Dashboard", Icons.Outlined.Dashboard),
    APPLICATIONS("applications", "Apps", Icons.Outlined.Apps),
    AI_SECURITY("ai_security", "AI Security", Icons.Outlined.Psychology),
    ALERTS("alerts", "Alerts", Icons.Outlined.NotificationsActive),
    REPORTS("reports", "Reports", Icons.Outlined.Assessment),
    SETTINGS("settings", "Settings", Icons.Outlined.Settings)
}

object AppDetailsDestination {
    const val ARG_PACKAGE = "packageName"
    const val ROUTE = "app_details/{$ARG_PACKAGE}"
    fun route(packageName: String): String = "app_details/${Uri.encode(packageName)}"
}

/** One alert with its full evidence (Phase 11). */
object AlertDetailDestination {
    const val ARG_ID = "alertId"
    const val ROUTE = "alert/{$ARG_ID}"
    fun route(id: Long): String = "alert/$id"
}

/** A report about one app (Phase 11). */
object AppReportDestination {
    const val ARG_PACKAGE = "packageName"
    const val ROUTE = "app_report/{$ARG_PACKAGE}"
    fun route(packageName: String): String = "app_report/${Uri.encode(packageName)}"
}

/** An app's privacy policy and its analysis (Phase 10). */
object PrivacyPolicyDestination {
    const val ARG_PACKAGE = "packageName"
    const val ROUTE = "privacy_policy/{$ARG_PACKAGE}"
    fun route(packageName: String): String = "privacy_policy/${Uri.encode(packageName)}"
}

/** One stored AI investigation (Phase 8). */
object InvestigationDestination {
    const val ARG_ID = "investigationId"
    const val ROUTE = "investigation/{$ARG_ID}"
    fun route(id: Long): String = "investigation/$id"
}

/** Apps allowed to use one permission category, e.g. all apps with microphone access. */
object PermissionCategoryDestination {
    const val ARG_CATEGORY = "category"
    const val ROUTE = "permission_category/{$ARG_CATEGORY}"
    fun route(category: PermissionCategory): String = "permission_category/${category.name}"
}

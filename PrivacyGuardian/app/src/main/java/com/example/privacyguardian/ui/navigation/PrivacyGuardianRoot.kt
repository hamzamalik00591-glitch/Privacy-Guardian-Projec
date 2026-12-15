package com.example.privacyguardian.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.privacyguardian.ui.screens.ai_security.AiSecurityScreen
import com.example.privacyguardian.ui.screens.alerts.AlertsScreen
import com.example.privacyguardian.ui.screens.app_details.AppDetailsScreen
import com.example.privacyguardian.ui.screens.applications.ApplicationsScreen
import com.example.privacyguardian.ui.screens.dashboard.DashboardScreen
import com.example.privacyguardian.ui.screens.investigation.InvestigationScreen
import com.example.privacyguardian.ui.screens.policy.PrivacyPolicyScreen
import com.example.privacyguardian.ui.screens.alerts.AlertDetailScreen
import com.example.privacyguardian.ui.screens.reports.AppReportScreen
import com.example.privacyguardian.ui.screens.onboarding.OnboardingScreen
import com.example.privacyguardian.ui.screens.permissions.PermissionCategoryScreen
import com.example.privacyguardian.ui.screens.reports.ReportsScreen
import com.example.privacyguardian.ui.screens.settings.SettingsScreen

@Composable
fun PrivacyGuardianRoot(
    pendingAppLink: String?,
    onAppLinkHandled: () -> Unit,
    viewModel: RootViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (state) {
        RootState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        // A pending link waits until onboarding is finished.
        RootState.Onboarding -> OnboardingScreen(onFinished = viewModel::completeOnboarding)
        RootState.Main -> {
            LaunchedEffect(Unit) { viewModel.onMainShown() }
            MainScaffold(pendingAppLink, onAppLinkHandled)
        }
    }
}

@Composable
private fun MainScaffold(pendingAppLink: String?, onAppLinkHandled: () -> Unit) {
    val navController = rememberNavController()
    LaunchedEffect(pendingAppLink) {
        if (pendingAppLink != null) {
            navController.navigate(AppDetailsDestination.route(pendingAppLink)) { launchSingleTop = true }
            onAppLinkHandled()
        }
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = TopLevelDestination.entries.any { top ->
        currentDestination?.hierarchy?.any { it.route == top.route } == true
    }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopLevelDestination.entries.forEach { destination ->
                        val selected = currentDestination?.hierarchy?.any { it.route == destination.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(destination.icon, contentDescription = destination.label) },
                            label = { Text(destination.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            alwaysShowLabel = false
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopLevelDestination.DASHBOARD.route,
            // consumeWindowInsets stops nested Scaffolds (App details) from padding the status bar twice.
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
        ) {
            val openApp: (String) -> Unit = { pkg -> navController.navigate(AppDetailsDestination.route(pkg)) }
            val openInvestigation: (Long) -> Unit = { id -> navController.navigate(InvestigationDestination.route(id)) }

            composable(TopLevelDestination.DASHBOARD.route) {
                DashboardScreen(
                    onOpenApp = openApp,
                    onOpenCategory = { category -> navController.navigate(PermissionCategoryDestination.route(category)) },
                    onOpenAlerts = {
                        navController.navigate(TopLevelDestination.ALERTS.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
            composable(TopLevelDestination.APPLICATIONS.route) { ApplicationsScreen(onOpenApp = openApp) }
            composable(TopLevelDestination.AI_SECURITY.route) { AiSecurityScreen(onOpenApp = openApp, onOpenInvestigation = openInvestigation) }
            val openAppReport: (String) -> Unit = { pkg -> navController.navigate(AppReportDestination.route(pkg)) }
            composable(TopLevelDestination.ALERTS.route) {
                AlertsScreen(
                    onOpenApp = openApp, onOpenInvestigation = openInvestigation,
                    onOpenAlert = { id -> navController.navigate(AlertDetailDestination.route(id)) }
                )
            }
            composable(TopLevelDestination.REPORTS.route) { ReportsScreen(onOpenAppReport = openAppReport) }
            composable(
                route = AlertDetailDestination.ROUTE,
                arguments = listOf(navArgument(AlertDetailDestination.ARG_ID) { type = NavType.LongType })
            ) {
                AlertDetailScreen(onBack = { navController.popBackStack() }, onOpenApp = openApp, onOpenInvestigation = openInvestigation)
            }
            composable(
                route = AppReportDestination.ROUTE,
                arguments = listOf(navArgument(AppReportDestination.ARG_PACKAGE) { type = NavType.StringType })
            ) {
                AppReportScreen(onBack = { navController.popBackStack() })
            }
            composable(TopLevelDestination.SETTINGS.route) { SettingsScreen() }
            composable(
                route = AppDetailsDestination.ROUTE,
                arguments = listOf(navArgument(AppDetailsDestination.ARG_PACKAGE) { type = NavType.StringType })
            ) {
                AppDetailsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenInvestigation = openInvestigation,
                    onOpenPolicy = { pkg -> navController.navigate(PrivacyPolicyDestination.route(pkg)) },
                    onOpenReport = { pkg -> navController.navigate(AppReportDestination.route(pkg)) }
                )
            }
            composable(
                route = PrivacyPolicyDestination.ROUTE,
                arguments = listOf(navArgument(PrivacyPolicyDestination.ARG_PACKAGE) { type = NavType.StringType })
            ) {
                PrivacyPolicyScreen(onBack = { navController.popBackStack() })
            }
            composable(
                route = InvestigationDestination.ROUTE,
                arguments = listOf(navArgument(InvestigationDestination.ARG_ID) { type = NavType.LongType })
            ) {
                InvestigationScreen(
                    onBack = { navController.popBackStack() },
                    onOpenApp = { pkg -> navController.navigate(AppDetailsDestination.route(pkg)) { launchSingleTop = true } },
                    // "Run again" replaces the current investigation screen instead of stacking a new one.
                    onOpenInvestigation = { id ->
                        navController.navigate(InvestigationDestination.route(id)) {
                            popUpTo(InvestigationDestination.ROUTE) { inclusive = true }
                        }
                    }
                )
            }
            composable(
                route = PermissionCategoryDestination.ROUTE,
                arguments = listOf(navArgument(PermissionCategoryDestination.ARG_CATEGORY) { type = NavType.StringType })
            ) {
                PermissionCategoryScreen(onBack = { navController.popBackStack() }, onOpenApp = openApp)
            }
        }
    }
}

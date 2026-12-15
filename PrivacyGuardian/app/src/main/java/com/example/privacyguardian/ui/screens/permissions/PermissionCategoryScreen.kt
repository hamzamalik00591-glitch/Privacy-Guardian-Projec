package com.example.privacyguardian.ui.screens.permissions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.dao.CategoryApp
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionCategoryScreen(
    onBack: () -> Unit,
    onOpenApp: (String) -> Unit,
    viewModel: PermissionCategoryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val category = state.category
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(category?.let { PermissionCatalog.categoryLabel(it) } ?: "Permission") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                category == null -> EmptyState(Icons.AutoMirrored.Outlined.HelpOutline, "Unknown permission category", "This link is not valid.")
                state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state.error != null -> EmptyState(Icons.Outlined.ErrorOutline, "Could not load", state.error!!)
                else -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        Text(PermissionCatalog.categoryDescription(category), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Observed from Android's grant flags. Allowed does not mean the app has used it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Include system apps", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Switch(checked = state.includeSystem, onCheckedChange = viewModel::setIncludeSystem)
                        }
                        if (state.hiddenSystemApps > 0) {
                            Text(
                                "${state.hiddenSystemApps} system apps hidden",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    item { SectionHeader("Allowed (${state.granted.size})") }
                    if (state.granted.isEmpty()) {
                        item { Text("No app in this view is allowed.", style = MaterialTheme.typography.bodyMedium) }
                    }
                    items(state.granted, key = { "g:" + it.packageName }) { CategoryAppRow(it, onOpenApp) }
                    item { SectionHeader("Declared but not allowed (${state.declaredOnly.size})") }
                    if (state.declaredOnly.isEmpty()) {
                        item { Text("None.", style = MaterialTheme.typography.bodyMedium) }
                    }
                    items(state.declaredOnly, key = { "d:" + it.packageName }) { CategoryAppRow(it, onOpenApp) }
                    if (state.granted.isEmpty() && state.declaredOnly.isEmpty() && state.hiddenSystemApps == 0) {
                        item {
                            EmptyState(Icons.Outlined.Lock, "No apps declare this", "No installed app requests a permission in this category.")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Column(Modifier.padding(top = 12.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun CategoryAppRow(app: CategoryApp, onOpenApp: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onOpenApp(app.packageName) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(app.appLabel, style = MaterialTheme.typography.bodyLarge)
            Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (app.isSystemApp) StatusPill("System", MaterialTheme.colorScheme.onSurfaceVariant)
            if (app.isMonitored) StatusPill("Monitored", RiskLow)
            StatusPill(if (app.granted) "Allowed" else "Not allowed", if (app.granted) RiskMedium else RiskLow)
        }
    }
}

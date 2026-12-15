package com.example.privacyguardian.ui.screens.investigation

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.ai.investigation.AttentionLevel
import com.example.privacyguardian.ai.investigation.Confidence
import com.example.privacyguardian.ai.investigation.Finding
import com.example.privacyguardian.ai.investigation.FindingSeverity
import com.example.privacyguardian.ai.investigation.InvestigationTrigger
import com.example.privacyguardian.ai.investigation.RecommendationAction
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.InvestigationEngine
import com.example.privacyguardian.data.local.entities.InvestigationStatus
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskHigh
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium
import com.example.privacyguardian.utils.SystemSettingsIntents
import com.example.privacyguardian.utils.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestigationScreen(
    onBack: () -> Unit,
    onOpenApp: (String) -> Unit,
    onOpenInvestigation: (Long) -> Unit,
    viewModel: InvestigationViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.openInvestigation.collect(onOpenInvestigation) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Investigation") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                InvestigationUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                InvestigationUiState.NotFound -> EmptyState(
                    Icons.AutoMirrored.Outlined.HelpOutline, "Investigation not found",
                    "It may have been deleted with the monitoring history or by the retention setting."
                )
                is InvestigationUiState.Error -> EmptyState(Icons.Outlined.ErrorOutline, "Could not load", s.message)
                is InvestigationUiState.Ready -> InvestigationContent(s.details, onOpenApp) { viewModel.runAgain(s.details.entity.packageName) }
            }
        }
    }
}

@Composable
private fun InvestigationContent(d: InvestigationDetails, onOpenApp: (String) -> Unit, onRunAgain: () -> Unit) {
    val context = LocalContext.current
    val e = d.entity
    val finished = e.status == InvestigationStatus.COMPLETED || e.status == InvestigationStatus.FAILED
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            SectionCard(title = d.appLabel, subtitle = e.packageName) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InvestigationStatusPill(e.status)
                    d.decoded.attention?.let { AttentionPill(it) }
                    StatusPill(triggerLabel(e.triggerType), MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    "Started ${TimeFormat.dateTime(e.createdAt)}" + (e.completedAt?.let { " · finished ${TimeFormat.relative(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!finished) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onOpenApp(e.packageName) }) { Text("App profile") }
                    if (finished) OutlinedButton(onClick = onRunAgain) { Text("Run again") }
                }
            }
        }
        item {
            SectionCard(title = "Summary", subtitle = engineSubtitle(e.engine)) {
                Text(
                    e.summary ?: if (finished) "No summary." else "Gathering evidence…",
                    style = MaterialTheme.typography.bodyMedium
                )
                d.decoded.narration.note?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (d.decoded.findings.isNotEmpty()) {
            item {
                SectionCard(
                    title = "Findings",
                    subtitle = "Each finding names where its evidence comes from. Observed = read from Android; inferred = result of analysis."
                ) {
                    d.decoded.findings.forEachIndexed { i, f ->
                        if (i > 0) HorizontalDivider(Modifier.padding(vertical = 2.dp))
                        FindingRow(f)
                    }
                }
            }
        }
        if (d.unavailable.isNotEmpty()) {
            item {
                SectionCard(title = "Could not be checked", subtitle = "Not available to Privacy Guardian. Nothing here is guessed.") {
                    d.unavailable.forEach { u ->
                        Column(Modifier.padding(vertical = 2.dp)) {
                            Text(u.item, style = MaterialTheme.typography.bodyMedium)
                            Text(u.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (d.recommendations.isNotEmpty()) {
            item {
                SectionCard(
                    title = "What you can do",
                    subtitle = "Suggestions only. Privacy Guardian never changes permissions, settings or apps itself."
                ) {
                    d.recommendations.forEach { r ->
                        Column(Modifier.padding(vertical = 2.dp)) {
                            Text(r.text, style = MaterialTheme.typography.bodyMedium)
                            when (r.action) {
                                RecommendationAction.OPEN_APP_SETTINGS -> TextButton(onClick = {
                                    SystemSettingsIntents.open(context, SystemSettingsIntents.appDetails(e.packageName))
                                }) { Text("Open Android app settings") }
                                RecommendationAction.OPEN_USAGE_ACCESS -> TextButton(onClick = {
                                    SystemSettingsIntents.open(context, SystemSettingsIntents.usageAccess())
                                }) { Text("Open Usage Access settings") }
                                RecommendationAction.NONE -> Unit
                            }
                        }
                    }
                }
            }
        }
        if (d.decoded.steps.isNotEmpty()) {
            item {
                SectionCard(
                    title = "Steps the agent ran",
                    subtitle = "Chosen by a fixed plan from the trigger. All tools only read Privacy Guardian's own records, except a rescan request."
                ) {
                    d.decoded.steps.forEach { s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${s.tool.label}${if (s.tool.readOnly) " · read-only" else " · queues a scan"}" +
                                    (s.note?.let { " · $it" } ?: ""),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall
                            )
                            StatusPill(if (s.ok) "${s.durationMs} ms" else "Failed", if (s.ok) RiskLow else RiskHigh)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FindingRow(f: Finding) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).background(severityColor(f.severity), CircleShape))
            Text(f.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        }
        Text(f.detail, style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusPill(if (f.provenance == DataProvenance.INFERRED) "Inferred" else "Observed", MaterialTheme.colorScheme.onSurfaceVariant)
            StatusPill("Confidence ${confidenceLabel(f.confidence)}", confidenceColor(f.confidence))
        }
        Text(
            "Source: ${f.evidenceSource} · " +
                if (f.evidenceIds.isEmpty()) "table ${f.evidenceTable}" else "${f.evidenceTable} #${f.evidenceIds.take(6).joinToString(", #")}" +
                    if (f.evidenceIds.size > 6) " (+${f.evidenceIds.size - 6})" else "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun severityColor(severity: FindingSeverity): Color = when (severity) {
    FindingSeverity.CONCERN -> RiskHigh
    FindingSeverity.NOTICE -> RiskMedium
    FindingSeverity.INFO -> RiskLow
}

@Composable
fun InvestigationStatusPill(status: InvestigationStatus) {
    when (status) {
        InvestigationStatus.PENDING -> StatusPill("Queued", MaterialTheme.colorScheme.onSurfaceVariant)
        InvestigationStatus.RUNNING -> StatusPill("Running", RiskMedium)
        InvestigationStatus.COMPLETED -> StatusPill("Completed", RiskLow)
        InvestigationStatus.FAILED -> StatusPill("Failed", MaterialTheme.colorScheme.error)
    }
}

@Composable
fun AttentionPill(level: AttentionLevel) {
    when (level) {
        AttentionLevel.NEEDS_ATTENTION -> StatusPill("Needs attention", RiskHigh)
        AttentionLevel.WORTH_REVIEWING -> StatusPill("Worth reviewing", RiskMedium)
        AttentionLevel.NOTHING_CONCERNING -> StatusPill("Nothing concerning", RiskLow)
    }
}

fun triggerLabel(type: String): String =
    if (type == InvestigationTrigger.USER_REQUEST) "Started by you"
    else "From alert: " + type.lowercase().replace('_', ' ')

fun engineLabel(engine: InvestigationEngine?): String = when (engine) {
    InvestigationEngine.GEMINI_NANO -> "Gemini Nano (on device)"
    InvestigationEngine.LOCAL_TEMPLATE -> "Template"
    InvestigationEngine.CLOUD_GEMINI -> "Cloud"
    null -> "Not written yet"
}

private fun engineSubtitle(engine: InvestigationEngine?): String = when (engine) {
    InvestigationEngine.GEMINI_NANO -> "Worded by Gemini Nano on this device, using only the findings below."
    InvestigationEngine.LOCAL_TEMPLATE -> "Written by a fixed template from the findings below (no language model)."
    InvestigationEngine.CLOUD_GEMINI -> "Worded by a cloud model."
    null -> "The explanation is written once the evidence is gathered."
}

private fun confidenceLabel(c: Confidence) = c.name.lowercase()

@Composable
private fun confidenceColor(c: Confidence): Color = when (c) {
    Confidence.HIGH -> RiskLow
    Confidence.MEDIUM -> RiskMedium
    Confidence.LOW -> RiskHigh
}

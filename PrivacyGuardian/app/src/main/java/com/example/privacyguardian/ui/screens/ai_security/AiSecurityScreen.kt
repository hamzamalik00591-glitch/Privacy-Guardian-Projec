package com.example.privacyguardian.ui.screens.ai_security

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.BaselineStatus
import com.example.privacyguardian.ai.anomaly.StatisticalBaseline
import com.example.privacyguardian.ai.profile.BehaviourJson
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.components.CapabilityRow
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskHigh
import com.example.privacyguardian.utils.TimeFormat
import com.example.privacyguardian.ui.screens.investigation.InvestigationStatusPill
import com.example.privacyguardian.ui.screens.investigation.engineLabel
import com.example.privacyguardian.ui.screens.investigation.triggerLabel
import androidx.compose.ui.text.style.TextOverflow

@Composable
private fun ModelCard(model: ModelStatus?) {
    SectionCard(title = "Anomaly model", subtitle = "Runs on this device with LiteRT. No data leaves the phone.") {
        when (model) {
            null -> Text("Checking model…", style = MaterialTheme.typography.bodyMedium)
            is ModelStatus.Unavailable -> {
                StatusPill("Not available", MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${model.reason} The statistical baseline is used instead.", style = MaterialTheme.typography.bodySmall)
            }
            is ModelStatus.Ready -> {
                val m = model.metadata
                StatusPill("Active · ${m.modelVersion}", RiskLow)
                Text(m.architecture, style = MaterialTheme.typography.bodySmall)
                Text(
                    "Trained on ${m.trainingData}, ${m.trainedOn}. Unusual = reconstruction error above ${"%.4f".format(m.threshold)} " +
                        "(99th percentile of normal validation days) and a meaningful increase.",
                    style = MaterialTheme.typography.bodySmall
                )
                m.evaluation?.let { e ->
                    Text(
                        "Evaluation on ${e.cases} simulated, labelled cases (not real device data): precision ${"%.2f".format(e.precision)}, " +
                            "recall ${"%.2f".format(e.recall)}, F1 ${"%.2f".format(e.f1)}, false-positive rate ${"%.1f".format(e.falsePositiveRate * 100)}% " +
                            "(statistical baseline F1 ${"%.2f".format(e.statisticalF1)}).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (e.heavyUseCases > 0) {
                        Text(
                            "Known weakness: ${e.heavyUseFalsePositives} of ${e.heavyUseCases} simulated heavy-use days were flagged, " +
                                "so a day of much heavier personal use can look unusual.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AiSecurityScreen(
    onOpenApp: (String) -> Unit,
    onOpenInvestigation: (Long) -> Unit,
    viewModel: AiSecurityViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column {
                Text("AI Security", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "AI results are inferences from recorded evidence, never direct observations.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        state.error?.let { msg ->
            item { EmptyState(Icons.Outlined.ErrorOutline, "Could not load analysis records", msg) }
        }
        item {
            SectionCard(title = "AI analysis status") {
                state.aiComponents.forEach { CapabilityRow(it, Modifier.padding(vertical = 4.dp)) }
            }
        }
        item {
            ModelCard(state.model)
        }
        item {
            SectionCard(
                title = "Behaviour profiles",
                subtitle = "Each app is compared only with its own recorded history (its last ${StatisticalBaseline.MAX_BASELINE_DAYS} " +
                    "normal days). The ML model decides when available; the statistical baseline (z-score) always runs too."
            ) {
                val established = state.profileCounts[BaselineStatus.ESTABLISHED] ?: 0
                val learning = state.profileCounts[BaselineStatus.LEARNING] ?: 0
                Text(
                    "$established established · $learning learning · ${state.scoredDays} days scored",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    "A baseline is trusted after ${StatisticalBaseline.MIN_BASELINE_DAYS} days. Days flagged as unusual are " +
                        "left out of the baseline so they cannot become the new normal.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.lastRun?.let { run ->
                    Text(
                        run.skippedReason?.let { "Last run ${TimeFormat.relative(run.ranAt)}: skipped. $it" }
                            ?: ("Last run ${TimeFormat.relative(run.ranAt)}: ${run.windowsExtracted} app-days profiled, " +
                                "${run.windowsScored} scored (${run.mlScored} by the ML model), ${run.flagged} flagged for monitored apps."),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        item {
            SectionCard(title = "Unusual days", subtitle = "Inferred from recorded data, not observed behaviour") {
                if (state.flagged.isEmpty()) {
                    EmptyState(
                        Icons.Outlined.Psychology,
                        "No unusual days",
                        if (state.scoredDays == 0) "Scores start once apps have ${StatisticalBaseline.MIN_BASELINE_DAYS} days of history."
                        else "Every scored day so far was within its app's normal range."
                    )
                } else {
                    state.flagged.forEach { item ->
                        val a = item.anomaly
                        val top = BehaviourJson.decodeEvidence(a.evidenceJson).firstOrNull()
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenApp(a.packageName) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(item.appLabel ?: a.packageName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    (top?.let { "${it.label}: ${"%.0f".format(it.value)} vs usual ${"%.0f".format(it.mean)} · " } ?: "") +
                                        "score ${"%.2f".format(a.anomalyScore)} · ${TimeFormat.relative(a.detectedAt)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            StatusPill(
                                if (a.method == AnomalyMethod.ML_LITERT) "ML model" else "Statistical",
                                RiskHigh
                            )
                        }
                    }
                }
            }
        }
        item {
            SectionCard(
                title = "Investigations",
                subtitle = "The agent gathers recorded evidence with read-only tools, then explains it. It never changes anything."
            ) {
                if (state.investigations.isEmpty()) {
                    EmptyState(
                        Icons.Outlined.TravelExplore,
                        "No investigations yet",
                        "Start one from an app's profile or an alert. New medium or higher alerts for monitored apps are " +
                            "investigated automatically after each scan."
                    )
                } else {
                    state.investigations.forEach { row ->
                        val inv = row.investigation
                        Column(
                            Modifier.fillMaxWidth().clickable { onOpenInvestigation(inv.id) }.padding(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row.appLabel ?: inv.packageName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                InvestigationStatusPill(inv.status)
                            }
                            Text(
                                "${triggerLabel(inv.triggerType)} · ${engineLabel(inv.engine)} · ${TimeFormat.relative(inv.createdAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            inv.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
    }
}

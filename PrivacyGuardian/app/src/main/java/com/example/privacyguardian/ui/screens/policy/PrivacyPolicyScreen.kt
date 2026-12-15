package com.example.privacyguardian.ui.screens.policy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.ai.privacy.PolicyComparison
import com.example.privacyguardian.ai.privacy.PolicyIntelligence
import com.example.privacyguardian.ai.privacy.Practice
import com.example.privacyguardian.ai.privacy.StoredPolicy
import com.example.privacyguardian.data.local.entities.PolicySource
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.ui.components.EmptyState
import com.example.privacyguardian.ui.components.SectionCard
import com.example.privacyguardian.ui.components.StatusPill
import com.example.privacyguardian.ui.theme.RiskHigh
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium
import com.example.privacyguardian.utils.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPolicyScreen(onBack: () -> Unit, viewModel: PrivacyPolicyViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Privacy policy") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                PolicyUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is PolicyUiState.Error -> EmptyState(Icons.Outlined.ErrorOutline, "Could not load", s.message)
                is PolicyUiState.Ready -> PolicyContent(s, busy, viewModel)
            }
        }
    }
}

@Composable
private fun PolicyContent(s: PolicyUiState.Ready, busy: String?, vm: PrivacyPolicyViewModel) {
    var replacing by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val label = s.app?.appLabel ?: vm.packageName
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column {
                Text(label, style = MaterialTheme.typography.headlineSmall)
                Text(vm.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (busy != null) item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(busy, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        val policy = s.policy
        if (policy == null || replacing) {
            item { AddPolicyCard(enabled = busy == null, onFetch = { vm.fetch(it); replacing = false }, onSave = { vm.saveText(it); replacing = false }) }
            if (policy != null) item { TextButton(onClick = { replacing = false }) { Text("Cancel") } }
        }
        if (policy != null && !replacing) {
            item { SummaryCard(policy) }
            s.comparison?.let { c -> item { ComparisonCard(c) } }
            if (policy.analysis != null) item { PracticesCard(policy) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { replacing = true }, enabled = busy == null) { Text("Replace policy") }
                    TextButton(onClick = { confirmDelete = true }, enabled = busy == null) { Text("Delete") }
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this policy?") },
            text = { Text("The stored policy text and its analysis are deleted from this phone. You can add it again later.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun AddPolicyCard(enabled: Boolean, onFetch: (String) -> Unit, onSave: (String) -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    SectionCard(
        title = "Add this app's privacy policy",
        subtitle = "Android does not give apps each other's privacy policies, so you provide it: the address shown on the " +
            "app's store page or website, or the text itself. It is stored encrypted on this phone."
    ) {
        Text("From a web address", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = url, onValueChange = { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text("https://…") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        Text(
            "Fetching opens a connection from your phone to that website only (it sees your IP address, as when you open " +
                "it in a browser). No other data is sent. This is the only time Privacy Guardian contacts a server itself.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = { onFetch(url) }, enabled = enabled && url.isNotBlank()) { Text("Fetch and analyse") }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Or paste the text", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
            label = { Text("Policy text") }
        )
        Button(onClick = { onSave(text) }, enabled = enabled && text.isNotBlank()) { Text("Analyse pasted text") }
    }
}

@Composable
private fun SummaryCard(p: StoredPolicy) {
    val e = p.entity
    SectionCard(
        title = "Summary",
        subtitle = if (p.summaryEngine == PolicyIntelligence.ENGINE_NANO) "AI summary by Gemini Nano on this device, from the analysis below."
        else "Automatic summary from keyword analysis (no language model). Not legal advice."
    ) {
        Text(e.aiSummary ?: "No summary.", style = MaterialTheme.typography.bodyMedium)
        p.summaryNote?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusPill(if (e.source == PolicySource.FETCHED_URL) "Fetched" else "Pasted by you", MaterialTheme.colorScheme.onSurfaceVariant)
            StatusPill("Added ${TimeFormat.relative(e.retrievedAt)}", MaterialTheme.colorScheme.onSurfaceVariant)
            p.meta?.let { StatusPill("${it.wordCount} words", MaterialTheme.colorScheme.onSurfaceVariant) }
            if (p.meta?.looksLikePolicy == false) StatusPill("May not be a privacy policy", RiskMedium)
            else if ((p.meta?.wordCount ?: 0) < com.example.privacyguardian.ai.privacy.PolicyAnalyzer.SHORT_POLICY_WORDS) {
                StatusPill("Short text: may be partial", RiskMedium)
            }
        }
        e.policyUrl?.let { Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        if (p.analysis == null) {
            Text(
                "The stored analysis could not be decrypted (the encryption key may have been reset). Replace the policy to analyse it again.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun ComparisonCard(c: PolicyComparison) {
    SectionCard(
        title = "The app's permissions vs the policy",
        subtitle = "For each sensitive permission the app declares: does any policy sentence mention that kind of data? " +
            "Keyword matching can miss different wording."
    ) {
        if (c.coverage.isEmpty()) {
            Text("The app declares no sensitive permission that maps to a data type.", style = MaterialTheme.typography.bodyMedium)
        }
        c.coverage.forEach { row ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(PermissionCatalog.displayName(row.permission), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${row.topic.label} · ${if (row.granted) "allowed" else "declared, not allowed"}",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (row.mentioned) StatusPill("Mentioned", RiskLow) else StatusPill("Not mentioned", if (row.granted) RiskHigh else RiskMedium)
                }
                row.evidence?.text?.takeIf { it.isNotBlank() }?.let { Quote(it) }
            }
        }
        if (c.mentionedWithoutPermission.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text(
                "The policy also mentions ${c.mentionedWithoutPermission.joinToString(", ") { it.label.lowercase() }}, which the app " +
                    "requests no permission for (it may receive such data in other ways, e.g. from you or a server).",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun PracticesCard(p: StoredPolicy) {
    val a = p.analysis ?: return
    SectionCard(
        title = "What the policy talks about",
        subtitle = "Statements found by keywords. Each shows the first matching sentence; it is what the policy says, not proof of what the app does."
    ) {
        if (a.practices.isEmpty()) Text("No statements about sharing, selling, retention, rights, children, security or transfers were found.",
            style = MaterialTheme.typography.bodyMedium)
        Practice.entries.filter { it in a.practices }.forEach { practice ->
            Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("${practice.label} · ${a.count(practice)} sentence(s)", style = MaterialTheme.typography.titleSmall)
                a.firstStatement(practice)?.let { Quote(it.text) }
            }
        }
        Text(
            "Analysis ${a.version}: ${a.sentenceCount} sentences read, ${a.statements.size} matched a keyword.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun Quote(text: String) {
    Text(
        "“" + (if (text.length > 280) text.take(280) + "…" else text) + "”",
        style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

package com.example.privacyguardian.ui.screens.reports

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.domain.report.Report
import com.example.privacyguardian.security.encryption.ReportCrypto
import com.example.privacyguardian.ui.components.SectionCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PeriodChips(selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        REPORT_PERIODS.forEach { d -> FilterChip(selected = selected == d, onClick = { onSelect(d) }, label = { Text("Last $d days") }) }
    }
}

private enum class PendingExport { SHARE, PDF, ENCRYPTED }

/** Share / PDF / encrypted export buttons with the confirmations each one needs. */
@Composable
fun ExportActions(vm: BaseReportViewModel, fileStem: String) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    var pending by rememberSaveable { mutableStateOf<PendingExport?>(null) }
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { vm.savePdf(it) }
    val encLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { vm.saveEncrypted(it) }

    SectionCard(
        title = "Export",
        subtitle = "Nothing leaves the phone unless you choose one of these. Each export is written to the audit log."
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { pending = PendingExport.ENCRYPTED }, enabled = !busy) { Text("Save encrypted") }
            OutlinedButton(onClick = { pending = PendingExport.PDF }, enabled = !busy) { Text("Save PDF") }
            OutlinedButton(onClick = { pending = PendingExport.SHARE }, enabled = !busy) { Text("Share as text") }
        }
        if (busy) CircularProgressIndicator()
        Text(
            "Encrypted files (.pgreport) use AES-256-GCM with a key derived from your password; open them with " +
                "tools/DecryptReport.java on a computer. PDFs and shared text are not encrypted.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    when (pending) {
        PendingExport.SHARE -> AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Share this report?") },
            text = { Text("The text leaves Privacy Guardian and goes to the app you pick. It contains app names, permissions, alerts and scores, and is not encrypted.") },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    vm.shareIntent()?.let { context.startActivity(it); vm.onShared() }
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
        PendingExport.PDF -> AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Save as PDF?") },
            text = { Text("The PDF is not encrypted: anyone who gets the file can read it. Use \"Save encrypted\" to protect it with a password.") },
            confirmButton = { TextButton(onClick = { pending = null; pdfLauncher.launch("$fileStem-$date.pdf") }) { Text("Choose location") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
        PendingExport.ENCRYPTED -> PasswordDialog(
            onDismiss = { pending = null },
            onConfirm = { pw ->
                pending = null
                vm.setPendingPassword(pw)
                encLauncher.launch("$fileStem-$date.pgreport")
            }
        )
        null -> Unit
    }
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onConfirm: (CharArray) -> Unit) {
    var password by remember { mutableStateOf("") } // not saveable: never written to the saved-state bundle
    var confirm by remember { mutableStateOf("") }
    val tooShort = password.length < ReportCrypto.MIN_PASSWORD
    val mismatch = confirm.isNotEmpty() && confirm != password
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Protect the report with a password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("At least ${ReportCrypto.MIN_PASSWORD} characters. It is not stored anywhere and cannot be recovered.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(confirm, { confirm = it }, label = { Text("Repeat password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), isError = mismatch, modifier = Modifier.fillMaxWidth())
                if (mismatch) Text("The passwords differ.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(password.toCharArray()); password = ""; confirm = "" }, enabled = !tooShort && confirm == password) {
                Text("Choose location")
            }
        },
        dismissButton = { TextButton(onClick = { password = ""; confirm = ""; onDismiss() }) { Text("Cancel") } }
    )
}

/** The report's sections as cards (the same content that is exported). */
fun LazyListScope.reportPreview(report: Report) {
    item {
        Column {
            Text(report.title, style = MaterialTheme.typography.titleMedium)
            Text(report.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    report.sections.forEach { s ->
        item {
            SectionCard(title = s.title) {
                s.lines.forEach { l ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(l.label, Modifier.weight(0.55f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            l.value + when (l.provenance) { DataProvenance.OBSERVED -> " · observed"; DataProvenance.INFERRED -> " · inferred"; else -> "" },
                            Modifier.weight(0.45f), style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                s.items.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                s.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
    item {
        SectionCard(title = "Not available to Privacy Guardian") {
            report.unavailable.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

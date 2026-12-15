package com.example.privacyguardian.data.export

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.domain.report.Report
import com.example.privacyguardian.domain.report.ReportRender
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.ReportCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Report export, always started by the user: a share-sheet text, a PDF, or a password-encrypted file, written
 * to a location the user picks (Storage Access Framework). Each export is recorded in the audit log (without
 * the report content).
 */
@Singleton
class ReportExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auditLogger: AuditLogger
) {
    fun shareIntent(report: Report): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, report.title)
            .putExtra(Intent.EXTRA_TEXT, ReportRender.text(report))
        return Intent.createChooser(send, "Share report")
    }

    suspend fun logShared(report: Report) = auditLogger.log(AuditActor.USER, "REPORT_SHARED_AS_TEXT", details = "kind=${report.kind}")

    suspend fun writePdf(report: Report, uri: Uri): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) { open(uri).use { renderPdf(report, it) } }
        auditLogger.log(AuditActor.USER, "REPORT_SAVED_PDF", details = "kind=${report.kind}")
    }

    /** Encrypts the JSON form of the report with a key derived from [password] (which is not stored). */
    suspend fun writeEncrypted(report: Report, password: CharArray, uri: Uri): Result<Unit> = runCatching {
        val content = withContext(Dispatchers.Default) { ReportCrypto.encrypt(ReportRender.json(report).toByteArray(Charsets.UTF_8), password) }
        withContext(Dispatchers.IO) { open(uri).use { it.write(content.toByteArray(Charsets.UTF_8)) } }
        auditLogger.log(AuditActor.USER, "REPORT_SAVED_ENCRYPTED", details = "kind=${report.kind} kdf=${ReportCrypto.availableKdf()}")
    }.also { password.fill('\u0000') }

    private fun open(uri: Uri): OutputStream =
        context.contentResolver.openOutputStream(uri, "wt") ?: error("Could not open the chosen file.")

    /** A4 pages; text wraps with StaticLayout and continues on new pages. */
    fun renderPdf(report: Report, out: OutputStream) {
        val doc = PdfDocument()
        val title = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD }
        val heading = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 12f; typeface = Typeface.DEFAULT_BOLD }
        val body = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 9f }
        val muted = TextPaint(body).apply { color = 0xFF555555.toInt() }
        val width = PAGE_W - 2 * MARGIN
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        fun finishPage() {
            page?.let { p ->
                p.canvas.drawText("Page $pageNo · ${report.title}", MARGIN, PAGE_H - 20f, muted)
                doc.finishPage(p)
            }
        }
        fun newPage() {
            finishPage()
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W.toInt(), PAGE_H.toInt(), pageNo).create())
            y = MARGIN
        }
        fun write(text: String, paint: TextPaint, gapAfter: Float = 3f) {
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            if (page == null || y + layout.height > PAGE_H - MARGIN) newPage()
            val c = page!!.canvas
            c.save(); c.translate(MARGIN, y); layout.draw(c); c.restore()
            y += layout.height + gapAfter
        }

        newPage()
        write(report.title, title, 4f)
        write(report.subtitle, body)
        write(
            "Generated ${SimpleDateFormat("yyyy-MM-dd HH:mm z", Locale.US).format(Date(report.generatedAt))} by ${report.generator}. " +
                "Built only from records stored on the phone. [observed] = read from Android; [inferred] = result of analysis.",
            muted, 10f
        )
        for (s in report.sections) {
            write(s.title, heading, 4f)
            s.lines.forEach { l ->
                val tag = when (l.provenance) { DataProvenance.OBSERVED -> " [observed]"; DataProvenance.INFERRED -> " [inferred]"; else -> "" }
                write("${l.label}: ${l.value}$tag", body, 1f)
            }
            s.items.forEach { write("• $it", body, 1f) }
            s.note?.let { write(it, muted, 1f) }
            y += 8f
        }
        write("Not available to Privacy Guardian", heading, 4f)
        report.unavailable.forEach { write("• $it", body, 1f) }
        finishPage()
        doc.writeTo(out)
        doc.close()
    }

    private companion object {
        const val PAGE_W = 595f
        const val PAGE_H = 842f
        const val MARGIN = 40f
    }
}

package com.example.privacyguardian.ui.screens.reports

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.BuildConfig
import com.example.privacyguardian.data.export.ReportExporter
import com.example.privacyguardian.data.local.dao.RiskWithApp
import com.example.privacyguardian.data.repository.AnalysisRepository
import com.example.privacyguardian.data.repository.ReportRepository
import com.example.privacyguardian.domain.report.Report
import com.example.privacyguardian.domain.report.ReportBuilder
import com.example.privacyguardian.ui.navigation.AppReportDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

sealed interface ReportState {
    data object Loading : ReportState
    data class Ready(val report: Report) : ReportState
    data class Error(val message: String) : ReportState
}

/** Report periods offered in the UI. */
val REPORT_PERIODS = listOf(7, 30, 90)

/** Building, previewing and exporting a report; subclasses decide what the report is about. */
abstract class BaseReportViewModel(private val exporter: ReportExporter) : ViewModel() {

    private val _state = MutableStateFlow<ReportState>(ReportState.Loading)
    val state: StateFlow<ReportState> = _state.asStateFlow()

    private val _periodDays = MutableStateFlow(30)
    val periodDays: StateFlow<Int> = _periodDays.asStateFlow()

    protected val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Password chosen in the dialog, held only until the file location is picked. */
    private var pendingPassword: CharArray? = null

    protected val builder = ReportBuilder(generator = "Privacy Guardian ${BuildConfig.VERSION_NAME}")

    protected abstract suspend fun build(from: Long, to: Long, now: Long): Report?

    fun setPeriod(days: Int) {
        _periodDays.value = days
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val from = now - TimeUnit.DAYS.toMillis(_periodDays.value.toLong())
            _state.value = runCatching { build(from, now, now) }.fold(
                onSuccess = { r -> if (r == null) ReportState.Error("No records for this report.") else ReportState.Ready(r) },
                onFailure = { ReportState.Error(it.message ?: "Could not build the report") }
            )
        }
    }

    private fun current(): Report? = (state.value as? ReportState.Ready)?.report

    fun shareIntent(): Intent? = current()?.let { exporter.shareIntent(it) }

    fun onShared() {
        current()?.let { r -> viewModelScope.launch { exporter.logShared(r) } }
    }

    fun savePdf(uri: Uri?) {
        val r = current() ?: return
        if (uri == null) return
        run { exporter.writePdf(r, uri).fold({ "PDF saved." }, { "Could not save the PDF: ${it.message}" }) }
    }

    fun setPendingPassword(password: CharArray) {
        pendingPassword?.fill('\u0000')
        pendingPassword = password
    }

    fun saveEncrypted(uri: Uri?) {
        val r = current()
        val password = pendingPassword
        pendingPassword = null
        if (r == null || password == null) return
        if (uri == null) {
            password.fill('\u0000'); return
        }
        run { exporter.writeEncrypted(r, password, uri).fold({ "Encrypted report saved. Keep the password: it cannot be recovered." }, { "Could not save: ${it.message}" }) }
    }

    private fun run(block: suspend () -> String) {
        viewModelScope.launch {
            _busy.value = true
            _messages.tryEmit(block())
            _busy.value = false
        }
    }

    override fun onCleared() {
        pendingPassword?.fill('\u0000')
        super.onCleared()
    }
}

@HiltViewModel
class ReportsViewModel @Inject constructor(
    private val repository: ReportRepository,
    analysisRepository: AnalysisRepository,
    exporter: ReportExporter
) : BaseReportViewModel(exporter) {

    /** Highest-risk apps, as shortcuts to per-app reports. */
    val topApps: StateFlow<List<RiskWithApp>> = analysisRepository.observeTopRisks(5)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    override suspend fun build(from: Long, to: Long, now: Long): Report =
        builder.device(repository.deviceData(from, to), from, to, now)
}

@HiltViewModel
class AppReportViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: ReportRepository,
    exporter: ReportExporter
) : BaseReportViewModel(exporter) {

    val packageName: String = checkNotNull(savedStateHandle[AppReportDestination.ARG_PACKAGE])

    private val _includeDestinations = MutableStateFlow(false)
    /** Network destinations can reveal browsing, so they are left out unless the user includes them. */
    val includeDestinations: StateFlow<Boolean> = _includeDestinations.asStateFlow()

    fun setIncludeDestinations(include: Boolean) {
        _includeDestinations.value = include
        refresh()
    }

    override suspend fun build(from: Long, to: Long, now: Long): Report? =
        repository.appData(packageName, from, to, now)?.let { builder.app(it, from, to, now, _includeDestinations.value) }
}

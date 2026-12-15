package com.example.privacyguardian.ui.screens.policy

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.ai.privacy.DeclaredPermission
import com.example.privacyguardian.ai.privacy.PolicyAnalyzer
import com.example.privacyguardian.ai.privacy.PolicyComparison
import com.example.privacyguardian.ai.privacy.PolicyIntelligence
import com.example.privacyguardian.ai.privacy.StoredPolicy
import com.example.privacyguardian.data.local.entities.ApplicationEntity
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.ui.navigation.PrivacyPolicyDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface PolicyUiState {
    data object Loading : PolicyUiState
    data class Error(val message: String) : PolicyUiState
    data class Ready(
        val app: ApplicationEntity?,
        val policy: StoredPolicy?,
        /** Permissions vs policy; null when no policy is stored. */
        val comparison: PolicyComparison?
    ) : PolicyUiState
}

@HiltViewModel
class PrivacyPolicyViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    applicationRepository: ApplicationRepository,
    private val intelligence: PolicyIntelligence
) : ViewModel() {

    val packageName: String = checkNotNull(savedStateHandle[PrivacyPolicyDestination.ARG_PACKAGE])

    private val _busy = MutableStateFlow<String?>(null)
    /** Non-null while fetching or analysing, with what is happening. */
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val uiState: StateFlow<PolicyUiState> = combine(
        applicationRepository.observeApp(packageName),
        intelligence.observe(packageName),
        applicationRepository.observePermissionsWithInfo(packageName)
    ) { app, policy, permissions ->
        val declared = permissions.filter { it.permission.isDeclared && it.permission.isApplicable }.map {
            val dangerous = it.isDangerous == true
            DeclaredPermission(
                it.permission.permissionName, it.permission.isGranted && dangerous,
                PermissionCatalog.category(it.permission.permissionName),
                PermissionCatalog.sensitivity(it.permission.permissionName, dangerous)
            )
        }
        val comparison = policy?.let {
            PolicyAnalyzer.compare(it.analysis, it.analysis?.topics ?: it.meta?.topics.orEmpty(), declared)
        }
        PolicyUiState.Ready(app, policy, comparison) as PolicyUiState
    }
        .catch { emit(PolicyUiState.Error(it.message ?: "Could not load the policy")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PolicyUiState.Loading)

    fun saveText(text: String) = run("Analysing the policy…") { intelligence.saveFromText(packageName, text) }

    /** Fetches only the address the user typed, when they tap Fetch. */
    fun fetch(url: String) = run("Fetching the page…") { intelligence.saveFromUrl(packageName, url) }

    fun delete() = run("Deleting…") { intelligence.delete(packageName) }

    private fun run(label: String, block: suspend () -> Result<Unit>) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = label
            block().onFailure { _messages.tryEmit(it.message ?: "Something went wrong") }
            _busy.value = null
        }
    }
}

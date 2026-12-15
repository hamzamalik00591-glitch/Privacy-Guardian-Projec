package com.example.privacyguardian.ui.screens.permissions

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.privacyguardian.data.local.dao.CategoryApp
import com.example.privacyguardian.data.local.entities.PermissionCategory
import com.example.privacyguardian.data.repository.ApplicationRepository
import com.example.privacyguardian.monitoring.work.ScanScheduler
import com.example.privacyguardian.ui.navigation.PermissionCategoryDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class PermissionCategoryUiState(
    val category: PermissionCategory?,
    val isLoading: Boolean = true,
    val includeSystem: Boolean = false,
    val granted: List<CategoryApp> = emptyList(),
    val declaredOnly: List<CategoryApp> = emptyList(),
    val hiddenSystemApps: Int = 0,
    val error: String? = null
)

@HiltViewModel
class PermissionCategoryViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    repository: ApplicationRepository,
    private val scanScheduler: ScanScheduler
) : ViewModel() {

    /** Null if the route argument is not a known category (e.g. from an outdated link). */
    val category: PermissionCategory? = savedStateHandle.get<String>(PermissionCategoryDestination.ARG_CATEGORY)
        ?.let { arg -> PermissionCategory.entries.firstOrNull { it.name == arg } }

    private val includeSystem = MutableStateFlow(false)

    val uiState: StateFlow<PermissionCategoryUiState> = combine(
        category?.let { repository.observeAppsInCategory(it) } ?: flowOf(emptyList()),
        includeSystem
    ) { apps, withSystem ->
        val visible = if (withSystem) apps else apps.filterNot { it.isSystemApp }
        PermissionCategoryUiState(
            category = category,
            isLoading = false,
            includeSystem = withSystem,
            granted = visible.filter { it.granted },
            declaredOnly = visible.filterNot { it.granted },
            hiddenSystemApps = if (withSystem) 0 else apps.count { it.isSystemApp }
        )
    }
        .catch { emit(PermissionCategoryUiState(category, isLoading = false, error = it.message ?: "Could not load")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PermissionCategoryUiState(category))

    fun setIncludeSystem(value: Boolean) { includeSystem.value = value }

    /** Re-reads grant state when the screen becomes visible (throttled). */
    fun refresh() = scanScheduler.requestRefresh()
}

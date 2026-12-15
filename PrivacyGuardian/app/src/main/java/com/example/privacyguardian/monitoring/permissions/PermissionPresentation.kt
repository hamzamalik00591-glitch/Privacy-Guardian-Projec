package com.example.privacyguardian.monitoring.permissions

import com.example.privacyguardian.data.local.dao.AppPermissionWithInfo
import com.example.privacyguardian.monitoring.usage.AppOpsCatalog
import com.example.privacyguardian.monitoring.usage.OpAccess

/** What the UI can truthfully say about one permission's state. */
enum class PermissionState {
    /** Android's grant flag is set: the app is allowed to use it. Not evidence of use. */
    GRANTED,
    NOT_GRANTED,
    /** Special access whose AppOps mode has not been read (AppOps monitoring off or op not checkable). */
    SPECIAL_ACCESS,
    /** Special access turned on, from the observed AppOps mode. */
    SPECIAL_ACCESS_ON,
    /** Special access turned off, from the observed AppOps mode. */
    SPECIAL_ACCESS_OFF,
    NOT_APPLICABLE,
    NO_LONGER_DECLARED
}

data class PermissionRowUi(
    val name: String,
    val displayName: String,
    val categoryLabel: String,
    val categoryDescription: String,
    val sensitivity: Sensitivity,
    val state: PermissionState,
    /** Why the permission has no effect, when state is NOT_APPLICABLE. */
    val reason: String?,
    /** Extra fact from the AppOps mode, e.g. "Only while the app is in use". */
    val modeNote: String? = null
)

data class PermissionGroupsUi(
    val sensitive: List<PermissionRowUi>,
    val other: List<PermissionRowUi>,
    val noLongerDeclared: List<PermissionRowUi>
) {
    val sensitiveGranted: Int get() = sensitive.count { it.state == PermissionState.GRANTED || it.state == PermissionState.SPECIAL_ACCESS_ON }
    val isEmpty: Boolean get() = sensitive.isEmpty() && other.isEmpty() && noLongerDeclared.isEmpty()
}

/** Pure mapping from stored rows to display rows; unit tested. */
object PermissionPresentation {

    /** @param opModes permissionName -> latest observed AppOps mode (empty if none was read). */
    fun group(
        rows: List<AppPermissionWithInfo>,
        deviceSdk: Int,
        targetSdk: Int,
        opModes: Map<String, Int> = emptyMap()
    ): PermissionGroupsUi {
        val mapped = rows.map { toRow(it, deviceSdk, targetSdk, opModes[it.permission.permissionName]) }
        val order = compareByDescending<PermissionRowUi> { it.sensitivity }
            .thenBy { it.state.ordinal }
            .thenBy { it.displayName.lowercase() }
        return PermissionGroupsUi(
            sensitive = mapped.filter { it.state != PermissionState.NO_LONGER_DECLARED && it.sensitivity >= Sensitivity.LOW }.sortedWith(order),
            other = mapped.filter { it.state != PermissionState.NO_LONGER_DECLARED && it.sensitivity == Sensitivity.NONE }
                .sortedBy { it.displayName.lowercase() },
            noLongerDeclared = mapped.filter { it.state == PermissionState.NO_LONGER_DECLARED }.sortedWith(order)
        )
    }

    fun toRow(row: AppPermissionWithInfo, deviceSdk: Int, targetSdk: Int, opMode: Int? = null): PermissionRowUi {
        val p = row.permission
        val defined = row.protectionLevel != null && row.protectionLevel != PermissionAnalyzer.UNDEFINED_PROTECTION
        val category = row.category ?: PermissionCatalog.category(p.permissionName)
        val reason = PermissionCatalog.notApplicableReason(p.permissionName, defined, deviceSdk, targetSdk)
        val access = opMode?.let { AppOpsCatalog.access(it, p.isGranted) }
        val state = when {
            !p.isDeclared -> PermissionState.NO_LONGER_DECLARED
            !p.isApplicable -> PermissionState.NOT_APPLICABLE
            PermissionCatalog.isSpecialAccess(p.permissionName) -> when (access) {
                null -> PermissionState.SPECIAL_ACCESS
                OpAccess.DENIED -> PermissionState.SPECIAL_ACCESS_OFF
                else -> PermissionState.SPECIAL_ACCESS_ON
            }
            // A runtime permission whose AppOps mode is "ignored" is effectively off even if the flag is set.
            p.isGranted && access == OpAccess.DENIED && opMode != AppOpsCatalog.MODE_DEFAULT -> PermissionState.NOT_GRANTED
            p.isGranted -> PermissionState.GRANTED
            else -> PermissionState.NOT_GRANTED
        }
        val modeNote = when {
            opMode == null || state == PermissionState.NO_LONGER_DECLARED || state == PermissionState.NOT_APPLICABLE -> null
            state == PermissionState.NOT_GRANTED && p.isGranted ->
                "The grant flag is set, but the AppOps mode is \"${AppOpsCatalog.modeLabel(opMode)}\", so access is blocked."
            state == PermissionState.GRANTED && access == OpAccess.WHILE_IN_USE -> "Only while the app is in use (AppOps mode)."
            state == PermissionState.GRANTED && access == OpAccess.ALLOWED && opMode == AppOpsCatalog.MODE_ALLOWED ->
                "AppOps mode: allowed."
            else -> null
        }
        return PermissionRowUi(
            name = p.permissionName,
            displayName = PermissionCatalog.displayName(p.permissionName, row.label),
            categoryLabel = PermissionCatalog.categoryLabel(category),
            categoryDescription = PermissionCatalog.categoryDescription(category),
            sensitivity = PermissionCatalog.sensitivity(p.permissionName, row.isDangerous == true),
            state = state,
            reason = if (state == PermissionState.NOT_APPLICABLE) reason ?: "Not applicable on this device." else null,
            modeNote = modeNote
        )
    }
}

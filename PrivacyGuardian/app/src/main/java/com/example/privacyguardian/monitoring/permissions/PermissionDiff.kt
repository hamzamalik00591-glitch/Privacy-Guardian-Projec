package com.example.privacyguardian.monitoring.permissions

import com.example.privacyguardian.data.local.entities.AppPermissionEntity
import com.example.privacyguardian.data.local.entities.PermissionChangeType

/** The current state of one declared permission, ready to compare. */
data class ObservedPermission(
    val name: String,
    val granted: Boolean,
    val applicable: Boolean,
    val flags: Int,
    /** Grant state of special-access permissions is not readable from the manifest flags. */
    val specialAccess: Boolean
)

data class PermissionDelta(
    val name: String,
    val type: PermissionChangeType,
    val previousDeclared: Boolean?,
    val newDeclared: Boolean,
    val previousGranted: Boolean?,
    val newGranted: Boolean
)

/** Result for one app: rows that are new (id = 0) or changed, and the changes to record. */
data class PermissionDiffResult(val rows: List<AppPermissionEntity>, val deltas: List<PermissionDelta>)

/**
 * Pure comparison of an app's stored permission rows with what Android reports now.
 * No Android or database code, so it is unit tested directly.
 */
object PermissionDiff {

    /**
     * @param recordChanges false for an app's first permission scan: rows are stored, no history is produced.
     */
    fun compute(
        packageName: String,
        prior: List<AppPermissionEntity>,
        observed: List<ObservedPermission>,
        recordChanges: Boolean,
        now: Long
    ): PermissionDiffResult {
        val priorByName = prior.associateBy { it.permissionName }
        val observedNames = HashSet<String>(observed.size)
        val rows = ArrayList<AppPermissionEntity>(observed.size + 4)
        val deltas = ArrayList<PermissionDelta>()

        for (obs in observed) {
            if (!observedNames.add(obs.name)) continue
            val old = priorByName[obs.name]
            val change: PermissionDelta? = when {
                old == null || !old.isDeclared -> PermissionDelta(
                    obs.name, PermissionChangeType.NEWLY_DECLARED,
                    previousDeclared = old?.isDeclared ?: false, newDeclared = true,
                    previousGranted = old?.isGranted, newGranted = obs.granted
                )
                old.isApplicable != obs.applicable -> PermissionDelta(
                    obs.name,
                    if (obs.applicable) PermissionChangeType.BECAME_APPLICABLE else PermissionChangeType.BECAME_NOT_APPLICABLE,
                    previousDeclared = true, newDeclared = true, previousGranted = old.isGranted, newGranted = obs.granted
                )
                // Grant changes of special-access permissions are not meaningful (see ObservedPermission).
                !obs.specialAccess && obs.applicable && old.isGranted != obs.granted -> PermissionDelta(
                    obs.name,
                    if (obs.granted) PermissionChangeType.GRANTED else PermissionChangeType.REVOKED,
                    previousDeclared = true, newDeclared = true, previousGranted = old.isGranted, newGranted = obs.granted
                )
                else -> null
            }
            if (change != null && recordChanges) deltas += change
            val stateChanged = old == null || old.isDeclared.not() || old.isGranted != obs.granted ||
                old.isApplicable != obs.applicable || old.requestFlags != obs.flags
            // Unchanged rows are not rewritten; their lastObservedAt is refreshed in one statement by the caller.
            if (!stateChanged) continue
            rows += AppPermissionEntity(
                id = old?.id ?: 0, // keep the row id so @Upsert updates instead of inserting
                packageName = packageName,
                permissionName = obs.name,
                isDeclared = true,
                isGranted = obs.granted,
                isApplicable = obs.applicable,
                requestFlags = obs.flags,
                firstObservedAt = old?.firstObservedAt ?: now,
                lastObservedAt = now,
                lastChangedAt = now
            )
        }

        for (old in prior) {
            if (old.isDeclared && old.permissionName !in observedNames) {
                if (recordChanges) {
                    deltas += PermissionDelta(
                        old.permissionName, PermissionChangeType.DECLARATION_REMOVED,
                        previousDeclared = true, newDeclared = false, previousGranted = old.isGranted, newGranted = false
                    )
                }
                // Kept (not deleted) so the profile can show "no longer declared".
                rows += old.copy(isDeclared = false, isGranted = false, lastChangedAt = now)
            }
        }
        return PermissionDiffResult(rows, deltas)
    }
}

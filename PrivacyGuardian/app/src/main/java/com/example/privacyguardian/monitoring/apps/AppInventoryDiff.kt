package com.example.privacyguardian.monitoring.apps

import com.example.privacyguardian.data.local.entities.ApplicationEntity

/** What happened to one package between the stored inventory and the current scan. */
sealed interface AppChange {
    val packageName: String

    /** Present on the very first scan. Recorded as a baseline; never alerted. */
    data class FirstSeen(val app: InstalledAppSnapshot) : AppChange {
        override val packageName get() = app.packageName
    }

    /**
     * Installed after the baseline. [previous] is set when the package was known before
     * (it was removed and installed again), so its history continues.
     */
    data class Installed(val app: InstalledAppSnapshot, val previous: ApplicationEntity?) : AppChange {
        override val packageName get() = app.packageName
        val isReinstall: Boolean get() = previous != null
    }

    /** Same install, new version code or new update time (includes downgrades and same-version reinstalls). */
    data class Updated(val app: InstalledAppSnapshot, val previous: ApplicationEntity) : AppChange {
        override val packageName get() = app.packageName
        val isDowngrade: Boolean get() = app.versionCode < previous.versionCode
    }

    /** Was installed at the last scan, is not visible now. */
    data class Removed(val previous: ApplicationEntity) : AppChange {
        override val packageName get() = previous.packageName
    }

    /** No install-level change; label or installer details may still be refreshed. */
    data class Unchanged(val app: InstalledAppSnapshot, val previous: ApplicationEntity) : AppChange {
        override val packageName get() = app.packageName
    }
}

/**
 * Pure comparison of the stored inventory with a fresh PackageManager snapshot.
 * Contains no Android or database code so it can be unit tested directly.
 */
object AppInventoryDiff {

    /**
     * @param stored every package ever recorded (installed and removed).
     * @param current the packages visible right now.
     * @param isBaseline true for the first ever scan: everything is FirstSeen, nothing is "new".
     */
    fun compute(
        stored: List<ApplicationEntity>,
        current: List<InstalledAppSnapshot>,
        isBaseline: Boolean
    ): List<AppChange> {
        val storedByPackage = stored.associateBy { it.packageName }
        val currentPackages = HashSet<String>(current.size)
        val changes = ArrayList<AppChange>(current.size + 8)

        for (app in current) {
            if (!currentPackages.add(app.packageName)) continue // PackageManager never duplicates; guard anyway.
            val previous = storedByPackage[app.packageName]
            changes += when {
                previous == null && isBaseline -> AppChange.FirstSeen(app)
                previous == null -> AppChange.Installed(app, previous = null)
                !previous.isInstalled -> AppChange.Installed(app, previous)
                // A different first-install time means the app was removed and installed again between scans.
                app.firstInstallTime != previous.firstInstallTime -> AppChange.Installed(app, previous)
                app.versionCode != previous.versionCode || app.lastUpdateTime != previous.lastUpdateTime ->
                    AppChange.Updated(app, previous)
                else -> AppChange.Unchanged(app, previous)
            }
        }

        for (previous in stored) {
            if (previous.isInstalled && previous.packageName !in currentPackages) {
                changes += AppChange.Removed(previous)
            }
        }
        return changes
    }
}

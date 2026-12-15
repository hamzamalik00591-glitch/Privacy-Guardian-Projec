package com.example.privacyguardian.ui.navigation

import android.content.Context
import android.content.Intent
import com.example.privacyguardian.MainActivity

/**
 * Intents that open a specific screen. MainActivity is exported (it is the launcher), so any app can
 * send it this intent: the package name is validated and the only effect is showing that app's
 * profile, which is read-only until the user acts.
 */
object DeepLinks {
    const val ACTION_OPEN_APP = "com.example.privacyguardian.action.OPEN_APP"
    const val EXTRA_PACKAGE = "com.example.privacyguardian.extra.PACKAGE"

    // Android package names: segments of letters, digits and underscores separated by dots.
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun openApp(context: Context, packageName: String): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_APP)
            .putExtra(EXTRA_PACKAGE, packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Returns a valid package name from [intent], or null if the intent is not an open-app link. */
    fun packageFrom(intent: Intent?): String? {
        if (intent?.action != ACTION_OPEN_APP) return null
        val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: return null
        return pkg.takeIf { isValidPackageName(it) }
    }

    fun isValidPackageName(value: String): Boolean = value.length <= 255 && PACKAGE_NAME.matches(value)
}

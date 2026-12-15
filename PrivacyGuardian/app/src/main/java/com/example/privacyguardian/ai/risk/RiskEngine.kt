package com.example.privacyguardian.ai.risk

import com.example.privacyguardian.data.local.entities.AnomalyMethod
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.monitoring.permissions.PermissionCatalog
import com.example.privacyguardian.monitoring.permissions.Sensitivity

/** One reason that adds points to an app's risk score. */
data class RiskFactor(
    /** Stable identifier, e.g. "HIGH_SENSITIVITY_GRANTED". */
    val id: String,
    val title: String,
    val points: Int,
    /** Plain-language explanation of why this matters, with the concrete values. */
    val reason: String,
    /** Where the evidence came from (PackageManager, AppOps, UsageStats, behaviour analysis). */
    val evidenceSource: String,
    /** OBSERVED for facts read from Android, INFERRED for analysis results. */
    val provenance: DataProvenance
)

/** A factor that could not be assessed (e.g. network data while the VPN module does not exist). */
data class UnassessedFactor(val id: String, val title: String, val reason: String)

data class RiskResult(
    val score: Int,
    val category: RiskCategory,
    val factors: List<RiskFactor>,
    val unassessed: List<UnassessedFactor>,
    /** Points from deterministic rules (0..100 before the total is capped). */
    val ruleScore: Int,
    /** Points from the ML anomaly model (0..30); null when no ML result was available. */
    val mlContribution: Int?
) {
    /** Changes when anything relevant changes; used to avoid storing identical assessments repeatedly. */
    val signature: String get() = "$score|" + factors.joinToString(",") { "${it.id}:${it.points}" }
}

/** The latest decisive behaviour result (ML when it ran, otherwise statistical) for one app. */
data class BehaviourSignal(
    val method: AnomalyMethod,
    val score: Float,
    val flagged: Boolean,
    val ageDays: Int,
    val modelVersion: String
)

/** Everything the engine needs for one app. All values come from stored records. */
data class RiskInputs(
    val isSystemApp: Boolean,
    val targetSdk: Int,
    val installerPackage: String?,
    /** Declared, granted and applicable runtime permissions (names). */
    val grantedRuntime: List<String>,
    /** Special-access permissions whose AppOps state is "on". */
    val specialAccessOn: List<String>,
    /** Sensitive permissions newly declared in the last 30 days. */
    val recentlyDeclared: List<String>,
    /** Sensitive permissions that became granted in the last 30 days. */
    val recentlyGranted: List<String>,
    /** Days since last use; null when usage is unknown (no Usage Access). */
    val inactiveDays: Int?,
    val inactivityThresholdDays: Int,
    /** Yesterday's foreground-service and on-screen minutes; null when unknown. */
    val backgroundMinutes: Float?,
    val foregroundMinutes: Float?,
    val behaviour: BehaviourSignal?,
    /** Yesterday's exactly attributed traffic; null unless the network monitor covered all of yesterday. */
    val networkYesterday: NetworkDay?
)

/** One app's connections on one fully monitored day. */
data class NetworkDay(val connections: Int, val destinations: Int, val bytesOut: Long)

/**
 * Deterministic, explainable risk scoring ("rules-v2": rules-v1 plus the network factor of Phase 9).
 * Pure: no Android or database code.
 *
 * Score = min(100, rule points + ML points). Rule points come from facts with stated reasons.
 * ML points are bounded to [MAX_ML_POINTS], so an app can never be rated above Medium by the model alone.
 * Categories: 0-24 Low, 25-49 Medium, 50-74 High, 75-100 Critical (RiskCategory.fromScore).
 */
object RiskEngine {
    const val ENGINE_VERSION = "rules-v2"
    const val MAX_ML_POINTS = 30
    /** 5 MB sent in a day with under 5 minutes on screen. */
    const val NETWORK_WITHOUT_USE_BYTES = 5L * 1_048_576

    private const val P = "android.permission."
    private val APP_STORES = setOf(
        "com.android.vending", "com.amazon.venezia", "com.sec.android.app.samsungapps", "com.huawei.appmarket",
        "com.xiaomi.market", "com.xiaomi.mipicks", "com.heytap.market", "com.oppo.market", "com.bbk.appstore",
        "com.vivo.appstore", "org.fdroid.fdroid"
    )
    /** Installers that mean "installed from a file or over USB", not from a store. */
    private val SIDELOAD_INSTALLERS = setOf(
        "com.google.android.packageinstaller", "com.android.packageinstaller", "com.android.shell"
    )
    private val SPECIAL_POINTS = mapOf(
        P + "SYSTEM_ALERT_WINDOW" to 12, P + "MANAGE_EXTERNAL_STORAGE" to 12,
        P + "PACKAGE_USAGE_STATS" to 8, P + "WRITE_SETTINGS" to 6
    )

    fun assess(input: RiskInputs): RiskResult {
        val factors = ArrayList<RiskFactor>()
        val unassessed = ArrayList<UnassessedFactor>()
        fun names(list: List<String>) = list.map { PermissionCatalog.displayName(it) }.distinct()

        // 1-2. Granted sensitive runtime permissions.
        val high = input.grantedRuntime.filter { PermissionCatalog.sensitivity(it, true) == Sensitivity.HIGH && !PermissionCatalog.isSpecialAccess(it) }
        if (high.isNotEmpty()) factors += RiskFactor(
            "HIGH_SENSITIVITY_GRANTED", "Highly sensitive permissions allowed",
            minOf(25, 10 * high.size),
            "Android allows ${names(high).joinToString()}. These give access to messages, call history or location at any time.",
            "PackageManager", DataProvenance.OBSERVED
        )
        val medium = input.grantedRuntime.filter { PermissionCatalog.sensitivity(it, true) == Sensitivity.MEDIUM && !PermissionCatalog.isSpecialAccess(it) }
        if (medium.isNotEmpty()) factors += RiskFactor(
            "SENSITIVE_GRANTED", "Sensitive permissions allowed",
            minOf(16, 4 * medium.size),
            "Android allows ${names(medium).joinToString()}.",
            "PackageManager", DataProvenance.OBSERVED
        )

        // 3. Special access turned on.
        val special = input.specialAccessOn.filter { it in SPECIAL_POINTS }
        if (special.isNotEmpty()) factors += RiskFactor(
            "SPECIAL_ACCESS_ON", "Special access turned on",
            minOf(25, special.sumOf { SPECIAL_POINTS.getValue(it) }),
            "${names(special).joinToString()} ${if (special.size == 1) "is" else "are"} turned on in Android settings.",
            "AppOps (mode)", DataProvenance.OBSERVED
        )

        // 4-5. Recent permission changes.
        if (input.recentlyDeclared.isNotEmpty()) factors += RiskFactor(
            "NEW_SENSITIVE_PERMISSION", "New sensitive permissions in the last 30 days",
            minOf(16, 8 * input.recentlyDeclared.distinct().size),
            "Newly requested after an update: ${names(input.recentlyDeclared).joinToString()}.",
            "Permission history", DataProvenance.OBSERVED
        )
        if (input.recentlyGranted.isNotEmpty()) factors += RiskFactor(
            "RECENTLY_GRANTED", "Sensitive permissions granted recently",
            minOf(8, 4 * input.recentlyGranted.distinct().size),
            "Granted in the last 30 days: ${names(input.recentlyGranted).joinToString()}.",
            "Permission history", DataProvenance.OBSERVED
        )

        // 6. Inactive but still holding sensitive access.
        val sensitiveHeld = high + medium
        when {
            input.inactiveDays == null -> unassessed += UnassessedFactor(
                "INACTIVE_WITH_ACCESS", "Unused app with access", "Needs Usage Access to know when the app was last used."
            )
            input.inactiveDays >= input.inactivityThresholdDays && sensitiveHeld.isNotEmpty() -> factors += RiskFactor(
                "INACTIVE_WITH_ACCESS", "Unused but keeps sensitive access", 10,
                "Not used for ${input.inactiveDays}+ days (threshold ${input.inactivityThresholdDays}) while still allowed " +
                    "${names(sensitiveHeld).take(3).joinToString()}.",
                "UsageStats", DataProvenance.OBSERVED
            )
        }

        // 7. Installed outside an app store (user apps only: system apps come with the device).
        if (!input.isSystemApp) {
            val installer = input.installerPackage
            when {
                installer == null -> factors += RiskFactor(
                    "UNKNOWN_SOURCE", "Install source not recorded", 6,
                    "Android has no record of which app installed it, which usually means it was installed from a file or over USB.",
                    "PackageManager", DataProvenance.OBSERVED
                )
                installer in SIDELOAD_INSTALLERS -> factors += RiskFactor(
                    "SIDELOADED", "Installed outside an app store", 6,
                    "Installed by $installer (from a file or over USB), so no store review applied.",
                    "PackageManager", DataProvenance.OBSERVED
                )
                installer !in APP_STORES -> Unit // Another installer (e.g. a work-profile tool): no points, no claim.
            }
        }

        // 8. Old target SDK: newer privacy protections may not apply.
        when {
            input.targetSdk < 23 -> factors += RiskFactor(
                "LEGACY_TARGET_SDK", "Targets Android 5 or older", 15,
                "Target SDK ${input.targetSdk}: runtime permission prompts were introduced in Android 6, so older apps are " +
                    "treated as having requested everything at install.",
                "PackageManager", DataProvenance.OBSERVED
            )
            input.targetSdk < 29 -> factors += RiskFactor(
                "OLD_TARGET_SDK", "Targets an old Android version", 6,
                "Target SDK ${input.targetSdk}: protections such as scoped storage and background-location limits may not apply.",
                "PackageManager", DataProvenance.OBSERVED
            )
        }

        // 9. Background work with almost no on-screen use.
        val bg = input.backgroundMinutes
        val fg = input.foregroundMinutes
        if (bg != null && fg != null && bg >= 60f && fg < 5f) factors += RiskFactor(
            "BACKGROUND_WITHOUT_USE", "Works in the background without being used",
            8,
            "Yesterday: ${bg.toInt()} min of foreground-service work and ${fg.toInt()} min on screen.",
            "UsageStats", DataProvenance.OBSERVED
        )

        // 10. Behaviour: ML points (bounded) or a statistical rule factor.
        var mlPoints: Int? = null
        val b = input.behaviour
        if (b != null && b.ageDays <= 7) {
            if (b.method == AnomalyMethod.ML_LITERT) {
                mlPoints = mlPoints(b)
                if (mlPoints > 0) factors += RiskFactor(
                    "ML_ANOMALY", if (b.flagged) "Unusual activity (ML model)" else "Slightly unusual activity (ML model)",
                    mlPoints,
                    "On-device model ${b.modelVersion} scored the latest day ${"%.2f".format(b.score)} (0.5 = threshold). " +
                        "The model was trained on simulated data; this is an inference, not an observation.",
                    "Behaviour analysis (LiteRT)", DataProvenance.INFERRED
                )
            } else if (b.flagged) {
                factors += RiskFactor(
                    "STATISTICAL_ANOMALY", "Unusual activity (statistical baseline)", 10,
                    "The latest day was far above this app's own baseline (z-score).",
                    "Behaviour analysis (statistical)", DataProvenance.INFERRED
                )
            }
        }

        // 11. Network: data sent while the app was hardly used (needs a fully monitored day).
        val net = input.networkYesterday
        if (net == null) {
            unassessed += UnassessedFactor(
                "NETWORK", "Network behaviour",
                "Network monitoring did not cover all of yesterday, so connections and data sent are not part of the score."
            )
        } else if (fg != null && fg < 5f && net.bytesOut >= NETWORK_WITHOUT_USE_BYTES) {
            factors += RiskFactor(
                "NETWORK_WITHOUT_USE", "Sends data without being used", 8,
                "Yesterday: ${net.bytesOut / 1_048_576} MB sent over ${net.connections} connections to ${net.destinations} " +
                    "destinations, with ${fg.toInt()} min on screen. Only metadata was recorded; the content is unknown.",
                "Local VPN (metadata)", DataProvenance.OBSERVED
            )
        }

        val ruleScore = factors.filter { it.id != "ML_ANOMALY" }.sumOf { it.points }
        val score = (ruleScore + (mlPoints ?: 0)).coerceIn(0, 100)
        return RiskResult(
            score = score,
            category = RiskCategory.fromScore(score),
            factors = factors.sortedByDescending { it.points },
            unassessed = unassessed,
            ruleScore = ruleScore,
            mlContribution = mlPoints
        )
    }

    /**
     * ML points from the anomaly score (0.5 = model threshold): flagged days give up to [MAX_ML_POINTS],
     * unflagged days at most a third of it, and scores well below the threshold give nothing.
     */
    fun mlPoints(b: BehaviourSignal): Int {
        val scaled = ((b.score - 0.25f) / 0.75f).coerceIn(0f, 1f)
        val cap = if (b.flagged) MAX_ML_POINTS else MAX_ML_POINTS / 3
        return Math.round(scaled * cap).coerceIn(0, cap)
    }
}

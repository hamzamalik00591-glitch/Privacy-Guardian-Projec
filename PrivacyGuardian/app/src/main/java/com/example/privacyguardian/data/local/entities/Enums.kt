package com.example.privacyguardian.data.local.entities

/*
 * All enums are persisted by Room as TEXT using their names (Room built-in enum support).
 * Never rename an existing constant without a database migration.
 */

/** Where a stored datum came from. The UI and AI layer must never upgrade INFERRED to OBSERVED. */
enum class DataProvenance { OBSERVED, INFERRED, UNAVAILABLE, SIMULATED_TEST }

enum class VersionEventType { FIRST_SEEN, INSTALLED, UPDATED, REMOVED }

enum class PermissionCategory {
    CAMERA, MICROPHONE, LOCATION, BACKGROUND_LOCATION, CONTACTS, PHONE, SMS, CALENDAR,
    NEARBY_DEVICES, FILES_AND_MEDIA, NOTIFICATIONS, BODY_SENSORS, ACTIVITY_RECOGNITION,
    NETWORK, SPECIAL_ACCESS, OTHER
}

enum class PermissionChangeType {
    NEWLY_DECLARED, DECLARATION_REMOVED, GRANTED, REVOKED, BECAME_APPLICABLE, BECAME_NOT_APPLICABLE
}

/** How a sensitive-operation observation was obtained. */
enum class OperationSource {
    /** AppOpsManager.checkOpNoThrow / unsafeCheckOpNoThrow: the *mode* (allowed/ignored), not an access event. */
    APP_OPS_MODE_CHECK,
    USAGE_STATS,
    VPN,
    OTHER
}

enum class BaselineStatus { LEARNING, ESTABLISHED, INSUFFICIENT_DATA }

enum class AnomalyMethod { ML_LITERT, STATISTICAL_FALLBACK }

enum class RiskCategory {
    LOW, MEDIUM, HIGH, CRITICAL;

    companion object {
        fun fromScore(score: Int): RiskCategory {
            val s = score.coerceIn(0, 100)
            return when {
                s >= 75 -> CRITICAL
                s >= 50 -> HIGH
                s >= 25 -> MEDIUM
                else -> LOW
            }
        }
    }
}

enum class AlertSeverity { INFO, LOW, MEDIUM, HIGH, CRITICAL }

enum class AlertCategory {
    NEW_APP_INSTALLED, MONITORING_CHANGED, NEW_SENSITIVE_PERMISSION, PERMISSION_STATE_CHANGED,
    PERMISSION_OPERATION, BACKGROUND_BEHAVIOUR, NETWORK_PATTERN, BEHAVIOUR_ANOMALY,
    HIGH_RISK_SCORE, INACTIVE_APP, APP_UPDATED
}

enum class AlertStatus { NEW, REVIEWED, DISMISSED }

/** How reliably a network observation is tied to an app. */
enum class NetworkAttribution { EXACT_UID, PARTIAL, DEVICE_WIDE }

enum class PolicySource { FETCHED_URL, USER_PROVIDED }

enum class InvestigationStatus { PENDING, RUNNING, COMPLETED, FAILED }

enum class InvestigationEngine { GEMINI_NANO, LOCAL_TEMPLATE, CLOUD_GEMINI }

enum class AuditActor { USER, SYSTEM, AGENT }

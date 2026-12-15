package com.example.privacyguardian.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Learned baseline for one app. Feature statistics are stored as JSON (featureName -> mean/std). */
@Entity(
    tableName = "behaviour_profiles",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class BehaviourProfileEntity(
    @PrimaryKey val packageName: String,
    val featureSchemaVersion: Int,
    val baselineStatsJson: String,
    val sampleCount: Int,
    val status: BaselineStatus,
    val baselineStartedAt: Long,
    val updatedAt: Long
)

/** One feature vector for one app over one time window. */
@Entity(
    tableName = "behaviour_observations",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("packageName"), Index("windowEnd")]
)
data class BehaviourObservationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val windowStart: Long,
    val windowEnd: Long,
    val featureSchemaVersion: Int,
    /** JSON array of floats in the order defined by the feature schema. */
    val featureVectorJson: String,
    /** OBSERVED for real device data, SIMULATED_TEST for labelled evaluation records. */
    val provenance: DataProvenance,
    /** Ground-truth label, only set for SIMULATED_TEST evaluation records. */
    val testLabelAnomalous: Boolean?,
    val createdAt: Long
)

@Entity(
    tableName = "anomalies",
    foreignKeys = [
        ForeignKey(
            entity = ApplicationEntity::class,
            parentColumns = ["packageName"],
            childColumns = ["packageName"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = BehaviourObservationEntity::class,
            parentColumns = ["id"],
            childColumns = ["observationId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("packageName"), Index("observationId"), Index("detectedAt")]
)
data class AnomalyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val observationId: Long?,
    /** 0.0 (normal) .. 1.0 (highly unusual). */
    val anomalyScore: Float,
    val isAnomalous: Boolean,
    val method: AnomalyMethod,
    /** Model version for ML_LITERT, algorithm version for the fallback. */
    val modelVersion: String,
    /** JSON list of the features that deviated most, with values and baseline. */
    val evidenceJson: String,
    val inferenceTimeMs: Long?,
    val detectedAt: Long,
    val isReviewed: Boolean = false
)

@Entity(
    tableName = "risk_assessments",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("packageName"), Index("assessedAt")]
)
data class RiskAssessmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val score: Int,
    val category: RiskCategory,
    /** JSON list of {factor, points, reason, evidenceSource}. */
    val factorsJson: String,
    val ruleScore: Int,
    /** Points contributed by the anomaly model; null when no anomaly result was available. */
    val mlContribution: Int?,
    val engineVersion: String,
    val assessedAt: Long
)

@Entity(
    tableName = "ai_investigations",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("packageName"), Index("createdAt")]
)
data class AIInvestigationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    /** What started the investigation, e.g. an AlertCategory name or "USER_REQUEST". */
    val triggerType: String,
    /** Id of the alert / anomaly that triggered it, if any. */
    val triggerRefId: Long?,
    val status: InvestigationStatus,
    val engine: InvestigationEngine?,
    /** JSON list of {finding, evidenceSource, evidenceIds, confidence}. */
    val findingsJson: String,
    val summary: String?,
    val recommendationsJson: String,
    /** Fields the agent wanted but Android does not expose; shown to the user. */
    val unavailableEvidenceJson: String,
    val createdAt: Long,
    val completedAt: Long?
)

@Entity(
    tableName = "privacy_policies",
    foreignKeys = [ForeignKey(
        entity = ApplicationEntity::class,
        parentColumns = ["packageName"],
        childColumns = ["packageName"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class PrivacyPolicyEntity(
    @PrimaryKey val packageName: String,
    val policyUrl: String?,
    val source: PolicySource,
    val retrievedAt: Long,
    /** Policy text, encrypted with the Keystore key (Base64). */
    val encryptedPolicyText: String?,
    val extractedStatementsJson: String?,
    val mentionedPermissionsJson: String?,
    val aiSummary: String?,
    val lastAnalyzedAt: Long?
)

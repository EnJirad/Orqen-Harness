package com.jarves.mh.multiagent.intelligence

import java.util.UUID

// ==================== CONFIGURATION & POLICY ENUMS ====================

enum class LearningMode {
    HYBRID,
    MANUAL,
    DISABLED,
}

enum class CrossProjectApprovalMode {
    REVIEW,
    MANUAL_ONLY,
    DISABLED,
}

enum class PreferenceCategory {
    DEVELOPMENT_STYLE,
    PLANNING_PREFERENCE,
    CODE_QUALITY,
    UI_PREFERENCE,
    TECHNICAL_PRIORITIES,
    COLLABORATION,
    COMMUNICATION,
    PROJECT_STANDARDS,
    TOOLING_AND_WORKFLOW,
    COST_AND_PERFORMANCE,
}

enum class PreferenceSourceType {
    EXPLICIT_INSTRUCTION,
    EXPLICIT_CORRECTION,
    REPEATED_OBSERVATION,
    ACCEPTED_RECOMMENDATION,
    REJECTED_RECOMMENDATION,
    WORKFLOW_PATTERN,
    PROJECT_DECISION,
    MANUAL_UI_EDIT,
}

enum class ExperienceCategory {
    BUG,
    ROOT_CAUSE,
    SOLUTION,
    WORKAROUND,
    TECHNICAL_PATTERN,
    ARCHITECTURAL_DECISION,
    BUILD_FIX,
    DEPENDENCY_FIX,
    PERFORMANCE_OPTIMIZATION,
    SECURITY_LESSON,
    SUCCESSFUL_WORKFLOW,
    FAILED_APPROACH,
    TESTING_STRATEGY,
}

enum class KnowledgeStatus {
    CANDIDATE,
    VERIFIED,
    APPROVED_CROSS_PROJECT,
    REJECTED,
    SUPERSEDED,
    REVOKED,
}

enum class CrossProjectReviewDecision {
    APPROVED,
    APPROVED_WITH_ADAPTATION,
    REJECTED,
    INSUFFICIENT_EVIDENCE,
    INCOMPATIBLE_ENVIRONMENT,
    REQUIRES_HUMAN_REVIEW,
}

enum class LearningEventType {
    KNOWLEDGE_DISCOVERED,
    CANDIDATE_CREATED,
    SECRET_SANITIZATION_COMPLETED,
    DUPLICATE_DETECTED,
    VERIFICATION_COMPLETED,
    VERIFICATION_INSUFFICIENT,
    CROSS_PROJECT_REVIEW_COMPLETED,
    KNOWLEDGE_APPROVED,
    KNOWLEDGE_REJECTED,
    KNOWLEDGE_UPDATED,
    KNOWLEDGE_SUPERSEDED,
    KNOWLEDGE_REUSED,
    KNOWLEDGE_REUSE_FAILED,
    KNOWLEDGE_DELETED,
    PREFERENCE_OBSERVED,
    PREFERENCE_CONFIRMED,
    PREFERENCE_OVERRIDDEN,
}

enum class AgentIntelligenceRole {
    SPV,
    DEV,
    QA,
    REVIEWER,
}

enum class AdaptiveTaskPreset {
    GENERAL_TASKS,
    SIMPLE_ANDROID_DEVELOPMENT,
    BUG_FIXING,
    FEATURE_DEVELOPMENT,
    LARGE_PROJECT_DEVELOPMENT,
    RESEARCH_AND_ANALYSIS,
    PERFORMANCE_OPTIMIZATION,
    ARCHITECTURE_PLANNING,
}

enum class AdaptiveConfigMode {
    AUTO,
    MANUAL,
}

// ==================== PHASE 1: DEVELOPER INTELLIGENCE MODELS ====================

/**
 * Versioned developer preference entry stored durably in SQLite (v9).
 * Never pre-populated with invented observations.
 */
data class DeveloperPreferenceEntity(
    val preferenceId: String = "pref-${UUID.randomUUID().toString().take(10)}",
    val profileId: String = DEFAULT_PROFILE_ID,
    val ownerId: String = DEFAULT_OWNER_ID,
    val schemaVersion: Int = PROFILE_SCHEMA_VERSION,
    val category: PreferenceCategory,
    val key: String,
    val value: String,
    val confidenceScore: Double = 0.35,
    val evidenceCount: Int = 1,
    val sourceType: PreferenceSourceType = PreferenceSourceType.REPEATED_OBSERVATION,
    val firstObservedAtMs: Long = System.currentTimeMillis(),
    val lastObservedAtMs: Long = System.currentTimeMillis(),
    val explicitlyConfirmed: Boolean = false,
    val userOverride: Boolean = false,
    val active: Boolean = true,
    val reviewAfterMs: Long? = null,
    val expiresAtMs: Long? = null,
    val conflictingValuesObserved: List<String> = emptyList(),
    val notes: String = "",
) {
    val isPermanent: Boolean
        get() = active && (explicitlyConfirmed || userOverride || (evidenceCount >= 2 && confidenceScore >= 0.70))

    companion object {
        const val DEFAULT_OWNER_ID = "local-developer"
        const val DEFAULT_PROFILE_ID = "profile-local-developer"
        const val PROFILE_SCHEMA_VERSION = 1
    }
}

data class PreferenceObservation(
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val category: PreferenceCategory,
    val key: String,
    val value: String,
    val sourceType: PreferenceSourceType,
    val notes: String = "",
    val observedAtMs: Long = System.currentTimeMillis(),
)

data class DeveloperProfileSnapshot(
    val profileId: String,
    val ownerId: String,
    val schemaVersion: Int = DeveloperPreferenceEntity.PROFILE_SCHEMA_VERSION,
    val confirmedPreferences: List<DeveloperPreferenceEntity>,
    val candidatePreferences: List<DeveloperPreferenceEntity>,
    val inactivePreferences: List<DeveloperPreferenceEntity>,
    val lastUpdatedAtMs: Long,
)

// ==================== PHASE 2: EXPERIENCE REPOSITORY MODELS ====================

data class EnvironmentFingerprint(
    val language: String = "",
    val framework: String = "",
    val frameworkVersion: String = "",
    val dependencyVersions: Map<String, String> = emptyMap(),
    val runtimeEnvironment: String = "",
    val operatingSystem: String = "",
    val buildTool: String = "",
    val apiOrProtocol: String = "",
    val affectedComponent: String = "",
)

data class BugFingerprint(
    val exceptionType: String = "",
    val errorCode: String = "",
    val normalizedErrorMessage: String = "",
    val stackTraceSignature: String = "",
    val failingOperation: String = "",
    val environment: EnvironmentFingerprint = EnvironmentFingerprint(),
    val fingerprintSha256: String = "",
)

data class VerificationEvidenceRef(
    val evidenceId: String,
    val evidenceType: String, // TEST, BUILD, REVIEW, FILE, COMMAND
    val passed: Boolean,
    val summary: String,
    val exitCode: Int? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Structured, sanitized, cross-project reusable engineering experience record.
 * Full private source files remain in their original project workspace.
 */
data class ExperienceMemoryEntity(
    val experienceId: String = "exp-${UUID.randomUUID().toString().take(10)}",
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val sourceProjectId: String,
    val sourceTaskId: String? = null,
    val sourceExecutionId: String? = null,
    val category: ExperienceCategory,
    val title: String,
    val problemDescription: String,
    val errorSymptoms: String = "",
    val rootCause: String = "",
    val bugFingerprint: BugFingerprint = BugFingerprint(),
    val techStack: List<String> = emptyList(),
    val frameworkVersions: Map<String, String> = emptyMap(),
    val relevantSymbols: List<String> = emptyList(),
    val diagnosticProcedure: String = "",
    val solution: String = "",
    val alternativeSolutions: List<String> = emptyList(),
    val failedAttemptDetails: String = "",
    val verificationMethod: String = "",
    val verificationEvidenceRefs: List<VerificationEvidenceRef> = emptyList(),
    val confidenceScore: Double = 0.40,
    val reusabilityScore: Double = 0.40,
    val tags: List<String> = emptyList(),
    val contentSha256: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastVerifiedAtMs: Long? = null,
    val lastReusedAtMs: Long? = null,
    val reuseCount: Int = 0,
    val successfulReuseCount: Int = 0,
    val failedReuseCount: Int = 0,
    val incompatibleEnvironments: List<String> = emptyList(),
    val status: KnowledgeStatus = KnowledgeStatus.CANDIDATE,
    val supersededByExperienceId: String? = null,
    val isDeleted: Boolean = false,
) {
    val hasRealVerificationEvidence: Boolean
        get() = verificationEvidenceRefs.any { it.passed }
}

data class ExperienceRevisionEntity(
    val revisionId: String = "rev-${UUID.randomUUID().toString().take(10)}",
    val experienceId: String,
    val previousExperienceId: String? = null,
    val revisionNumber: Int = 1,
    val reason: String,
    val previousSolutionSummary: String = "",
    val newSolutionSummary: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
)

// ==================== PHASE 4: CROSS-PROJECT REVIEW & REUSE MODELS ====================

data class KnowledgeReviewEntity(
    val reviewId: String = "krev-${UUID.randomUUID().toString().take(10)}",
    val experienceId: String,
    val ownerId: String,
    val sourceProjectId: String,
    val targetProjectId: String,
    val targetTaskId: String? = null,
    val decision: CrossProjectReviewDecision,
    val compatibilityScore: Double,
    val rationale: String,
    val environmentDifferences: List<String> = emptyList(),
    val reviewerId: String = "orqen-knowledge-reviewer",
    val reviewedAtMs: Long = System.currentTimeMillis(),
)

data class ExperienceReuseEventEntity(
    val reuseEventId: String = "reuse-${UUID.randomUUID().toString().take(10)}",
    val experienceId: String,
    val ownerId: String,
    val sourceProjectId: String,
    val targetProjectId: String,
    val targetTaskId: String? = null,
    val requestingAgentId: String,
    val succeeded: Boolean,
    val environmentSummary: String = "",
    val outcomeNotes: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
)

// ==================== PHASE 3 & 10: LEARNING ACTIVITY & POLICY MODELS ====================

data class LearningEventEntity(
    val eventId: String = "le-${UUID.randomUUID().toString().take(10)}",
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val projectId: String? = null,
    val taskId: String? = null,
    val experienceId: String? = null,
    val eventType: LearningEventType,
    val summary: String,
    val details: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
)

data class ProjectKnowledgePolicyEntity(
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val projectId: String = GLOBAL_POLICY_PROJECT_ID,
    val learningEnabled: Boolean = true,
    val learningMode: LearningMode = LearningMode.HYBRID,
    val crossProjectApprovalMode: CrossProjectApprovalMode = CrossProjectApprovalMode.REVIEW,
    val allowCrossProjectExport: Boolean = true,
    val allowCrossProjectImport: Boolean = true,
    val maxExperiencesRetained: Int = 500,
    val retentionDays: Int = 365,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    companion object {
        const val GLOBAL_POLICY_PROJECT_ID = "__GLOBAL__"
    }
}

// ==================== PHASE 4 & 9: RETRIEVAL & METRICS MODELS ====================

enum class MatchStrengthTier {
    VERIFIED_REUSABLE_SOLUTION,
    COMPATIBLE_SOLUTION,
    SIMILAR_ROOT_CAUSE,
    SIMILAR_SYMPTOM,
}

data class RankedExperienceMatch(
    val experience: ExperienceMemoryEntity,
    val totalScore: Double,
    val rootCauseSimilarity: Double,
    val symptomSimilarity: Double,
    val stackCompatibility: Double,
    val environmentCompatibility: Double,
    val verificationQuality: Double,
    val freshnessScore: Double,
    val historicalReuseScore: Double,
    val matchTier: MatchStrengthTier,
    val reviewDecision: CrossProjectReviewDecision,
    val reviewRationale: String,
    val environmentDifferences: List<String> = emptyList(),
)

data class CrossProjectReuseReport(
    val experienceId: String,
    val title: String,
    val category: ExperienceCategory,
    val sourceProjectId: String,
    val previousSymptoms: String,
    val verifiedRootCause: String,
    val previousSolution: String,
    val environmentDifferences: List<String>,
    val evidenceSummary: String,
    val compatibilityScore: Double,
    val confidenceScore: Double,
    val reviewDecision: CrossProjectReviewDecision,
    val matchTier: MatchStrengthTier,
    val recommendedNextDiagnosticStep: String,
    val isDiagnosticSuggestionOnly: Boolean,
)

data class RetrievalMetrics(
    val memoriesSearched: Int,
    val memoriesSelected: Int,
    val retrievalDurationMs: Long,
    val estimatedTokensInjected: Int,
    val averageRelevanceScore: Double,
    val crossProjectMatchCount: Int,
    val rejectedCandidateCount: Int,
)

// ==================== PHASE 7: ADAPTIVE AI CONFIGURATION MODELS ====================

data class AdaptivePerformanceOutcome(
    val taskId: String,
    val projectId: String,
    val preset: AdaptiveTaskPreset,
    val providerId: String,
    val modelId: String,
    val agentId: String,
    val verifiedSuccess: Boolean,
    val buildPassed: Boolean,
    val testsPassed: Boolean,
    val inputTokens: Long,
    val cachedTokens: Long = 0L,
    val outputTokens: Long,
    val reasoningTokens: Long = 0L,
    val costUsd: Double,
    val durationMs: Long,
    val reworkCount: Int = 0,
    val retryCount: Int = 0,
    val userCorrected: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class AdaptiveConfigurationRecommendation(
    val preset: AdaptiveTaskPreset,
    val mode: AdaptiveConfigMode,
    val recommendedTemperature: Double,
    val recommendedMaxOutputTokens: Int,
    val recommendedAgentCount: Int,
    val recommendedParallelism: Int,
    val requireIndependentReview: Boolean,
    val recommendedContextBudgetChars: Int,
    val recommendedMemoryRetrievalLimit: Int,
    val verificationDepth: String, // LIGHT, STANDARD, STRICT
    val modelOverridesByAgent: Map<String, Pair<String, String>> = emptyMap(), // agentId -> (providerId, modelId)
    val rationale: List<String> = emptyList(),
    val respectsManualOverrides: Boolean = true,
)

data class AdaptiveConfigurationHistoryEntity(
    val historyId: String = "acfg-${UUID.randomUUID().toString().take(10)}",
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val projectId: String,
    val preset: AdaptiveTaskPreset,
    val mode: AdaptiveConfigMode,
    val configSnapshotJson: String,
    val reason: String,
    val applied: Boolean = false,
    val rolledBack: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class ExportedDeveloperKnowledge(
    val ownerId: String,
    val exportedAtMs: Long,
    val preferences: List<DeveloperPreferenceEntity>,
    val experiences: List<ExperienceMemoryEntity>,
    val policies: List<ProjectKnowledgePolicyEntity>,
)

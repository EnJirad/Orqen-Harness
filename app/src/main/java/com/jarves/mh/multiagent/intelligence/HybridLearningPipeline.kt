package com.jarves.mh.multiagent.intelligence

import com.jarves.mh.multiagent.engine.VerificationOutcome
import com.jarves.mh.multiagent.persistence.OrqenTaskStore
import com.jarves.mh.multiagent.persistence.SecretSanitizer
import com.jarves.mh.multiagent.persistence.VerificationEvidenceEntity

enum class LearningTriggerKind {
    TASK_COMPLETED,
    VERIFIED_BUG_FIX,
    BUILD_RECOVERY,
    PERFORMANCE_IMPROVEMENT,
    ARCHITECTURAL_DECISION,
    QA_REJECTION_REWORK,
    FAILED_APPROACH,
    DEVELOPER_CORRECTION,
}

data class LearningExtractionInput(
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val sourceProjectId: String,
    val sourceTaskId: String? = null,
    val sourceExecutionId: String? = null,
    val trigger: LearningTriggerKind,
    val category: ExperienceCategory,
    val title: String,
    val problemDescription: String,
    val errorSymptoms: String = "",
    val stackTrace: String = "",
    val failingOperation: String = "",
    val rootCause: String = "",
    val diagnosticProcedure: String = "",
    val solution: String = "",
    val alternativeSolutions: List<String> = emptyList(),
    val failedAttemptDetails: String = "",
    val environment: EnvironmentFingerprint = EnvironmentFingerprint(),
    val techStack: List<String> = emptyList(),
    val frameworkVersions: Map<String, String> = emptyMap(),
    val relevantSymbols: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val verificationEntities: List<VerificationEvidenceEntity> = emptyList(),
    val verificationOutcomes: List<VerificationOutcome> = emptyList(),
    val reviewerApproved: Boolean = false,
    val nowMs: Long = System.currentTimeMillis(),
)

data class LearningPipelineResult(
    val experience: ExperienceMemoryEntity?,
    val finalStatus: KnowledgeStatus?,
    val verifiedByRealEvidence: Boolean,
    val wasDeduplicated: Boolean,
    val stagesExecuted: List<String>,
    val rationale: String,
)

/**
 * Phase 3 — HYBRID Learning Pipeline.
 *
 * Lifecycle:
 * TASK EXECUTED -> RESULT VERIFICATION -> EXPERIENCE EXTRACTION -> SECRET SCRUBBING
 * -> DUPLICATE DETECTION -> CANDIDATE KNOWLEDGE -> EVIDENCE REVIEW
 * -> (VERIFIED | KEEP AS CANDIDATE) -> REUSABILITY REVIEW -> APPROVED FOR CROSS-PROJECT REUSE.
 *
 * Non-negotiable rule:
 * An LLM statement without real verification evidence (test/build/file/command/review proof)
 * can NEVER become VERIFIED or APPROVED_CROSS_PROJECT knowledge.
 */
class HybridLearningPipeline(
    private val store: OrqenTaskStore,
    private val repository: ExperienceRepositoryEngine,
) {

    fun processOutcome(input: LearningExtractionInput): LearningPipelineResult {
        val stages = mutableListOf<String>()
        val ownerId = input.ownerId.trim().ifBlank { DeveloperPreferenceEntity.DEFAULT_OWNER_ID }
        val policy = repository.getEffectivePolicy(ownerId, input.sourceProjectId)
        if (!policy.learningEnabled || policy.learningMode == LearningMode.DISABLED) {
            return LearningPipelineResult(
                experience = null,
                finalStatus = null,
                verifiedByRealEvidence = false,
                wasDeduplicated = false,
                stagesExecuted = listOf("POLICY_DISABLED"),
                rationale = "Learning pipeline skipped: learning disabled by policy.",
            )
        }

        // Stage 1: Experience Extraction & Noise Check
        stages += "EXPERIENCE_EXTRACTION"
        val cleanTitle = SecretSanitizer.sanitize(input.title.trim())
        val cleanProblem = SecretSanitizer.sanitize(input.problemDescription.trim())
        if (cleanTitle.length < 4 || cleanProblem.length < 16) {
            return LearningPipelineResult(
                experience = null,
                finalStatus = null,
                verifiedByRealEvidence = false,
                wasDeduplicated = false,
                stagesExecuted = stages,
                rationale = "Skipped trivial/noisy output below experience floor.",
            )
        }
        recordEvent(
            ownerId = ownerId,
            projectId = input.sourceProjectId,
            taskId = input.sourceTaskId,
            eventType = LearningEventType.KNOWLEDGE_DISCOVERED,
            summary = "Discovered candidate ${input.category.name}: ${cleanTitle.take(80)}",
            timestampMs = input.nowMs,
        )

        // Stage 2: Secret Scrubbing & Bug Fingerprinting
        stages += "SECRET_SCRUBBING"
        val cleanSymptoms = SecretSanitizer.sanitize(input.errorSymptoms.trim())
        val cleanRootCause = SecretSanitizer.sanitize(input.rootCause.trim())
        val cleanSolution = SecretSanitizer.sanitize(input.solution.trim())
        val cleanDiagnostic = SecretSanitizer.sanitize(input.diagnosticProcedure.trim())
        val cleanFailedDetails = SecretSanitizer.sanitize(input.failedAttemptDetails.trim())

        val fingerprint = BugFingerprintAndDeduplicator.buildFingerprint(
            errorMessage = cleanSymptoms.ifBlank { cleanProblem },
            stackTrace = input.stackTrace,
            failingOperation = input.failingOperation.ifBlank { cleanTitle },
            environment = input.environment,
        )
        recordEvent(
            ownerId = ownerId,
            projectId = input.sourceProjectId,
            taskId = input.sourceTaskId,
            eventType = LearningEventType.SECRET_SANITIZATION_COMPLETED,
            summary = "Sanitized and fingerprinted candidate '${cleanTitle.take(64)}'",
            timestampMs = input.nowMs,
        )

        // Stage 3: Evidence Collection (strictly from real verification artifacts)
        stages += "EVIDENCE_REVIEW"
        val evidenceRefs = collectRealEvidenceRefs(input)
        val hasRealPassingEvidence = evidenceRefs.any { it.passed }
        val isFailedApproach = input.category == ExperienceCategory.FAILED_APPROACH ||
            input.trigger == LearningTriggerKind.FAILED_APPROACH
        val hasFailureEvidence = isFailedApproach && evidenceRefs.isNotEmpty()

        val verified = when {
            isFailedApproach -> hasFailureEvidence && cleanFailedDetails.isNotBlank()
            else -> hasRealPassingEvidence
        }

        val initialStatus: KnowledgeStatus
        val initialConfidence: Double
        val initialReusability: Double
        if (verified) {
            initialStatus = KnowledgeStatus.VERIFIED
            initialConfidence = computeInitialVerifiedConfidence(evidenceRefs, input.reviewerApproved)
            initialReusability = computeInitialReusability(
                rootCause = cleanRootCause,
                solution = cleanSolution,
                failedDetails = cleanFailedDetails,
                isFailedApproach = isFailedApproach,
                techStack = input.techStack,
            )
        } else {
            initialStatus = KnowledgeStatus.CANDIDATE
            initialConfidence = 0.35
            initialReusability = 0.25
        }

        // Stage 4: Candidate Knowledge & Duplicate Detection
        stages += "DUPLICATE_DETECTION"
        stages += "CANDIDATE_KNOWLEDGE"
        val candidate = ExperienceMemoryEntity(
            ownerId = ownerId,
            sourceProjectId = input.sourceProjectId,
            sourceTaskId = input.sourceTaskId,
            sourceExecutionId = input.sourceExecutionId,
            category = input.category,
            title = cleanTitle,
            problemDescription = cleanProblem,
            errorSymptoms = cleanSymptoms,
            rootCause = cleanRootCause,
            bugFingerprint = fingerprint,
            techStack = input.techStack.map { it.trim() }.filter(String::isNotBlank).distinct(),
            frameworkVersions = input.frameworkVersions,
            relevantSymbols = input.relevantSymbols
                .map { SecretSanitizer.sanitize(it.trim()) }
                .filter { it.isNotBlank() && !it.startsWith("/data/") && !it.startsWith("/workspace/") }
                .distinct()
                .take(12),
            diagnosticProcedure = cleanDiagnostic,
            solution = cleanSolution,
            alternativeSolutions = input.alternativeSolutions,
            failedAttemptDetails = cleanFailedDetails,
            verificationMethod = evidenceRefs.joinToString(", ") { it.evidenceType }.ifBlank { "UNVERIFIED" },
            verificationEvidenceRefs = evidenceRefs,
            confidenceScore = initialConfidence,
            reusabilityScore = initialReusability,
            tags = (input.tags + listOf(input.category.name.lowercase(), input.trigger.name.lowercase())).distinct(),
            createdAtMs = input.nowMs,
            lastVerifiedAtMs = if (verified) input.nowMs else null,
            status = initialStatus,
        )

        val upsertResult = repository.saveExperience(candidate, nowMs = input.nowMs)
        val stored = upsertResult.experience ?: return LearningPipelineResult(
            experience = null,
            finalStatus = null,
            verifiedByRealEvidence = false,
            wasDeduplicated = false,
            stagesExecuted = stages,
            rationale = upsertResult.rationale,
        )
        val wasDedup = upsertResult.outcome == ExperienceUpsertOutcome.MERGED_DUPLICATE

        if (!wasDedup) {
            recordEvent(
                ownerId = ownerId,
                projectId = input.sourceProjectId,
                taskId = input.sourceTaskId,
                experienceId = stored.experienceId,
                eventType = LearningEventType.CANDIDATE_CREATED,
                summary = "Created experience ${stored.experienceId} (${stored.status.name})",
                timestampMs = input.nowMs,
            )
        }

        if (!verified) {
            recordEvent(
                ownerId = ownerId,
                projectId = input.sourceProjectId,
                taskId = input.sourceTaskId,
                experienceId = stored.experienceId,
                eventType = LearningEventType.VERIFICATION_INSUFFICIENT,
                summary = "Kept '${stored.title}' as CANDIDATE: insufficient real verification evidence.",
                timestampMs = input.nowMs,
            )
            return LearningPipelineResult(
                experience = stored,
                finalStatus = KnowledgeStatus.CANDIDATE,
                verifiedByRealEvidence = false,
                wasDeduplicated = wasDedup,
                stagesExecuted = stages,
                rationale = "Stored as CANDIDATE: real verification evidence is required before promotion to VERIFIED.",
            )
        }

        recordEvent(
            ownerId = ownerId,
            projectId = input.sourceProjectId,
            taskId = input.sourceTaskId,
            experienceId = stored.experienceId,
            eventType = LearningEventType.VERIFICATION_COMPLETED,
            summary = "Verified '${stored.title}' with ${evidenceRefs.size} evidence record(s).",
            timestampMs = input.nowMs,
        )

        // Stage 5: Reusability Review (HYBRID mode)
        stages += "REUSABILITY_REVIEW"
        val reusable = policy.learningMode == LearningMode.HYBRID &&
            policy.allowCrossProjectExport &&
            stored.reusabilityScore >= MIN_REUSABILITY_FOR_CROSS_PROJECT &&
            (stored.solution.isNotBlank() || stored.failedAttemptDetails.isNotBlank())

        val finalEntity = if (reusable) {
            stages += "APPROVED_FOR_CROSS_PROJECT_REUSE"
            val promoted = repository.updateStatus(
                experienceId = stored.experienceId,
                newStatus = KnowledgeStatus.APPROVED_CROSS_PROJECT,
                confidenceDelta = 0.03,
                nowMs = input.nowMs,
            ) ?: stored
            recordEvent(
                ownerId = ownerId,
                projectId = input.sourceProjectId,
                taskId = input.sourceTaskId,
                experienceId = promoted.experienceId,
                eventType = LearningEventType.KNOWLEDGE_APPROVED,
                summary = "Prepared '${promoted.title}' for reviewed cross-project reuse.",
                timestampMs = input.nowMs,
            )
            promoted
        } else {
            stored
        }

        return LearningPipelineResult(
            experience = finalEntity,
            finalStatus = finalEntity.status,
            verifiedByRealEvidence = true,
            wasDeduplicated = wasDedup,
            stagesExecuted = stages,
            rationale = if (reusable) {
                "Verified and eligible for reviewed cross-project reuse."
            } else {
                "Verified for source project (cross-project reuse gated by policy or reusability threshold)."
            },
        )
    }

    /**
     * Phase 3.4 — Structured capture of a meaningful failed approach.
     */
    fun recordFailedApproach(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        sourceProjectId: String,
        sourceTaskId: String?,
        title: String,
        whatWasAttempted: String,
        whyItFailed: String,
        failureConditions: String,
        whatChangedAfterward: String,
        avoidInSimilarEnvironments: Boolean,
        failureEvidence: List<VerificationEvidenceEntity> = emptyList(),
        environment: EnvironmentFingerprint = EnvironmentFingerprint(),
        techStack: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): LearningPipelineResult {
        val details = buildString {
            appendLine("Attempted: $whatWasAttempted")
            appendLine("Why it failed: $whyItFailed")
            if (failureConditions.isNotBlank()) appendLine("Failure conditions: $failureConditions")
            if (whatChangedAfterward.isNotBlank()) appendLine("Changed afterward: $whatChangedAfterward")
            appendLine("Avoid in similar environments: $avoidInSimilarEnvironments")
        }.trim()

        return processOutcome(
            LearningExtractionInput(
                ownerId = ownerId,
                sourceProjectId = sourceProjectId,
                sourceTaskId = sourceTaskId,
                trigger = LearningTriggerKind.FAILED_APPROACH,
                category = ExperienceCategory.FAILED_APPROACH,
                title = title,
                problemDescription = "Failed approach: $whatWasAttempted",
                errorSymptoms = whyItFailed,
                rootCause = failureConditions.ifBlank { whyItFailed },
                solution = whatChangedAfterward,
                failedAttemptDetails = details,
                environment = environment,
                techStack = techStack,
                verificationEntities = failureEvidence,
                tags = listOf("failed_approach", if (avoidInSimilarEnvironments) "avoid_similar_env" else "context_dependent"),
                nowMs = nowMs,
            ),
        )
    }

    private fun collectRealEvidenceRefs(input: LearningExtractionInput): List<VerificationEvidenceRef> {
        val refs = mutableListOf<VerificationEvidenceRef>()

        input.verificationEntities.forEach { ev ->
            val passed = when (ev.evidenceType.uppercase()) {
                "TEST", "BUILD", "COMMAND" -> ev.exitCode == 0 && (ev.failedCount == null || ev.failedCount == 0)
                "REVIEW" -> ev.reviewVerdict.equals("REVIEW_APPROVED", ignoreCase = true)
                "FILE" -> ev.changedFiles.isNotEmpty() || !ev.artifactPath.isNullOrBlank()
                else -> ev.exitCode == 0
            }
            refs += VerificationEvidenceRef(
                evidenceId = ev.evidenceId,
                evidenceType = ev.evidenceType.uppercase(),
                passed = passed,
                summary = SecretSanitizer.sanitize(
                    ev.command.ifBlank { ev.reviewVerdict ?: ev.evidenceType },
                ).take(200),
                exitCode = ev.exitCode,
                timestampMs = ev.timestampMs,
            )
        }

        input.verificationOutcomes.forEachIndexed { idx, out ->
            refs += VerificationEvidenceRef(
                evidenceId = "verout-${input.sourceTaskId ?: "task"}-$idx-${input.nowMs}",
                evidenceType = out.mode.name,
                passed = out.passed,
                summary = SecretSanitizer.sanitize(out.details).take(200),
                exitCode = if (out.passed) 0 else 1,
                timestampMs = input.nowMs,
            )
        }

        if (input.reviewerApproved && refs.none { it.evidenceType == "REVIEW" && it.passed }) {
            refs += VerificationEvidenceRef(
                evidenceId = "rev-approval-${input.sourceTaskId ?: "task"}-${input.nowMs}",
                evidenceType = "REVIEW",
                passed = true,
                summary = "Independent reviewer approved the verified change.",
                exitCode = 0,
                timestampMs = input.nowMs,
            )
        }

        return refs.distinctBy { it.evidenceId }
    }

    private fun computeInitialVerifiedConfidence(
        evidenceRefs: List<VerificationEvidenceRef>,
        reviewerApproved: Boolean,
    ): Double {
        var score = 0.60
        if (evidenceRefs.any { it.evidenceType.contains("TEST") && it.passed }) score += 0.15
        if (evidenceRefs.any { it.evidenceType.contains("BUILD") && it.passed }) score += 0.12
        if (reviewerApproved || evidenceRefs.any { it.evidenceType == "REVIEW" && it.passed }) score += 0.08
        return score.coerceIn(0.55, 0.95)
    }

    private fun computeInitialReusability(
        rootCause: String,
        solution: String,
        failedDetails: String,
        isFailedApproach: Boolean,
        techStack: List<String>,
    ): Double {
        var score = 0.40
        if (rootCause.length >= 16) score += 0.20
        if (solution.length >= 16 || (isFailedApproach && failedDetails.length >= 24)) score += 0.20
        if (techStack.isNotEmpty()) score += 0.10
        return score.coerceIn(0.25, 0.90)
    }

    private fun recordEvent(
        ownerId: String,
        projectId: String?,
        taskId: String?,
        experienceId: String? = null,
        eventType: LearningEventType,
        summary: String,
        details: String = "",
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        store.insertLearningEvent(
            LearningEventEntity(
                ownerId = ownerId,
                projectId = projectId,
                taskId = taskId,
                experienceId = experienceId,
                eventType = eventType,
                summary = summary,
                details = details,
                timestampMs = timestampMs,
            ),
        )
    }

    companion object {
        private const val MIN_REUSABILITY_FOR_CROSS_PROJECT = 0.55
    }
}

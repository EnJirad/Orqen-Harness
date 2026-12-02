package com.jarves.mh.multiagent.intelligence

import com.jarves.mh.multiagent.persistence.OrqenTaskStore
import com.jarves.mh.multiagent.persistence.SecretSanitizer
import com.jarves.mh.multiagent.runtime.ByteBoundedLruCache
import kotlin.math.exp

enum class ExperienceUpsertOutcome {
    CREATED,
    MERGED_DUPLICATE,
    REJECTED_POLICY_DISABLED,
    REJECTED_EMPTY,
}

data class ExperienceUpsertResult(
    val outcome: ExperienceUpsertOutcome,
    val experience: ExperienceMemoryEntity? = null,
    val duplicateAnalysis: DuplicateAnalysisResult = DuplicateAnalysisResult(DuplicateMatchKind.NONE),
    val rationale: String = "",
)

/**
 * Phase 2 & Phase 5 — Persistent Experience Repository & Knowledge Evolution Engine.
 *
 * Backed durably by [OrqenTaskStore] (SQLite v9) with a [ByteBoundedLruCache] from
 * [com.jarves.mh.multiagent.runtime.AgentResourceManager] for fast bounded reads and
 * guaranteed cache invalidation on writes/deletes.
 *
 * Implements:
 * - Secret scrubbing prior to hashing, indexing, and persistence
 * - Root-cause-preserving deduplication via [BugFingerprintAndDeduplicator]
 * - Confidence evolution from real verification evidence & reuse outcomes
 * - Non-destructive knowledge revisions & superseding
 * - Negative learning (records failure context & incompatible environments without globally
 *   invalidating solutions that remain valid in their original environment)
 * - Category-aware freshness decay policies
 * - Bounded retention enforcement & data export/deletion
 */
class ExperienceRepositoryEngine(
    private val store: OrqenTaskStore,
    cacheMaxBytes: Long = 2L * 1024L * 1024L,
    cacheTtlMs: Long = 5L * 60L * 1000L,
) {
    private val ownerCache = ByteBoundedLruCache<String, List<ExperienceMemoryEntity>>(
        maxBytes = cacheMaxBytes,
        ttlMs = cacheTtlMs,
        sizeOf = { _, list -> (list.size.toLong() * 512L).coerceAtLeast(128L) },
    )

    fun saveExperience(
        raw: ExperienceMemoryEntity,
        nowMs: Long = System.currentTimeMillis(),
    ): ExperienceUpsertResult {
        val ownerId = raw.ownerId.trim().ifBlank { DeveloperPreferenceEntity.DEFAULT_OWNER_ID }
        val policy = getEffectivePolicy(ownerId, raw.sourceProjectId)
        if (!policy.learningEnabled || policy.learningMode == LearningMode.DISABLED) {
            return ExperienceUpsertResult(
                outcome = ExperienceUpsertOutcome.REJECTED_POLICY_DISABLED,
                rationale = "Learning is disabled by policy for owner=$ownerId project=${raw.sourceProjectId}.",
            )
        }

        val sanitized = sanitizeExperience(raw.copy(ownerId = ownerId))
        if (sanitized.title.isBlank() || sanitized.problemDescription.isBlank()) {
            return ExperienceUpsertResult(
                outcome = ExperienceUpsertOutcome.REJECTED_EMPTY,
                rationale = "Experience title and problemDescription are required.",
            )
        }

        val sha = BugFingerprintAndDeduplicator.computeContentSha256(
            category = sanitized.category,
            title = sanitized.title,
            problemDescription = sanitized.problemDescription,
            rootCause = sanitized.rootCause,
            solution = sanitized.solution,
        )
        val fp = if (sanitized.bugFingerprint.fingerprintSha256.isBlank() && sanitized.errorSymptoms.isNotBlank()) {
            BugFingerprintAndDeduplicator.buildFingerprint(
                errorMessage = sanitized.errorSymptoms,
                failingOperation = sanitized.title,
                environment = sanitized.bugFingerprint.environment,
            )
        } else {
            sanitized.bugFingerprint
        }

        val prepared = sanitized.copy(
            contentSha256 = sha,
            bugFingerprint = fp,
            createdAtMs = if (sanitized.createdAtMs == 0L) nowMs else sanitized.createdAtMs,
        )

        val existingList = listOwnerExperiences(ownerId)
        val dup = BugFingerprintAndDeduplicator.analyzeDuplicate(prepared, existingList)
        if (dup.shouldMerge && dup.matchedExperience != null) {
            val matched = dup.matchedExperience
            val mergedEvidence = (matched.verificationEvidenceRefs + prepared.verificationEvidenceRefs)
                .distinctBy { it.evidenceId }
            val mergedAlts = (matched.alternativeSolutions + prepared.alternativeSolutions +
                listOfNotNull(prepared.solution.takeIf { it.isNotBlank() && !it.equals(matched.solution, ignoreCase = true) }))
                .distinct()
                .take(5)
            val mergedTags = (matched.tags + prepared.tags).distinct().take(12)
            val mergedConfidence = (matched.confidenceScore + 0.08).coerceAtMost(0.98)
            val mergedStatus = if (mergedEvidence.any { it.passed } && matched.status == KnowledgeStatus.CANDIDATE) {
                KnowledgeStatus.VERIFIED
            } else {
                matched.status
            }
            val updated = matched.copy(
                verificationEvidenceRefs = mergedEvidence,
                alternativeSolutions = mergedAlts,
                tags = mergedTags,
                confidenceScore = mergedConfidence,
                status = mergedStatus,
                lastVerifiedAtMs = if (mergedEvidence.any { it.passed }) nowMs else matched.lastVerifiedAtMs,
            )
            store.upsertExperienceMemory(updated)
            invalidateCache(ownerId)
            store.insertLearningEvent(
                LearningEventEntity(
                    ownerId = ownerId,
                    projectId = prepared.sourceProjectId,
                    taskId = prepared.sourceTaskId,
                    experienceId = updated.experienceId,
                    eventType = LearningEventType.DUPLICATE_DETECTED,
                    summary = "Merged duplicate experience into ${updated.experienceId}",
                    details = dup.rationale,
                    timestampMs = nowMs,
                ),
            )
            return ExperienceUpsertResult(
                outcome = ExperienceUpsertOutcome.MERGED_DUPLICATE,
                experience = updated,
                duplicateAnalysis = dup,
                rationale = dup.rationale,
            )
        }

        store.upsertExperienceMemory(prepared)
        invalidateCache(ownerId)
        enforceRetentionLimit(ownerId, policy.maxExperiencesRetained, policy.retentionDays, nowMs)
        return ExperienceUpsertResult(
            outcome = ExperienceUpsertOutcome.CREATED,
            experience = prepared,
            duplicateAnalysis = dup,
            rationale = dup.rationale.ifBlank { "Created new experience ${prepared.experienceId}." },
        )
    }

    /**
     * Phase 5.2 — Non-destructive knowledge update:
     * Preserves the original experience and its historical evidence, marks it SUPERSEDED,
     * links it to the new revision, and stores an [ExperienceRevisionEntity].
     */
    fun supersedeExperience(
        oldExperienceId: String,
        improvedExperience: ExperienceMemoryEntity,
        reason: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ExperienceMemoryEntity? {
        val old = store.getExperienceMemory(oldExperienceId) ?: return null
        val ownerId = old.ownerId
        val sanitizedNew = sanitizeExperience(
            improvedExperience.copy(
                ownerId = ownerId,
                createdAtMs = nowMs,
                reuseCount = 0,
            ),
        )
        val sha = BugFingerprintAndDeduplicator.computeContentSha256(
            category = sanitizedNew.category,
            title = sanitizedNew.title,
            problemDescription = sanitizedNew.problemDescription,
            rootCause = sanitizedNew.rootCause,
            solution = sanitizedNew.solution,
        )
        val finalNew = sanitizedNew.copy(contentSha256 = sha)
        val priorRevisions = store.listExperienceRevisions(oldExperienceId)

        store.runInTransaction {
            store.upsertExperienceMemory(finalNew)
            store.upsertExperienceMemory(
                old.copy(
                    status = KnowledgeStatus.SUPERSEDED,
                    supersededByExperienceId = finalNew.experienceId,
                ),
            )
            store.insertExperienceRevision(
                ExperienceRevisionEntity(
                    experienceId = finalNew.experienceId,
                    previousExperienceId = old.experienceId,
                    revisionNumber = priorRevisions.size + 1,
                    reason = SecretSanitizer.sanitize(reason),
                    previousSolutionSummary = old.solution.take(300),
                    newSolutionSummary = finalNew.solution.take(300),
                    createdAtMs = nowMs,
                ),
            )
            store.insertLearningEvent(
                LearningEventEntity(
                    ownerId = ownerId,
                    projectId = finalNew.sourceProjectId,
                    taskId = finalNew.sourceTaskId,
                    experienceId = finalNew.experienceId,
                    eventType = LearningEventType.KNOWLEDGE_SUPERSEDED,
                    summary = "Superseded ${old.experienceId} with ${finalNew.experienceId}",
                    details = reason,
                    timestampMs = nowMs,
                ),
            )
        }
        invalidateCache(ownerId)
        return finalNew
    }

    /**
     * Phase 5.1 & 5.3 — Confidence evolution & negative learning on reuse outcome.
     *
     * On success: boosts confidence & reusability.
     * On failure: records failure context & marks the failing environment as incompatible
     * without globally invalidating the experience for environments where it remains valid.
     */
    fun recordReuseOutcome(
        experienceId: String,
        targetProjectId: String,
        targetTaskId: String?,
        requestingAgentId: String,
        succeeded: Boolean,
        environmentSummary: String = "",
        outcomeNotes: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): ExperienceMemoryEntity? {
        val existing = store.getExperienceMemory(experienceId) ?: return null
        val cleanEnv = SecretSanitizer.sanitize(environmentSummary.trim()).take(160)
        val cleanNotes = SecretSanitizer.sanitize(outcomeNotes.trim()).take(400)

        val nextConfidence = if (succeeded) {
            (existing.confidenceScore + 0.08).coerceAtMost(0.99)
        } else {
            // Only modest confidence reduction; never destroy a solution that worked elsewhere
            val penalty = if (cleanEnv.isNotBlank()) 0.06 else 0.10
            (existing.confidenceScore - penalty).coerceAtLeast(0.25)
        }

        val nextReusability = if (succeeded) {
            (existing.reusabilityScore + 0.10).coerceAtMost(0.99)
        } else {
            (existing.reusabilityScore - 0.08).coerceAtLeast(0.15)
        }

        val nextIncompatibleEnvs = if (!succeeded && cleanEnv.isNotBlank()) {
            (existing.incompatibleEnvironments + cleanEnv).distinct().takeLast(12)
        } else {
            existing.incompatibleEnvironments
        }

        val updated = existing.copy(
            confidenceScore = nextConfidence,
            reusabilityScore = nextReusability,
            reuseCount = existing.reuseCount + 1,
            successfulReuseCount = existing.successfulReuseCount + if (succeeded) 1 else 0,
            failedReuseCount = existing.failedReuseCount + if (succeeded) 0 else 1,
            lastReusedAtMs = nowMs,
            incompatibleEnvironments = nextIncompatibleEnvs,
        )

        store.runInTransaction {
            store.upsertExperienceMemory(updated)
            store.insertExperienceReuseEvent(
                ExperienceReuseEventEntity(
                    experienceId = experienceId,
                    ownerId = existing.ownerId,
                    sourceProjectId = existing.sourceProjectId,
                    targetProjectId = targetProjectId,
                    targetTaskId = targetTaskId,
                    requestingAgentId = requestingAgentId,
                    succeeded = succeeded,
                    environmentSummary = cleanEnv,
                    outcomeNotes = cleanNotes,
                    timestampMs = nowMs,
                ),
            )
            store.insertLearningEvent(
                LearningEventEntity(
                    ownerId = existing.ownerId,
                    projectId = targetProjectId,
                    taskId = targetTaskId,
                    experienceId = experienceId,
                    eventType = if (succeeded) LearningEventType.KNOWLEDGE_REUSED else LearningEventType.KNOWLEDGE_REUSE_FAILED,
                    summary = if (succeeded) {
                        "Verified reuse of '${existing.title}' succeeded in project $targetProjectId"
                    } else {
                        "Reuse of '${existing.title}' failed in project $targetProjectId ($cleanEnv)"
                    },
                    details = cleanNotes,
                    timestampMs = nowMs,
                ),
            )
        }
        invalidateCache(existing.ownerId)
        return updated
    }

    /**
     * Phase 5.4 — Category-aware freshness decay score in [0.15, 1.0].
     * Stable engineering principles decay very slowly; dependency/build workarounds decay faster.
     */
    fun computeFreshnessScore(
        experience: ExperienceMemoryEntity,
        nowMs: Long = System.currentTimeMillis(),
    ): Double {
        val refTime = maxOf(
            experience.createdAtMs,
            experience.lastVerifiedAtMs ?: 0L,
            experience.lastReusedAtMs ?: 0L,
        )
        val ageDays = ((nowMs - refTime).coerceAtLeast(0L)) / (24.0 * 60.0 * 60.0 * 1000.0)
        val halfLifeDays = when (experience.category) {
            ExperienceCategory.ARCHITECTURAL_DECISION,
            ExperienceCategory.TECHNICAL_PATTERN,
            ExperienceCategory.TESTING_STRATEGY,
            ExperienceCategory.SECURITY_LESSON,
            ExperienceCategory.SUCCESSFUL_WORKFLOW,
            -> 365.0
            ExperienceCategory.BUG,
            ExperienceCategory.ROOT_CAUSE,
            ExperienceCategory.SOLUTION,
            ExperienceCategory.PERFORMANCE_OPTIMIZATION,
            ExperienceCategory.FAILED_APPROACH,
            -> 180.0
            ExperienceCategory.BUILD_FIX,
            ExperienceCategory.DEPENDENCY_FIX,
            ExperienceCategory.WORKAROUND,
            -> 75.0
        }
        val decay = exp(-0.693147 * (ageDays / halfLifeDays))
        return decay.coerceIn(0.15, 1.0)
    }

    fun updateStatus(
        experienceId: String,
        newStatus: KnowledgeStatus,
        confidenceDelta: Double = 0.0,
        nowMs: Long = System.currentTimeMillis(),
    ): ExperienceMemoryEntity? {
        val existing = store.getExperienceMemory(experienceId) ?: return null
        val updated = existing.copy(
            status = newStatus,
            confidenceScore = (existing.confidenceScore + confidenceDelta).coerceIn(0.0, 1.0),
            lastVerifiedAtMs = if (newStatus == KnowledgeStatus.VERIFIED || newStatus == KnowledgeStatus.APPROVED_CROSS_PROJECT) {
                nowMs
            } else {
                existing.lastVerifiedAtMs
            },
        )
        store.upsertExperienceMemory(updated)
        invalidateCache(existing.ownerId)
        return updated
    }

    fun revokeExperience(experienceId: String, reason: String = "Revoked by developer"): Boolean {
        val existing = store.getExperienceMemory(experienceId) ?: return false
        store.upsertExperienceMemory(existing.copy(status = KnowledgeStatus.REVOKED))
        invalidateCache(existing.ownerId)
        store.insertLearningEvent(
            LearningEventEntity(
                ownerId = existing.ownerId,
                projectId = existing.sourceProjectId,
                experienceId = experienceId,
                eventType = LearningEventType.KNOWLEDGE_REJECTED,
                summary = "Revoked experience '${existing.title}'",
                details = reason,
            ),
        )
        return true
    }

    fun deleteExperience(experienceId: String): Boolean {
        val existing = store.getExperienceMemory(experienceId) ?: return false
        store.deleteExperienceMemory(experienceId)
        invalidateCache(existing.ownerId)
        store.insertLearningEvent(
            LearningEventEntity(
                ownerId = existing.ownerId,
                projectId = existing.sourceProjectId,
                experienceId = experienceId,
                eventType = LearningEventType.KNOWLEDGE_DELETED,
                summary = "Deleted experience '${existing.title}' and invalidated caches",
            ),
        )
        return true
    }

    fun clearProjectExperiences(ownerId: String, projectId: String) {
        store.deleteExperiencesForProject(ownerId, projectId)
        invalidateCache(ownerId)
        store.insertLearningEvent(
            LearningEventEntity(
                ownerId = ownerId,
                projectId = projectId,
                eventType = LearningEventType.KNOWLEDGE_DELETED,
                summary = "Cleared all experiences for project $projectId",
            ),
        )
    }

    fun deleteAllOwnerExperiences(ownerId: String) {
        store.deleteAllExperiencesForOwner(ownerId)
        invalidateCache(ownerId)
    }

    fun listOwnerExperiences(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        limit: Int = 500,
        offset: Int = 0,
    ): List<ExperienceMemoryEntity> {
        if (offset == 0 && limit >= 500) {
            ownerCache.get(ownerId)?.let { return it }
            val loaded = store.listExperienceMemories(ownerId, includeDeleted = false, limit = limit, offset = 0)
            ownerCache.put(ownerId, loaded)
            return loaded
        }
        return store.listExperienceMemories(ownerId, includeDeleted = false, limit = limit, offset = offset)
    }

    fun exportDeveloperKnowledge(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        nowMs: Long = System.currentTimeMillis(),
    ): ExportedDeveloperKnowledge {
        return ExportedDeveloperKnowledge(
            ownerId = ownerId,
            exportedAtMs = nowMs,
            preferences = store.listDeveloperPreferences(ownerId, includeInactive = true),
            experiences = store.listExperienceMemories(ownerId, includeDeleted = false, limit = 10_000, offset = 0),
            policies = store.listProjectKnowledgePolicies(ownerId),
        )
    }

    fun getEffectivePolicy(ownerId: String, projectId: String): ProjectKnowledgePolicyEntity {
        val projectPolicy = store.getProjectKnowledgePolicy(ownerId, projectId)
        val globalPolicy = store.getProjectKnowledgePolicy(ownerId, ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID)
            ?: ProjectKnowledgePolicyEntity(ownerId = ownerId)
        if (projectPolicy == null) return globalPolicy
        return projectPolicy.copy(
            learningEnabled = globalPolicy.learningEnabled && projectPolicy.learningEnabled,
            allowCrossProjectExport = globalPolicy.allowCrossProjectExport && projectPolicy.allowCrossProjectExport,
            allowCrossProjectImport = globalPolicy.allowCrossProjectImport && projectPolicy.allowCrossProjectImport,
        )
    }

    fun invalidateCache(ownerId: String? = null) {
        if (ownerId == null) {
            ownerCache.clear()
        } else {
            ownerCache.clear()
        }
    }

    fun trimCacheUnderPressure() {
        ownerCache.trimToBytes(0L)
    }

    private fun enforceRetentionLimit(
        ownerId: String,
        maxRetained: Int,
        retentionDays: Int,
        nowMs: Long,
    ) {
        val all = store.listExperienceMemories(ownerId, includeDeleted = false, limit = 5_000, offset = 0)
        val cutoffMs = if (retentionDays > 0) nowMs - (retentionDays.toLong() * 86_400_000L) else 0L

        // Expire old unverified candidates beyond retentionDays
        val expiredCandidates = all.filter {
            it.status == KnowledgeStatus.CANDIDATE && cutoffMs > 0L && it.createdAtMs < cutoffMs
        }
        expiredCandidates.forEach { store.deleteExperienceMemory(it.experienceId) }

        val remaining = if (expiredCandidates.isEmpty()) all else {
            store.listExperienceMemories(ownerId, includeDeleted = false, limit = 5_000, offset = 0)
        }
        if (remaining.size > maxRetained && maxRetained > 0) {
            val toEvict = remaining
                .sortedWith(
                    compareBy<ExperienceMemoryEntity> {
                        when (it.status) {
                            KnowledgeStatus.APPROVED_CROSS_PROJECT -> 3
                            KnowledgeStatus.VERIFIED -> 2
                            KnowledgeStatus.CANDIDATE -> 1
                            else -> 0
                        }
                    }.thenBy { it.confidenceScore }.thenBy { it.createdAtMs },
                )
                .take(remaining.size - maxRetained)
            toEvict.forEach { store.deleteExperienceMemory(it.experienceId) }
            invalidateCache(ownerId)
        }
    }

    private fun sanitizeExperience(exp: ExperienceMemoryEntity): ExperienceMemoryEntity = exp.copy(
        title = SecretSanitizer.sanitize(exp.title.trim()).take(160),
        problemDescription = SecretSanitizer.sanitize(exp.problemDescription.trim()).take(1_600),
        errorSymptoms = SecretSanitizer.sanitize(exp.errorSymptoms.trim()).take(1_200),
        rootCause = SecretSanitizer.sanitize(exp.rootCause.trim()).take(1_000),
        diagnosticProcedure = SecretSanitizer.sanitize(exp.diagnosticProcedure.trim()).take(1_000),
        solution = SecretSanitizer.sanitize(exp.solution.trim()).take(1_600),
        alternativeSolutions = exp.alternativeSolutions.map { SecretSanitizer.sanitize(it.trim()).take(500) }.filter(String::isNotBlank),
        failedAttemptDetails = SecretSanitizer.sanitize(exp.failedAttemptDetails.trim()).take(1_000),
        tags = exp.tags.map { SecretSanitizer.sanitize(it.trim().lowercase()) }.filter(String::isNotBlank).distinct().take(12),
    )
}

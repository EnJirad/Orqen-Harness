package com.jarves.mh.multiagent.intelligence

import com.jarves.mh.multiagent.persistence.OrqenTaskStore
import com.jarves.mh.multiagent.persistence.SecretSanitizer

/**
 * Phase 1 — Developer Intelligence Engine.
 *
 * Progressively learns developer preferences from real observed interactions and explicit
 * instructions/corrections, persisted durably in [OrqenTaskStore].
 *
 * Guarantees:
 * - Never pre-populates invented observations.
 * - One isolated inferred instruction stays a low-confidence candidate (not permanent).
 * - Repeated observations increase confidence and promote to permanent.
 * - Explicit instructions/corrections override inferred preferences.
 * - Contradictory observations are reconciled without silently clobbering user overrides.
 * - Project-private source code, credentials, and sensitive personal attributes are rejected.
 */
class DeveloperProfileEngine(
    private val store: OrqenTaskStore,
) {
    private val privateCodeIndicators = listOf(
        "package ", "import ", "class ", "fun ", "-----BEGIN ", "/data/user/", "/workspace/",
    )

    fun observePreference(observation: PreferenceObservation): DeveloperPreferenceEntity? {
        val ownerId = observation.ownerId.trim().ifBlank { DeveloperPreferenceEntity.DEFAULT_OWNER_ID }
        val policy = resolveEffectivePolicy(ownerId)
        if (!policy.learningEnabled || policy.learningMode == LearningMode.DISABLED) {
            return null
        }

        val normalizedKey = normalizeKey(observation.key)
        val rawValue = observation.value.trim()
        if (normalizedKey.isBlank() || rawValue.isBlank()) return null

        // Privacy & isolation guard: reject secrets or raw source code dumps as global preferences
        if (SecretSanitizer.containsSensitiveSecret(rawValue) || looksLikePrivateSourceCode(rawValue)) {
            return null
        }

        val cleanValue = SecretSanitizer.sanitize(rawValue).take(MAX_PREFERENCE_VALUE_CHARS)
        val cleanNotes = SecretSanitizer.sanitize(observation.notes.trim()).take(300)
        val now = observation.observedAtMs
        val isExplicit = observation.sourceType in setOf(
            PreferenceSourceType.EXPLICIT_INSTRUCTION,
            PreferenceSourceType.EXPLICIT_CORRECTION,
            PreferenceSourceType.MANUAL_UI_EDIT,
        )

        val existing = store.listDeveloperPreferences(ownerId, includeInactive = true)
            .firstOrNull { it.category == observation.category && normalizeKey(it.key) == normalizedKey }

        if (existing == null) {
            val initialConfidence = when (observation.sourceType) {
                PreferenceSourceType.EXPLICIT_CORRECTION,
                PreferenceSourceType.EXPLICIT_INSTRUCTION,
                PreferenceSourceType.MANUAL_UI_EDIT,
                -> 1.0
                PreferenceSourceType.ACCEPTED_RECOMMENDATION -> 0.45
                else -> 0.35
            }
            val created = DeveloperPreferenceEntity(
                profileId = "profile-$ownerId",
                ownerId = ownerId,
                category = observation.category,
                key = normalizedKey,
                value = cleanValue,
                confidenceScore = initialConfidence,
                evidenceCount = 1,
                sourceType = observation.sourceType,
                firstObservedAtMs = now,
                lastObservedAtMs = now,
                explicitlyConfirmed = isExplicit,
                userOverride = isExplicit,
                active = true,
                reviewAfterMs = now + DEFAULT_REVIEW_INTERVAL_MS,
                notes = cleanNotes,
            )
            store.upsertDeveloperPreference(created)
            recordPreferenceEvent(
                ownerId = ownerId,
                eventType = if (isExplicit) LearningEventType.PREFERENCE_CONFIRMED else LearningEventType.PREFERENCE_OBSERVED,
                summary = "Preference '${created.key}' = '${created.value}' (${observation.sourceType.name})",
                timestampMs = now,
            )
            return created
        }

        val sameValue = existing.value.equals(cleanValue, ignoreCase = true)

        // Explicit corrections / instructions always take priority
        if (isExplicit) {
            val overridden = existing.copy(
                value = cleanValue,
                confidenceScore = 1.0,
                evidenceCount = existing.evidenceCount + 1,
                sourceType = observation.sourceType,
                lastObservedAtMs = now,
                explicitlyConfirmed = true,
                userOverride = true,
                active = true,
                reviewAfterMs = now + DEFAULT_REVIEW_INTERVAL_MS,
                conflictingValuesObserved = if (sameValue) {
                    existing.conflictingValuesObserved
                } else {
                    (existing.conflictingValuesObserved + existing.value).distinct().takeLast(5)
                },
                notes = cleanNotes.ifBlank { existing.notes },
            )
            store.upsertDeveloperPreference(overridden)
            recordPreferenceEvent(
                ownerId = ownerId,
                eventType = if (sameValue) LearningEventType.PREFERENCE_CONFIRMED else LearningEventType.PREFERENCE_OVERRIDDEN,
                summary = "Explicitly set preference '${overridden.key}' = '${overridden.value}'",
                timestampMs = now,
            )
            return overridden
        }

        // Non-explicit observation matching existing value: increase evidence & confidence
        if (sameValue) {
            val nextEvidence = existing.evidenceCount + 1
            val boostedConfidence = (existing.confidenceScore + CONFIDENCE_STEP).coerceAtMost(0.95)
            val updated = existing.copy(
                confidenceScore = if (existing.userOverride) 1.0 else boostedConfidence,
                evidenceCount = nextEvidence,
                lastObservedAtMs = now,
                active = true,
                reviewAfterMs = now + DEFAULT_REVIEW_INTERVAL_MS,
                notes = cleanNotes.ifBlank { existing.notes },
            )
            store.upsertDeveloperPreference(updated)
            recordPreferenceEvent(
                ownerId = ownerId,
                eventType = LearningEventType.PREFERENCE_OBSERVED,
                summary = "Reinforced preference '${updated.key}' (evidence=${updated.evidenceCount}, conf=${"%.2f".format(updated.confidenceScore)})",
                timestampMs = now,
            )
            return updated
        }

        // Contradictory inferred observation:
        // Never silently overwrite an explicit user override; record conflict for review.
        val conflicts = (existing.conflictingValuesObserved + cleanValue).distinct().takeLast(5)
        if (existing.userOverride || existing.explicitlyConfirmed) {
            val preserved = existing.copy(
                lastObservedAtMs = now,
                conflictingValuesObserved = conflicts,
            )
            store.upsertDeveloperPreference(preserved)
            recordPreferenceEvent(
                ownerId = ownerId,
                eventType = LearningEventType.PREFERENCE_OBSERVED,
                summary = "Observed conflicting value '$cleanValue' for confirmed preference '${existing.key}'; preserved explicit value '${existing.value}'.",
                timestampMs = now,
            )
            return preserved
        }

        // Contradictory inferred observation on an unconfirmed preference:
        // Reconcile by reducing confidence so it drops back to candidate review until confirmed.
        val reconciledConfidence = (existing.confidenceScore - CONTRADICTION_PENALTY).coerceAtLeast(0.20)
        val reconciled = existing.copy(
            confidenceScore = reconciledConfidence,
            lastObservedAtMs = now,
            conflictingValuesObserved = conflicts,
            notes = "Contradictory observation recorded: '$cleanValue' vs '${existing.value}'",
        )
        store.upsertDeveloperPreference(reconciled)
        recordPreferenceEvent(
            ownerId = ownerId,
            eventType = LearningEventType.PREFERENCE_OBSERVED,
            summary = "Reconciled conflicting preference '${existing.key}': confidence lowered to ${"%.2f".format(reconciledConfidence)}",
            timestampMs = now,
        )
        return reconciled
    }

    fun setExplicitPreference(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        category: PreferenceCategory,
        key: String,
        value: String,
        isCorrection: Boolean = false,
        notes: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): DeveloperPreferenceEntity? = observePreference(
        PreferenceObservation(
            ownerId = ownerId,
            category = category,
            key = key,
            value = value,
            sourceType = if (isCorrection) PreferenceSourceType.EXPLICIT_CORRECTION else PreferenceSourceType.EXPLICIT_INSTRUCTION,
            notes = notes,
            observedAtMs = nowMs,
        ),
    )

    fun confirmPreference(preferenceId: String, nowMs: Long = System.currentTimeMillis()): DeveloperPreferenceEntity? {
        val existing = store.getDeveloperPreference(preferenceId) ?: return null
        val confirmed = existing.copy(
            explicitlyConfirmed = true,
            confidenceScore = 1.0,
            active = true,
            lastObservedAtMs = nowMs,
            reviewAfterMs = nowMs + DEFAULT_REVIEW_INTERVAL_MS,
        )
        store.upsertDeveloperPreference(confirmed)
        recordPreferenceEvent(
            ownerId = confirmed.ownerId,
            eventType = LearningEventType.PREFERENCE_CONFIRMED,
            summary = "Confirmed preference '${confirmed.key}' = '${confirmed.value}'",
            timestampMs = nowMs,
        )
        return confirmed
    }

    fun editPreference(
        preferenceId: String,
        newValue: String,
        notes: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): DeveloperPreferenceEntity? {
        val existing = store.getDeveloperPreference(preferenceId) ?: return null
        if (SecretSanitizer.containsSensitiveSecret(newValue) || looksLikePrivateSourceCode(newValue)) {
            return null
        }
        val edited = existing.copy(
            value = SecretSanitizer.sanitize(newValue.trim()).take(MAX_PREFERENCE_VALUE_CHARS),
            sourceType = PreferenceSourceType.MANUAL_UI_EDIT,
            explicitlyConfirmed = true,
            userOverride = true,
            confidenceScore = 1.0,
            active = true,
            lastObservedAtMs = nowMs,
            conflictingValuesObserved = emptyList(),
            notes = notes?.let { SecretSanitizer.sanitize(it.trim()).take(300) } ?: existing.notes,
        )
        store.upsertDeveloperPreference(edited)
        return edited
    }

    fun deactivatePreference(preferenceId: String): Boolean {
        val existing = store.getDeveloperPreference(preferenceId) ?: return false
        store.upsertDeveloperPreference(existing.copy(active = false))
        return true
    }

    fun deletePreference(preferenceId: String): Boolean {
        val existing = store.getDeveloperPreference(preferenceId) ?: return false
        store.deleteDeveloperPreference(preferenceId)
        recordPreferenceEvent(
            ownerId = existing.ownerId,
            eventType = LearningEventType.KNOWLEDGE_DELETED,
            summary = "Deleted developer preference '${existing.key}'",
        )
        return true
    }

    fun deleteAllPreferences(ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID) {
        store.deleteAllDeveloperPreferences(ownerId)
        recordPreferenceEvent(
            ownerId = ownerId,
            eventType = LearningEventType.KNOWLEDGE_DELETED,
            summary = "Deleted all developer preferences for owner $ownerId",
        )
    }

    fun getProfileSnapshot(ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID): DeveloperProfileSnapshot {
        val all = store.listDeveloperPreferences(ownerId, includeInactive = true)
        val active = all.filter { it.active }
        val confirmed = active.filter { it.isPermanent }
        val candidates = active.filter { !it.isPermanent }
        val inactive = all.filter { !it.active }
        val lastUpdated = all.maxOfOrNull { it.lastObservedAtMs } ?: 0L
        return DeveloperProfileSnapshot(
            profileId = "profile-$ownerId",
            ownerId = ownerId,
            confirmedPreferences = confirmed,
            candidatePreferences = candidates,
            inactivePreferences = inactive,
            lastUpdatedAtMs = lastUpdated,
        )
    }

    fun listReviewableOutdatedPreferences(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DeveloperPreferenceEntity> {
        return store.listDeveloperPreferences(ownerId, includeInactive = false).filter { pref ->
            (pref.reviewAfterMs != null && nowMs >= pref.reviewAfterMs) ||
                (pref.expiresAtMs != null && nowMs >= pref.expiresAtMs) ||
                pref.conflictingValuesObserved.isNotEmpty()
        }
    }

    /**
     * Selects only the permanent preferences that materially affect the current task & role,
     * avoiding dumping the entire developer profile into every LLM prompt.
     */
    fun selectRelevantPreferencesForTask(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        taskQuery: String,
        role: AgentIntelligenceRole,
        limit: Int = 5,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DeveloperPreferenceEntity> {
        val permanent = store.listDeveloperPreferences(ownerId, includeInactive = false)
            .filter { it.isPermanent && (it.expiresAtMs == null || it.expiresAtMs > nowMs) }
        if (permanent.isEmpty()) return emptyList()

        val roleCategories = when (role) {
            AgentIntelligenceRole.SPV -> setOf(
                PreferenceCategory.PLANNING_PREFERENCE,
                PreferenceCategory.DEVELOPMENT_STYLE,
                PreferenceCategory.COLLABORATION,
                PreferenceCategory.COMMUNICATION,
                PreferenceCategory.COST_AND_PERFORMANCE,
                PreferenceCategory.PROJECT_STANDARDS,
            )
            AgentIntelligenceRole.DEV -> setOf(
                PreferenceCategory.DEVELOPMENT_STYLE,
                PreferenceCategory.CODE_QUALITY,
                PreferenceCategory.UI_PREFERENCE,
                PreferenceCategory.TECHNICAL_PRIORITIES,
                PreferenceCategory.PROJECT_STANDARDS,
                PreferenceCategory.TOOLING_AND_WORKFLOW,
            )
            AgentIntelligenceRole.QA -> setOf(
                PreferenceCategory.CODE_QUALITY,
                PreferenceCategory.TECHNICAL_PRIORITIES,
                PreferenceCategory.PROJECT_STANDARDS,
                PreferenceCategory.TOOLING_AND_WORKFLOW,
            )
            AgentIntelligenceRole.REVIEWER -> setOf(
                PreferenceCategory.CODE_QUALITY,
                PreferenceCategory.PROJECT_STANDARDS,
                PreferenceCategory.TECHNICAL_PRIORITIES,
                PreferenceCategory.UI_PREFERENCE,
            )
        }

        val queryTokens = tokenize(taskQuery)
        return permanent
            .filter { it.category in roleCategories || hasTokenOverlap(it, queryTokens) }
            .sortedByDescending { pref ->
                val overrideBoost = if (pref.userOverride) 2.0 else 0.0
                val overlapBoost = if (hasTokenOverlap(pref, queryTokens)) 1.5 else 0.0
                val roleBoost = if (pref.category in roleCategories) 0.8 else 0.0
                overrideBoost + overlapBoost + roleBoost + pref.confidenceScore
            }
            .take(limit.coerceAtLeast(0))
    }

    private fun resolveEffectivePolicy(ownerId: String): ProjectKnowledgePolicyEntity {
        return store.getProjectKnowledgePolicy(ownerId, ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID)
            ?: ProjectKnowledgePolicyEntity(ownerId = ownerId)
    }

    private fun recordPreferenceEvent(
        ownerId: String,
        eventType: LearningEventType,
        summary: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        store.insertLearningEvent(
            LearningEventEntity(
                ownerId = ownerId,
                eventType = eventType,
                summary = summary,
                timestampMs = timestampMs,
            ),
        )
    }

    private fun normalizeKey(key: String): String = key.trim()
        .lowercase()
        .replace(Regex("[^a-z0-9_\\-]+"), "_")
        .trim('_')
        .take(64)

    private fun looksLikePrivateSourceCode(value: String): Boolean {
        if (value.length > MAX_PREFERENCE_VALUE_CHARS) return true
        if (value.count { it == '\n' } >= 4) return true
        return privateCodeIndicators.any { value.contains(it, ignoreCase = false) }
    }

    private fun hasTokenOverlap(pref: DeveloperPreferenceEntity, queryTokens: Set<String>): Boolean {
        if (queryTokens.isEmpty()) return false
        val prefTokens = tokenize("${pref.key} ${pref.value} ${pref.category.name}")
        return queryTokens.any { it in prefTokens }
    }

    private fun tokenize(text: String): Set<String> = text.lowercase()
        .split(Regex("[^a-z0-9\\u0E00-\\u0E7F]+"))
        .filter { it.length >= 2 }
        .toSet()

    companion object {
        private const val MAX_PREFERENCE_VALUE_CHARS = 240
        private const val CONFIDENCE_STEP = 0.25
        private const val CONTRADICTION_PENALTY = 0.25
        private const val DEFAULT_REVIEW_INTERVAL_MS = 90L * 24L * 60L * 60L * 1000L // 90 days
    }
}

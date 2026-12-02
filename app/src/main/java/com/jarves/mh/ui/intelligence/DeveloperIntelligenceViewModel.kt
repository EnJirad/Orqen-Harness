package com.jarves.mh.ui.intelligence

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarves.mh.multiagent.intelligence.AdaptiveConfigMode
import com.jarves.mh.multiagent.intelligence.AdaptiveConfigRequest
import com.jarves.mh.multiagent.intelligence.AdaptiveConfigurationHistoryEntity
import com.jarves.mh.multiagent.intelligence.AdaptiveConfigurationRecommendation
import com.jarves.mh.multiagent.intelligence.AdaptiveTaskPreset
import com.jarves.mh.multiagent.intelligence.CrossProjectApprovalMode
import com.jarves.mh.multiagent.intelligence.CrossProjectReviewDecision
import com.jarves.mh.multiagent.intelligence.DeveloperIntelligenceCoordinator
import com.jarves.mh.multiagent.intelligence.DeveloperPreferenceEntity
import com.jarves.mh.multiagent.intelligence.DeveloperProfileSnapshot
import com.jarves.mh.multiagent.intelligence.ExperienceCategory
import com.jarves.mh.multiagent.intelligence.ExperienceMemoryEntity
import com.jarves.mh.multiagent.intelligence.ExportedDeveloperKnowledge
import com.jarves.mh.multiagent.intelligence.KnowledgeReviewEntity
import com.jarves.mh.multiagent.intelligence.KnowledgeStatus
import com.jarves.mh.multiagent.intelligence.LearningEventEntity
import com.jarves.mh.multiagent.intelligence.LearningEventType
import com.jarves.mh.multiagent.intelligence.LearningMode
import com.jarves.mh.multiagent.intelligence.PreferenceCategory
import com.jarves.mh.multiagent.intelligence.ProjectKnowledgePolicyEntity
import com.jarves.mh.multiagent.persistence.SecretSanitizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

enum class IntelligenceTab {
    DASHBOARD,
    EXPERIENCES,
    CROSS_PROJECT,
    ADVISOR,
    CONTROLS,
}

data class DeveloperIntelligenceUiState(
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val activeProjectId: String = ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID,
    val selectedTab: IntelligenceTab = IntelligenceTab.DASHBOARD,
    val isLoading: Boolean = false,
    val profileSnapshot: DeveloperProfileSnapshot = DeveloperProfileSnapshot(
        profileId = DeveloperPreferenceEntity.DEFAULT_PROFILE_ID,
        ownerId = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        confirmedPreferences = emptyList(),
        candidatePreferences = emptyList(),
        inactivePreferences = emptyList(),
        lastUpdatedAtMs = 0L,
    ),
    val experiences: List<ExperienceMemoryEntity> = emptyList(),
    val searchQuery: String = "",
    val selectedCategory: ExperienceCategory? = null,
    val selectedStatus: KnowledgeStatus? = null,
    val pendingCrossProjectQueue: List<ExperienceMemoryEntity> = emptyList(),
    val knowledgeReviews: List<KnowledgeReviewEntity> = emptyList(),
    val learningEvents: List<LearningEventEntity> = emptyList(),
    val globalPolicy: ProjectKnowledgePolicyEntity = ProjectKnowledgePolicyEntity(),
    val projectPolicies: List<ProjectKnowledgePolicyEntity> = emptyList(),
    val availableProjectIds: List<String> = emptyList(),
    val selectedPreset: AdaptiveTaskPreset = AdaptiveTaskPreset.SIMPLE_ANDROID_DEVELOPMENT,
    val adaptiveMode: AdaptiveConfigMode = AdaptiveConfigMode.AUTO,
    val maxTaskCostUsd: Double = 5.0,
    val recommendation: AdaptiveConfigurationRecommendation? = null,
    val configHistory: List<AdaptiveConfigurationHistoryEntity> = emptyList(),
    val estimatedStorageBytes: Long = 0L,
    val exportedJson: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val filteredExperiences: List<ExperienceMemoryEntity>
        get() = experiences.filter { exp ->
            val matchesCategory = selectedCategory == null || exp.category == selectedCategory
            val matchesStatus = selectedStatus == null || exp.status == selectedStatus
            val q = searchQuery.trim().lowercase()
            val matchesQuery = q.isBlank() ||
                exp.title.lowercase().contains(q) ||
                exp.problemDescription.lowercase().contains(q) ||
                exp.rootCause.lowercase().contains(q) ||
                exp.solution.lowercase().contains(q) ||
                exp.sourceProjectId.lowercase().contains(q) ||
                exp.tags.any { it.lowercase().contains(q) }
            matchesCategory && matchesStatus && matchesQuery
        }

    val totalPreferencesCount: Int
        get() = profileSnapshot.confirmedPreferences.size + profileSnapshot.candidatePreferences.size
}

class DeveloperIntelligenceViewModel(
    private val coordinator: DeveloperIntelligenceCoordinator,
    private val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    activeProjectId: String? = null,
    knownProjectIds: List<String> = emptyList(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val customScope: CoroutineScope? = null,
) : ViewModel() {

    private val workScope: CoroutineScope
        get() = customScope ?: viewModelScope

    private val resolvedActiveProjectId = activeProjectId?.takeIf { it.isNotBlank() }
        ?: ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID

    private val initialKnownProjects = knownProjectIds.filter { it.isNotBlank() }.distinct()

    private val _uiState = MutableStateFlow(
        DeveloperIntelligenceUiState(
            ownerId = ownerId,
            activeProjectId = resolvedActiveProjectId,
            availableProjectIds = initialKnownProjects,
        ),
    )
    val uiState: StateFlow<DeveloperIntelligenceUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun selectTab(tab: IntelligenceTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectCategoryFilter(category: ExperienceCategory?) {
        _uiState.update { it.copy(selectedCategory = category) }
    }

    fun selectStatusFilter(status: KnowledgeStatus?) {
        _uiState.update { it.copy(selectedStatus = status) }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun dismissExportPreview() {
        _uiState.update { it.copy(exportedJson = null) }
    }

    fun refresh() {
        workScope.launch(ioDispatcher) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                val snapshot = coordinator.profileEngine.getProfileSnapshot(ownerId)
                val experiences = coordinator.experienceRepository.listOwnerExperiences(ownerId)
                val pendingQueue = experiences.filter { exp ->
                    !exp.isDeleted && (
                        exp.status == KnowledgeStatus.VERIFIED ||
                            (exp.status == KnowledgeStatus.CANDIDATE && exp.hasRealVerificationEvidence)
                        )
                }.sortedByDescending { it.confidenceScore }

                val reviews = loadRecentReviews(experiences)
                val events = coordinator.store.listLearningEvents(ownerId = ownerId, projectId = null, limit = 100)
                val allPolicies = coordinator.store.listProjectKnowledgePolicies(ownerId)
                val globalPolicy = allPolicies.firstOrNull {
                    it.projectId == ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID
                } ?: ProjectKnowledgePolicyEntity(ownerId = ownerId)
                val projectPolicies = allPolicies.filter {
                    it.projectId != ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID
                }

                val discoveredProjects = buildSet {
                    addAll(initialKnownProjects)
                    if (resolvedActiveProjectId != ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID) {
                        add(resolvedActiveProjectId)
                    }
                    experiences.forEach { if (it.sourceProjectId.isNotBlank()) add(it.sourceProjectId) }
                    projectPolicies.forEach { if (it.projectId.isNotBlank()) add(it.projectId) }
                }.toList().sorted()

                val current = _uiState.value
                val recommendation = coordinator.configurationAdvisor.recommendConfiguration(
                    AdaptiveConfigRequest(
                        ownerId = ownerId,
                        projectId = current.activeProjectId,
                        preset = current.selectedPreset,
                        mode = current.adaptiveMode,
                        maxTaskCostUsd = current.maxTaskCostUsd,
                    ),
                )
                val history = coordinator.store.listAdaptiveConfigHistory(
                    ownerId = ownerId,
                    projectId = null,
                    limit = 50,
                )
                val storageBytes = estimateStorageBytes(snapshot, experiences, events)

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        profileSnapshot = snapshot,
                        experiences = experiences,
                        pendingCrossProjectQueue = pendingQueue,
                        knowledgeReviews = reviews,
                        learningEvents = events,
                        globalPolicy = globalPolicy,
                        projectPolicies = projectPolicies,
                        availableProjectIds = discoveredProjects,
                        recommendation = recommendation,
                        configHistory = history,
                        estimatedStorageBytes = storageBytes,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Failed to load Developer Intelligence state",
                    )
                }
            }
        }
    }

    // ==================== DEVELOPER PROFILE ACTIONS ====================

    fun addOrUpdatePreference(
        category: PreferenceCategory,
        key: String,
        value: String,
        notes: String = "",
    ) {
        workScope.launch(ioDispatcher) {
            val saved = coordinator.profileEngine.setExplicitPreference(
                ownerId = ownerId,
                category = category,
                key = key,
                value = value,
                isCorrection = false,
                notes = notes,
            )
            if (saved == null) {
                _uiState.update {
                    it.copy(errorMessage = "Preference rejected (empty, contains secrets, or learning disabled).")
                }
            } else {
                _uiState.update { it.copy(statusMessage = "Saved preference '${saved.key}'.", errorMessage = null) }
                refresh()
            }
        }
    }

    fun editPreference(preferenceId: String, newValue: String, notes: String? = null) {
        workScope.launch(ioDispatcher) {
            val edited = coordinator.profileEngine.editPreference(preferenceId, newValue, notes)
            if (edited == null) {
                _uiState.update {
                    it.copy(errorMessage = "Could not update preference (invalid value or contains secrets).")
                }
            } else {
                _uiState.update { it.copy(statusMessage = "Updated preference '${edited.key}'.", errorMessage = null) }
                refresh()
            }
        }
    }

    fun confirmPreference(preferenceId: String) {
        workScope.launch(ioDispatcher) {
            val confirmed = coordinator.profileEngine.confirmPreference(preferenceId)
            if (confirmed != null) {
                _uiState.update { it.copy(statusMessage = "Confirmed preference '${confirmed.key}'.", errorMessage = null) }
                refresh()
            }
        }
    }

    fun deactivatePreference(preferenceId: String) {
        workScope.launch(ioDispatcher) {
            if (coordinator.profileEngine.deactivatePreference(preferenceId)) {
                _uiState.update { it.copy(statusMessage = "Preference deactivated.", errorMessage = null) }
                refresh()
            }
        }
    }

    fun deletePreference(preferenceId: String) {
        workScope.launch(ioDispatcher) {
            if (coordinator.profileEngine.deletePreference(preferenceId)) {
                _uiState.update { it.copy(statusMessage = "Preference deleted.", errorMessage = null) }
                refresh()
            }
        }
    }

    // ==================== EXPERIENCE & CROSS-PROJECT ACTIONS ====================

    fun approveForCrossProject(
        experienceId: String,
        targetProjectId: String = _uiState.value.activeProjectId,
        rationale: String = "Approved by developer in Cross-Project Knowledge Review Queue.",
    ) {
        workScope.launch(ioDispatcher) {
            val exp = coordinator.store.getExperienceMemory(experienceId) ?: return@launch
            coordinator.experienceRepository.updateStatus(
                experienceId = experienceId,
                newStatus = KnowledgeStatus.APPROVED_CROSS_PROJECT,
                confidenceDelta = 0.05,
            )
            coordinator.store.insertKnowledgeReview(
                KnowledgeReviewEntity(
                    experienceId = experienceId,
                    ownerId = ownerId,
                    sourceProjectId = exp.sourceProjectId,
                    targetProjectId = targetProjectId,
                    decision = CrossProjectReviewDecision.APPROVED,
                    compatibilityScore = exp.confidenceScore.coerceIn(0.0, 1.0),
                    rationale = SecretSanitizer.sanitize(rationale),
                    reviewerId = "developer-human-review",
                ),
            )
            coordinator.store.insertLearningEvent(
                LearningEventEntity(
                    ownerId = ownerId,
                    projectId = exp.sourceProjectId,
                    experienceId = experienceId,
                    eventType = LearningEventType.KNOWLEDGE_APPROVED,
                    summary = "Approved '${exp.title}' for cross-project reuse",
                    details = rationale,
                ),
            )
            _uiState.update { it.copy(statusMessage = "Approved '${exp.title}' for cross-project reuse.", errorMessage = null) }
            refresh()
        }
    }

    fun rejectCrossProjectCandidate(
        experienceId: String,
        targetProjectId: String = _uiState.value.activeProjectId,
        reason: String = "Rejected by developer in Cross-Project Knowledge Review Queue.",
    ) {
        workScope.launch(ioDispatcher) {
            val exp = coordinator.store.getExperienceMemory(experienceId) ?: return@launch
            coordinator.experienceRepository.updateStatus(
                experienceId = experienceId,
                newStatus = KnowledgeStatus.REJECTED,
                confidenceDelta = -0.10,
            )
            coordinator.store.insertKnowledgeReview(
                KnowledgeReviewEntity(
                    experienceId = experienceId,
                    ownerId = ownerId,
                    sourceProjectId = exp.sourceProjectId,
                    targetProjectId = targetProjectId,
                    decision = CrossProjectReviewDecision.REJECTED,
                    compatibilityScore = 0.0,
                    rationale = SecretSanitizer.sanitize(reason),
                    reviewerId = "developer-human-review",
                ),
            )
            coordinator.store.insertLearningEvent(
                LearningEventEntity(
                    ownerId = ownerId,
                    projectId = exp.sourceProjectId,
                    experienceId = experienceId,
                    eventType = LearningEventType.KNOWLEDGE_REJECTED,
                    summary = "Rejected '${exp.title}' for cross-project reuse",
                    details = reason,
                ),
            )
            _uiState.update { it.copy(statusMessage = "Rejected '${exp.title}'.", errorMessage = null) }
            refresh()
        }
    }

    fun revokeExperience(experienceId: String) {
        workScope.launch(ioDispatcher) {
            if (coordinator.experienceRepository.revokeExperience(experienceId)) {
                _uiState.update { it.copy(statusMessage = "Experience revoked.", errorMessage = null) }
                refresh()
            }
        }
    }

    fun deleteExperience(experienceId: String) {
        workScope.launch(ioDispatcher) {
            if (coordinator.experienceRepository.deleteExperience(experienceId)) {
                _uiState.update { it.copy(statusMessage = "Experience deleted.", errorMessage = null) }
                refresh()
            }
        }
    }

    fun clearProjectExperiences(projectId: String) {
        workScope.launch(ioDispatcher) {
            coordinator.experienceRepository.clearProjectExperiences(ownerId, projectId)
            _uiState.update { it.copy(statusMessage = "Cleared experiences for project '$projectId'.", errorMessage = null) }
            refresh()
        }
    }

    fun deleteAllDeveloperMemories() {
        workScope.launch(ioDispatcher) {
            coordinator.profileEngine.deleteAllPreferences(ownerId)
            coordinator.experienceRepository.deleteAllOwnerExperiences(ownerId)
            _uiState.update {
                it.copy(
                    statusMessage = "Deleted all developer preferences and experience memories.",
                    errorMessage = null,
                    exportedJson = null,
                )
            }
            refresh()
        }
    }

    fun exportKnowledgeJson() {
        workScope.launch(ioDispatcher) {
            val exported = coordinator.experienceRepository.exportDeveloperKnowledge(ownerId)
            val json = serializeExportedKnowledge(exported)
            _uiState.update {
                it.copy(
                    exportedJson = json,
                    statusMessage = "Exported ${exported.preferences.size} preferences and ${exported.experiences.size} experiences.",
                    errorMessage = null,
                )
            }
        }
    }

    // ==================== AI PERFORMANCE ADVISOR ACTIONS ====================

    fun selectAdaptivePreset(preset: AdaptiveTaskPreset) {
        _uiState.update { it.copy(selectedPreset = preset) }
        previewAdaptiveConfig()
    }

    fun setAdaptiveMode(mode: AdaptiveConfigMode) {
        _uiState.update { it.copy(adaptiveMode = mode) }
        previewAdaptiveConfig()
    }

    fun setMaxTaskCostUsd(costUsd: Double) {
        val clamped = costUsd.coerceIn(0.10, 500.0)
        _uiState.update { it.copy(maxTaskCostUsd = clamped) }
        previewAdaptiveConfig()
    }

    fun previewAdaptiveConfig(projectId: String = _uiState.value.activeProjectId) {
        workScope.launch(ioDispatcher) {
            val current = _uiState.value
            val rec = coordinator.configurationAdvisor.recommendConfiguration(
                AdaptiveConfigRequest(
                    ownerId = ownerId,
                    projectId = projectId,
                    preset = current.selectedPreset,
                    mode = current.adaptiveMode,
                    maxTaskCostUsd = current.maxTaskCostUsd,
                ),
            )
            _uiState.update { it.copy(recommendation = rec) }
        }
    }

    fun applyOrSaveAdaptiveConfig(
        projectId: String = _uiState.value.activeProjectId,
        applyNow: Boolean = _uiState.value.adaptiveMode == AdaptiveConfigMode.AUTO,
        isTaskCurrentlyActive: Boolean = false,
    ) {
        workScope.launch(ioDispatcher) {
            val current = _uiState.value
            val rec = current.recommendation ?: coordinator.configurationAdvisor.recommendConfiguration(
                AdaptiveConfigRequest(
                    ownerId = ownerId,
                    projectId = projectId,
                    preset = current.selectedPreset,
                    mode = current.adaptiveMode,
                    maxTaskCostUsd = current.maxTaskCostUsd,
                    isTaskCurrentlyActive = isTaskCurrentlyActive,
                ),
            )
            val snapshot = coordinator.configurationAdvisor.recordConfigurationSnapshot(
                ownerId = ownerId,
                projectId = projectId,
                recommendation = rec,
                applyNow = applyNow,
                isTaskCurrentlyActive = isTaskCurrentlyActive,
            )
            val label = if (snapshot.applied) "Applied" else "Saved preview for"
            _uiState.update {
                it.copy(
                    statusMessage = "$label ${snapshot.preset.name} configuration.",
                    errorMessage = null,
                )
            }
            refresh()
        }
    }

    fun rollbackAdaptiveConfig(projectId: String, historyId: String) {
        workScope.launch(ioDispatcher) {
            val rolledBack = coordinator.configurationAdvisor.rollbackConfiguration(
                ownerId = ownerId,
                projectId = projectId,
                historyId = historyId,
            )
            if (rolledBack != null) {
                _uiState.update {
                    it.copy(
                        statusMessage = "Rolled back configuration snapshot ${rolledBack.historyId}.",
                        errorMessage = null,
                    )
                }
                refresh()
            }
        }
    }

    // ==================== PRIVACY & POLICY CONTROLS ====================

    fun updateGlobalPolicy(
        learningEnabled: Boolean = _uiState.value.globalPolicy.learningEnabled,
        learningMode: LearningMode = _uiState.value.globalPolicy.learningMode,
        crossProjectApprovalMode: CrossProjectApprovalMode = _uiState.value.globalPolicy.crossProjectApprovalMode,
        allowCrossProjectExport: Boolean = _uiState.value.globalPolicy.allowCrossProjectExport,
        allowCrossProjectImport: Boolean = _uiState.value.globalPolicy.allowCrossProjectImport,
        maxExperiencesRetained: Int = _uiState.value.globalPolicy.maxExperiencesRetained,
        retentionDays: Int = _uiState.value.globalPolicy.retentionDays,
    ) {
        workScope.launch(ioDispatcher) {
            val updated = _uiState.value.globalPolicy.copy(
                ownerId = ownerId,
                projectId = ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID,
                learningEnabled = learningEnabled,
                learningMode = learningMode,
                crossProjectApprovalMode = crossProjectApprovalMode,
                allowCrossProjectExport = allowCrossProjectExport,
                allowCrossProjectImport = allowCrossProjectImport,
                maxExperiencesRetained = maxExperiencesRetained.coerceIn(10, 10_000),
                retentionDays = retentionDays.coerceIn(7, 3650),
                updatedAtMs = System.currentTimeMillis(),
            )
            coordinator.store.upsertProjectKnowledgePolicy(updated)
            _uiState.update {
                it.copy(
                    globalPolicy = updated,
                    statusMessage = "Privacy & learning policy updated.",
                    errorMessage = null,
                )
            }
            refresh()
        }
    }

    fun updateProjectPolicy(
        projectId: String,
        learningEnabled: Boolean,
        allowCrossProjectExport: Boolean,
        allowCrossProjectImport: Boolean,
    ) {
        workScope.launch(ioDispatcher) {
            val base = coordinator.store.getProjectKnowledgePolicy(ownerId, projectId)
                ?: _uiState.value.globalPolicy.copy(projectId = projectId)
            val updated = base.copy(
                ownerId = ownerId,
                projectId = projectId,
                learningEnabled = learningEnabled,
                allowCrossProjectExport = allowCrossProjectExport,
                allowCrossProjectImport = allowCrossProjectImport,
                updatedAtMs = System.currentTimeMillis(),
            )
            coordinator.store.upsertProjectKnowledgePolicy(updated)
            _uiState.update {
                it.copy(statusMessage = "Updated sharing policy for project '$projectId'.", errorMessage = null)
            }
            refresh()
        }
    }

    // ==================== HELPERS ====================

    private fun loadRecentReviews(experiences: List<ExperienceMemoryEntity>): List<KnowledgeReviewEntity> {
        val byExp = experiences.take(40).flatMap { exp ->
            coordinator.store.listKnowledgeReviewsForExperience(exp.experienceId)
        }
        val byProject = if (resolvedActiveProjectId != ProjectKnowledgePolicyEntity.GLOBAL_POLICY_PROJECT_ID) {
            coordinator.store.listKnowledgeReviewsForProject(resolvedActiveProjectId, limit = 50)
        } else {
            emptyList()
        }
        return (byExp + byProject)
            .distinctBy { it.reviewId }
            .sortedByDescending { it.reviewedAtMs }
            .take(50)
    }

    private fun estimateStorageBytes(
        snapshot: DeveloperProfileSnapshot,
        experiences: List<ExperienceMemoryEntity>,
        events: List<LearningEventEntity>,
    ): Long {
        val prefBytes = (snapshot.confirmedPreferences + snapshot.candidatePreferences + snapshot.inactivePreferences)
            .sumOf { (it.key.length + it.value.length + it.notes.length + 64).toLong() }
        val expBytes = experiences.sumOf {
            (it.title.length + it.problemDescription.length + it.errorSymptoms.length +
                it.rootCause.length + it.solution.length + it.failedAttemptDetails.length + 128).toLong()
        }
        val eventBytes = events.sumOf { (it.summary.length + it.details.length + 48).toLong() }
        return prefBytes + expBytes + eventBytes
    }

    companion object {
        fun serializeExportedKnowledge(exported: ExportedDeveloperKnowledge): String {
            val root = JSONObject()
            root.put("ownerId", exported.ownerId)
            root.put("exportedAtMs", exported.exportedAtMs)

            val prefsArray = JSONArray()
            exported.preferences.forEach { pref ->
                prefsArray.put(
                    JSONObject()
                        .put("preferenceId", pref.preferenceId)
                        .put("category", pref.category.name)
                        .put("key", SecretSanitizer.sanitize(pref.key))
                        .put("value", SecretSanitizer.sanitize(pref.value))
                        .put("confidenceScore", pref.confidenceScore)
                        .put("evidenceCount", pref.evidenceCount)
                        .put("explicitlyConfirmed", pref.explicitlyConfirmed)
                        .put("userOverride", pref.userOverride)
                        .put("active", pref.active),
                )
            }
            root.put("preferences", prefsArray)

            val expsArray = JSONArray()
            exported.experiences.forEach { exp ->
                expsArray.put(
                    JSONObject()
                        .put("experienceId", exp.experienceId)
                        .put("sourceProjectId", exp.sourceProjectId)
                        .put("category", exp.category.name)
                        .put("title", SecretSanitizer.sanitize(exp.title))
                        .put("problemDescription", SecretSanitizer.sanitize(exp.problemDescription))
                        .put("rootCause", SecretSanitizer.sanitize(exp.rootCause))
                        .put("solution", SecretSanitizer.sanitize(exp.solution))
                        .put("status", exp.status.name)
                        .put("confidenceScore", exp.confidenceScore)
                        .put("reusabilityScore", exp.reusabilityScore)
                        .put("reuseCount", exp.reuseCount)
                        .put("tags", JSONArray(exp.tags)),
                )
            }
            root.put("experiences", expsArray)

            val policiesArray = JSONArray()
            exported.policies.forEach { pol ->
                policiesArray.put(
                    JSONObject()
                        .put("projectId", pol.projectId)
                        .put("learningEnabled", pol.learningEnabled)
                        .put("learningMode", pol.learningMode.name)
                        .put("crossProjectApprovalMode", pol.crossProjectApprovalMode.name)
                        .put("allowCrossProjectExport", pol.allowCrossProjectExport)
                        .put("allowCrossProjectImport", pol.allowCrossProjectImport)
                        .put("maxExperiencesRetained", pol.maxExperiencesRetained)
                        .put("retentionDays", pol.retentionDays),
                )
            }
            root.put("policies", policiesArray)
            return root.toString(2)
        }

        fun factory(
            coordinator: DeveloperIntelligenceCoordinator,
            ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
            activeProjectId: String? = null,
            knownProjectIds: List<String> = emptyList(),
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DeveloperIntelligenceViewModel(
                    coordinator = coordinator,
                    ownerId = ownerId,
                    activeProjectId = activeProjectId,
                    knownProjectIds = knownProjectIds,
                ) as T
            }
        }
    }
}

package com.jarves.mh.ui.intelligence

import com.jarves.mh.multiagent.intelligence.AdaptiveConfigMode
import com.jarves.mh.multiagent.intelligence.AdaptiveTaskPreset
import com.jarves.mh.multiagent.intelligence.CrossProjectApprovalMode
import com.jarves.mh.multiagent.intelligence.CrossProjectReviewDecision
import com.jarves.mh.multiagent.intelligence.DeveloperIntelligenceCoordinator
import com.jarves.mh.multiagent.intelligence.ExperienceCategory
import com.jarves.mh.multiagent.intelligence.ExperienceMemoryEntity
import com.jarves.mh.multiagent.intelligence.KnowledgeStatus
import com.jarves.mh.multiagent.intelligence.LearningMode
import com.jarves.mh.multiagent.intelligence.PreferenceCategory
import com.jarves.mh.multiagent.intelligence.PreferenceObservation
import com.jarves.mh.multiagent.intelligence.PreferenceSourceType
import com.jarves.mh.multiagent.intelligence.VerificationEvidenceRef
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperIntelligenceViewModelTest {

    private fun createVm(
        store: InMemoryOrqenTaskStore = InMemoryOrqenTaskStore(),
        activeProjectId: String = "proj-alpha",
        knownProjectIds: List<String> = listOf("proj-alpha", "proj-beta"),
    ): Pair<DeveloperIntelligenceCoordinator, DeveloperIntelligenceViewModel> {
        val coordinator = DeveloperIntelligenceCoordinator(store)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = DeveloperIntelligenceViewModel(
            coordinator = coordinator,
            activeProjectId = activeProjectId,
            knownProjectIds = knownProjectIds,
            ioDispatcher = Dispatchers.Unconfined,
            customScope = scope,
        )
        return coordinator to vm
    }

    private fun sampleVerifiedExperience(
        id: String = "exp-1",
        projectId: String = "proj-alpha",
        category: ExperienceCategory = ExperienceCategory.BUILD_FIX,
        title: String = "Fix Gradle Kotlin metadata mismatch",
        problemDescription: String = "Problem for $id in $projectId.",
        errorSymptoms: String = "Symptom signature for $id",
        rootCause: String = "Root cause isolated for $id.",
        solution: String = "Verified fix applied for $id.",
        tags: List<String> = listOf("tag-$id"),
        status: KnowledgeStatus = KnowledgeStatus.VERIFIED,
    ): ExperienceMemoryEntity = ExperienceMemoryEntity(
        experienceId = id,
        sourceProjectId = projectId,
        category = category,
        title = title,
        problemDescription = problemDescription,
        errorSymptoms = errorSymptoms,
        rootCause = rootCause,
        solution = solution,
        verificationMethod = "assembleOnlineDebug",
        verificationEvidenceRefs = listOf(
            VerificationEvidenceRef(
                evidenceId = "ev-$id",
                evidenceType = "BUILD",
                passed = true,
                summary = "assembleOnlineDebug succeeded",
                exitCode = 0,
            ),
        ),
        confidenceScore = 0.85,
        reusabilityScore = 0.80,
        tags = tags,
        status = status,
    )

    @Test
    fun developerProfile_addEditConfirmAndDelete_updatesUiStateAndRejectsSecrets() {
        val (coordinator, vm) = createVm()

        // Single inferred observation appears as pending candidate
        coordinator.profileEngine.observePreference(
            PreferenceObservation(
                category = PreferenceCategory.DEVELOPMENT_STYLE,
                key = "implementation_first",
                value = "Prefer code over long discussion",
                sourceType = PreferenceSourceType.REPEATED_OBSERVATION,
            ),
        )
        vm.refresh()
        assertEquals(1, vm.uiState.value.profileSnapshot.candidatePreferences.size)
        assertEquals(0, vm.uiState.value.profileSnapshot.confirmedPreferences.size)

        // Confirm candidate moves it to confirmedPreferences
        val candidateId = vm.uiState.value.profileSnapshot.candidatePreferences.first().preferenceId
        vm.confirmPreference(candidateId)
        assertEquals(0, vm.uiState.value.profileSnapshot.candidatePreferences.size)
        assertEquals(1, vm.uiState.value.profileSnapshot.confirmedPreferences.size)

        // Edit confirmed preference
        vm.editPreference(candidateId, "Implement directly and verify via CI", "Updated from UI")
        val edited = vm.uiState.value.profileSnapshot.confirmedPreferences.first()
        assertEquals("Implement directly and verify via CI", edited.value)
        assertTrue(edited.userOverride)

        // Add manual preference
        vm.addOrUpdatePreference(
            category = PreferenceCategory.UI_PREFERENCE,
            key = "minimal_monochrome",
            value = "Keep UI clean without emojis",
        )
        assertEquals(2, vm.uiState.value.profileSnapshot.confirmedPreferences.size)

        // Secret-bearing preference must be rejected with error message
        vm.addOrUpdatePreference(
            category = PreferenceCategory.TOOLING_AND_WORKFLOW,
            key = "api_key_pref",
            value = "sk-proj-1234567890abcdefghijklmnopqrstuvwxyz123456",
        )
        assertNotNull(vm.uiState.value.errorMessage)
        assertEquals(2, vm.uiState.value.profileSnapshot.confirmedPreferences.size)

        // Delete preference
        vm.deletePreference(candidateId)
        assertEquals(1, vm.uiState.value.profileSnapshot.confirmedPreferences.size)
    }

    @Test
    fun experienceBrowser_searchFilterDeleteAndExportJson() {
        val (coordinator, vm) = createVm()
        coordinator.experienceRepository.saveExperience(
            sampleVerifiedExperience(
                id = "exp-build",
                category = ExperienceCategory.BUILD_FIX,
                title = "Gradle Kotlin mismatch",
                problemDescription = "Build failed due to mismatched Kotlin compiler metadata.",
                errorSymptoms = "Module was compiled with an incompatible version of Kotlin",
                rootCause = "Gradle plugin version drifted from Kotlin stdlib version.",
                solution = "Align Kotlin Gradle plugin and stdlib to 2.0.21.",
                tags = listOf("gradle", "kotlin"),
            ),
        )
        coordinator.experienceRepository.saveExperience(
            sampleVerifiedExperience(
                id = "exp-sec",
                category = ExperienceCategory.SECURITY_LESSON,
                title = "Scrub Bearer tokens in logs",
                problemDescription = "Authorization headers were exposed in debug logs.",
                errorSymptoms = "Raw token printed in diagnostic trace",
                rootCause = "HTTP logger printed headers before redaction.",
                solution = "Pass all diagnostic log payloads through SecretSanitizer.",
                tags = listOf("security", "logging"),
            ),
        )
        vm.refresh()

        assertEquals(2, vm.uiState.value.filteredExperiences.size)

        // Filter by category
        vm.selectCategoryFilter(ExperienceCategory.SECURITY_LESSON)
        assertEquals(1, vm.uiState.value.filteredExperiences.size)
        assertEquals("exp-sec", vm.uiState.value.filteredExperiences.first().experienceId)

        // Search query
        vm.selectCategoryFilter(null)
        vm.updateSearchQuery("gradle")
        assertEquals(1, vm.uiState.value.filteredExperiences.size)
        assertEquals("exp-build", vm.uiState.value.filteredExperiences.first().experienceId)

        // Export JSON is valid and contains both experiences
        vm.exportKnowledgeJson()
        val jsonStr = vm.uiState.value.exportedJson
        assertNotNull(jsonStr)
        val parsed = JSONObject(jsonStr!!)
        assertEquals(2, parsed.getJSONArray("experiences").length())
        vm.dismissExportPreview()
        assertNull(vm.uiState.value.exportedJson)

        // Delete individual experience
        vm.updateSearchQuery("")
        vm.deleteExperience("exp-build")
        assertEquals(1, vm.uiState.value.experiences.size)
        assertEquals("exp-sec", vm.uiState.value.experiences.first().experienceId)
    }

    @Test
    fun crossProjectQueue_approveRejectAndRevoke_recordsReviewsAndStatuses() {
        val (coordinator, vm) = createVm(activeProjectId = "proj-beta")
        coordinator.experienceRepository.saveExperience(
            sampleVerifiedExperience(
                id = "exp-a",
                projectId = "proj-alpha",
                category = ExperienceCategory.BUILD_FIX,
                title = "Reuse candidate A",
                problemDescription = "NDK ABI filter omitted arm64-v8a during CI assemble.",
                errorSymptoms = "UnsatisfiedLinkError for native proot binary",
                rootCause = "Missing abiFilters entry in Gradle defaultConfig.",
                solution = "Pin arm64-v8a in defaultConfig.ndk.abiFilters.",
                tags = listOf("ndk", "abi"),
            ),
        )
        coordinator.experienceRepository.saveExperience(
            sampleVerifiedExperience(
                id = "exp-b",
                projectId = "proj-alpha",
                category = ExperienceCategory.TESTING_SOLUTION,
                title = "Reuse candidate B",
                problemDescription = "Robolectric resource lookup failed in JVM unit test.",
                errorSymptoms = "Resources.NotFoundException during ViewModel test",
                rootCause = "isIncludeAndroidResources was not enabled in testOptions.",
                solution = "Enable unitTests.isIncludeAndroidResources = true.",
                tags = listOf("robolectric", "testing"),
            ),
        )
        vm.refresh()

        assertEquals(2, vm.uiState.value.pendingCrossProjectQueue.size)

        // Approve exp-a
        vm.approveForCrossProject("exp-a")
        val approved = coordinator.store.getExperienceMemory("exp-a")
        assertEquals(KnowledgeStatus.APPROVED_CROSS_PROJECT, approved?.status)
        assertTrue(
            vm.uiState.value.knowledgeReviews.any {
                it.experienceId == "exp-a" && it.decision == CrossProjectReviewDecision.APPROVED
            },
        )

        // Reject exp-b
        vm.rejectCrossProjectCandidate("exp-b")
        val rejected = coordinator.store.getExperienceMemory("exp-b")
        assertEquals(KnowledgeStatus.REJECTED, rejected?.status)
        assertEquals(0, vm.uiState.value.pendingCrossProjectQueue.size)

        // Revoke exp-a
        vm.revokeExperience("exp-a")
        assertEquals(KnowledgeStatus.REVOKED, coordinator.store.getExperienceMemory("exp-a")?.status)
    }

    @Test
    fun aiPerformanceAdvisor_presetSwitchingApplyAndRollback() {
        val (_, vm) = createVm()

        // Switch preset and mode
        vm.selectAdaptivePreset(AdaptiveTaskPreset.LARGE_PROJECT_DEVELOPMENT)
        assertEquals(AdaptiveTaskPreset.LARGE_PROJECT_DEVELOPMENT, vm.uiState.value.selectedPreset)
        assertEquals("STRICT", vm.uiState.value.recommendation?.verificationDepth)
        assertEquals(4, vm.uiState.value.recommendation?.recommendedAgentCount)

        // Apply in AUTO mode
        vm.setAdaptiveMode(AdaptiveConfigMode.AUTO)
        vm.applyOrSaveAdaptiveConfig(projectId = "proj-alpha", applyNow = true)
        assertEquals(1, vm.uiState.value.configHistory.size)
        val firstEntry = vm.uiState.value.configHistory.first()
        assertTrue(firstEntry.applied)
        assertFalse(firstEntry.rolledBack)

        // Rollback snapshot
        vm.rollbackAdaptiveConfig(firstEntry.projectId, firstEntry.historyId)
        val updatedEntry = vm.uiState.value.configHistory.first { it.historyId == firstEntry.historyId }
        assertTrue(updatedEntry.rolledBack)

        // Manual mode only saves preview (applied = false)
        vm.setAdaptiveMode(AdaptiveConfigMode.MANUAL)
        vm.selectAdaptivePreset(AdaptiveTaskPreset.BUG_FIXING)
        vm.applyOrSaveAdaptiveConfig(projectId = "proj-alpha", applyNow = true)
        val manualEntry = vm.uiState.value.configHistory.first { it.preset == AdaptiveTaskPreset.BUG_FIXING }
        assertFalse(manualEntry.applied)
    }

    @Test
    fun privacyControls_policyUpdatesClearProjectAndDeleteAll() {
        val (coordinator, vm) = createVm()
        vm.addOrUpdatePreference(PreferenceCategory.CODE_QUALITY, "no_duplication", "Extend existing engines")
        coordinator.experienceRepository.saveExperience(
            sampleVerifiedExperience(
                id = "exp-p1",
                projectId = "proj-alpha",
                category = ExperienceCategory.BUILD_FIX,
                title = "Alpha fix",
                problemDescription = "Alpha module manifest merger conflict on FileProvider.",
                errorSymptoms = "Attribute provider#authorities conflict",
                rootCause = "Duplicate FileProvider authority across build flavors.",
                solution = "Use applicationId placeholder in provider authorities.",
                tags = listOf("alpha", "manifest"),
            ),
        )
        coordinator.experienceRepository.saveExperience(
            sampleVerifiedExperience(
                id = "exp-p2",
                projectId = "proj-beta",
                category = ExperienceCategory.ANDROID_PLATFORM_FIX,
                title = "Beta fix",
                problemDescription = "Beta foreground service crashed on Android 14 start.",
                errorSymptoms = "MissingForegroundServiceTypeException",
                rootCause = "Service declaration omitted foregroundServiceType.",
                solution = "Declare dataSync foregroundServiceType in AndroidManifest.",
                tags = listOf("beta", "service"),
            ),
        )
        vm.refresh()

        // Update global privacy policy
        vm.updateGlobalPolicy(
            learningEnabled = false,
            learningMode = LearningMode.MANUAL,
            crossProjectApprovalMode = CrossProjectApprovalMode.MANUAL_ONLY,
            allowCrossProjectExport = false,
            allowCrossProjectImport = true,
            maxExperiencesRetained = 250,
            retentionDays = 180,
        )
        val gp = vm.uiState.value.globalPolicy
        assertFalse(gp.learningEnabled)
        assertEquals(LearningMode.MANUAL, gp.learningMode)
        assertEquals(CrossProjectApprovalMode.MANUAL_ONLY, gp.crossProjectApprovalMode)
        assertFalse(gp.allowCrossProjectExport)
        assertEquals(250, gp.maxExperiencesRetained)
        assertEquals(180, gp.retentionDays)

        // Update project-level sharing opt-out
        vm.updateProjectPolicy(
            projectId = "proj-alpha",
            learningEnabled = true,
            allowCrossProjectExport = false,
            allowCrossProjectImport = false,
        )
        val projPolicy = vm.uiState.value.projectPolicies.firstOrNull { it.projectId == "proj-alpha" }
        assertNotNull(projPolicy)
        assertFalse(projPolicy!!.allowCrossProjectExport)
        assertFalse(projPolicy.allowCrossProjectImport)

        // Clear single project experiences
        vm.clearProjectExperiences("proj-alpha")
        assertEquals(1, vm.uiState.value.experiences.size)
        assertEquals("proj-beta", vm.uiState.value.experiences.first().sourceProjectId)

        // Delete all developer memories & preferences
        vm.deleteAllDeveloperMemories()
        assertTrue(vm.uiState.value.experiences.isEmpty())
        assertTrue(vm.uiState.value.profileSnapshot.confirmedPreferences.isEmpty())
    }
}

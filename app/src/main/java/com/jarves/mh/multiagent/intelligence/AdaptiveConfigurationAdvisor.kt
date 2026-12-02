package com.jarves.mh.multiagent.intelligence

import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.persistence.OrqenTaskStore
import com.jarves.mh.multiagent.runtime.MemoryPressureLevel
import com.jarves.mh.multiagent.supervisor.ModelCapabilityProfile
import com.jarves.mh.multiagent.supervisor.TeamModelIntelligence
import com.jarves.mh.multiagent.supervisor.TeamOptimizationGoal
import org.json.JSONObject

data class AdaptiveConfigRequest(
    val ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    val projectId: String,
    val preset: AdaptiveTaskPreset = AdaptiveTaskPreset.GENERAL_TASKS,
    val mode: AdaptiveConfigMode = AdaptiveConfigMode.AUTO,
    val agents: List<AgentState> = emptyList(),
    val modelPool: List<ModelCapabilityProfile> = emptyList(),
    val historicalOutcomes: List<AdaptivePerformanceOutcome> = emptyList(),
    val manualModelOverrides: Map<String, Pair<String, String>> = emptyMap(), // agentId -> (providerId, modelId)
    val maxTaskCostUsd: Double = 10.0,
    val memoryPressure: MemoryPressureLevel = MemoryPressureLevel.NORMAL,
    val isTaskCurrentlyActive: Boolean = false,
)

/**
 * Phase 7 — Adaptive AI Configuration Integration.
 *
 * Extends existing [TeamModelIntelligence] (does NOT create a duplicate model router) by
 * combining:
 * - Developer preferences from [DeveloperProfileEngine]
 * - Verified historical outcomes (cost per verified task, build/test pass rates, rework/retry counts)
 * - Device resource pressure ([MemoryPressureLevel])
 * - 8 configurable task presets ([AdaptiveTaskPreset])
 * - Safe adaptation: preserves manual overrides, supports Auto/Manual preview, respects cost
 *   ceilings, never mutates active in-flight agent settings, and stores rollback history.
 */
class AdaptiveConfigurationAdvisor(
    private val store: OrqenTaskStore,
    private val profileEngine: DeveloperProfileEngine? = null,
) {

    fun recommendConfiguration(request: AdaptiveConfigRequest): AdaptiveConfigurationRecommendation {
        val rationale = mutableListOf<String>()

        // 1. Base preset defaults (all 8 configurable presets)
        var temp = 0.25
        var maxOutputTokens = 4_096
        var agentCount = 2
        var parallelism = 2
        var requireReview = true
        var contextBudgetChars = 16_000
        var memoryRetrievalLimit = 5
        var verificationDepth = "STANDARD"
        var goal = TeamOptimizationGoal.BALANCED

        when (request.preset) {
            AdaptiveTaskPreset.GENERAL_TASKS -> {
                temp = 0.30; maxOutputTokens = 4_096; agentCount = 2; parallelism = 1
                requireReview = false; contextBudgetChars = 12_000; memoryRetrievalLimit = 4; verificationDepth = "LIGHT"
            }
            AdaptiveTaskPreset.SIMPLE_ANDROID_DEVELOPMENT -> {
                temp = 0.20; maxOutputTokens = 6_144; agentCount = 2; parallelism = 2
                requireReview = true; contextBudgetChars = 16_000; memoryRetrievalLimit = 5; verificationDepth = "STANDARD"
                goal = TeamOptimizationGoal.ANDROID_DEVELOPMENT
            }
            AdaptiveTaskPreset.BUG_FIXING -> {
                temp = 0.15; maxOutputTokens = 4_096; agentCount = 2; parallelism = 1
                requireReview = true; contextBudgetChars = 16_000; memoryRetrievalLimit = 6; verificationDepth = "STRICT"
            }
            AdaptiveTaskPreset.FEATURE_DEVELOPMENT -> {
                temp = 0.20; maxOutputTokens = 8_192; agentCount = 3; parallelism = 2
                requireReview = true; contextBudgetChars = 20_000; memoryRetrievalLimit = 6; verificationDepth = "STANDARD"
                goal = TeamOptimizationGoal.ANDROID_DEVELOPMENT
            }
            AdaptiveTaskPreset.LARGE_PROJECT_DEVELOPMENT -> {
                temp = 0.20; maxOutputTokens = 8_192; agentCount = 4; parallelism = 3
                requireReview = true; contextBudgetChars = 24_000; memoryRetrievalLimit = 8; verificationDepth = "STRICT"
                goal = TeamOptimizationGoal.HIGH_QUALITY
            }
            AdaptiveTaskPreset.RESEARCH_AND_ANALYSIS -> {
                temp = 0.35; maxOutputTokens = 6_144; agentCount = 2; parallelism = 2
                requireReview = false; contextBudgetChars = 20_000; memoryRetrievalLimit = 7; verificationDepth = "LIGHT"
            }
            AdaptiveTaskPreset.PERFORMANCE_OPTIMIZATION -> {
                temp = 0.15; maxOutputTokens = 6_144; agentCount = 3; parallelism = 2
                requireReview = true; contextBudgetChars = 18_000; memoryRetrievalLimit = 6; verificationDepth = "STRICT"
                goal = TeamOptimizationGoal.HIGH_QUALITY
            }
            AdaptiveTaskPreset.ARCHITECTURE_PLANNING -> {
                temp = 0.25; maxOutputTokens = 8_192; agentCount = 2; parallelism = 1
                requireReview = true; contextBudgetChars = 24_000; memoryRetrievalLimit = 8; verificationDepth = "STRICT"
                goal = TeamOptimizationGoal.HIGH_QUALITY
            }
        }

        // 2. Apply developer preferences (only confirmed/permanent preferences)
        val prefs = profileEngine?.getProfileSnapshot(request.ownerId)?.confirmedPreferences.orEmpty()
        prefs.forEach { p ->
            val keyLower = p.key.lowercase()
            val valLower = p.value.lowercase()
            when {
                keyLower.contains("cost") && (valLower.contains("low") || valLower.contains("budget") || valLower.contains("save")) -> {
                    goal = TeamOptimizationGoal.LOW_COST
                    rationale += "Developer preference '${p.key}=${p.value}' shifted optimization goal to LOW_COST."
                }
                keyLower.contains("quality") && (valLower.contains("high") || valLower.contains("strict")) -> {
                    goal = TeamOptimizationGoal.HIGH_QUALITY
                    verificationDepth = "STRICT"
                    requireReview = true
                    rationale += "Developer preference '${p.key}=${p.value}' enabled STRICT verification & HIGH_QUALITY."
                }
            }
        }

        // 3. Adapt from verified historical outcomes (never raw response length!)
        val presetHistory = request.historicalOutcomes.filter { it.preset == request.preset }
            .ifEmpty { request.historicalOutcomes }
        if (presetHistory.isNotEmpty()) {
            val verifiedSuccessRate = presetHistory.count { it.verifiedSuccess && it.buildPassed && it.testsPassed }
                .toDouble() / presetHistory.size.toDouble()
            val avgRework = presetHistory.map { it.reworkCount }.average()
            val avgCost = presetHistory.map { it.costUsd }.average()

            if (verifiedSuccessRate < 0.70 || avgRework >= 1.5) {
                requireReview = true
                verificationDepth = "STRICT"
                temp = (temp - 0.05).coerceAtLeast(0.10)
                memoryRetrievalLimit = (memoryRetrievalLimit + 2).coerceAtMost(10)
                rationale += "Historical verified success=${"%.0f".format(verifiedSuccessRate * 100)}% (avgRework=${"%.1f".format(avgRework)}): tightened temperature and raised verification to STRICT."
            }
            if (avgCost > request.maxTaskCostUsd * 0.80) {
                goal = TeamOptimizationGoal.LOW_COST
                maxOutputTokens = minOf(maxOutputTokens, 4_096)
                rationale += "Historical avg cost ($${"%.2f".format(avgCost)}) nears budget ceiling ($${"%.2f".format(request.maxTaskCostUsd)}): bounded output tokens and selected LOW_COST goal."
            }
        }

        // 4. Adapt to device resource pressure (Xiaomi 15T Pro / Android memory safety)
        when (request.memoryPressure) {
            MemoryPressureLevel.CRITICAL -> {
                parallelism = 1
                agentCount = minOf(agentCount, 2)
                contextBudgetChars = minOf(contextBudgetChars, 10_000)
                memoryRetrievalLimit = minOf(memoryRetrievalLimit, 3)
                rationale += "CRITICAL memory pressure: throttled parallelism to 1 and reduced context budget."
            }
            MemoryPressureLevel.HIGH -> {
                parallelism = minOf(parallelism, 1)
                contextBudgetChars = minOf(contextBudgetChars, 12_000)
                rationale += "HIGH memory pressure: throttled parallelism to 1."
            }
            MemoryPressureLevel.MODERATE -> {
                parallelism = minOf(parallelism, 2)
                rationale += "MODERATE memory pressure: capped parallelism to 2."
            }
            MemoryPressureLevel.NORMAL -> Unit
        }

        // 5. Delegate model selection to existing TeamModelIntelligence (zero duplication!)
        val modelOverrides = linkedMapOf<String, Pair<String, String>>()
        if (request.agents.isNotEmpty() && request.modelPool.isNotEmpty()) {
            val poolFilteredByCost = if (request.maxTaskCostUsd < 2.0) {
                request.modelPool.filter { it.costTier <= 2 }.ifEmpty { request.modelPool }
            } else {
                request.modelPool
            }
            val recs = TeamModelIntelligence.recommendModelAssignments(
                agents = request.agents,
                pool = poolFilteredByCost,
                goal = goal,
            )
            for (rec in recs) {
                val agentId = rec.slot.id
                val manual = request.manualModelOverrides[agentId]
                if (manual != null) {
                    modelOverrides[agentId] = manual
                    rationale += "Preserved manual override for $agentId (${manual.first}/${manual.second})."
                } else {
                    modelOverrides[agentId] = rec.recommendedProviderId to rec.recommendedModelId
                }
            }
        } else {
            modelOverrides.putAll(request.manualModelOverrides)
        }

        if (request.isTaskCurrentlyActive) {
            rationale += "Task is currently active: recommendation is preview-only and will not mutate in-flight agent settings."
        }

        return AdaptiveConfigurationRecommendation(
            preset = request.preset,
            mode = request.mode,
            recommendedTemperature = temp,
            recommendedMaxOutputTokens = maxOutputTokens,
            recommendedAgentCount = agentCount.coerceIn(1, 4),
            recommendedParallelism = parallelism.coerceIn(1, agentCount.coerceIn(1, 4)),
            requireIndependentReview = requireReview,
            recommendedContextBudgetChars = contextBudgetChars,
            recommendedMemoryRetrievalLimit = memoryRetrievalLimit,
            verificationDepth = verificationDepth,
            modelOverridesByAgent = modelOverrides,
            rationale = rationale,
            respectsManualOverrides = true,
        )
    }

    /**
     * Persists a configuration change (or preview) to history so it can be audited or rolled back.
     * Refuses to mark `applied = true` if [isTaskCurrentlyActive] is true.
     */
    fun recordConfigurationSnapshot(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        projectId: String,
        recommendation: AdaptiveConfigurationRecommendation,
        applyNow: Boolean,
        isTaskCurrentlyActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): AdaptiveConfigurationHistoryEntity {
        val canApply = applyNow && !isTaskCurrentlyActive && recommendation.mode == AdaptiveConfigMode.AUTO
        val snapshotJson = JSONObject()
            .put("temperature", recommendation.recommendedTemperature)
            .put("maxOutputTokens", recommendation.recommendedMaxOutputTokens)
            .put("agentCount", recommendation.recommendedAgentCount)
            .put("parallelism", recommendation.recommendedParallelism)
            .put("requireReview", recommendation.requireIndependentReview)
            .put("contextBudgetChars", recommendation.recommendedContextBudgetChars)
            .put("memoryRetrievalLimit", recommendation.recommendedMemoryRetrievalLimit)
            .put("verificationDepth", recommendation.verificationDepth)
            .toString()

        val entry = AdaptiveConfigurationHistoryEntity(
            ownerId = ownerId,
            projectId = projectId,
            preset = recommendation.preset,
            mode = recommendation.mode,
            configSnapshotJson = snapshotJson,
            reason = recommendation.rationale.joinToString(" | ").ifBlank { "Preset ${recommendation.preset.name}" },
            applied = canApply,
            rolledBack = false,
            timestampMs = nowMs,
        )
        store.insertAdaptiveConfigHistory(entry)
        return entry
    }

    fun rollbackConfiguration(
        ownerId: String = DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
        projectId: String,
        historyId: String,
    ): AdaptiveConfigurationHistoryEntity? {
        val target = store.listAdaptiveConfigHistory(ownerId, projectId, limit = 100)
            .firstOrNull { it.historyId == historyId }
            ?: return null
        val updated = target.copy(applied = false, rolledBack = true)
        store.updateAdaptiveConfigHistory(updated)
        return updated
    }
}

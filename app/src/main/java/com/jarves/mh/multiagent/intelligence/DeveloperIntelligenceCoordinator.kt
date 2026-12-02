package com.jarves.mh.multiagent.intelligence

import com.jarves.mh.multiagent.persistence.OrqenTaskStore

/**
 * Unified entry point for ORQEN Developer Intelligence & Persistent Experience.
 *
 * Composes all core engines over the single shared [OrqenTaskStore] (SQLite v9) without
 * duplicating persistence, memory scopes, verification, or model routing.
 */
class DeveloperIntelligenceCoordinator(
    val store: OrqenTaskStore,
) {
    val profileEngine = DeveloperProfileEngine(store)
    val experienceRepository = ExperienceRepositoryEngine(store)
    val learningPipeline = HybridLearningPipeline(store, experienceRepository)
    val retrievalEngine = CrossProjectRetrievalEngine(store, experienceRepository, profileEngine)
    val configurationAdvisor = AdaptiveConfigurationAdvisor(store, profileEngine)

    fun roleForAgentId(agentId: String, requiresReview: Boolean = false): AgentIntelligenceRole = when {
        agentId == "agent-01" -> AgentIntelligenceRole.SPV
        requiresReview || agentId == "agent-04" -> AgentIntelligenceRole.REVIEWER
        agentId == "agent-03" -> AgentIntelligenceRole.QA
        else -> AgentIntelligenceRole.DEV
    }

    fun trimCachesUnderPressure() {
        experienceRepository.trimCacheUnderPressure()
    }
}

package com.jarves.mh.context

import kotlin.math.roundToInt

/**
 * Adaptive request budget derived from the model that is actually being called.
 *
 * There is no single "token limit" in this file. The previous design bounded a request by a message
 * count, which is not a budget: eight 24 KB tool results are eight messages and ~190 KB of prompt.
 * Here the budget is computed from the model's real context window, minus the output the model must
 * be allowed to generate, minus the fixed cost of the system instruction and the tool schemas and
 * minus a configurable safety margin. The remaining space is what messages, memory and tool results
 * may occupy, scaled by the complexity of the task on the current step.
 *
 * Models are resolved through [ModelContextProfileRegistry]; unknown models fall back to a
 * conservative, explicitly configurable default instead of pretending every model has the same
 * window.
 */

data class ModelContextProfile(
    /** Total input+output window the provider accepts for this model. */
    val contextWindowTokens: Int,
    /** Largest single completion the model is allowed to produce. */
    val maxOutputTokens: Int,
    val source: String = "registry",
) {
    init {
        require(contextWindowTokens > 0) { "contextWindowTokens must be positive" }
        require(maxOutputTokens > 0) { "maxOutputTokens must be positive" }
    }
}

/**
 * Known model families. Values are the *published* window sizes at the time of writing; a caller can
 * always override with [ContextBudgetConfig.modelWindows] or a per-session
 * [ContextBudgetConfig.contextWindowOverride] when a gateway exposes a different value.
 */
object ModelContextProfileRegistry {
    private val profiles: List<Pair<Regex, ModelContextProfile>> = listOf(
        Regex("""(?i)^(gpt-4\.1|gpt-4o|gpt-4-turbo|o1|o3|o4)""") to
            ModelContextProfile(128_000, 16_384),
        Regex("""(?i)^gpt-3\.5""") to ModelContextProfile(16_385, 4_096),
        Regex("""(?i)^(claude|anthropic)""") to ModelContextProfile(200_000, 8_192),
        Regex("""(?i)^(gemini|gemini-1|gemini-2|gemini-3)""") to ModelContextProfile(1_000_000, 8_192),
        Regex("""(?i)^deepseek""") to ModelContextProfile(128_000, 8_192),
        Regex("""(?i)^(qwen|qwq)""") to ModelContextProfile(131_072, 8_192),
        Regex("""(?i)^(llama|meta-llama)""") to ModelContextProfile(128_000, 8_192),
        Regex("""(?i)^(mistral|mixtral|codestral)""") to ModelContextProfile(128_000, 8_192),
        Regex("""(?i)^(command-r|cohere)""") to ModelContextProfile(128_000, 4_096),
        Regex("""(?i)^(kimi|moonshot)""") to ModelContextProfile(128_000, 8_192),
        Regex("""(?i)^(glm|zhipu)""") to ModelContextProfile(128_000, 8_192),
        Regex("""(?i)^(grok)""") to ModelContextProfile(131_072, 8_192),
    )

    /** Resolves a profile for [modelId], honouring an explicit override first. */
    fun resolve(
        modelId: String,
        explicit: ModelContextProfile? = null,
        default: ModelContextProfile = ModelContextProfile(128_000, 8_192, "default"),
    ): ModelContextProfile {
        if (explicit != null) return explicit.copy(source = "config")
        val id = modelId.trim()
        if (id.isNotBlank()) {
            profiles.firstOrNull { (pattern, _) -> pattern.containsMatchIn(id) }?.let { return it.second }
        }
        return default
    }
}

/** Tunable margins. All of them are fractions/tokens, never a universal message or byte limit. */
data class ContextBudgetConfig(
    /** Fraction of the window kept free so the provider's own accounting cannot overflow. */
    val safetyMarginFraction: Double = 0.08,
    val minimumSafetyTokens: Int = 400,
    /** Share of the window reserved for the completion the model is about to write. */
    val outputReserveFraction: Double = 0.30,
    val minimumOutputReserveTokens: Int = 1_024,
    val maximumOutputReserveTokens: Int = 32_768,
    /** At this share of the message budget the engine compacts proactively, before overflow. */
    val compactionTriggerFraction: Double = 0.80,
    /** Beyond this share the engine hard-trims even if the model window is still large. */
    val hardLimitFraction: Double = 0.97,
    /** Per-model overrides (model id -> profile). */
    val modelWindows: Map<String, ModelContextProfile> = emptyMap(),
    /** Explicit override for the session's model, when the gateway publishes a non-standard window. */
    val contextWindowOverride: ModelContextProfile? = null,
    /** Models that do not match the registry (or are unknown) use this profile. */
    val fallbackProfile: ModelContextProfile = ModelContextProfile(128_000, 8_192, "fallback"),
    /** Usable fraction of the post-reserve window for the simplest task. */
    val minimumUsableFraction: Double = 0.55,
    /** Usable fraction of the post-reserve window for the most complex task. */
    val maximumUsableFraction: Double = 0.85,
    /** How many recent turns the compactor always tries to keep verbatim. */
    val minimumRecentMessages: Int = 6,
    /**
     * Economic targets, deliberately separate from the model's context window.
     *
     * A 1 M-token window is a *capability*, not a budget: nothing about a one-line bug fix needs
     * 40 K input tokens just because the model would accept them. These are the smallest useful
     * input sizes per tier, and they are ranges/knobs, never one universal number.
     */
    val economicBudgetEnabled: Boolean = true,
    val economicSimpleTokens: Int = 4_000,
    val economicStandardTokens: Int = 10_000,
    val economicComplexTokens: Int = 20_000,
    val economicExceptionalTokens: Int = 40_000,
    /** Each justified escalation may expand the economic target by this fraction. */
    val economicEscalationFactor: Double = 0.5,
    /** Maximum number of escalations; escalation is bounded, never runaway. */
    val economicMaxEscalations: Int = 2,
) {
    fun profileFor(modelId: String): ModelContextProfile {
        contextWindowOverride?.let { return it.copy(source = "config") }
        modelWindows[modelId.trim()]?.let { return it.copy(source = "config") }
        val byPrefix = modelWindows.entries.firstOrNull { (key, _) ->
            key.isNotBlank() && modelId.trim().startsWith(key, ignoreCase = true)
        }
        if (byPrefix != null) return byPrefix.value.copy(source = "config")
        return ModelContextProfileRegistry.resolve(modelId, default = fallbackProfile)
    }
}

/** Task shape used to scale how much of the available window this step may claim. */
data class TaskComplexityInput(
    val stepCount: Int = 0,
    val stepDescriptionChars: Int = 0,
    val targetFileCount: Int = 0,
    val pendingStepCount: Int = 0,
    val toolCount: Int = 0,
    val memoryChars: Int = 0,
) {
    /**
     * 0.0 (trivial) .. 1.0 (large multi-file step). Derived from observable task state only — no
     * magic per-provider number and no penalty for models with smaller windows.
     */
    val score: Double
        get() {
            val steps = (stepCount.coerceAtMost(24) / 24.0) * 0.30
            val description = (stepDescriptionChars.coerceAtMost(8_000) / 8_000.0) * 0.25
            val files = (targetFileCount.coerceAtMost(12) / 12.0) * 0.20
            val pending = (pendingStepCount.coerceAtMost(16) / 16.0) * 0.15
            val memory = (memoryChars.coerceAtMost(8_000) / 8_000.0) * 0.10
            return (steps + description + files + pending + memory).coerceIn(0.0, 1.0)
        }

    companion object {
        val TRIVIAL = TaskComplexityInput()
    }
}

/** The concrete budget for one request. */
data class ContextBudget(
    val modelId: String,
    val contextWindowTokens: Int,
    val profileSource: String,
    val outputReserveTokens: Int,
    val safetyMarginTokens: Int,
    val systemInstructionTokens: Int,
    val toolSchemaTokens: Int,
    /** Tokens available to messages, memory blocks and tool results. */
    val messageBudgetTokens: Int,
    val compactionTriggerTokens: Int,
    val hardLimitTokens: Int,
    val taskComplexityScore: Double,
    val usableFraction: Double,
    /** The economic ceiling the messages were actually allowed (null when disabled). */
    val economicTargetTokens: Int? = null,
    /** How many adaptive escalations have been applied to the economic target. */
    val escalations: Int = 0,
) {
    val totalInputBudgetTokens: Int
        get() = contextWindowTokens - outputReserveTokens - safetyMarginTokens
}

/**
 * Computes a [ContextBudget] from the real model and the real request shape.
 */
class AdaptiveContextBudget(
    private val config: ContextBudgetConfig = ContextBudgetConfig(),
) {
    val configuration: ContextBudgetConfig get() = config

    fun forRequest(
        modelId: String,
        systemInstruction: String,
        tools: List<com.jarves.mh.provider.core.ToolSpec>,
        complexity: TaskComplexityInput = TaskComplexityInput.TRIVIAL,
        desiredMaxOutputTokens: Int? = null,
        /** Economic ceiling for this specific request (already escalation-adjusted). */
        economicTargetTokens: Int? = null,
        escalations: Int = 0,
    ): ContextBudget {
        val profile = config.profileFor(modelId)
        val window = profile.contextWindowTokens

        val safety = maxOf(
            config.minimumSafetyTokens,
            (window * config.safetyMarginFraction).roundToInt(),
        )
        val desiredReserve = desiredMaxOutputTokens
            ?: (window * config.outputReserveFraction).roundToInt()
        val upperReserve = minOf(profile.maxOutputTokens, config.maximumOutputReserveTokens)
            .coerceAtLeast(config.minimumOutputReserveTokens)
        val outputReserve = desiredReserve.coerceIn(config.minimumOutputReserveTokens, upperReserve)

        val systemTokens = estimateTokens(systemInstruction)
        val toolTokens = estimateTokens(renderTools(tools))

        val afterFixed = (window - outputReserve - safety - systemTokens - toolTokens).coerceAtLeast(0)
        val score = complexity.score
        val usableFraction = config.minimumUsableFraction +
            (config.maximumUsableFraction - config.minimumUsableFraction) * score
        val windowBudget = (afterFixed * usableFraction).roundToInt().coerceAtLeast(MIN_MESSAGE_BUDGET)
        // The economic target is an upper bound on the *messages we send*, not on the model. When it
        // is smaller than what the window would allow, the smaller one wins; when the agent proves
        // it needs more (escalation), the target grows and never exceeds the window budget.
        val messageBudget = if (config.economicBudgetEnabled && economicTargetTokens != null && economicTargetTokens > 0) {
            val economicallyAllowed = (economicTargetTokens - systemTokens - toolTokens)
                .coerceAtLeast(MIN_MESSAGE_BUDGET)
            minOf(windowBudget, economicallyAllowed)
        } else {
            windowBudget
        }
        val trigger = (messageBudget * config.compactionTriggerFraction).roundToInt()
        val hard = (messageBudget * config.hardLimitFraction).roundToInt().coerceAtMost(messageBudget)

        return ContextBudget(
            modelId = modelId,
            contextWindowTokens = window,
            profileSource = profile.source,
            outputReserveTokens = outputReserve,
            safetyMarginTokens = safety,
            systemInstructionTokens = systemTokens,
            toolSchemaTokens = toolTokens,
            messageBudgetTokens = messageBudget,
            compactionTriggerTokens = trigger,
            hardLimitTokens = hard,
            taskComplexityScore = score,
            usableFraction = usableFraction,
            economicTargetTokens = economicTargetTokens?.takeIf { config.economicBudgetEnabled },
            escalations = escalations,
        )
    }

    /**
     * The economic input-token target for a task of the given complexity, before escalation.
     *
     * Deliberately independent of the model: the tier decides what the work costs, the model only
     * decides what is physically possible.
     */
    fun economicTargetFor(complexityScore: Double): Int = when {
        complexityScore < 0.25 -> config.economicSimpleTokens
        complexityScore < 0.50 -> config.economicStandardTokens
        complexityScore < 0.75 -> config.economicComplexTokens
        else -> config.economicExceptionalTokens
    }

    /** Expands an economic target for [escalations] justified escalations, bounded by the config. */
    fun escalatedTarget(baseTarget: Int, escalations: Int): Int {
        val bounded = escalations.coerceIn(0, config.economicMaxEscalations)
        var target = baseTarget.toDouble()
        repeat(bounded) { target *= (1.0 + config.economicEscalationFactor) }
        return target.roundToInt()
    }

    companion object {
        /** Never zero: a tiny message budget would make the agent unable to answer at all. */
        const val MIN_MESSAGE_BUDGET = 1_024

        /** Conservative, provider-independent token estimate (~4 chars/token) used for budgeting. */
        fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else (text.length / 4).coerceAtLeast(1)

        fun renderTools(tools: List<com.jarves.mh.provider.core.ToolSpec>): String {
            if (tools.isEmpty()) return ""
            return tools.joinToString("\n") { tool ->
                "${tool.name}|${tool.description}|${tool.parameters}"
            }
        }
    }
}

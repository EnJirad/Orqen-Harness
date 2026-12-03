package com.jarves.mh.multiagent.engine

/**
 * Deterministic, auditable execution-shape policy.
 *
 * ORQEN used to answer every request with the same machinery: a fixed CEO -> Developer -> Reviewer
 * chain in Team Chat, and a forced N-way parallel swarm in Task Mode whenever two or more coders
 * were enabled. Neither decision looked at the request. A one-line bug fix therefore paid for a
 * planner call, a developer call, a reviewer call, and — with Parallel Swarm on, which is the
 * default — up to four implementation Parts and four more review Parts.
 *
 * This file is the single place that decides how much machinery a request actually needs. Every
 * decision here is a pure function of the objective text and the team configuration: no model call,
 * no randomness, no wall-clock, so the same input always produces the same shape and the decision
 * can be unit tested.
 *
 * The policy never removes verification. It scales *how* it happens:
 *  - SIMPLE      -> one implementation step that must produce real test/command evidence.
 *  - STANDARD    -> implementation + independent review.
 *  - COMPLEX     -> up to 3 Parts, each with independent review, parallel only when disjoint.
 *  - EXCEPTIONAL -> up to 4 Parts (the existing configurable maximum).
 */
enum class LeanTaskTier {
    SIMPLE,
    STANDARD,
    COMPLEX,
    EXCEPTIONAL,
}

/** Everything the policy may spend, expressed as configurable ranges rather than one fixed cap. */
data class LeanExecutionConfig(
    /** Input-token target for a simple task. A range, because a task is not a constant. */
    val simpleInputTokens: IntRange = 2_000..4_000,
    val standardInputTokens: IntRange = 5_000..10_000,
    val complexInputTokens: IntRange = 10_000..20_000,
    val exceptionalInputTokens: IntRange = 20_000..40_000,
    /** Maximum Parts a tier may create, regardless of how many agents are enabled. */
    val simpleMaxParts: Int = 1,
    val standardMaxParts: Int = 2,
    val complexMaxParts: Int = 3,
    val exceptionalMaxParts: Int = 4,
    /** Hard ceiling on agents taking part in one task, matching the existing four-slot model. */
    val maxAgents: Int = 4,
    /** Tier from which an independent reviewer step is mandatory. */
    val independentReviewFrom: LeanTaskTier = LeanTaskTier.STANDARD,
    /** Objective length (characters) above which a task cannot be SIMPLE. */
    val simpleMaxObjectiveChars: Int = 140,
    /** Distinct complexity signals above which a task cannot be SIMPLE. */
    val simpleMaxSignals: Int = 1,
) {
    fun inputTokenRange(tier: LeanTaskTier): IntRange = when (tier) {
        LeanTaskTier.SIMPLE -> simpleInputTokens
        LeanTaskTier.STANDARD -> standardInputTokens
        LeanTaskTier.COMPLEX -> complexInputTokens
        LeanTaskTier.EXCEPTIONAL -> exceptionalInputTokens
    }

    fun maxParts(tier: LeanTaskTier): Int = when (tier) {
        LeanTaskTier.SIMPLE -> simpleMaxParts
        LeanTaskTier.STANDARD -> standardMaxParts
        LeanTaskTier.COMPLEX -> complexMaxParts
        LeanTaskTier.EXCEPTIONAL -> exceptionalMaxParts
    }
}

/** The concrete shape a request should take. */
data class ExecutionShape(
    val tier: LeanTaskTier,
    /** How many Parts the plan may contain. */
    val maxParts: Int,
    /** True when the task needs a separate (different-agent) review step. */
    val independentReview: Boolean,
    /** True only when parallel fan-out is justified by real independent work. */
    val allowParallelFanOut: Boolean,
    /** The economic input-token target for this request. */
    val inputTokenTarget: Int,
)

object LeanExecutionPolicy {

    val DEFAULT_CONFIG = LeanExecutionConfig()

    /**
     * Signals that a request genuinely spans subsystems. Matching is substring-based and
     * case-insensitive on purpose: no tokenizer, no model, identical behaviour on every device.
     */
    private val complexitySignals = listOf(
        "authentication", "oauth", "login", "signup", "database", "room ", "sqlite", "persistence",
        "migration", "api", "backend", "server", "network", "sync", "offline", "cache",
        "dashboard", "multiple screens", "multi-screen", "navigation", "refactor", "architecture",
        "payment", "checkout", "cart", "notification", "permission", "security", "encryption",
        "analytics", "export", "import", "pdf", "csv", "graphql", "websocket", "realtime",
        "microservice", "multi-tenant", "full-stack", "integration test", "unit test", "tests",
        "multi-module", "parallel", "several screens", "workflow", "state machine",
    )

    /** Signals that a request is a focused, single-place change. */
    private val focusedSignals = listOf(
        "fix", "bug", "typo", "crash", "rename", "tweak", "adjust", "change", "update",
        "แก้", "บั๊ก", "ปรับ", "แก้ไข",
    )

    /**
     * Classifies a request into a tier.
     *
     * Rules, in order (first match wins):
     *  1. four or more explicit subtasks, or a very large objective -> EXCEPTIONAL;
     *  2. three explicit subtasks, or a large objective / many complexity signals -> COMPLEX;
     *  3. two explicit subtasks, or moderate signals -> STANDARD;
     *  4. a short, focused objective with few signals -> SIMPLE.
     */
    fun classify(
        objective: String,
        explicitSubtasks: List<String> = emptyList(),
        config: LeanExecutionConfig = DEFAULT_CONFIG,
    ): LeanTaskTier {
        val text = objective.trim()
        if (text.isBlank()) return LeanTaskTier.SIMPLE
        val lower = text.lowercase()
        val signals = complexitySignals.count { lower.contains(it) }
        val focused = focusedSignals.count { lower.contains(it) }

        if (explicitSubtasks.size >= 4) return LeanTaskTier.EXCEPTIONAL
        if (explicitSubtasks.size == 3) return LeanTaskTier.COMPLEX
        if (explicitSubtasks.size == 2) return LeanTaskTier.STANDARD

        if (text.length >= 900 || signals >= 6) return LeanTaskTier.EXCEPTIONAL
        if (text.length >= 400 || signals >= 3 || (text.length >= 160 && signals >= 2)) {
            return LeanTaskTier.COMPLEX
        }
        // A delivery that must ship a real artifact (APK/release) *and* be tested/composed is more
        // than a one-step edit even when the feature is small: the build and test stages are real
        // work. This mirrors the "multi-stage delivery" rule the planner used before, which kept
        // such objectives at two Parts.
        val multiStageDelivery = (lower.contains("apk") || lower.contains("deploy") || lower.contains("release build")) &&
            (lower.contains("test") || lower.contains("compose") || lower.contains("database"))
        if (multiStageDelivery) return LeanTaskTier.STANDARD
        if (signals >= 2 || (text.length >= 240 && signals >= 1)) return LeanTaskTier.STANDARD
        if (text.length > config.simpleMaxObjectiveChars && signals > config.simpleMaxSignals) {
            return LeanTaskTier.STANDARD
        }
        if (focused >= 2 && signals <= 1) return LeanTaskTier.SIMPLE
        return if (signals <= config.simpleMaxSignals) LeanTaskTier.SIMPLE else LeanTaskTier.STANDARD
    }

    /**
     * Decides whether a request may fan out across several coding agents.
     *
     * [requestedParallel] is the owner's switch; it is necessary but never sufficient. A trivial
     * request stays single-agent even when the owner left Parallel Swarm on, because splitting it
     * only duplicates the shared context across identical steps.
     */
    fun shouldFanOut(
        requestedParallel: Boolean,
        enabledCoderCount: Int,
        tier: LeanTaskTier,
        config: LeanExecutionConfig = DEFAULT_CONFIG,
    ): Boolean {
        if (!requestedParallel) return false
        if (enabledCoderCount < 2) return false
        if (tier == LeanTaskTier.SIMPLE) return false
        return tier == LeanTaskTier.COMPLEX || tier == LeanTaskTier.EXCEPTIONAL
    }

    /** True when this tier needs a separate reviewer step (never weaker than the old rule). */
    fun requiresIndependentReview(
        tier: LeanTaskTier,
        config: LeanExecutionConfig = DEFAULT_CONFIG,
    ): Boolean = tier.ordinal >= config.independentReviewFrom.ordinal

    /** Builds the execution shape for one request. */
    fun shape(
        objective: String,
        explicitSubtasks: List<String> = emptyList(),
        requestedParallel: Boolean = false,
        enabledCoderCount: Int = 1,
        config: LeanExecutionConfig = DEFAULT_CONFIG,
    ): ExecutionShape {
        val tier = classify(objective, explicitSubtasks, config)
        val fanOut = shouldFanOut(requestedParallel, enabledCoderCount, tier, config)
        val codedParts = config.maxParts(tier)
        // Parallel work cannot exceed the agents available for it; sequential Parts can, because one
        // developer executes them one after another. Capping sequential work by the agent count
        // would silently collapse a genuinely multi-part task back into a single mega-step.
        val agentCap = enabledCoderCount.coerceIn(1, config.maxAgents)
        val parts = if (fanOut) minOf(codedParts, agentCap) else codedParts
        val range = config.inputTokenRange(tier)
        return ExecutionShape(
            tier = tier,
            maxParts = parts,
            independentReview = requiresIndependentReview(tier, config),
            allowParallelFanOut = fanOut,
            inputTokenTarget = range.last,
        )
    }

    /**
     * Progressive escalation.
     *
     * When an agent genuinely lacks information or verification failed, the budget is allowed to
     * grow to the next tier's target instead of retrying with the same too-small context. Escalation
     * is explicit and bounded — it never inflates silently and it never exceeds EXCEPTIONAL.
     */
    fun escalate(
        current: LeanTaskTier,
        reason: EscalationReason,
        config: LeanExecutionConfig = DEFAULT_CONFIG,
    ): LeanTaskTier {
        if (reason == EscalationReason.NONE) return current
        val target = when (reason) {
            EscalationReason.MISSING_INFORMATION, EscalationReason.FAILED_VERIFICATION ->
                current.ordinal + 1
            EscalationReason.REPEATED_ERROR -> current.ordinal + 2
            EscalationReason.NONE -> current.ordinal
        }.coerceAtMost(LeanTaskTier.EXCEPTIONAL.ordinal)
        return LeanTaskTier.values()[target]
    }

    /** Why a context budget is being expanded. */
    enum class EscalationReason {
        NONE,
        MISSING_INFORMATION,
        FAILED_VERIFICATION,
        REPEATED_ERROR,
    }

    /**
     * Derives an escalation reason from what actually happened in the loop. Pure and deterministic:
     * the caller passes observable facts, never a guess.
     */
    fun escalationReason(
        failedToolCalls: Int,
        failingTestRuns: Int,
        turnsWithoutNewInformation: Int,
    ): EscalationReason = when {
        failingTestRuns >= 2 -> EscalationReason.REPEATED_ERROR
        failingTestRuns >= 1 -> EscalationReason.FAILED_VERIFICATION
        turnsWithoutNewInformation >= 2 -> EscalationReason.MISSING_INFORMATION
        failedToolCalls >= 3 -> EscalationReason.MISSING_INFORMATION
        else -> EscalationReason.NONE
    }
}

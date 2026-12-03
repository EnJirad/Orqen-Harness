package com.jarves.mh.context

import com.jarves.mh.provider.core.TokenUsage

/**
 * ORQEN Intelligent Context Engine — shared models.
 *
 * The engine exists because every API-backed agent path used to assemble its own request
 * independently: the task context builder, the swarm directive, the tool protocol block and the
 * per-agent system prompt were concatenated at three different layers, while the conversation
 * window was bounded only by a *message count* (24). A message count says nothing about bytes:
 * eight `read_file` results of 24 KB each are eight messages and roughly 190 KB of prompt, so the
 * same session could legally grow from ~1 K input tokens to ~40 K while every individual limit was
 * "respected".
 *
 * Everything here is plain JVM Kotlin (no Android imports) so the whole engine is testable in a
 * normal JVM unit test.
 */

/** Which product mode the request belongs to. Chat Mode is consultation-only; Task Mode executes. */
enum class ContextMode {
    CHAT,
    TASK,
    ;

    companion object {
        fun of(readOnly: Boolean): ContextMode = if (readOnly) CHAT else TASK
    }
}

/**
 * Identity of ONE agent conversation.
 *
 * The key is deliberately composed of *all four* scopes. Two agents, two tasks and two
 * conversations can never resolve to the same context bucket, which is what makes context
 * isolation a property of the data structure instead of a convention every call site must
 * remember.
 */
data class ContextIdentity(
    val agentId: String,
    val conversationId: String,
    val taskId: String? = null,
    val projectId: String? = null,
    val stepId: String? = null,
    val sessionId: String? = null,
) {
    init {
        require(agentId.isNotBlank()) { "ContextIdentity requires a non-blank agentId" }
    }

    /** Stable, filesystem/JSON safe bucket key. Never contains spaces or path separators. */
    val key: String
        get() = listOf(
            clean(agentId),
            clean(projectId.orEmpty()),
            clean(taskId.orEmpty()),
            clean(conversationId),
        ).joinToString("|")

    private fun clean(value: String): String =
        value.trim().ifBlank { "-" }.replace(Regex("[^A-Za-z0-9_.-]"), "-").take(64)

    /** Human-facing label used by analytics and diagnostics. */
    val label: String
        get() = "agent=${agentId.ifBlank { "-" }} task=${taskId ?: "-"} conv=${conversationId.ifBlank { "-" }}"
}

/**
 * Durable, compaction-surviving execution state for one task/step.
 *
 * Compaction must never lose *why* the agent is working. Ordinary conversation messages may be
 * summarised away, but the objective, the constraints the Owner imposed, the decisions already
 * taken, the files believed relevant, unresolved errors and real verification evidence are carried
 * here and re-injected after every compaction — and are persisted, so a process restart resumes
 * with the same state instead of a blank context.
 */
data class TaskExecutionContext(
    val objective: String = "",
    val constraints: List<String> = emptyList(),
    val decisions: List<String> = emptyList(),
    val fileReferences: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val verificationEvidence: List<String> = emptyList(),
    val completedSteps: List<String> = emptyList(),
    val pendingSteps: List<String> = emptyList(),
    val modifiedFiles: List<String> = emptyList(),
    val compactionCount: Int = 0,
    val updatedAtMs: Long = 0L,
) {
    fun withObjective(text: String): TaskExecutionContext =
        copy(objective = text.trim().take(MAX_OBJECTIVE_CHARS), updatedAtMs = System.currentTimeMillis())

    fun withConstraints(values: Iterable<String>): TaskExecutionContext =
        copy(constraints = bounded(constraints + values, MAX_CONSTRAINTS), updatedAtMs = System.currentTimeMillis())

    fun withDecision(value: String): TaskExecutionContext =
        copy(decisions = bounded(decisions + value, MAX_DECISIONS), updatedAtMs = System.currentTimeMillis())

    fun withFileReferences(values: Iterable<String>): TaskExecutionContext =
        copy(fileReferences = bounded(fileReferences + values, MAX_FILES), updatedAtMs = System.currentTimeMillis())

    fun withError(value: String): TaskExecutionContext =
        copy(errors = bounded(errors + value, MAX_ERRORS), updatedAtMs = System.currentTimeMillis())

    fun withVerificationEvidence(value: String): TaskExecutionContext =
        copy(verificationEvidence = bounded(verificationEvidence + value, MAX_EVIDENCE), updatedAtMs = System.currentTimeMillis())

    fun withCompletedStep(value: String): TaskExecutionContext =
        copy(completedSteps = bounded(completedSteps + value, MAX_STEPS), updatedAtMs = System.currentTimeMillis())

    fun withPendingSteps(values: Iterable<String>): TaskExecutionContext =
        copy(pendingSteps = unique(values).take(MAX_STEPS), updatedAtMs = System.currentTimeMillis())

    fun withModifiedFiles(values: Iterable<String>): TaskExecutionContext =
        copy(modifiedFiles = bounded(modifiedFiles + values, MAX_FILES), updatedAtMs = System.currentTimeMillis())

    fun afterCompaction(): TaskExecutionContext = copy(
        compactionCount = compactionCount + 1,
        updatedAtMs = System.currentTimeMillis(),
    )

    /** Deduplicating, order-preserving and bounded merge. */
    fun merge(other: TaskExecutionContext): TaskExecutionContext = copy(
        objective = other.objective.ifBlank { objective }.take(MAX_OBJECTIVE_CHARS),
        constraints = bounded(constraints + other.constraints, MAX_CONSTRAINTS),
        decisions = bounded(decisions + other.decisions, MAX_DECISIONS),
        fileReferences = bounded(fileReferences + other.fileReferences, MAX_FILES),
        errors = bounded(errors + other.errors, MAX_ERRORS),
        verificationEvidence = bounded(verificationEvidence + other.verificationEvidence, MAX_EVIDENCE),
        completedSteps = bounded(completedSteps + other.completedSteps, MAX_STEPS),
        pendingSteps = unique(pendingSteps + other.pendingSteps).take(MAX_STEPS),
        modifiedFiles = bounded(modifiedFiles + other.modifiedFiles, MAX_FILES),
        compactionCount = maxOf(compactionCount, other.compactionCount),
        updatedAtMs = maxOf(updatedAtMs, other.updatedAtMs),
    )

    val isEmpty: Boolean
        get() = objective.isBlank() && constraints.isEmpty() && decisions.isEmpty() &&
            fileReferences.isEmpty() && errors.isEmpty() && verificationEvidence.isEmpty() &&
            completedSteps.isEmpty() && pendingSteps.isEmpty() && modifiedFiles.isEmpty()

    /**
     * Renders the durable state as a block that is re-injected after compaction.
     * Only non-empty sections are emitted, and every value is already bounded, so the block size is
     * predictable rather than growing with history.
     */
    fun render(): String {
        if (isEmpty) return ""
        return buildString {
            appendLine("## Task State (persistent — survives compaction)")
            if (objective.isNotBlank()) appendLine("Objective: ${objective.take(MAX_OBJECTIVE_CHARS)}")
            if (constraints.isNotEmpty()) {
                appendLine("Constraints:")
                constraints.take(MAX_CONSTRAINTS).forEach { appendLine("- ${it.take(MAX_LINE_CHARS)}") }
            }
            if (decisions.isNotEmpty()) {
                appendLine("Decisions:")
                decisions.take(MAX_DECISIONS).forEach { appendLine("- ${it.take(MAX_LINE_CHARS)}") }
            }
            if (fileReferences.isNotEmpty()) {
                appendLine("Key files: ${fileReferences.take(MAX_FILES).joinToString(", ")}")
            }
            if (modifiedFiles.isNotEmpty()) {
                appendLine("Files changed in this session: ${modifiedFiles.take(MAX_FILES).joinToString(", ")}")
            }
            if (errors.isNotEmpty()) {
                appendLine("Unresolved errors:")
                errors.take(MAX_ERRORS).forEach { appendLine("- ${it.take(MAX_LINE_CHARS)}") }
            }
            if (verificationEvidence.isNotEmpty()) {
                appendLine("Verification evidence:")
                verificationEvidence.take(MAX_EVIDENCE).forEach { appendLine("- ${it.take(MAX_LINE_CHARS)}") }
            }
            if (completedSteps.isNotEmpty()) {
                appendLine("Completed steps: ${completedSteps.take(MAX_STEPS).joinToString("; ")}")
            }
            if (pendingSteps.isNotEmpty()) {
                appendLine("Remaining steps: ${pendingSteps.take(MAX_STEPS).joinToString("; ")}")
            }
            if (compactionCount > 0) appendLine("Context compactions so far: $compactionCount")
        }.trim()
    }

    companion object {
        const val MAX_OBJECTIVE_CHARS = 700
        const val MAX_LINE_CHARS = 220
        const val MAX_CONSTRAINTS = 12
        const val MAX_DECISIONS = 14
        const val MAX_FILES = 30
        const val MAX_ERRORS = 10
        const val MAX_EVIDENCE = 14
        const val MAX_STEPS = 14

        private fun unique(values: Iterable<String>): List<String> =
            values.map { it.trim() }.filter(String::isNotBlank).distinct()

        private fun bounded(values: Iterable<String>, max: Int): List<String> =
            unique(values).takeLast(max)
    }
}

/** What a single tool result became after optimisation. */
data class CompactedToolResult(
    val text: String,
    /** Stable reference id the agent can cite, e.g. `tr_3`. */
    val referenceId: String,
    val originalChars: Int,
    val retainedChars: Int,
    val wasDeduplicated: Boolean = false,
    val wasSummarized: Boolean = false,
    val omittedChars: Int = 0,
)

/** Usage snapshot captured immediately before/after one governed request. */
data class ContextUsageSnapshot(
    val estimatedTokens: Int,
    val messageCount: Int,
    val toolResultCount: Int,
    val toolResultBytes: Int,
    val payloadBytes: Int,
)

/** Per-request analytics produced by the engine. */
data class ContextRequestMetrics(
    val requestId: String,
    val turnIndex: Int,
    val agentId: String,
    val taskId: String?,
    val stepId: String?,
    val sessionId: String?,
    val conversationId: String,
    val projectId: String?,
    val providerId: String,
    val modelId: String,
    val mode: ContextMode,
    val systemInstructionChars: Int = 0,
    val toolSchemaChars: Int = 0,
    val estimatedInputTokens: Int = 0,
    val providerInputTokens: Int? = null,
    val providerOutputTokens: Int? = null,
    val providerReasoningTokens: Int? = null,
    val providerCacheReadTokens: Int? = null,
    val providerCacheWriteTokens: Int? = null,
    val providerReportedUsage: Boolean = false,
    val outputTextChars: Int = 0,
    val requestPayloadBytes: Long = 0L,
    val toolResultBytes: Long = 0L,
    val messageCount: Int = 0,
    val toolResultCount: Int = 0,
    val contextTokensBeforeCompaction: Int = 0,
    val contextTokensAfterCompaction: Int = 0,
    val compacted: Boolean = false,
    val compactionCount: Int = 0,
    val deduplicatedToolResults: Int = 0,
    val retryCount: Int = 0,
    val recoveryCount: Int = 0,
    val estimatedCostUsd: Double? = null,
    val actualCostUsd: Double? = null,
    val budgetTokens: Int = 0,
    val overBudget: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    /** Token figure to charge to the local usage counters, clearly labelled by source. */
    val billableInputTokens: Int
        get() = providerInputTokens ?: estimatedInputTokens

    val usageSource: UsageSourceLabel
        get() = if (providerReportedUsage) UsageSourceLabel.PROVIDER_REPORTED else UsageSourceLabel.ESTIMATED_LOCAL
}

enum class UsageSourceLabel {
    PROVIDER_REPORTED,
    ESTIMATED_LOCAL,
}

/** Aggregate view used by diagnostics/tests. */
data class ContextAnalyticsSnapshot(
    val requests: List<ContextRequestMetrics>,
    val requestCount: Int,
    val totalEstimatedInputTokens: Int,
    val totalProviderInputTokens: Int,
    val totalOutputTokens: Int,
    val maxInputTokens: Int,
    val maxPayloadBytes: Long,
    val totalToolResultBytes: Long,
    val totalCompactions: Int,
    val totalDeduplicatedToolResults: Int,
    val totalInterventions: Int,
    val growthByAgent: Map<String, Int>,
    val topGrowthContributor: String?,
    /** Token mass attributed to each context component across all recorded requests. */
    val attribution: Map<String, Long>,
    val topAttributionComponent: String?,
) {
    companion object {
        val EMPTY = ContextAnalyticsSnapshot(
            requests = emptyList(),
            requestCount = 0,
            totalEstimatedInputTokens = 0,
            totalProviderInputTokens = 0,
            totalOutputTokens = 0,
            maxInputTokens = 0,
            maxPayloadBytes = 0L,
            totalToolResultBytes = 0L,
            totalCompactions = 0,
            totalDeduplicatedToolResults = 0,
            totalInterventions = 0,
            growthByAgent = emptyMap(),
            topGrowthContributor = null,
            attribution = emptyMap(),
            topAttributionComponent = null,
        )
    }
}

/**
 * Provider usage normalised across the three wire formats.
 *
 * `reasoning` and `cacheRead`/`cacheWrite` are only non-null when the provider actually reported
 * them: inventing a reasoning-token count would make the analytics lie about cost.
 */
internal fun TokenUsage?.normalized(): NormalizedUsage = NormalizedUsage(
    input = this?.promptTokens?.takeIf { it > 0 },
    output = this?.completionTokens?.takeIf { it > 0 },
    reasoning = null,
    cacheRead = this?.cachedTokens?.takeIf { it > 0 },
    cacheWrite = null,
)

internal data class NormalizedUsage(
    val input: Int?,
    val output: Int?,
    val reasoning: Int?,
    val cacheRead: Int?,
    val cacheWrite: Int?,
) {
    val reported: Boolean
        get() = input != null || output != null || reasoning != null || cacheRead != null || cacheWrite != null

    fun merge(other: NormalizedUsage): NormalizedUsage = NormalizedUsage(
        input = other.input ?: input,
        output = other.output ?: output,
        reasoning = other.reasoning ?: reasoning,
        cacheRead = other.cacheRead ?: cacheRead,
        cacheWrite = other.cacheWrite ?: cacheWrite,
    )

    companion object {
        val NONE = NormalizedUsage(null, null, null, null, null)
    }
}

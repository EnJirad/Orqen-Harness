package com.jarves.mh.context

import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Per-request token/context analytics for every API-backed agent request.
 *
 * The old instrumentation reported `(prompt.length / 4)` once per *step*, ignored the provider's
 * own `usage` payload entirely, and — for native tool calling — did not even add the tool messages
 * the loop appended. In other words the number the UI showed was neither the provider's number nor
 * a correct local estimate. This store keeps both, separately labelled, plus the payload size that
 * is actually serialised onto the wire, so "input tokens grew from 1 K to 36 K" can be traced to a
 * concrete component instead of guessed at.
 *
 * The store is bounded (a ring of the most recent [capacity] requests) and thread-safe: parallel
 * agents record concurrently.
 */
class TokenAnalytics(
    private val capacity: Int = 500,
) {
    private val records = ConcurrentLinkedDeque<ContextRequestMetrics>()
    private val taskOutcomes = java.util.concurrent.ConcurrentHashMap<String, TaskOutcome>()

    fun record(metrics: ContextRequestMetrics) {
        records.addLast(metrics)
        while (records.size > capacity) {
            records.pollFirst()
        }
    }

    fun requests(): List<ContextRequestMetrics> = records.toList()

    fun requestsFor(agentId: String): List<ContextRequestMetrics> =
        records.filter { it.agentId == agentId }

    fun latest(): ContextRequestMetrics? = records.peekLast()

    fun clear() {
        records.clear()
        taskOutcomes.clear()
    }

    /**
     * Per-scope consumption, so "which task/agent/project costs what" is answerable.
     *
     * Provider-reported and locally estimated figures stay in separate columns; they are never
     * added together and labelled as one number.
     */
    fun aggregateByTask(): List<UsageAggregate> = aggregateBy { it.taskId ?: "(chat)" }

    fun aggregateByAgent(): List<UsageAggregate> = aggregateBy { it.agentId }

    fun aggregateByProject(): List<UsageAggregate> = aggregateBy { it.projectId ?: "(unspecified)" }

    fun aggregateByModel(): List<UsageAggregate> = aggregateBy { "${it.providerId}/${it.modelId}" }

    private fun aggregateBy(selector: (ContextRequestMetrics) -> String): List<UsageAggregate> =
        records.toList()
            .groupBy(selector)
            .map { (key, list) ->
                UsageAggregate(
                    key = key,
                    requests = list.size,
                    providerReportedRequests = list.count { it.providerReportedUsage },
                    estimatedInputTokens = list.sumOf { it.estimatedInputTokens.toLong() },
                    providerInputTokens = list.sumOf { it.providerInputTokens?.toLong() ?: 0L },
                    outputTokens = list.sumOf { it.providerOutputTokens?.toLong() ?: 0L },
                    reasoningTokens = list.sumOf { it.providerReasoningTokens?.toLong() ?: 0L },
                    cacheReadTokens = list.sumOf { it.providerCacheReadTokens?.toLong() ?: 0L },
                    cacheWriteTokens = list.sumOf { it.providerCacheWriteTokens?.toLong() ?: 0L },
                    estimatedCostUsd = list.sumOf { it.estimatedCostUsd ?: 0.0 },
                    actualCostUsd = list.sumOf { it.actualCostUsd ?: 0.0 },
                    maxPayloadBytes = list.maxOf { it.requestPayloadBytes },
                    totalToolResultBytes = list.sumOf { it.toolResultBytes },
                    compactions = list.sumOf { it.compactionCount },
                    retries = list.sumOf { it.retryCount },
                    recoveries = list.sumOf { it.recoveryCount },
                )
            }
            .sortedByDescending { it.providerInputTokens + it.estimatedInputTokens }

    /** Records the final outcome of a task so token spend can be compared with completion. */
    fun recordTaskOutcome(taskId: String, completed: Boolean, testsPassed: Boolean?, note: String = "") {
        if (taskId.isBlank()) return
        taskOutcomes[taskId] = TaskOutcome(
            taskId = taskId,
            completed = completed,
            testsPassed = testsPassed,
            note = note.take(240),
            recordedAtMs = System.currentTimeMillis(),
        )
    }

    fun taskOutcomes(): List<TaskOutcome> = taskOutcomes.values.sortedByDescending { it.recordedAtMs }

    fun snapshot(): ContextAnalyticsSnapshot {
        val all = records.toList()
        if (all.isEmpty()) return ContextAnalyticsSnapshot.EMPTY

        val totalEstimated = all.sumOf { it.estimatedInputTokens }
        val totalProvider = all.sumOf { it.providerInputTokens ?: 0 }
        val totalOutput = all.sumOf { it.providerOutputTokens ?: 0 }
        val maxInput = all.maxOf { it.providerInputTokens ?: it.estimatedInputTokens }
        val maxPayload = all.maxOf { it.requestPayloadBytes }
        val toolBytes = all.sumOf { it.toolResultBytes }
        val compactions = all.count { it.compacted }
        val dedupes = all.sumOf { it.deduplicatedToolResults }
        val interventions = all.count { it.compacted || it.deduplicatedToolResults > 0 || it.overBudget }

        val growthByAgent = all.groupBy { it.agentId }.mapValues { (_, list) ->
            val first = list.first().estimatedInputTokens
            val last = list.last().estimatedInputTokens
            val max = list.maxOf { it.estimatedInputTokens }
            maxOf(last - first, max - minOf(first, list.minOf { it.estimatedInputTokens }))
        }

        val attribution = linkedMapOf(
            "tool_results" to all.sumOf { it.toolResultBytes / 4 },
            "system_instruction" to all.sumOf { it.systemInstructionChars.toLong() / 4 },
            "tool_schemas" to all.sumOf { it.toolSchemaChars.toLong() / 4 },
        )
        val accounted = attribution.values.sum()
        val messageMass = (totalEstimated - accounted).coerceAtLeast(0L)
        attribution["conversation_messages"] = messageMass

        return ContextAnalyticsSnapshot(
            requests = all,
            requestCount = all.size,
            totalEstimatedInputTokens = totalEstimated,
            totalProviderInputTokens = totalProvider,
            totalOutputTokens = totalOutput,
            maxInputTokens = maxInput,
            maxPayloadBytes = maxPayload,
            totalToolResultBytes = toolBytes,
            totalCompactions = compactions,
            totalDeduplicatedToolResults = dedupes,
            totalInterventions = interventions,
            growthByAgent = growthByAgent,
            topGrowthContributor = growthByAgent.entries.maxByOrNull { it.value }?.key,
            attribution = attribution,
            topAttributionComponent = attribution.entries.maxByOrNull { it.value }?.key,
        )
    }

    companion object {
        /**
         * Process-wide analytics store.
         *
         * Deliberately shared: the question "which agent/session grew the context" spans paths
         * (chat, task, background supervisor), and a per-run store could not answer it.
         */
        val shared = TokenAnalytics()

        /** Convenience for diagnostics that only need the latest summary. */
        fun snapshotShared(): ContextAnalyticsSnapshot = shared.snapshot()
    }
}

/** One aggregated consumption row (per task, agent, project, or model). */
data class UsageAggregate(
    val key: String,
    val requests: Int,
    val providerReportedRequests: Int,
    val estimatedInputTokens: Long,
    val providerInputTokens: Long,
    val outputTokens: Long,
    val reasoningTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val estimatedCostUsd: Double,
    val actualCostUsd: Double,
    val maxPayloadBytes: Long,
    val totalToolResultBytes: Long,
    val compactions: Int,
    val retries: Int,
    val recoveries: Int,
) {
    /** True when every request in this scope carried provider-reported usage. */
    val providerReported: Boolean get() = requests > 0 && providerReportedRequests == requests
}

/** Outcome of a task, recorded next to its token spend. */
data class TaskOutcome(
    val taskId: String,
    val completed: Boolean,
    val testsPassed: Boolean?,
    val note: String,
    val recordedAtMs: Long,
)

/**
 * Conservative cost estimator.
 *
 * Prices are USD per 1 M tokens and are only used to display an *estimate*. When a model is not in
 * the table the estimate is `null` rather than a fabricated number, and provider-reported usage is
 * the only figure ever labelled "actual".
 */
object ModelPriceTable {
    private data class Price(val inputPerM: Double, val outputPerM: Double)

    private val prices: Map<String, Price> = mapOf(
        "gpt-4o" to Price(2.50, 10.00),
        "gpt-4o-mini" to Price(0.15, 0.60),
        "gpt-4.1" to Price(2.00, 8.00),
        "o3" to Price(2.00, 8.00),
        "claude-3-5-sonnet" to Price(3.00, 15.00),
        "claude-sonnet-4" to Price(3.00, 15.00),
        "claude-3-7-sonnet" to Price(3.00, 15.00),
        "claude-3-opus" to Price(15.00, 75.00),
        "deepseek-chat" to Price(0.27, 1.10),
        "deepseek-reasoner" to Price(0.55, 2.19),
        "gemini-2.5-pro" to Price(1.25, 10.00),
        "gemini-2.5-flash" to Price(0.30, 2.50),
        "gemini-3-pro" to Price(1.25, 10.00),
    )

    fun estimateUsd(modelId: String, inputTokens: Int, outputTokens: Int): Double? {
        val price = resolve(modelId) ?: return null
        return (inputTokens * price.inputPerM + outputTokens * price.outputPerM) / 1_000_000.0
    }

    private fun resolve(modelId: String): Price? {
        val id = modelId.trim().lowercase()
        if (id.isBlank()) return null
        prices[id]?.let { return it }
        return prices.entries.firstOrNull { (key, _) -> id.startsWith(key) }?.value
    }
}

package com.jarves.mh.runtime

import org.json.JSONObject

/** What a model request was for, so spend can be attributed instead of lumped together. */
enum class UsagePurpose {
    USER_TURN,
    PLANNING,
    EXECUTION,
    TOOL_CONTINUATION,
    REVIEW,
    MEMORY_COMPACTION,
    SUMMARY,
    RECOVERY,
    RETRY,
    BUILD_REPAIR,
}

/**
 * Per-million-token prices for one model family.
 *
 * Cache reads and cache writes are priced separately because providers bill them differently: a
 * cache read is roughly a tenth of the input rate, a cache write carries a premium. Folding cache
 * tokens into the plain input rate mis-bills by up to 10x in either direction.
 */
data class TokenPrice(
    val inputPerMillion: Double,
    val outputPerMillion: Double,
    val cacheReadPerMillion: Double,
    val cacheWritePerMillion: Double,
)

/**
 * One model request's measured usage.
 *
 * [providerReportedCostUsd] is authoritative when present: the CLI/provider charged that amount,
 * so no local arithmetic should override it. Otherwise [estimatedCostUsd] is used and the record
 * stays flagged as an estimate.
 */
data class NativeUsageRecord(
    val projectId: String,
    val providerName: String,
    val modelId: String,
    val purpose: UsagePurpose,
    val inputTokens: Int,
    val outputTokens: Int,
    val cacheReadTokens: Int,
    val cacheWriteTokens: Int,
    val reasoningTokens: Int,
    val providerReportedCostUsd: Double?,
    val cacheTokensIncludedInInput: Boolean,
    val recordedAtMillis: Long,
) {
    val totalTokens: Int get() = inputTokens + outputTokens + cacheReadTokens + cacheWriteTokens

    val isCostEstimated: Boolean get() = providerReportedCostUsd == null

    /** Provider-reported cost when available, otherwise a cache-aware estimate. */
    val costUsd: Double
        get() = providerReportedCostUsd
            ?: NativeUsageLedger.estimateCostUsd(
                modelId = modelId,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cacheReadTokens = cacheReadTokens,
                cacheWriteTokens = cacheWriteTokens,
                cacheTokensIncludedInInput = cacheTokensIncludedInInput,
            )
}

/**
 * Single sink for measured native-CLI usage.
 *
 * The CLI's terminal `result` event already carries the provider's token counters and, for Claude
 * Code, the exact billed amount (`total_cost_usd`). Reading it is free; ignoring it leaves the app
 * guessing. This ledger keeps that authoritative record and a cache-aware estimate as a fallback.
 */
object NativeUsageLedger {

    private const val MAX_RECORDS = 500

    private val lock = Any()
    private val records = ArrayDeque<NativeUsageRecord>()

    fun record(record: NativeUsageRecord) = synchronized(lock) {
        records.addLast(record)
        while (records.size > MAX_RECORDS) records.removeFirst()
    }

    fun last(): NativeUsageRecord? = synchronized(lock) { records.lastOrNull() }

    fun recent(limit: Int = 50): List<NativeUsageRecord> = synchronized(lock) {
        records.takeLast(limit.coerceAtLeast(0))
    }

    fun recentForProject(projectId: String, limit: Int = 50): List<NativeUsageRecord> = synchronized(lock) {
        records.filter { it.projectId == projectId }.takeLast(limit.coerceAtLeast(0))
    }

    /** Totals across the retained window, split so real and estimated spend never mix. */
    fun totals(): Totals = synchronized(lock) {
        val measured = records.filterNot { it.isCostEstimated }
        val estimated = records.filter { it.isCostEstimated }
        Totals(
            requestCount = records.size,
            inputTokens = records.sumOf { it.inputTokens },
            outputTokens = records.sumOf { it.outputTokens },
            cacheReadTokens = records.sumOf { it.cacheReadTokens },
            cacheWriteTokens = records.sumOf { it.cacheWriteTokens },
            reasoningTokens = records.sumOf { it.reasoningTokens },
            measuredCostUsd = measured.sumOf { it.costUsd },
            estimatedCostUsd = estimated.sumOf { it.costUsd },
            cacheHitRequests = records.count { it.cacheReadTokens > 0 },
        )
    }

    fun reset() = synchronized(lock) { records.clear() }

    data class Totals(
        val requestCount: Int,
        val inputTokens: Int,
        val outputTokens: Int,
        val cacheReadTokens: Int,
        val cacheWriteTokens: Int,
        val reasoningTokens: Int,
        val measuredCostUsd: Double,
        val estimatedCostUsd: Double,
        val cacheHitRequests: Int,
    ) {
        val cacheHitRate: Double
            get() = if (requestCount == 0) 0.0 else cacheHitRequests.toDouble() / requestCount
    }

    /** Longest matching family wins, so `claude-sonnet-4-5` beats the generic `claude` entry. */
    fun priceFor(modelId: String): TokenPrice {
        val model = modelId.lowercase()
        PRICES.entries
            .filter { model.contains(it.key) }
            .maxByOrNull { it.key.length }
            ?.let { return it.value }
        return DEFAULT_PRICE
    }

    /**
     * Cache-aware cost.
     *
     * Anthropic's `input_tokens` deliberately excludes cache reads and writes, so those are added
     * at their own rates. OpenAI-compatible and Gemini counters fold cached tokens into the prompt
     * count instead; that is signalled by [cacheTokensIncludedInInput] so cached tokens are not
     * billed twice.
     */
    fun estimateCostUsd(
        modelId: String,
        inputTokens: Int,
        outputTokens: Int,
        cacheReadTokens: Int = 0,
        cacheWriteTokens: Int = 0,
        cacheTokensIncludedInInput: Boolean = false,
    ): Double {
        val price = priceFor(modelId)
        val uncachedInput = if (cacheTokensIncludedInInput) {
            (inputTokens - cacheReadTokens - cacheWriteTokens).coerceAtLeast(0)
        } else {
            inputTokens.coerceAtLeast(0)
        }
        val inputCost = uncachedInput / 1_000_000.0 * price.inputPerMillion
        val cacheReadCost = cacheReadTokens.coerceAtLeast(0) / 1_000_000.0 * price.cacheReadPerMillion
        val cacheWriteCost = cacheWriteTokens.coerceAtLeast(0) / 1_000_000.0 * price.cacheWritePerMillion
        val outputCost = outputTokens.coerceAtLeast(0) / 1_000_000.0 * price.outputPerMillion
        return inputCost + cacheReadCost + cacheWriteCost + outputCost
    }

    /**
     * Reads Claude Code's terminal `result` event, which is the provider's own accounting.
     *
     * Returns null for every other event type so the caller can walk the stream unconditionally.
     */
    fun parseClaudeResult(
        json: JSONObject,
        projectId: String,
        providerName: String,
        modelId: String,
        purpose: UsagePurpose = UsagePurpose.USER_TURN,
        nowMillis: Long = System.currentTimeMillis(),
    ): NativeUsageRecord? {
        if (json.optString("type") != "result") return null
        val usage = json.optJSONObject("usage") ?: aggregateModelUsage(json) ?: return null
        val input = usage.optInt("input_tokens", 0)
        val output = usage.optInt("output_tokens", 0)
        val cacheRead = usage.optInt("cache_read_input_tokens", 0)
        val cacheWrite = usage.optInt("cache_creation_input_tokens", 0)
        val reasoning = usage.optInt("reasoning_tokens", 0) + usage.optInt("thoughtsTokenCount", 0)
        val reportedCost = when {
            json.has("total_cost_usd") -> json.optDouble("total_cost_usd", Double.NaN).takeIf { it.isFinite() }
            else -> null
        }
        if (input == 0 && output == 0 && cacheRead == 0 && cacheWrite == 0 && reportedCost == null) return null
        return NativeUsageRecord(
            projectId = projectId,
            providerName = providerName,
            modelId = modelId,
            purpose = purpose,
            inputTokens = input,
            outputTokens = output,
            cacheReadTokens = cacheRead,
            cacheWriteTokens = cacheWrite,
            reasoningTokens = reasoning,
            providerReportedCostUsd = reportedCost,
            // Anthropic's counters exclude cache traffic from input_tokens.
            cacheTokensIncludedInInput = false,
            recordedAtMillis = nowMillis,
        )
    }

    /** Newer CLIs report per-model buckets instead of a single usage object. */
    private fun aggregateModelUsage(json: JSONObject): JSONObject? {
        val modelUsage = json.optJSONObject("modelUsage") ?: return null
        if (modelUsage.length() == 0) return null
        var input = 0
        var output = 0
        var cacheRead = 0
        var cacheWrite = 0
        modelUsage.keys().forEach { key ->
            val entry = modelUsage.optJSONObject(key) ?: return@forEach
            input += entry.optInt("inputTokens", entry.optInt("input_tokens", 0))
            output += entry.optInt("outputTokens", entry.optInt("output_tokens", 0))
            cacheRead += entry.optInt("cacheReadInputTokens", entry.optInt("cache_read_input_tokens", 0))
            cacheWrite += entry.optInt("cacheCreationInputTokens", entry.optInt("cache_creation_input_tokens", 0))
        }
        return JSONObject()
            .put("input_tokens", input)
            .put("output_tokens", output)
            .put("cache_read_input_tokens", cacheRead)
            .put("cache_creation_input_tokens", cacheWrite)
    }

    private val DEFAULT_PRICE = TokenPrice(
        inputPerMillion = 3.0,
        outputPerMillion = 15.0,
        cacheReadPerMillion = 0.30,
        cacheWritePerMillion = 3.75,
    )

    /** USD per million tokens. Cache read is ~10% of input; cache write carries a 1.25x premium. */
    private val PRICES: Map<String, TokenPrice> = mapOf(
        "claude-opus" to TokenPrice(15.0, 75.0, 1.50, 18.75),
        "claude-sonnet" to TokenPrice(3.0, 15.0, 0.30, 3.75),
        "claude-haiku" to TokenPrice(0.80, 4.0, 0.08, 1.0),
        "claude-3-5-haiku" to TokenPrice(0.80, 4.0, 0.08, 1.0),
        "deepseek" to TokenPrice(0.28, 0.42, 0.028, 0.28),
        "gemini-2.5-pro" to TokenPrice(1.25, 10.0, 0.31, 1.25),
        "gemini-2.5-flash" to TokenPrice(0.30, 2.50, 0.075, 0.30),
        "gpt-5" to TokenPrice(1.25, 10.0, 0.125, 1.25),
        "gpt-4.1" to TokenPrice(2.0, 8.0, 0.50, 2.0),
        "gpt-4o" to TokenPrice(2.50, 10.0, 1.25, 2.50),
        "kimi" to TokenPrice(0.60, 2.50, 0.15, 0.60),
    )
}

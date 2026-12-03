package com.jarves.mh.context

import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.TokenUsage
import com.jarves.mh.provider.core.ToolSpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Central context manager used by every API-based agent execution path.
 *
 * One instance governs all contexts; each `(agent, project, task, conversation)` pair gets its own
 * [AgentContextSession]. The session owns the five context layers the audit asked for:
 *
 *  1. system instructions (fixed per session, never re-injected into the message list),
 *  2. durable task state (objective, constraints, decisions, errors, evidence — survives
 *     compaction and process restart),
 *  3. retrieved memory blocks (deduplicated against what the request already contains),
 *  4. recent conversation messages,
 *  5. tool results (compacted, referenced, deduplicated).
 *
 * The session is the only place that decides when a request is too large and what to drop, so a
 * provider change, a chat request and a background swarm step all obey the same rules.
 */
class AgentContextManager(
    val budgetPolicy: AdaptiveContextBudget = AdaptiveContextBudget(),
    val compactor: ToolResultCompactor = ToolResultCompactor(),
    val analytics: TokenAnalytics = TokenAnalytics.shared,
    private val stateStore: ContextStateStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val sessions = ConcurrentHashMap<String, AgentContextSession>()

    fun session(
        identity: ContextIdentity,
        mode: ContextMode,
        modelId: String,
        providerId: String,
        systemInstruction: String = "",
        tools: List<ToolSpec> = emptyList(),
        maxOutputTokens: Int? = null,
        initialTaskState: TaskExecutionContext? = null,
        complexity: TaskComplexityInput = TaskComplexityInput.TRIVIAL,
    ): AgentContextSession {
        val key = scopedKey(identity, mode)
        val session = sessions.computeIfAbsent(key) {
            AgentContextSession(
                identity = identity,
                mode = mode,
                manager = this,
                modelId = modelId,
                providerId = providerId,
                stateStore = stateStore,
                clock = clock,
            )
        }
        session.configure(
            modelId = modelId,
            providerId = providerId,
            systemInstruction = systemInstruction,
            tools = tools,
            maxOutputTokens = maxOutputTokens,
            complexity = complexity,
            initialTaskState = initialTaskState,
        )
        return session
    }

    fun sessionOrNull(identity: ContextIdentity, mode: ContextMode): AgentContextSession? =
        sessions[scopedKey(identity, mode)]

    fun activeSessions(): List<AgentContextSession> = sessions.values.toList()

    fun closeSession(identity: ContextIdentity, mode: ContextMode) {
        sessions.remove(scopedKey(identity, mode))?.close()
    }

    /**
     * Evicts sessions that have not been used for [maxIdleMs]. Durable state remains on disk, so
     * eviction is a memory optimisation and never loses execution progress.
     */
    fun pruneIdle(maxIdleMs: Long = 30 * 60_000L, nowMs: Long = System.currentTimeMillis()): Int {
        val stale = sessions.entries.filter { nowMs - it.value.lastUsedAtMs > maxIdleMs }.map { it.key }
        stale.forEach { key -> sessions.remove(key)?.close() }
        return stale.size
    }

    /** Drops every in-memory session. Durable state stays on disk for the next resume. */
    fun reset() {
        sessions.values.forEach { it.close() }
        sessions.clear()
    }

    fun snapshot(): ContextAnalyticsSnapshot = analytics.snapshot()

    fun persistAll() {
        sessions.values.forEach { runCatching { it.persist() } }
    }

    private fun scopedKey(identity: ContextIdentity, mode: ContextMode): String =
        "${mode.name}|${identity.key}"
}

/**
 * One isolated agent context. All mutating operations are synchronised: parallel tool execution
 * inside a turn still produces a single, consistent message window.
 */
class AgentContextSession internal constructor(
    val identity: ContextIdentity,
    val mode: ContextMode,
    private val manager: AgentContextManager,
    modelId: String,
    providerId: String,
    private val stateStore: ContextStateStore?,
    private val clock: () -> Long,
) {
    private val lock = Any()
    private val compactor = manager.compactor

    var modelId: String = modelId
        private set
    var providerId: String = providerId
        private set

    private var systemInstruction: String = ""
    private var tools: List<ToolSpec> = emptyList()
    private var maxOutputTokens: Int? = null
    private var complexity: TaskComplexityInput = TaskComplexityInput.TRIVIAL

    /** Durable execution state. Compaction never drops it; disk persistence survives restarts. */
    var taskState: TaskExecutionContext = TaskExecutionContext()
        private set

    private val delivered = LinkedHashMap<String, DeliveredToolResult>()
    private var referenceCounter = 0

    var requestCount: Int = 0
        private set
    var compactionCount: Int = 0
        private set
    var deduplicatedCount: Int = 0
        private set
    /** Pure reads served from the retry cache instead of being executed again. */
    var reusedReadCount: Int = 0
        private set
    /** Current escalation level of the economic budget (bounded by config). */
    private var economicEscalation: Int = 0
    var retryCount: Int = 0
        private set
    var recoveryCount: Int = 0
        private set
    var createdAtMs: Long = clock()
        private set
    var lastUsedAtMs: Long = clock()
        private set
    val openedAtMs: Long = createdAtMs

    private var pendingUsage: NormalizedUsage = NormalizedUsage.NONE
    private var pendingBeforeCompactionTokens: Int = 0
    private var pendingAfterCompactionTokens: Int = 0
    private var pendingCompacted: Boolean = false
    private var pendingToolResultBytes: Long = 0L
    private var pendingDeduplicated: Int = 0
    private var pendingTurnIndex: Int = 0
    private var pendingBudget: ContextBudget? = null

    internal fun configure(
        modelId: String,
        providerId: String,
        systemInstruction: String,
        tools: List<ToolSpec>,
        maxOutputTokens: Int?,
        complexity: TaskComplexityInput,
        initialTaskState: TaskExecutionContext?,
    ) {
        synchronized(lock) {
            this.modelId = modelId
            this.providerId = providerId
            // The same session may be reused across steps of one task. Replacing the system prompt
            // is correct (it is stable per agent) but must never concatenate, which is exactly the
            // duplication the audit found between the swarm directive and the system instruction.
            this.systemInstruction = systemInstruction
            this.tools = tools
            this.maxOutputTokens = maxOutputTokens
            this.complexity = complexity
            if (initialTaskState != null) {
                taskState = taskState.merge(initialTaskState)
            } else if (taskState.isEmpty) {
                restorePersistedState()
            }
            lastUsedAtMs = clock()
        }
    }

    val systemInstructionText: String get() = synchronized(lock) { systemInstruction }
    val toolSpecs: List<ToolSpec> get() = synchronized(lock) { tools }

    fun updateTaskState(block: (TaskExecutionContext) -> TaskExecutionContext) {
        synchronized(lock) {
            val updated = block(taskState)
            if (updated != taskState) {
                taskState = updated
                persist()
            }
        }
    }

    fun rememberDecision(text: String) = updateTaskState { it.withDecision(text) }
    fun rememberError(text: String) = updateTaskState { it.withError(text) }
    fun rememberVerification(text: String) = updateTaskState { it.withVerificationEvidence(text) }
    fun rememberFiles(paths: Iterable<String>) = updateTaskState { it.withFileReferences(paths) }
    fun rememberModifiedFiles(paths: Iterable<String>) = updateTaskState { it.withModifiedFiles(paths) }
    fun rememberCompletedStep(text: String) = updateTaskState { it.withCompletedStep(text) }
    fun rememberObjective(text: String) = updateTaskState { it.withObjective(text) }

    fun taskStateBlock(): String = synchronized(lock) { taskState.render() }

    fun budget(): ContextBudget = synchronized(lock) {
        val policy = manager.budgetPolicy
        val baseTarget = policy.economicTargetFor(complexity.score)
        policy.forRequest(
            modelId = modelId,
            systemInstruction = systemInstruction,
            tools = tools,
            complexity = complexity,
            desiredMaxOutputTokens = maxOutputTokens,
            economicTargetTokens = policy.escalatedTarget(baseTarget, economicEscalation),
            escalations = economicEscalation,
        )
    }

    /**
     * Expands the economic budget because the agent proved it needs more context.
     *
     * Called only with an observed, deterministic reason (a failed verification, a repeated error,
     * or turns that produced no new information) and bounded by
     * [ContextBudgetConfig.economicMaxEscalations]. It never relaxes the model window limit, it only
     * lifts the economic ceiling back toward it.
     */
    fun escalateContext(failedToolCalls: Int, failingTestRuns: Int, turnsWithoutNewInformation: Int): Boolean {
        synchronized(lock) {
            // Same thresholds as LeanExecutionPolicy.escalationReason: repeated failed tool calls
            // mean the agent is missing information, not that it needs a bigger prompt for free.
            val reason = failingTestRuns >= 1 ||
                failedToolCalls >= 3 ||
                turnsWithoutNewInformation >= 2
            if (!reason) return false
            if (economicEscalation >= manager.budgetPolicy.configuration.economicMaxEscalations) return false
            economicEscalation++
            escalatedCount++
            lastUsedAtMs = clock()
            return true
        }
    }

    /** Number of times this context was deliberately expanded. */
    var escalatedCount: Int = 0
        private set

    fun noteRetry() {
        synchronized(lock) { retryCount++ }
    }

    fun noteRecovery() {
        synchronized(lock) { recoveryCount++ }
    }

    private var activeStepId: String? = null
    private val attemptedSteps = mutableSetOf<String>()

    /**
     * Read-only tool outcomes that can be replayed on a retry.
     *
     * Recovery re-runs a step; re-reading a file whose fingerprint (lastModified xor length) has not
     * changed cannot produce new information, and a retry that repeats successful reads burns the
     * same tokens again. Only pure reads are cached — mutations, commands and tests never are.
     */
    private val readOutcomes = LinkedHashMap<String, CachedReadOutcome>(16, 0.75f, true)

    fun rememberReadOutcome(key: String, outcome: CachedReadOutcome) {
        synchronized(lock) {
            readOutcomes[key] = outcome
            while (readOutcomes.size > MAX_CACHED_READS) {
                val eldest = readOutcomes.keys.firstOrNull() ?: break
                readOutcomes.remove(eldest)
            }
        }
    }

    fun recallReadOutcome(key: String, fingerprint: Long): CachedReadOutcome? = synchronized(lock) {
        readOutcomes[key]?.takeIf { it.fingerprint == fingerprint }?.also { reusedReadCount++ }
    }

    /**
     * Marks the step that is about to execute and reports whether it is a *retry* of work this
     * context has already attempted.
     *
     * Retries reuse the durable task state and the persisted objective instead of rebuilding the
     * context from zero, and completed tool operations stay recorded, so a retried step does not
     * silently start over.
     */
    fun enterStep(stepId: String?): Boolean {
        if (stepId.isNullOrBlank()) return false
        synchronized(lock) {
            val retry = activeStepId == stepId || stepId in attemptedSteps
            // A different step starts with the tier's economic target again. A retry of the *same*
            // step keeps whatever escalation it earned, so recovery never restarts from a context
            // that was already proven too small.
            if (activeStepId != null && activeStepId != stepId) economicEscalation = 0
            activeStepId = stepId
            attemptedSteps.add(stepId)
            if (retry) retryCount++
            lastUsedAtMs = clock()
            return retry
        }
    }

    /** Records the provider's own usage, when the provider actually reported it. */
    fun observeUsage(usage: TokenUsage?) {
        val normalized = usage.normalized()
        if (!normalized.reported) return
        synchronized(lock) { pendingUsage = pendingUsage.merge(normalized) }
    }

    fun beginTurn(turnIndex: Int) {
        synchronized(lock) {
            pendingTurnIndex = turnIndex
            pendingUsage = NormalizedUsage.NONE
            pendingToolResultBytes = 0L
            pendingDeduplicated = 0
            pendingCompacted = false
        }
    }

    /**
     * Governs the message window in place: dedupe-aware trimming to the message ceiling, then
     * token-budget compaction, then a hard trim if a single oversized message survives.
     */
    fun govern(messages: MutableList<AiMessage>, maxContextMessages: Int, turnIndex: Int): GovernanceOutcome {
        synchronized(lock) {
            val budget = manager.budgetPolicy.forRequest(
                modelId = modelId,
                systemInstruction = systemInstruction,
                tools = tools,
                complexity = complexity,
                desiredMaxOutputTokens = maxOutputTokens,
            )
            pendingBudget = budget
            val before = estimateMessages(messages)
            var compacted = false

            if (messages.size > maxContextMessages && messages.size > 3) {
                trimToMessageCeiling(messages, maxContextMessages)
            }
            var current = estimateMessages(messages)
            if (current > budget.compactionTriggerTokens) {
                compactToBudget(messages, budget.messageBudgetTokens, budget, hard = false)
                compacted = true
            }
            current = estimateMessages(messages)
            if (current > budget.hardLimitTokens) {
                compactToBudget(messages, budget.messageBudgetTokens, budget, hard = true)
                compacted = true
            }
            // Last resort: a single message larger than the whole budget (e.g. one enormous tool
            // result). Elide its body rather than letting the provider reject the request.
            current = estimateMessages(messages)
            if (current > budget.hardLimitTokens) {
                elideLargestMessage(messages, budget.hardLimitTokens)
                compacted = true
                current = estimateMessages(messages)
            }

            refreshLiveness(messages)
            if (compacted) {
                compactionCount++
                taskState = taskState.afterCompaction()
                persist()
            }
            pendingBeforeCompactionTokens = max(before, current)
            pendingAfterCompactionTokens = current
            pendingCompacted = pendingCompacted || compacted
            lastUsedAtMs = clock()
            return GovernanceOutcome(
                beforeTokens = before,
                afterTokens = current,
                compacted = compacted,
                budget = budget,
                messageCount = messages.size,
            )
        }
    }

    /**
     * Optimises one tool result and registers it for future deduplication.
     *
     * [argsKey] distinguishes two calls to the same file with different line ranges: they are
     * different results and must never collapse into one entry.
     */
    fun renderToolResult(
        toolName: String,
        targetPath: String?,
        argsKey: String,
        stdout: String,
        stderr: String,
        success: Boolean,
        maxChars: Int,
        queryTokens: Set<String> = emptySet(),
    ): CompactedToolResult {
        synchronized(lock) {
            val resultKey = "$toolName|${targetPath.orEmpty()}|$argsKey"
            val previous = delivered[resultKey]
            val referenceId = "tr_${++referenceCounter}"
            val compacted = compactor.compact(
                toolName = toolName,
                targetPath = targetPath,
                stdout = stdout,
                stderr = stderr,
                success = success,
                maxChars = maxChars,
                referenceId = referenceId,
                queryTokens = queryTokens,
                previouslyDelivered = previous,
            )
            if (compacted.wasDeduplicated && previous != null) {
                deduplicatedCount++
                pendingDeduplicated++
            } else {
                delivered[resultKey] = DeliveredToolResult(
                    referenceId = referenceId,
                    contentHash = compactor.contentHash(toolName, targetPath, stdout, stderr),
                    toolName = toolName,
                    targetPath = targetPath,
                )
            }
            pendingToolResultBytes += compacted.retainedChars.toLong()
            lastUsedAtMs = clock()
            return compacted
        }
    }

    /**
     * Records one finished request and returns its metrics.
     *
     * [estimatedInputTokens] is the local estimate of everything actually sent; provider-reported
     * usage (if any) is stored alongside it and never overwritten by the estimate.
     */
    fun finishRequest(
        turnIndex: Int,
        messages: List<AiMessage>,
        inputPromptChars: Int,
        outputText: String,
        payloadBytes: Long,
        budget: ContextBudget? = null,
    ): ContextRequestMetrics {
        synchronized(lock) {
            requestCount++
            val effectiveBudget = budget ?: pendingBudget ?: this.budget()
            val estimatedInput = inputPromptChars / 4
            val usage = pendingUsage
            val providerInput = usage.input
            val outputTokens = usage.output ?: (outputText.length / 4)
            val metrics = ContextRequestMetrics(
                requestId = "${identity.key}#${requestCount}",
                turnIndex = turnIndex,
                agentId = identity.agentId,
                taskId = identity.taskId,
                stepId = activeStepId ?: identity.stepId,
                sessionId = identity.sessionId,
                conversationId = identity.conversationId,
                projectId = identity.projectId,
                providerId = providerId,
                modelId = modelId,
                mode = mode,
                systemInstructionChars = systemInstruction.length,
                toolSchemaChars = AdaptiveContextBudget.renderTools(tools).length,
                estimatedInputTokens = estimatedInput,
                providerInputTokens = providerInput,
                providerOutputTokens = usage.output,
                providerReasoningTokens = usage.reasoning,
                providerCacheReadTokens = usage.cacheRead,
                providerCacheWriteTokens = usage.cacheWrite,
                providerReportedUsage = usage.reported,
                outputTextChars = outputText.length,
                requestPayloadBytes = payloadBytes,
                toolResultBytes = pendingToolResultBytes,
                messageCount = messages.size,
                toolResultCount = messages.count { it.role == "tool" },
                contextTokensBeforeCompaction = pendingBeforeCompactionTokens,
                contextTokensAfterCompaction = pendingAfterCompactionTokens,
                compacted = pendingCompacted,
                compactionCount = compactionCount,
                deduplicatedToolResults = pendingDeduplicated,
                retryCount = retryCount,
                recoveryCount = recoveryCount,
                estimatedCostUsd = ModelPriceTable.estimateUsd(modelId, providerInput ?: estimatedInput, outputTokens),
                actualCostUsd = null,
                budgetTokens = effectiveBudget.messageBudgetTokens,
                overBudget = (providerInput ?: estimatedInput) > effectiveBudget.totalInputBudgetTokens,
            )
            manager.analytics.record(metrics)
            pendingUsage = NormalizedUsage.NONE
            pendingToolResultBytes = 0L
            pendingDeduplicated = 0
            pendingCompacted = false
            lastUsedAtMs = clock()
            return metrics
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Compaction internals
    // ---------------------------------------------------------------------------------------------

    /**
     * Group-aware trim: an `assistant` message that carries tool calls is a single unit together
     * with the `tool` messages that answer it. Removing half a group produces a request every
     * provider rejects, which is the bug the old one-message-at-a-time pruning had.
     */
    private fun trimToMessageCeiling(messages: MutableList<AiMessage>, ceiling: Int) {
        while (messages.size > ceiling && messages.size > 3) {
            val removed = removeOldestGroup(messages)
            if (!removed) return
        }
    }

    private fun removeOldestGroup(messages: MutableList<AiMessage>): Boolean {
        if (messages.size <= 3) return false
        // Never remove the pinned task message at index 0; groups start at index 1.
        var end = 1
        val first = messages[1]
        if (first.role == "assistant" && first.toolCalls.isNotEmpty()) {
            end = 2
            while (end < messages.size && messages[end].role == "tool") end++
        }
        if (messages.size - end < 2) return false
        repeat(end - 1) { messages.removeAt(1) }
        return true
    }

    /**
     * Condenses older groups into one durable summary (task state + completed tool operations)
     * while keeping the most recent groups verbatim.
     *
     * The summary is placed at index 1 so the original task at index 0 remains the first thing the
     * model sees, and the newest turns stay adjacent to the next response.
     */
    private fun compactToBudget(
        messages: MutableList<AiMessage>,
        targetTokens: Int,
        budget: ContextBudget,
        hard: Boolean,
    ) {
        if (messages.size <= 3) return
        val keepFraction = if (hard) 0.35 else 0.55
        val recentBudget = (targetTokens * keepFraction).toInt()
        val groups = groupIndices(messages)
        if (groups.size <= 1) return

        val keepFromIndex = chooseKeepStart(messages, groups, recentBudget, budget)
        if (keepFromIndex <= 1) return

        val dropped = messages.subList(1, keepFromIndex).toList()
        val summary = buildCompactionSummary(dropped)
        // Record the dropped refs as no longer live so a future identical call re-sends content.
        markDroppedReferencesDead(dropped)

        repeat(keepFromIndex - 1) { messages.removeAt(1) }
        if (summary.isNotBlank()) {
            // The summary is folded into the PINNED first message rather than inserted as a new
            // message: Anthropic rejects consecutive same-role messages, and a synthetic extra
            // message per compaction would itself become unbounded growth. Re-deriving the base
            // from the marker makes compaction idempotent.
            val pinned = messages.first()
            val base = pinned.content.substringBefore(COMPACTION_MARKER).trimEnd()
            messages[0] = pinned.copy(content = base + "\n\n" + COMPACTION_MARKER + "\n" + summary)
        }
    }

    private fun groupIndices(messages: List<AiMessage>): List<IntRange> {
        val groups = mutableListOf<IntRange>()
        var i = 1
        while (i < messages.size) {
            val m = messages[i]
            var end = i
            if (m.role == "assistant" && m.toolCalls.isNotEmpty()) {
                end = i + 1
                while (end < messages.size && messages[end].role == "tool") end++
                end -= 1
            }
            groups.add(i..end)
            i = end + 1
        }
        return groups
    }

    private fun chooseKeepStart(
        messages: List<AiMessage>,
        groups: List<IntRange>,
        recentBudget: Int,
        budget: ContextBudget,
    ): Int {
        if (groups.isEmpty()) return messages.size
        var accumulated = 0
        var keepStart = messages.size
        val minimumGroups = max(1, manager.budgetPolicy.configuration.minimumRecentMessages / 2)
        for (index in groups.indices.reversed()) {
            val group = groups[index]
            val tokens = group.sumOf { estimateMessage(messages[it]) }
            val wouldExceed = accumulated + tokens > recentBudget && accumulated > 0
            if (wouldExceed && groups.size - index >= minimumGroups) break
            accumulated += tokens
            keepStart = group.first
        }
        return keepStart.coerceAtLeast(1)
    }

    private fun buildCompactionSummary(dropped: List<AiMessage>): String {
        val toolNames = linkedSetOf<String>()
        val refs = linkedSetOf<String>()
        val assistantNotes = linkedSetOf<String>()
        val userNotes = linkedSetOf<String>()
        val filePaths = linkedSetOf<String>()
        for (message in dropped) {
            if (message.role == "assistant") {
                message.toolCalls.forEach { call ->
                    toolNames.add(call.name)
                    extractPath(call.argumentsJson)?.let { filePaths.add(it) }
                }
                val text = message.content.trim()
                if (text.isNotBlank()) assistantNotes.add(text.replace('\n', ' ').take(160))
            } else if (message.role == "tool") {
                message.name?.let { toolNames.add(it) }
                Regex("""ref="(tr_\d+)"""").find(message.content)?.groupValues?.get(1)?.let { refs.add(it) }
            } else if (message.role == "user") {
                val text = message.content.trim()
                if (text.isNotBlank()) userNotes.add(text.replace('\n', ' ').take(160))
            }
        }
        val stateBlock = taskState.render()
        return buildString {
            if (stateBlock.isNotBlank()) {
                appendLine(stateBlock)
                appendLine()
            }
            if (toolNames.isNotEmpty()) {
                appendLine("Tool operations completed earlier: ${toolNames.take(12).joinToString(", ")}")
            }
            if (filePaths.isNotEmpty()) {
                appendLine("Files touched: ${filePaths.take(20).joinToString(", ")}")
            }
            if (refs.isNotEmpty()) {
                appendLine("Prior tool-result references compacted away: ${refs.take(10).joinToString(", ")} (re-request any file you need).")
            }
            if (assistantNotes.isNotEmpty()) {
                appendLine("Earlier agent statements:")
                assistantNotes.toList().takeLast(6).forEach { appendLine("- $it") }
            }
            if (userNotes.isNotEmpty()) {
                appendLine("Earlier instructions/results:")
                userNotes.toList().takeLast(4).forEach { appendLine("- $it") }
            }
            append("Continue the task from this state. Do not restart completed work.")
        }.trim()
    }

    private fun elideLargestMessage(messages: MutableList<AiMessage>, hardLimitTokens: Int) {
        val budget = (hardLimitTokens * 4).coerceAtLeast(2_000)
        var guard = 0
        while (estimateMessages(messages) > hardLimitTokens && guard++ < 8) {
            val index = messages.indices.filter { it > 0 }.maxByOrNull { messages[it].content.length } ?: break
            val message = messages[index]
            if (message.content.length <= budget / 2) break
            messages[index] = message.copy(content = compactor.elide(message.content, budget / 2))
        }
    }

    private fun markDroppedReferencesDead(dropped: List<AiMessage>) {
        val droppedRefs = dropped.flatMap { message ->
            Regex("""ref="(tr_\d+)"""").findAll(message.content).map { it.groupValues[1] }.toList()
        }.toSet()
        delivered.values.forEach { entry ->
            if (entry.referenceId in droppedRefs) entry.stillLive = false
        }
    }

    private fun refreshLiveness(messages: List<AiMessage>) {
        val liveRefs = messages.flatMap { message ->
            Regex("""ref="(tr_\d+)"""").findAll(message.content).map { it.groupValues[1] }.toList()
        }.toSet()
        delivered.values.forEach { entry -> entry.stillLive = entry.referenceId in liveRefs }
    }

    private fun extractPath(argsJson: String): String? =
        Regex(""""path"\s*:\s*"([^"]+)"""").find(argsJson)?.groupValues?.get(1)

    internal fun estimateMessages(messages: List<AiMessage>): Int = messages.sumOf { estimateMessage(it) }

    private fun estimateMessage(message: AiMessage): Int {
        var chars = message.content.length
        if (message.toolCalls.isNotEmpty()) {
            chars += message.toolCalls.sumOf { it.name.length + it.argumentsJson.length + 16 }
        }
        if (message.images.isNotEmpty()) chars += message.images.sumOf { it.base64Data.length }
        return (chars / 4).coerceAtLeast(1)
    }

    // ---------------------------------------------------------------------------------------------
    // Persistence
    // ---------------------------------------------------------------------------------------------

    fun exportJson(): String = synchronized(lock) {
        JSONObject().apply {
            put("version", 1)
            put("agentId", identity.agentId)
            put("projectId", identity.projectId ?: "")
            put("taskId", identity.taskId ?: "")
            put("conversationId", identity.conversationId)
            put("stepId", identity.stepId ?: "")
            put("mode", mode.name)
            put("modelId", modelId)
            put("providerId", providerId)
            put("requestCount", requestCount)
            put("compactionCount", compactionCount)
            put("deduplicatedCount", deduplicatedCount)
            put("retryCount", retryCount)
            put("recoveryCount", recoveryCount)
            put("taskState", taskState.toJson())
            put("updatedAtMs", clock())
        }.toString()
    }

    fun restoreJson(json: String) {
        synchronized(lock) {
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
            // Isolation: never restore a record that belongs to a different agent/task/conversation.
            if (obj.optString("agentId") != identity.agentId) return
            if (obj.optString("projectId", "") != (identity.projectId ?: "")) return
            if (obj.optString("taskId", "") != (identity.taskId ?: "")) return
            if (obj.optString("conversationId") != identity.conversationId) return
            taskState = taskState.merge(taskContextFromJson(obj.optJSONObject("taskState")))
            compactionCount = maxOf(compactionCount, obj.optInt("compactionCount", 0))
            deduplicatedCount = maxOf(deduplicatedCount, obj.optInt("deduplicatedCount", 0))
            retryCount = maxOf(retryCount, obj.optInt("retryCount", 0))
            recoveryCount = maxOf(recoveryCount, obj.optInt("recoveryCount", 0))
        }
    }

    private fun restorePersistedState() {
        val store = stateStore ?: return
        val key = persistenceKey()
        val json = runCatching { store.load(key) }.getOrNull() ?: return
        restoreJson(json)
    }

    fun persist() {
        val store = stateStore ?: return
        runCatching { store.save(persistenceKey(), exportJson()) }
    }

    private fun persistenceKey(): String =
        "${mode.name}-${identity.key}".replace(Regex("[^A-Za-z0-9_.|-]"), "-").take(160)

    internal fun close() {
        persist()
    }
}

private const val COMPACTION_MARKER = "[COMPACTED CONTEXT — earlier turns condensed to keep this request within budget]"

/** Result of governing one turn's message window. */
data class GovernanceOutcome(
    val beforeTokens: Int,
    val afterTokens: Int,
    val compacted: Boolean,
    val budget: ContextBudget,
    val messageCount: Int,
)

private const val MAX_CACHED_READS = 40

/** A pure read whose result can be safely reused while its input fingerprint is unchanged. */
data class CachedReadOutcome(
    val toolName: String,
    val argsJson: String,
    val path: String?,
    val exitCode: Int?,
    val stdout: String,
    val stderr: String,
    val success: Boolean,
    val fingerprint: Long,
)

/** Durable store for task-state continuity across process restarts. */
interface ContextStateStore {
    fun load(key: String): String?
    fun save(key: String, json: String)
}

/** File-backed store: one JSON file per context bucket, bounded and atomically replaced. */
class FileContextStateStore(private val rootDir: File) : ContextStateStore {
    override fun load(key: String): String? {
        val file = fileFor(key)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()
    }

    override fun save(key: String, json: String) {
        runCatching {
            rootDir.mkdirs()
            val file = fileFor(key)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) {
                file.writeText(json)
                tmp.delete()
            }
        }
    }

    private fun fileFor(key: String): File = File(rootDir, "$key.json")
}

private fun TaskExecutionContext.toJson(): JSONObject = JSONObject().apply {
    put("objective", objective)
    put("constraints", JSONArray(constraints))
    put("decisions", JSONArray(decisions))
    put("fileReferences", JSONArray(fileReferences))
    put("errors", JSONArray(errors))
    put("verificationEvidence", JSONArray(verificationEvidence))
    put("completedSteps", JSONArray(completedSteps))
    put("pendingSteps", JSONArray(pendingSteps))
    put("modifiedFiles", JSONArray(modifiedFiles))
    put("compactionCount", compactionCount)
    put("updatedAtMs", updatedAtMs)
}

private fun taskContextFromJson(obj: JSONObject?): TaskExecutionContext {
    if (obj == null) return TaskExecutionContext()
    fun array(name: String): List<String> {
        val a = obj.optJSONArray(name) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
    }
    return TaskExecutionContext(
        objective = obj.optString("objective", ""),
        constraints = array("constraints"),
        decisions = array("decisions"),
        fileReferences = array("fileReferences"),
        errors = array("errors"),
        verificationEvidence = array("verificationEvidence"),
        completedSteps = array("completedSteps"),
        pendingSteps = array("pendingSteps"),
        modifiedFiles = array("modifiedFiles"),
        compactionCount = obj.optInt("compactionCount", 0),
        updatedAtMs = obj.optLong("updatedAtMs", 0L),
    )
}

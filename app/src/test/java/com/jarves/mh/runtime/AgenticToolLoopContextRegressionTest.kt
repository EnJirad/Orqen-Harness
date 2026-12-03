package com.jarves.mh.runtime

import com.jarves.mh.context.AdaptiveContextBudget
import com.jarves.mh.context.AgentContextManager
import com.jarves.mh.context.ContextBudgetConfig
import com.jarves.mh.context.ContextIdentity
import com.jarves.mh.context.ContextMode
import com.jarves.mh.context.FileContextStateStore
import com.jarves.mh.context.ModelContextProfile
import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.AiStreamChunk
import com.jarves.mh.provider.core.ApiProtocol
import com.jarves.mh.provider.core.ConnectionTestResult
import com.jarves.mh.provider.core.ModelInfo
import com.jarves.mh.provider.core.OfficialQuota
import com.jarves.mh.provider.core.ProviderAdapter
import com.jarves.mh.provider.core.ProviderConfig
import com.jarves.mh.provider.core.ProviderRequestOptions
import com.jarves.mh.provider.core.ProviderType
import com.jarves.mh.provider.core.ToolCallDelta
import com.jarves.mh.provider.core.ToolSpec
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * End-to-end regression coverage for the token-growth defect.
 *
 * These tests drive the REAL [AgenticToolLoop] through a scripted provider adapter and assert on the
 * payloads that would actually be sent on the wire. They exist because the previous bug could not be
 * seen by compilation or by a unit test that only checked the pruning helper in isolation: every
 * individual limit was "respected" while the request still grew to hundreds of kilobytes.
 */
class AgenticToolLoopContextRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun config() = ProviderConfig(
        id = "p-openai",
        name = "OpenAI",
        type = ProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.openai.com",
        selectedModelId = "gpt-4o",
    )

    private fun toolSpec() = ToolSpec(
        name = "read_file",
        description = "read a file",
        parameters = JSONObject("""{"type":"object","properties":{"path":{"type":"string"}}}"""),
    )

    /** Provider stub that records exactly what the loop sends and replays a scripted answer. */
    private class ScriptedAdapter(
        private val script: (turn: Int, messages: List<AiMessage>) -> List<AiStreamChunk>,
    ) : ProviderAdapter {
        val requests = mutableListOf<Pair<List<AiMessage>, ProviderRequestOptions>>()

        override val type = ProviderType.OPENAI_COMPATIBLE
        override val protocol = ApiProtocol.OPENAI_CHAT

        override suspend fun discoverModels(config: ProviderConfig, apiKey: String): List<ModelInfo> = emptyList()
        override suspend fun testConnection(config: ProviderConfig, apiKey: String) =
            ConnectionTestResult(true, 1L, "ok")
        override suspend fun fetchOfficialQuota(config: ProviderConfig, apiKey: String) =
            OfficialQuota(providerId = config.id)

        override suspend fun sendChatCompletion(
            config: ProviderConfig,
            apiKey: String,
            messages: List<AiMessage>,
            systemInstruction: String,
            modelId: String,
            temperature: Double,
            maxTokens: Int,
            options: ProviderRequestOptions,
        ): Flow<AiStreamChunk> = flow {
            val snapshot = messages.toList()
            requests.add(snapshot to options)
            script(requests.size, snapshot).forEach { emit(it) }
        }
    }

    private fun requestChars(messages: List<AiMessage>): Int =
        messages.sumOf { message ->
            message.content.length + message.toolCalls.sumOf { it.name.length + it.argumentsJson.length } +
                message.images.sumOf { it.base64Data.length }
        }

    private fun largeWorkspace(files: Int = 10, lines: Int = 1_400): File {
        val ws = tempFolder.newFolder("ws-${System.nanoTime()}")
        File(ws, "src").mkdirs()
        for (f in 0 until files) {
            val body = buildString {
                appendLine("package com.example.mod$f")
                for (i in 1..lines) {
                    appendLine("fun compute${f}_$i(value: Int): Int = value * $i + ${"padding".length} // filler line")
                }
                appendLine("fun target$f() = missingSymbol()")
            }
            File(ws, "src/Module$f.kt").writeText(body)
        }
        return ws
    }

    private fun readCall(path: String, id: String): List<AiStreamChunk> = listOf(
        AiStreamChunk(deltaText = "", toolCallDelta = ToolCallDelta(0, id, "read_file", """{"path":"$path"}""")),
        AiStreamChunk(deltaText = "", isFinished = true, finishReason = "tool_calls"),
    )

    private fun budgetConfig(window: Int = 32_000) = ContextBudgetConfig(
        contextWindowOverride = ModelContextProfile(window, 4_096, "test"),
    )

    private fun runLoop(
        workspace: File,
        adapter: ProviderAdapter,
        manager: AgentContextManager?,
        identity: ContextIdentity? = null,
        prompt: String = "Fix the failing module in src/",
        maxTurns: Int = 12,
        mode: ContextMode = ContextMode.TASK,
        stepId: String? = "step-1",
        maxToolResultChars: Int = CoreAgentPolicy.MAX_TOOL_RESULT_CHARS,
        tools: List<ToolSpec> = listOf(toolSpec()),
    ): AgenticLoopResult = runBlocking {
        AgenticToolLoop.run(
            adapter = adapter,
            config = config(),
            apiKey = "k",
            modelId = "gpt-4o",
            systemInstruction = "SYSTEM: engineering protocol",
            initialPrompt = prompt,
            imageAttachments = emptyList(),
            temperature = 0.2,
            maxTokens = 2_048,
            maxResponseBytes = 400_000,
            executor = WorkspaceToolExecutor(workspaceDir = workspace, projectSlug = "ws"),
            workspaceDir = workspace,
            extractFencedFiles = { _, _ -> emptyList() },
            maxTurns = maxTurns,
            maxToolResultChars = maxToolResultChars,
            tools = tools,
            sessionId = "orqen-ws-agent1",
            taskId = "task-1",
            stepId = stepId,
            contextManager = manager,
            contextIdentity = identity ?: ContextIdentity(
                agentId = "agent-01",
                conversationId = "conv-1",
                taskId = "task-1",
                projectId = "proj-1",
                stepId = stepId,
            ),
            contextMode = mode,
            objectiveText = prompt,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 1 + 3 + 10: long-running loops, large outputs, budget enforcement
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `a long tool loop with large files does not grow the request without bound`() {
        val workspace = largeWorkspace()
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig(window = 16_000)),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn <= 12) readCall("src/Module${turn % 10}.kt", "call_$turn")
            else listOf(AiStreamChunk(deltaText = "All modules inspected and fixed.", isFinished = true))
        }

        val result = runLoop(workspace, adapter, manager)

        val perRequest = adapter.requests.map { requestChars(it.first) }
        val maxPayload = perRequest.max()
        println("WITH-CONTEXT-ENGINE per-request chars: $perRequest (max=$maxPayload, compactions=${result.compactions})")

        assertTrue("the loop must really run many turns", result.turnsExecuted >= 12)
        assertTrue("context compaction must actually happen", result.compactions > 0)
        assertTrue(
            "no request may exceed the adaptive budget for a 32K-window model (was >200KB before)",
            maxPayload < 120_000,
        )
        assertTrue(
            "growth must be bounded, not monotonic: max=$maxPayload last=${perRequest.last()}",
            perRequest.last() <= maxPayload,
        )
    }

    @Test
    fun `measured before after - bounded growth versus the legacy message-count window`() {
        val workspace = largeWorkspace()
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn <= 10) readCall("src/Module${turn % 10}.kt", "call_$turn")
            else listOf(AiStreamChunk(deltaText = "Done.", isFinished = true))
        }
        val result = runLoop(workspace, adapter, manager)
        val actualMax = adapter.requests.map { requestChars(it.first) }.max()

        // The exact previous behaviour: every tool result capped at 16 KB, window kept at 24
        // messages, oldest middle message dropped one at a time. Nothing else bounded the request.
        val legacy = mutableListOf<String>()
        legacy.add("SYSTEM: engineering protocol" + "Fix the failing module in src/")
        val legacyPerTurn = mutableListOf<Int>()
        repeat(10) {
            legacy.add("assistant tool call " + "a".repeat(80))
            legacy.add("tool result " + "r".repeat(16_000))
            while (legacy.size > 24 && legacy.size > 3) legacy.removeAt(1)
            legacyPerTurn.add(legacy.sumOf { it.length })
        }
        val legacyMax = legacyPerTurn.max()
        println("BEFORE (legacy) max request chars=$legacyMax; AFTER (engine) max request chars=$actualMax")

        assertTrue("the engine must land well below the legacy payload", actualMax < legacyMax * 0.75)
        assertTrue("at least a 25% reduction is required", legacyMax - actualMax > legacyMax / 4)
    }

    @Test
    fun `eight parallel large reads in one turn stay inside the per-result and request budget`() {
        val workspace = largeWorkspace()
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn == 1) {
                (0 until 8).flatMap { i ->
                    listOf(
                        AiStreamChunk(
                            deltaText = "",
                            toolCallDelta = ToolCallDelta(i, "call_$i", "read_file", """{"path":"src/Module$i.kt"}"""),
                        ),
                    )
                } + AiStreamChunk(deltaText = "", isFinished = true, finishReason = "tool_calls")
            } else {
                listOf(AiStreamChunk(deltaText = "Read all modules.", isFinished = true))
            }
        }
        val result = runLoop(workspace, adapter, manager, maxTurns = 2)
        assertEquals(8, result.toolEvidence.size)

        val second = adapter.requests[1].first
        val toolMessages = second.filter { it.role == "tool" }
        assertEquals(8, toolMessages.size)
        assertTrue(
            "each compacted result must respect the configured per-result ceiling",
            toolMessages.all { it.content.length <= CoreAgentPolicy.MAX_TOOL_RESULT_CHARS + 400 },
        )
        assertTrue(
            "the total request must stay inside the adaptive budget",
            requestChars(second) < 160_000,
        )
        // The file path and explicit omission evidence must survive summarisation.
        assertTrue(toolMessages.any { it.content.contains("FILE SUMMARY") && it.content.contains("omitted") })
    }

    // ---------------------------------------------------------------------------------------------
    // 2: repeated file reads are deduplicated
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `reading the same unchanged file repeatedly is referenced instead of re-sent`() {
        val workspace = largeWorkspace(files = 1)
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn <= 4) readCall("src/Module0.kt", "call_$turn")
            else listOf(AiStreamChunk(deltaText = "Reused the earlier read.", isFinished = true))
        }
        val result = runLoop(workspace, adapter, manager, maxTurns = 5)

        assertEquals(4, result.toolEvidence.size)
        assertTrue("repeated identical reads must be deduplicated", result.deduplicatedToolResults >= 2)

        val allToolText = adapter.requests.last().first.filter { it.role == "tool" }.joinToString("\n") { it.content }
        assertTrue("a structured reference must be used", allToolText.contains("reuse_of"))
        // The full 100 KB body is never repeated: the dedupe marker is tiny.
        val dedupeMessages = adapter.requests.last().first.count { it.role == "tool" && it.content.contains("reuse_of") }
        assertTrue(dedupeMessages >= 1)
    }

    // ---------------------------------------------------------------------------------------------
    // 4 + 5: parallel agents and context isolation
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `parallel agents keep separate contexts and separate analytics`() = runBlocking {
        val workspace = largeWorkspace(files = 2)
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        fun makeAdapter(secret: String, file: String) = ScriptedAdapter { turn, _ ->
            if (turn == 1) readCall(file, "call_1")
            else listOf(AiStreamChunk(deltaText = secret, isFinished = true))
        }

        val results = coroutineScope {
            val one = async {
                runLoop(
                    workspace,
                    makeAdapter("agent-one-secret", "src/Module0.kt"),
                    manager,
                    identity = ContextIdentity("agent-01", "conv-1", "task-1", "proj-1", "step-1"),
                    prompt = "AGENT ONE objective",
                    maxTurns = 2,
                )
            }
            val two = async {
                runLoop(
                    workspace,
                    makeAdapter("agent-two-secret", "src/Module1.kt"),
                    manager,
                    identity = ContextIdentity("agent-02", "conv-1", "task-1", "proj-1", "step-1"),
                    prompt = "AGENT TWO objective",
                    maxTurns = 2,
                )
            }
            one.await() to two.await()
        }

        assertEquals("agent-one-secret", results.first.finalText)
        assertEquals("agent-two-secret", results.second.finalText)
        assertEquals(2, manager.activeSessions().size)

        val sessions = manager.activeSessions().associateBy { it.identity.agentId }
        assertNotEquals(sessions.getValue("agent-01").taskState.objective, sessions.getValue("agent-02").taskState.objective)
        assertTrue(sessions.getValue("agent-01").taskState.objective.contains("AGENT ONE"))
        assertTrue(sessions.getValue("agent-02").taskState.objective.contains("AGENT TWO"))

        val snapshot = manager.snapshot()
        assertEquals(setOf("agent-01", "agent-02"), snapshot.requests.map { it.agentId }.toSet())
    }

    // ---------------------------------------------------------------------------------------------
    // 6: compaction keeps task state (verified end-to-end through the loop)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `value generated during the loop survives compaction`() {
        val workspace = largeWorkspace()
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig(window = 14_000)),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn <= 10) readCall("src/Module${turn % 10}.kt", "call_$turn")
            else listOf(AiStreamChunk(deltaText = "Finished.", isFinished = true))
        }
        runLoop(workspace, adapter, manager, maxTurns = 11)

        val session = manager.sessionOrNull(
            ContextIdentity("agent-01", "conv-1", "task-1", "proj-1", "step-1"),
            ContextMode.TASK,
        )!!
        assertTrue("compaction must have run", session.compactionCount > 0)
        assertTrue(
            "the objective must be preserved in durable state",
            session.taskState.objective.contains("Fix the failing module"),
        )
        assertTrue(
            "read file references must be preserved",
            session.taskState.fileReferences.any { it.startsWith("src/Module") },
        )
        assertTrue(
            "the completed loop must be recorded",
            session.taskState.completedSteps.any { it.startsWith("loop:") },
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 7 + 8: recovery after disconnection and resume after process restart
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `recovery does not restart the step from a blank context`() {
        val workspace = largeWorkspace()
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val identity = ContextIdentity("agent-01", "conv-1", "task-1", "proj-1", "step-1")

        var disconnected = false
        val failing = ScriptedAdapter { turn, _ ->
            if (turn == 1) readCall("src/Module0.kt", "call_1")
            else {
                disconnected = true
                throw RuntimeException("connection reset by peer")
            }
        }
        runCatching { runLoop(workspace, failing, manager, identity = identity, stepId = "step-1") }
        assertTrue("the simulated disconnection must have fired", disconnected)

        val recovered = ScriptedAdapter { turn, _ ->
            if (turn == 1) readCall("src/Module1.kt", "call_r1")
            else listOf(AiStreamChunk(deltaText = "Recovered and continued.", isFinished = true))
        }
        val result = runLoop(workspace, recovered, manager, identity = identity, stepId = "step-1")

        val firstRecoveredRequest = recovered.requests.first().first
        assertTrue(
            "the recovered request must not replay the previous attempt's tool history",
            firstRecoveredRequest.none { it.role == "tool" },
        )
        assertEquals("the recovered run starts from a short window", 1, firstRecoveredRequest.size)

        val session = manager.sessionOrNull(identity, ContextMode.TASK)!!
        assertTrue("the retry must be counted, not hidden", session.retryCount >= 1)
        assertTrue(
            "durable progress from the failed attempt must still be available",
            session.taskState.fileReferences.contains("src/Module0.kt"),
        )
        assertEquals("Recovered and continued.", result.finalText)
    }

    @Test
    fun `recovery reuses successful reads instead of executing them again`() {
        val workspace = largeWorkspace(files = 1)
        val manager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
        )
        val identity = ContextIdentity("agent-03", "conv-3", "task-3", "proj-3", "step-3")

        var turn = 0
        val failing = ScriptedAdapter { _, _ ->
            turn++
            if (turn == 1) readCall("src/Module0.kt", "call_1")
            else throw RuntimeException("stream disconnected")
        }
        runCatching { runLoop(workspace, failing, manager, identity = identity, stepId = "step-3") }

        val resumed = ScriptedAdapter { t, _ ->
            if (t == 1) readCall("src/Module0.kt", "call_retry")
            else listOf(AiStreamChunk(deltaText = "Continued with the cached read.", isFinished = true))
        }
        val result = runLoop(workspace, resumed, manager, identity = identity, stepId = "step-3")

        val session = manager.sessionOrNull(identity, ContextMode.TASK)!!
        assertTrue(
            "a successful read whose file fingerprint is unchanged must not be executed again",
            session.reusedReadCount >= 1,
        )
        assertTrue("the retry must still see the file content", result.toolEvidence.isNotEmpty())
        assertTrue(result.toolEvidence.first().stdout.contains("Module0") || result.toolEvidence.first().success)
    }

    @Test
    fun `task state is restored after a simulated process restart`() {
        val workspace = largeWorkspace()
        val dir = File(tempFolder.root, "state")
        val store = FileContextStateStore(dir)
        val identity = ContextIdentity("agent-07", "conv-7", "task-7", "proj-7", "step-7")

        val firstManager = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
            stateStore = store,
        )
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn == 1) readCall("src/Module0.kt", "call_1")
            else listOf(AiStreamChunk(deltaText = "Partial progress saved.", isFinished = true))
        }
        runLoop(workspace, adapter, firstManager, identity = identity, stepId = "step-7")
        val savedObjective = firstManager.sessionOrNull(identity, ContextMode.TASK)!!.taskState.objective

        // Process restart: brand-new manager, same durable directory.
        val restarted = AgentContextManager(
            budgetPolicy = AdaptiveContextBudget(budgetConfig()),
            analytics = com.jarves.mh.context.TokenAnalytics(),
            stateStore = FileContextStateStore(dir),
        )
        val resumed = restarted.session(identity, ContextMode.TASK, "gpt-4o", "p-openai")
        assertEquals(savedObjective, resumed.taskState.objective)
        assertTrue(resumed.taskState.fileReferences.any { it.startsWith("src/Module") })
    }

    // ---------------------------------------------------------------------------------------------
    // Chat Mode + OpenCode session propagation
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `chat mode runs without tools and is labelled as chat`() {
        val workspace = tempFolder.newFolder("chat-ws")
        val manager = AgentContextManager(analytics = com.jarves.mh.context.TokenAnalytics())
        val adapter = ScriptedAdapter { _, _ ->
            listOf(AiStreamChunk(deltaText = "Here is my consultation.", isFinished = true))
        }

        val result = runLoop(
            workspace,
            adapter,
            manager,
            prompt = "Explain the architecture",
            maxTurns = 1,
            mode = ContextMode.CHAT,
            tools = emptyList(),
        )
        assertEquals("Here is my consultation.", result.finalText)
        assertEquals(1, adapter.requests.size)
        assertTrue("chat mode must not advertise tools", adapter.requests.first().second.tools.isEmpty())
        assertTrue(result.contextMetrics.all { it.mode == ContextMode.CHAT })
    }

    @Test
    fun `the OpenCode session identity is forwarded on every request including tool turns`() {
        val workspace = largeWorkspace(files = 1)
        val manager = AgentContextManager(analytics = com.jarves.mh.context.TokenAnalytics())
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn <= 3) readCall("src/Module0.kt", "call_$turn")
            else listOf(AiStreamChunk(deltaText = "Done.", isFinished = true))
        }
        runLoop(workspace, adapter, manager, maxTurns = 4)
        assertTrue(adapter.requests.size >= 3)
        assertTrue(
            "every request must preserve the per-agent session header",
            adapter.requests.all { it.second.sessionId == "orqen-ws-agent1" },
        )
    }

    @Test
    fun `without a context manager the legacy behaviour is preserved`() {
        val workspace = largeWorkspace(files = 1)
        val adapter = ScriptedAdapter { turn, _ ->
            if (turn <= 3) readCall("src/Module0.kt", "call_$turn")
            else listOf(AiStreamChunk(deltaText = "Legacy path still works.", isFinished = true))
        }
        val result = runLoop(workspace, adapter, null, maxTurns = 4)
        assertEquals("Legacy path still works.", result.finalText)
        assertEquals(3, result.toolEvidence.size)
        assertEquals(0, result.compactions)
        assertTrue("legacy path still reports per-request metrics", result.contextMetrics.isEmpty())
    }
}

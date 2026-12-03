package com.jarves.mh.context

import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.TokenUsage
import com.jarves.mh.provider.core.ToolCallInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Unit coverage for the intelligent context engine: adaptive budgeting, tool-result optimisation,
 * compaction that preserves task state, analytics provenance and durable resume.
 */
class ContextEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun manager(
        budget: ContextBudgetConfig = ContextBudgetConfig(),
        store: ContextStateStore? = null,
    ) = AgentContextManager(
        budgetPolicy = AdaptiveContextBudget(budget),
        analytics = TokenAnalytics(capacity = 100),
        stateStore = store,
    )

    private fun identity(
        agent: String = "agent-01",
        task: String? = "task-1",
        conversation: String = "conv-1",
    ) = ContextIdentity(
        agentId = agent,
        conversationId = conversation,
        taskId = task,
        projectId = "proj-1",
        stepId = "step-1",
    )

    // ---------------------------------------------------------------------------------------------
    // Adaptive budget: derived from the model, never one universal limit.
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `budget is derived from the model window and differs across models`() {
        val policy = AdaptiveContextBudget()
        val small = policy.forRequest("claude-3-5-sonnet", "sys", emptyList())
        val large = policy.forRequest("gemini-2.5-pro", "sys", emptyList())

        assertTrue("different models must not share a universal limit", large.messageBudgetTokens > small.messageBudgetTokens)
        assertEquals(200_000, small.contextWindowTokens)
        assertEquals(1_000_000, large.contextWindowTokens)
        assertTrue("output reserve must be smaller than the window", small.outputReserveTokens < small.contextWindowTokens)
        assertTrue("a safety margin must exist", small.safetyMarginTokens > 0)
        assertTrue(
            "input budget + reserve + margin cannot exceed the window",
            small.totalInputBudgetTokens + small.outputReserveTokens + small.safetyMarginTokens <= small.contextWindowTokens,
        )
    }

    @Test
    fun `unknown models fall back to a configurable profile instead of a hidden constant`() {
        val fallback = ModelContextProfile(64_000, 4_096, "test")
        val policy = AdaptiveContextBudget(ContextBudgetConfig(fallbackProfile = fallback))
        val budget = policy.forRequest("mystery-model-v9", "", emptyList())
        assertEquals(64_000, budget.contextWindowTokens)
        // The fallback profile carries its own provenance label, so diagnostics can tell a
        // configured fallback apart from a registry hit.
        assertEquals("test", budget.profileSource)
    }

    @Test
    fun `per model overrides and session overrides win over the registry`() {
        val policy = AdaptiveContextBudget(
            ContextBudgetConfig(
                modelWindows = mapOf("gpt-4o" to ModelContextProfile(32_000, 4_096, "config")),
            ),
        )
        assertEquals(32_000, policy.forRequest("gpt-4o", "", emptyList()).contextWindowTokens)

        val withOverride = AdaptiveContextBudget(
            ContextBudgetConfig(contextWindowOverride = ModelContextProfile(16_000, 2_048, "config")),
        )
        assertEquals(16_000, withOverride.forRequest("gpt-4o", "", emptyList()).contextWindowTokens)
    }

    @Test
    fun `complex tasks receive a larger share of the available window`() {
        val policy = AdaptiveContextBudget()
        val trivial = policy.forRequest("gpt-4o", "sys", emptyList(), TaskComplexityInput())
        val complex = policy.forRequest(
            "gpt-4o",
            "sys",
            emptyList(),
            TaskComplexityInput(stepCount = 20, stepDescriptionChars = 6_000, targetFileCount = 10, pendingStepCount = 12),
        )
        assertTrue(complex.messageBudgetTokens > trivial.messageBudgetTokens)
        assertTrue(complex.compactionTriggerTokens > trivial.compactionTriggerTokens)
    }

    // ---------------------------------------------------------------------------------------------
    // Tool-result optimisation
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `a large file read becomes a summary with path line ranges and an omission marker`() {
        val compactor = ToolResultCompactor()
        val body = buildString {
            appendLine("package com.example")
            for (i in 2..900) appendLine("val line$i = computeSomething($i) // padding padding")
            appendLine("fun targetFunction() { brokenCall() }")
        }
        val result = compactor.compact(
            toolName = "read_file",
            targetPath = "src/Main.kt",
            stdout = body,
            stderr = "",
            success = true,
            maxChars = 3_000,
            referenceId = "tr_1",
            queryTokens = setOf("targetfunction"),
        )

        assertTrue(result.wasSummarized)
        assertTrue("must carry the file path", result.text.contains("src/Main.kt"))
        assertTrue("must carry retained line ranges", result.text.contains("@@ "))
        assertTrue("omission must be explicit", result.text.contains("omitted"))
        assertTrue("relevant content must survive", result.text.contains("targetFunction"))
        assertTrue("budget must be respected", result.text.length <= 3_400)
        assertTrue(result.omittedChars > 0)
    }

    @Test
    fun `build failures survive log compaction`() {
        val compactor = ToolResultCompactor()
        val log = buildString {
            for (i in 1..2_000) appendLine("> Task :app:compileDebugKotlin progress $i")
            appendLine("e: Foo.kt:42: unresolved reference: bar")
            appendLine("> Task :app:compileDebugKotlin FAILED")
            appendLine("BUILD FAILED in 12s")
        }
        val result = compactor.compact(
            toolName = "run_command",
            targetPath = null,
            stdout = log,
            stderr = "warning: deprecated API",
            success = false,
            maxChars = 4_000,
            referenceId = "tr_2",
        )
        assertTrue(result.text.contains("unresolved reference: bar"))
        assertTrue(result.text.contains("BUILD FAILED"))
        assertTrue("stderr must be preserved", result.text.contains("deprecated API"))
        assertTrue(result.text.contains("COMMAND LOG SUMMARY"))
    }

    @Test
    fun `unchanged repeats are referenced, not re-sent, while the original is live`() {
        val compactor = ToolResultCompactor()
        val body = "fun a() = 1\n".repeat(2_000)
        val first = compactor.compact("read_file", "src/A.kt", body, "", true, 8_000, "tr_1")
        val delivered = DeliveredToolResult("tr_1", compactor.contentHash("read_file", "src/A.kt", body, ""), "read_file", "src/A.kt")

        val second = compactor.compact(
            "read_file", "src/A.kt", body, "", true, 8_000, "tr_2", previouslyDelivered = delivered,
        )
        assertTrue(second.wasDeduplicated)
        assertTrue("must point at the original", second.text.contains("tr_1"))
        assertTrue("must not re-send the body", second.retainedChars < first.retainedChars)

        delivered.stillLive = false
        val third = compactor.compact(
            "read_file", "src/A.kt", body, "", true, 8_000, "tr_3", previouslyDelivered = delivered,
        )
        assertFalse("after eviction the full body is available again", third.wasDeduplicated)
    }

    // ---------------------------------------------------------------------------------------------
    // Sessions: isolation, dedupe, compaction, task state
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `each agent task and conversation gets an isolated session`() {
        val mgr = manager()
        val a = mgr.session(identity("agent-01", "task-1", "conv-1"), ContextMode.TASK, "gpt-4o", "p")
        val b = mgr.session(identity("agent-02", "task-1", "conv-1"), ContextMode.TASK, "gpt-4o", "p")
        val c = mgr.session(identity("agent-01", "task-2", "conv-1"), ContextMode.TASK, "gpt-4o", "p")
        val d = mgr.session(identity("agent-01", "task-1", "conv-2"), ContextMode.TASK, "gpt-4o", "p")

        assertFalse(a === b)
        assertFalse(a === c)
        assertFalse(a === d)

        a.rememberDecision("only agent-01 sees this")
        assertTrue(b.taskState.decisions.isEmpty())
        assertTrue(c.taskState.decisions.isEmpty())
        assertTrue(d.taskState.decisions.isEmpty())
        assertEquals(4, mgr.activeSessions().size)
    }

    @Test
    fun `chat mode and task mode never share a session`() {
        val mgr = manager()
        val task = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        val chat = mgr.session(identity(), ContextMode.CHAT, "gpt-4o", "p")
        assertFalse(task === chat)
        assertNotNull(mgr.sessionOrNull(identity(), ContextMode.TASK))
        assertNotNull(mgr.sessionOrNull(identity(), ContextMode.CHAT))
    }

    @Test
    fun `compaction preserves durable task state and recent turns`() {
        val config = ContextBudgetConfig(
            contextWindowOverride = ModelContextProfile(4_000, 1_024, "test"),
            minimumUsableFraction = 0.55,
            maximumUsableFraction = 0.85,
            minimumRecentMessages = 4,
        )
        val mgr = manager(config)
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        session.updateTaskState {
            it.withObjective("Ship the checkout flow")
                .withConstraints(listOf("Never touch the payments schema"))
                .withDecision("Use the existing OrderService")
                .withError("TestCheckout.kt:42 fails on null coupon")
                .withVerificationEvidence("tests passed (./gradlew test)")
                .withFileReferences(listOf("src/Checkout.kt"))
        }

        val messages = mutableListOf<AiMessage>(AiMessage(role = "user", content = "TASK: ship checkout"))
        repeat(30) { index ->
            messages.add(AiMessage(role = "assistant", content = "step $index " + "x".repeat(1_500)))
            messages.add(AiMessage(role = "user", content = "result $index " + "y".repeat(1_500)))
        }
        val recentBefore = messages.takeLast(2).map { it.content }

        val outcome = session.govern(messages, maxContextMessages = 100, turnIndex = 5)

        assertTrue("compaction must trigger", outcome.compacted)
        assertTrue("window must shrink", messages.size < 61)
        assertTrue("token estimate must drop", outcome.afterTokens < outcome.beforeTokens)
        assertTrue("objective must survive", messages.any { it.content.contains("Ship the checkout flow") })
        assertTrue("constraint must survive", messages.any { it.content.contains("Never touch the payments schema") })
        assertTrue("decision must survive", messages.any { it.content.contains("Use the existing OrderService") })
        assertTrue("error must survive", messages.any { it.content.contains("TestCheckout.kt:42") })
        assertTrue("evidence must survive", messages.any { it.content.contains("tests passed") })
        assertTrue("file reference must survive", messages.any { it.content.contains("src/Checkout.kt") })
        assertTrue(
            "the original task stays pinned first",
            messages.first().content.startsWith("TASK: ship checkout"),
        )
        assertEquals("newest turn stays verbatim", recentBefore.last(), messages.last().content)
        assertTrue(session.compactionCount >= 1)
    }

    @Test
    fun `a single oversized tool message is elided rather than sent`() {
        val config = ContextBudgetConfig(
            contextWindowOverride = ModelContextProfile(3_000, 512, "test"),
            minimumUsableFraction = 0.5,
            maximumUsableFraction = 0.6,
        )
        val mgr = manager(config)
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        val messages = mutableListOf(
            AiMessage(role = "user", content = "TASK"),
            AiMessage(role = "user", content = "z".repeat(200_000)),
        )
        val outcome = session.govern(messages, 24, turnIndex = 1)
        assertTrue(outcome.compacted)
        assertTrue(messages[1].content.length < 200_000)
        assertTrue("elision must be visible", messages[1].content.contains("chars elided"))
        assertTrue("must stay inside the hard budget", session.estimateMessages(messages) <= outcome.budget.hardLimitTokens + 64)
    }

    @Test
    fun `tool results are deduplicated inside a session`() {
        val mgr = manager()
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        val body = "line\n".repeat(3_000)

        val first = session.renderToolResult("read_file", "src/A.kt", """{"path":"src/A.kt"}""", body, "", true, 8_000)
        val messages = mutableListOf(AiMessage(role = "tool", content = first.text, name = "read_file", toolCallId = "1"))
        session.govern(messages, 24, turnIndex = 1)

        val second = session.renderToolResult("read_file", "src/A.kt", """{"path":"src/A.kt"}""", body, "", true, 8_000)
        assertTrue(second.wasDeduplicated)
        assertTrue(second.retainedChars < first.retainedChars)
        assertEquals(1, session.deduplicatedCount)
    }

    @Test
    fun `task state is persisted and restored only for the same agent task and conversation`() {
        val dir = tempFolder.newFolder("ctx")
        val store = FileContextStateStore(dir)
        val mgr = manager(store = store)
        mgr.session(identity("agent-01", "task-9", "conv-9"), ContextMode.TASK, "gpt-4o", "p").apply {
            updateTaskState {
                it.withObjective("persist me").withDecision("decision-A").withError("error-A")
            }
            persist()
        }
        mgr.reset()

        val resumed = manager(store = store)
            .session(identity("agent-01", "task-9", "conv-9"), ContextMode.TASK, "gpt-4o", "p")
        assertEquals("persist me", resumed.taskState.objective)
        assertTrue(resumed.taskState.decisions.contains("decision-A"))
        assertTrue(resumed.taskState.errors.contains("error-A"))

        // A different agent must never inherit the record, even with the same key shape.
        val intruder = manager(store = store)
            .session(identity("agent-02", "task-9", "conv-9"), ContextMode.TASK, "gpt-4o", "p")
        assertEquals("", intruder.taskState.objective)
        assertTrue(intruder.taskState.decisions.isEmpty())
    }

    // ---------------------------------------------------------------------------------------------
    // Analytics provenance
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `provider usage and local estimates are reported separately`() {
        val analytics = TokenAnalytics()
        val mgr = AgentContextManager(analytics = analytics)
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        session.beginTurn(1)
        session.observeUsage(TokenUsage(promptTokens = 9_000, completionTokens = 700, totalTokens = 9_700, cachedTokens = 2_000))
        val reported = session.finishRequest(1, listOf(AiMessage("user", "hi")), 400, "done", 4_000)
        assertTrue(reported.providerReportedUsage)
        assertEquals(9_000, reported.providerInputTokens)
        assertEquals(700, reported.providerOutputTokens)
        assertEquals(2_000, reported.providerCacheReadTokens)
        assertEquals(UsageSourceLabel.PROVIDER_REPORTED, reported.usageSource)

        session.beginTurn(2)
        val estimated = session.finishRequest(2, listOf(AiMessage("user", "hi")), 4_000, "done", 2_000)
        assertFalse(estimated.providerReportedUsage)
        assertNull(estimated.providerInputTokens)
        assertEquals(1_000, estimated.estimatedInputTokens)
        assertEquals(UsageSourceLabel.ESTIMATED_LOCAL, estimated.usageSource)

        val snapshot = analytics.snapshot()
        assertEquals(2, snapshot.requestCount)
        assertEquals(9_000, snapshot.totalProviderInputTokens)
        assertNotNull(snapshot.topAttributionComponent)
    }

    @Test
    fun `retries of the same step are counted and reuse task state`() {
        val mgr = manager()
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        assertFalse(session.enterStep("step-1"))
        session.rememberCompletedStep("#1 done")
        assertTrue("second attempt is a retry", session.enterStep("step-1"))
        assertEquals(1, session.retryCount)
        assertTrue(session.taskState.completedSteps.contains("#1 done"))
        assertFalse("a different step is not a retry", session.enterStep("step-2"))
    }

    @Test
    fun `idle sessions are evicted from memory without losing durable state`() {
        val dir = tempFolder.newFolder("ctx2")
        val mgr = manager(store = FileContextStateStore(dir))
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        session.rememberDecision("durable")
        val evicted = mgr.pruneIdle(maxIdleMs = -1L)
        assertEquals(1, evicted)
        assertNull(mgr.sessionOrNull(identity(), ContextMode.TASK))

        val restored = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        assertTrue(restored.taskState.decisions.contains("durable"))
    }

    @Test
    fun `file-backed store round trips atomically`() {
        val dir = File(tempFolder.root, "store")
        val store = FileContextStateStore(dir)
        assertNull(store.load("missing"))
        store.save("bucket", """{"a":1}""")
        assertEquals("""{"a":1}""", store.load("bucket"))
        store.save("bucket", """{"a":2}""")
        assertEquals("""{"a":2}""", store.load("bucket"))
    }

    @Test
    fun `analytics is bounded and thread safe under parallel agents`() {
        val analytics = TokenAnalytics(capacity = 20)
        val mgr = AgentContextManager(analytics = analytics)
        val threads = (1..8).map { agent ->
            Thread {
                repeat(10) { turn ->
                    val session = mgr.session(identity("agent-$agent"), ContextMode.TASK, "gpt-4o", "p")
                    session.beginTurn(turn)
                    session.finishRequest(turn, listOf(AiMessage("user", "hello $agent $turn")), 2_000, "ok", 1_000)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertTrue("ring buffer must stay bounded", analytics.requests().size <= 20)
        assertEquals(analytics.requests().size, analytics.snapshot().requestCount)
    }

    @Test
    fun `compactor does not invent cost for unknown models`() {
        assertNull(ModelPriceTable.estimateUsd("totally-unknown-model", 1_000, 1_000))
        assertNotNull(ModelPriceTable.estimateUsd("gpt-4o", 1_000_000, 1_000_000))
        assertEquals(12.5, ModelPriceTable.estimateUsd("gpt-4o", 1_000_000, 1_000_000)!!, 0.001)
    }

    @Test
    fun `session object is stable for the same identity`() {
        val mgr = manager()
        val a = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        val b = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        assertSame(a, b)
    }

    @Test
    fun `assistant tool call and its tool results are removed as one group`() {
        val config = ContextBudgetConfig(
            contextWindowOverride = ModelContextProfile(20_000, 2_000, "test"),
        )
        val mgr = manager(config)
        val session = mgr.session(identity(), ContextMode.TASK, "gpt-4o", "p")
        val messages = mutableListOf<AiMessage>(AiMessage("user", "TASK"))
        repeat(10) { index ->
            messages.add(
                AiMessage(
                    role = "assistant",
                    content = "calling tools $index",
                    toolCalls = listOf(ToolCallInfo(id = "call_$index", name = "read_file", argumentsJson = "{}")),
                ),
            )
            messages.add(AiMessage(role = "tool", name = "read_file", toolCallId = "call_$index", content = "ok $index"))
        }
        session.govern(messages, 8, turnIndex = 3)
        // Every surviving tool message must still be answered by its assistant tool-call message.
        messages.forEachIndexed { index, message ->
            if (message.role == "tool") {
                val prior = messages[index - 1]
                assertTrue(
                    "orphaned tool message at $index: ${message.content}",
                    prior.role == "assistant" && prior.toolCalls.isNotEmpty(),
                )
            }
        }
    }
}

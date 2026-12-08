package com.jarves.mh.runtime

import com.jarves.mh.model.ChatMessage
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the token-economy contract of the native agent lane:
 * whole-message history, resumable native sessions, measured provider usage, and failure retries
 * that never rotate a healthy credential.
 */
class NativeSessionAndUsageTest {

    // --- history budget -------------------------------------------------------------------

    @Test
    fun historyBudgetKeepsWholeMessagesAndDropsTheRest() {
        val messages = (1..3).map { ChatMessage(fromUser = true, text = "m$it-payload") }
        val kept = messages.recentWithinCharacterBudget(24)
        assertEquals(2, kept.size)
        // No message is ever truncated, so no prompt is billed for a head-chopped code block.
        kept.forEach { keptMessage ->
            assertTrue(messages.any { it.text == keptMessage.text })
        }
        assertEquals(listOf("m2-payload", "m3-payload"), kept.map { it.text })
    }

    @Test
    fun oversizedNewestMessageYieldsNoHistoryInsteadOfAPartialOne() {
        val messages = listOf(ChatMessage(fromUser = false, text = "x".repeat(50)))
        assertTrue(messages.recentWithinCharacterBudget(10).isEmpty())
    }

    @Test
    fun zeroBudgetDisablesReplay() {
        val messages = listOf(ChatMessage(fromUser = true, text = "hi"))
        assertTrue(messages.recentWithinCharacterBudget(0).isEmpty())
    }

    // --- native session identity ----------------------------------------------------------

    @Test
    fun firstTurnIsFreshAndSecondTurnResumes() {
        val store = NativeSessionStore(tempDir())
        val first = store.resolve("claude:p1") { false }
        assertFalse(first.resume)
        store.recordTurn("claude:p1", first.sessionId)
        val second = store.resolve("claude:p1") { it == first.sessionId }
        assertTrue(second.resume)
        assertEquals(first.sessionId, second.sessionId)
    }

    @Test
    fun missingTranscriptNeverResumesAndMintsANewId() {
        val store = NativeSessionStore(tempDir())
        val first = store.resolve("claude:p1") { false }
        store.recordTurn("claude:p1", first.sessionId)
        val next = store.resolve("claude:p1") { false }
        assertFalse(next.resume)
        assertNotEquals(first.sessionId, next.sessionId)
    }

    @Test
    fun invalidateForcesAFreshSession() {
        val store = NativeSessionStore(tempDir())
        val first = store.resolve("claude:p1") { false }
        store.recordTurn("claude:p1", first.sessionId)
        store.invalidate("claude:p1")
        val next = store.resolve("claude:p1") { true }
        assertFalse(next.resume)
        assertNotEquals(first.sessionId, next.sessionId)
    }

    @Test
    fun sessionStateSurvivesARestartOfTheStore() {
        val directory = tempDir()
        val first = NativeSessionStore(directory).let {
            val resolution = it.resolve("claude:p1") { false }
            it.recordTurn("claude:p1", resolution.sessionId)
            resolution
        }
        val reopened = NativeSessionStore(directory).resolve("claude:p1") { it == first.sessionId }
        assertTrue(reopened.resume)
        assertEquals(first.sessionId, reopened.sessionId)
    }

    // --- provider usage ----------------------------------------------------------------

    @Test
    fun claudeResultUsageIsMeasuredNotEstimated() {
        val json = JSONObject(
            """
            {"type":"result","is_error":false,"total_cost_usd":0.0123,
             "usage":{"input_tokens":120,"output_tokens":45,
                      "cache_read_input_tokens":9000,"cache_creation_input_tokens":300}}
            """.trimIndent(),
        )
        val record = NativeUsageLedger.parseClaudeResult(json, "p1", "CLAUDE", "claude-sonnet-4-5")
        assertTrue(record != null)
        record!!
        assertEquals(120, record.inputTokens)
        assertEquals(45, record.outputTokens)
        assertEquals(9000, record.cacheReadTokens)
        assertEquals(300, record.cacheWriteTokens)
        // The CLI's billed amount wins over any local arithmetic.
        assertEquals(0.0123, record.costUsd, 1e-9)
        assertFalse(record.isCostEstimated)
    }

    @Test
    fun nonResultEventsAndEmptyUsageAreIgnored() {
        assertNull(
            NativeUsageLedger.parseClaudeResult(
                JSONObject("""{"type":"assistant","usage":{"input_tokens":10}}"""),
                "p1", "CLAUDE", "claude-sonnet-4-5",
            ),
        )
        assertNull(
            NativeUsageLedger.parseClaudeResult(
                JSONObject("""{"type":"result"}"""),
                "p1", "CLAUDE", "claude-sonnet-4-5",
            ),
        )
    }

    @Test
    fun perModelUsageBucketsAreAggregated() {
        val json = JSONObject(
            """
            {"type":"result","modelUsage":{
              "claude-sonnet-4-5":{"inputTokens":100,"outputTokens":20,"cacheReadInputTokens":500},
              "claude-haiku-4":{"inputTokens":10,"outputTokens":5}}}
            """.trimIndent(),
        )
        val record = NativeUsageLedger.parseClaudeResult(json, "p1", "CLAUDE", "claude-sonnet-4-5")
        assertTrue(record != null)
        assertEquals(110, record!!.inputTokens)
        assertEquals(25, record.outputTokens)
        assertEquals(500, record.cacheReadTokens)
        // No billed amount in the payload, so the record must be flagged as an estimate.
        assertTrue(record.isCostEstimated)
    }

    @Test
    fun cachedTokensAreCheaperThanFreshInput() {
        val fresh = NativeUsageLedger.estimateCostUsd("claude-sonnet-4-5", 1_000_000, 0)
        val cached = NativeUsageLedger.estimateCostUsd("claude-sonnet-4-5", 0, 0, cacheReadTokens = 1_000_000)
        assertEquals(3.0, fresh, 1e-9)
        assertEquals(0.30, cached, 1e-9)
        assertTrue(cached < fresh)
    }

    @Test
    fun cacheTokensCountedInsidePromptAreNotBilledTwice() {
        // Claude excludes cache traffic from input_tokens; OpenAI and Gemini include it.
        val anthropic = NativeUsageLedger.estimateCostUsd(
            modelId = "claude-sonnet-4-5",
            inputTokens = 1_000_000,
            outputTokens = 0,
            cacheReadTokens = 1_000_000,
        )
        val openAiStyle = NativeUsageLedger.estimateCostUsd(
            modelId = "claude-sonnet-4-5",
            inputTokens = 1_000_000,
            outputTokens = 0,
            cacheReadTokens = 1_000_000,
            cacheTokensIncludedInInput = true,
        )
        assertEquals(3.0 + 0.30, anthropic, 1e-9)
        assertEquals(0.30, openAiStyle, 1e-9)
    }

    @Test
    fun ledgerSeparatesMeasuredFromEstimatedSpend() {
        NativeUsageLedger.reset()
        NativeUsageLedger.record(
            NativeUsageRecord(
                projectId = "p1", providerName = "CLAUDE", modelId = "claude-sonnet-4-5",
                purpose = UsagePurpose.USER_TURN, inputTokens = 1000, outputTokens = 100,
                cacheReadTokens = 0, cacheWriteTokens = 0, reasoningTokens = 0,
                providerReportedCostUsd = 0.01, cacheTokensIncludedInInput = false,
                recordedAtMillis = 0L,
            ),
        )
        NativeUsageLedger.record(
            NativeUsageRecord(
                projectId = "p1", providerName = "CLAUDE", modelId = "claude-sonnet-4-5",
                purpose = UsagePurpose.USER_TURN, inputTokens = 1000, outputTokens = 100,
                cacheReadTokens = 2000, cacheWriteTokens = 0, reasoningTokens = 0,
                providerReportedCostUsd = null, cacheTokensIncludedInInput = false,
                recordedAtMillis = 0L,
            ),
        )
        val totals = NativeUsageLedger.totals()
        assertEquals(2, totals.requestCount)
        assertEquals(0.01, totals.measuredCostUsd, 1e-9)
        assertTrue(totals.estimatedCostUsd > 0.0)
        assertEquals(1, totals.cacheHitRequests)
        assertEquals(0.5, totals.cacheHitRate, 1e-9)
        assertEquals(1, NativeUsageLedger.recentForProject("p1").count { it.cacheReadTokens > 0 })
        NativeUsageLedger.reset()
    }

    // --- failure classification -----------------------------------------------------------

    @Test
    fun rateLimitsAreRetriedOnTheSameKeyNotTreatedAsBadCredentials() {
        assertEquals(RuntimeFailureKind.RATE_LIMIT, RuntimeFailureClassifier.classify("HTTP 429 rate limit"))
        assertEquals(RuntimeFailureKind.RATE_LIMIT, RuntimeFailureClassifier.classify("quota exceeded"))
        assertFalse(RuntimeFailureClassifier.classify("HTTP 429") == RuntimeFailureKind.AUTH)
    }

    @Test
    fun credentialsAndTransientErrorsAreDistinguished() {
        assertEquals(RuntimeFailureKind.AUTH, RuntimeFailureClassifier.classify("Invalid API key"))
        assertEquals(RuntimeFailureKind.AUTH, RuntimeFailureClassifier.classify("HTTP 401"))
        assertEquals(RuntimeFailureKind.TRANSIENT, RuntimeFailureClassifier.classify("connection reset"))
        assertEquals(RuntimeFailureKind.TRANSIENT, RuntimeFailureClassifier.classify("HTTP 503"))
        assertEquals(RuntimeFailureKind.FATAL, RuntimeFailureClassifier.classify("Stopped by user"))
    }

    @Test
    fun backoffGrowsAndIsCapped() {
        val first = RuntimeFailureClassifier.backoffMillis(0)
        val second = RuntimeFailureClassifier.backoffMillis(1)
        val third = RuntimeFailureClassifier.backoffMillis(2)
        assertTrue(first < second && second < third)
        assertEquals(30_000L, RuntimeFailureClassifier.backoffMillis(20))
        assertTrue(RuntimeFailureClassifier.maxAttempts(RuntimeFailureKind.FATAL) == 1)
        assertTrue(RuntimeFailureClassifier.maxAttempts(RuntimeFailureKind.RATE_LIMIT) in 2..3)
    }

    private fun tempDir(): File =
        Files.createTempDirectory("native-session").toFile().apply { deleteOnExit() }
}

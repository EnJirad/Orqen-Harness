package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.collab.InMemoryCollaborationStore
import com.jarves.mh.multiagent.engine.CheckpointManager
import com.jarves.mh.multiagent.engine.ExecutionRecoverySupervisor
import com.jarves.mh.multiagent.engine.PersistentTaskOrchestrator
import com.jarves.mh.multiagent.engine.StepExecutionAdapter
import com.jarves.mh.multiagent.engine.StepExecutionInput
import com.jarves.mh.multiagent.engine.StepExecutionOutput
import com.jarves.mh.multiagent.host.LocalAndroidExecutionHost
import com.jarves.mh.multiagent.locks.FileLockManager
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.session.MultiSessionChatController
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UiProductionReadinessTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeForDisplayRedactsAllSensitiveCredentials(): Unit {
        val raw = buildString {
            appendLine("Bearer eyJhbGciOiJIUzI1NiJ9.secretPayloadToken")
            appendLine("Authorization: Token superSecretAuthValue")
            appendLine("x-api-key: my-custom-header-secret")
            appendLine("OPENAI=sk-proj-1234567890abcdef123456")
            appendLine("GEMINI=AIzaSyDummyKeyValue1234567890abcd")
            appendLine("GITHUB=ghp_1234567890abcdefghij123456")
            appendLine("PASSWORD=correct-horse-battery-staple")
            appendLine("https://alice:topSecretPass@git.example.com/repo.git")
        }
        val sanitized = UiDisplaySafety.sanitizeForDisplay(raw)
        assertFalse(sanitized.contains("secretPayloadToken"))
        assertFalse(sanitized.contains("superSecretAuthValue"))
        assertFalse(sanitized.contains("my-custom-header-secret"))
        assertFalse(sanitized.contains("sk-proj-1234567890abcdef123456"))
        assertFalse(sanitized.contains("AIzaSyDummyKeyValue1234567890abcd"))
        assertFalse(sanitized.contains("ghp_1234567890abcdefghij123456"))
        assertFalse(sanitized.contains("correct-horse-battery-staple"))
        assertFalse(sanitized.contains("topSecretPass"))
        assertTrue(sanitized.contains("[REDACTED"))
    }

    @Test
    fun boundLogWindowCapsLineCountTruncatesRunawayLinesAndRedacts(): Unit {
        val rawLogs = (1..80).map { idx ->
            val padding = "x".repeat(600)
            "[$idx] Bearer secretTokenValue$idx $padding"
        }
        val bounded = UiDisplaySafety.boundLogWindow(
            lines = rawLogs,
            maxLines = 40,
            maxCharsPerLine = 120,
        )
        assertEquals(40, bounded.size)
        assertTrue(bounded.first().startsWith("[41] "))
        assertTrue(bounded.last().startsWith("[80] "))
        bounded.forEach { line ->
            assertFalse(line.contains("secretTokenValue"))
            assertTrue(line.endsWith("… [truncated]"))
            assertTrue(line.length <= 120 + "… [truncated]".length)
        }
    }

    @Test
    fun boundTailWindowReportsExactOmittedCounts(): Unit {
        val empty = UiDisplaySafety.boundTailWindow(emptyList<Int>(), maxItems = 10)
        assertEquals(0, empty.totalCount)
        assertEquals(0, empty.omittedCount)
        assertTrue(empty.items.isEmpty())

        val under = UiDisplaySafety.boundTailWindow((1..5).toList(), maxItems = 10)
        assertEquals(5, under.totalCount)
        assertEquals(0, under.omittedCount)
        assertEquals(listOf(1, 2, 3, 4, 5), under.items)

        val over = UiDisplaySafety.boundTailWindow((1..200).toList(), maxItems = 150)
        assertEquals(200, over.totalCount)
        assertEquals(50, over.omittedCount)
        assertEquals(150, over.items.size)
        assertEquals(51, over.items.first())
        assertEquals(200, over.items.last())
    }

    @Test
    fun sanitizeAndBoundLiveOutputPreservesTailAndRedactsSecrets(): Unit {
        val headerSecret = "sk-ant-1234567890abcdefghij"
        val tailContent = "FINAL_BUILD_STEP_OK"
        val massive = "$headerSecret\n" + ("a".repeat(30_000)) + "\n$tailContent"
        val bounded = UiDisplaySafety.sanitizeAndBoundLiveOutput(massive, maxChars = 512)
        assertFalse(bounded.contains(headerSecret))
        assertTrue(bounded.startsWith("[… older output trimmed to preserve memory …]\n"))
        assertTrue(bounded.endsWith(tailContent))
    }

    @Test
    fun boundCodeLinesCapsLargeFilesAndTracksTotalLines(): Unit {
        val largeCode = (1..6_000).joinToString("\n") { "val line$it = $it" }
        val snapshot = UiDisplaySafety.boundCodeLines(largeCode, maxDisplayLines = 5_000)
        assertTrue(snapshot.wasTruncated)
        assertEquals(6_000, snapshot.totalLines)
        assertEquals(5_000, snapshot.lines.size)
        assertEquals("val line1 = 1", snapshot.lines.first())
        assertEquals("val line5000 = 5000", snapshot.lines.last())

        val small = UiDisplaySafety.boundCodeLines("line1\nline2", maxDisplayLines = 5_000)
        assertFalse(small.wasTruncated)
        assertEquals(2, small.totalLines)
        assertEquals(listOf("line1", "line2"), small.lines)
    }

    @Test
    fun prepareWebPreviewHtmlInjectsBasePreservesExistingAndCapsSize(): Unit {
        val baseDir = "file:///workspace/app/"
        val withHead = "<html><head><title>App</title></head><body>Hi</body></html>"
        val injected = UiDisplaySafety.prepareWebPreviewHtml(withHead, baseDir)
        assertTrue(injected.contains("<head><base href=\"$baseDir\"><title>App</title>"))

        val alreadyHasBase = "<html><head><base href=\"https://custom/\"></head><body></body></html>"
        assertEquals(alreadyHasBase, UiDisplaySafety.prepareWebPreviewHtml(alreadyHasBase, baseDir))

        val noHead = "<div>Hello</div>"
        assertEquals("<base href=\"$baseDir\"><div>Hello</div>", UiDisplaySafety.prepareWebPreviewHtml(noHead, baseDir))

        val hugeHtml = "<html><head></head><body>" + "x".repeat(5_000) + "</body></html>"
        val capped = UiDisplaySafety.prepareWebPreviewHtml(hugeHtml, baseDir, maxChars = 256)
        assertTrue(capped.length <= 256 + "<base href=\"$baseDir\">".length)
    }

    @Test
    fun computeThumbnailSampleSizeHandlesEdgeAndHighResDimensions(): Unit {
        assertEquals(1, UiDisplaySafety.computeThumbnailSampleSize(0, 0, 256))
        assertEquals(1, UiDisplaySafety.computeThumbnailSampleSize(-10, 500, 256))
        assertEquals(1, UiDisplaySafety.computeThumbnailSampleSize(128, 128, 256))
        assertEquals(16, UiDisplaySafety.computeThumbnailSampleSize(4000, 3000, 256))
        assertEquals(32, UiDisplaySafety.computeThumbnailSampleSize(8192, 6144, 256))
    }

    @Test
    fun formatHealthBadgeLabelProducesEmojiFreeSemanticLabels(): Unit {
        assertEquals("Recovering (2)", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.RECOVERING, 2))
        assertEquals("Rate Limited (1)", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.RATE_LIMITED, 1))
        assertEquals("Timed Out", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.TIMEOUT, 0))
        assertEquals("Stalled (3)", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.SUSPECTED_STALL, 3))
        assertEquals("Provider Error (4)", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.PROVIDER_ERROR, 4))
        assertEquals("Unavailable", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.UNAVAILABLE, 0))
        assertEquals("Healthy", UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.HEALTHY, 5))
    }

    @Test
    fun commandCenterSubmissionTokenSetIsBoundedAndEvictsOldest(): Unit {
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val chat = MultiSessionChatController(store)
        val chk = CheckpointManager(store)
        val lock = FileLockManager()
        val sup = ExecutionRecoverySupervisor(store, chk, lock)
        val orch = PersistentTaskOrchestrator(
            store = store,
            checkpointManager = chk,
            supervisor = sup,
            fileLockManager = lock,
            stepAdapter = object : StepExecutionAdapter {
                override suspend fun executeStep(input: StepExecutionInput) = StepExecutionOutput(true, "OK")
            },
        )
        val ctrl = OrqenCommandCenterController(
            taskStore = store,
            collabStore = collab,
            chatController = chat,
            orchestrator = orch,
            executionHosts = listOf(LocalAndroidExecutionHost(store, orch)),
        )
        chat.ensureProject("p-ui", "UiProj", tempFolder.newFolder("p-ui").absolutePath)
        val conv = chat.createConversation("p-ui", "Bounded")

        val totalToSubmit = OrqenCommandCenterController.MAX_SUBMISSION_TOKENS + 50
        for (i in 1..totalToSubmit) {
            assertTrue(ctrl.submitMessageOnce("tok-$i", conv.conversationId, "p-ui", "Owner", "msg-$i"))
        }
        // Most recent token is still guarded against duplicate submission
        assertFalse(ctrl.submitMessageOnce("tok-$totalToSubmit", conv.conversationId, "p-ui", "Owner", "dup"))
        // Oldest token (tok-1) was evicted so bounded set never grows past MAX_SUBMISSION_TOKENS
        assertTrue(ctrl.submitMessageOnce("tok-1", conv.conversationId, "p-ui", "Owner", "re-allowed-after-eviction"))
    }

    @Test
    fun sanitizeForDisplayStripsCorruptedNullRunsAndPreservesValidSingleNull(): Unit {
        assertEquals("", UiDisplaySafety.sanitizeForDisplay("nullnullnullnullnull"))
        val mixed = "nullnullnull Completed UI update; value can be null when unset."
        val cleaned = UiDisplaySafety.sanitizeForDisplay(mixed)
        assertFalse(cleaned.contains("nullnull"))
        assertTrue(cleaned.contains("Completed UI update; value can be null when unset."))
    }

    @Test
    fun formatModelVerificationBadgeLabelCoversAllPhasesAndRedactsSecrets(): Unit {
        assertEquals("", UiDisplaySafety.formatModelVerificationBadgeLabel(ModelVerificationState()))

        val checking = ModelSwitchVerification.checking("gemini-3.8-flash-high")
        assertEquals(ModelVerificationPhase.CHECKING, checking.phase)
        assertTrue(checking.isInProgress)
        assertEquals("Verifying gemini-3.8-flash-high...", UiDisplaySafety.formatModelVerificationBadgeLabel(checking))

        val ready = ModelSwitchVerification.resolve("gemini-3.8-flash-high", probeSucceeded = true, probeMessage = "OK")
        assertEquals(ModelVerificationPhase.READY, ready.phase)
        assertTrue(ready.isUsable)
        assertEquals("Ready · Resumed (gemini-3.8-flash-high)", UiDisplaySafety.formatModelVerificationBadgeLabel(ready))

        val unusable = ModelSwitchVerification.resolve(
            modelId = "gpt-4o",
            probeSucceeded = false,
            probeMessage = "HTTP 401 Bearer secretTokenValue999",
        )
        assertEquals(ModelVerificationPhase.UNUSABLE, unusable.phase)
        assertFalse(unusable.isUsable)
        val badge = UiDisplaySafety.formatModelVerificationBadgeLabel(unusable)
        assertTrue(badge.startsWith("Unavailable · "))
        assertFalse(badge.contains("secretTokenValue999"))
        assertTrue(badge.contains("[REDACTED"))

        val fallbackCfg = AgentConfig(
            slot = AgentSlot.AGENT_2,
            role = AgentRole(AgentRoleType.SOFTWARE_ENGINEER, systemInstructions = "", responsibilities = emptyList()),
            providerId = "preset-openai",
            modelId = "",
        )
        assertEquals("preset-openai", ModelSwitchVerification.modelLabel(fallbackCfg))
    }

    @Test
    fun agentElapsedSessionTrackerDoesNotResetOnActivityUpdatesUntilAgentStops(): Unit {
        val tracker = AgentElapsedSessionTracker()
        val t0 = 100_000L

        // Agent starts working at t0
        val s0 = tracker.syncActiveAgents(mapOf(AgentSlot.AGENT_2 to t0), nowElapsedMs = t0)
        assertEquals(t0, s0[AgentSlot.AGENT_2])
        assertEquals(0, tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = t0))

        // 18 seconds later, backend updates activity and overwrites startedAtElapsedMs = t0 + 18_000L
        val t18 = t0 + 18_000L
        val s18 = tracker.syncActiveAgents(mapOf(AgentSlot.AGENT_2 to t18), nowElapsedMs = t18)
        assertEquals(
            "Start timestamp must remain pinned to t0 across continuous tool transitions",
            t0,
            s18[AgentSlot.AGENT_2],
        )
        assertEquals(18, tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = t18))

        // 65 seconds later, another tool update bumps startedAtElapsedMs again; timer keeps counting accurately
        val t65 = t0 + 65_000L
        tracker.syncActiveAgents(mapOf(AgentSlot.AGENT_2 to t65), nowElapsedMs = t65)
        assertEquals(65, tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = t65))
        assertEquals("1m 5s", formatHarnessElapsedSeconds(tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = t65)))

        // Agent finishes (no longer active) -> session cleared
        tracker.syncActiveAgents(emptyMap(), nowElapsedMs = t65 + 1_000L)
        assertEquals(0, tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = t65 + 2_000L))

        // Brand-new task starts later -> begins cleanly from 0s
        val newRunStart = t65 + 10_000L
        tracker.syncActiveAgents(mapOf(AgentSlot.AGENT_2 to newRunStart), nowElapsedMs = newRunStart)
        assertEquals(0, tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = newRunStart))
        assertEquals(4, tracker.elapsedSecondsFor(AgentSlot.AGENT_2, nowElapsedMs = newRunStart + 4_000L))
    }

    @Test
    fun computeElapsedSecondsAndChatInputCapBoundsAreSafe(): Unit {
        assertEquals(0, computeElapsedSeconds(0L, 50_000L))
        assertEquals(0, computeElapsedSeconds(60_000L, 50_000L))
        assertEquals(42, computeElapsedSeconds(10_000L, 52_900L))
        assertTrue(CHAT_INPUT_MAX_LINES in 3..5)
        assertTrue(CHAT_INPUT_MAX_HEIGHT_DP in 72..120)
    }

    @Test
    fun agentActivityStatePreservesStartedAtElapsedMsAcrossContinuousProgressUpdates(): Unit {
        val t0 = 500_000L
        // Idle -> PLANNING starts a new work session at t0
        val startMs = com.jarves.mh.multiagent.model.AgentActivityState.resolveStartedAtElapsedMs(
            wasWorking = false,
            previousStartedAtElapsedMs = 0L,
            nextActivity = com.jarves.mh.multiagent.model.ActivityType.PLANNING,
            nowElapsedMs = t0,
        )
        assertEquals(t0, startMs)

        // 18s later, progress update transitions to WRITING_CODE -> must keep t0 (no reset!)
        val after18s = com.jarves.mh.multiagent.model.AgentActivityState.resolveStartedAtElapsedMs(
            wasWorking = true,
            previousStartedAtElapsedMs = startMs,
            nextActivity = com.jarves.mh.multiagent.model.ActivityType.WRITING_CODE,
            nowElapsedMs = t0 + 18_000L,
        )
        assertEquals(t0, after18s)

        // 72s later, transitions to REVIEWING -> still pinned to t0
        val after72s = com.jarves.mh.multiagent.model.AgentActivityState.resolveStartedAtElapsedMs(
            wasWorking = true,
            previousStartedAtElapsedMs = after18s,
            nextActivity = com.jarves.mh.multiagent.model.ActivityType.REVIEWING,
            nowElapsedMs = t0 + 72_000L,
        )
        assertEquals(t0, after72s)

        // Agent finishes (COMPLETED / WAITING / PAUSED) -> resets to 0L
        assertEquals(
            0L,
            com.jarves.mh.multiagent.model.AgentActivityState.resolveStartedAtElapsedMs(
                wasWorking = true,
                previousStartedAtElapsedMs = after72s,
                nextActivity = com.jarves.mh.multiagent.model.ActivityType.COMPLETED,
                nowElapsedMs = t0 + 80_000L,
            ),
        )
        assertEquals(
            0L,
            com.jarves.mh.multiagent.model.AgentActivityState.resolveStartedAtElapsedMs(
                wasWorking = true,
                previousStartedAtElapsedMs = after72s,
                nextActivity = com.jarves.mh.multiagent.model.ActivityType.WAITING,
                nowElapsedMs = t0 + 81_000L,
            ),
        )

        // Brand-new work session starts cleanly at new timestamp
        val nextStart = t0 + 120_000L
        assertEquals(
            nextStart,
            com.jarves.mh.multiagent.model.AgentActivityState.resolveStartedAtElapsedMs(
                wasWorking = false,
                previousStartedAtElapsedMs = 0L,
                nextActivity = com.jarves.mh.multiagent.model.ActivityType.ANALYZING,
                nowElapsedMs = nextStart,
            ),
        )
    }
}

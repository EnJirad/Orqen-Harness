package com.jarves.mh.multiagent

import com.jarves.mh.multiagent.engine.ActionableFinding
import com.jarves.mh.multiagent.engine.BudgetVerdict
import com.jarves.mh.multiagent.engine.CheckpointManager
import com.jarves.mh.multiagent.engine.VerificationBudget
import com.jarves.mh.multiagent.engine.VerificationCycleBudget
import com.jarves.mh.multiagent.persistence.IdempotencyRecordEntity
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStatusTransitionValidator
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.recovery.ExecutionLivenessMonitor
import com.jarves.mh.multiagent.recovery.InterruptionCause
import com.jarves.mh.multiagent.recovery.ProcessRecoveryCoordinator
import com.jarves.mh.multiagent.recovery.RecoveryMode
import com.jarves.mh.multiagent.recovery.RecoveryPolicy
import com.jarves.mh.multiagent.recovery.RecoverySchedulerBackend
import com.jarves.mh.multiagent.recovery.ScheduledRecoveryWork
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
import com.jarves.mh.runtime.AgenticToolLoop
import com.jarves.mh.runtime.WorkspaceToolExecutor
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoUnblockAndCycleRecoveryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class FakeRecoveryScheduler : RecoverySchedulerBackend {
        private val items = linkedMapOf<String, ScheduledRecoveryWork>()
        override fun scheduleUnique(taskId: String, requireNetwork: Boolean, delayMs: Long): Boolean {
            val name = "orqen_recovery_$taskId"
            items[name] = ScheduledRecoveryWork(name, taskId, requireNetwork, delayMs)
            return true
        }
        override fun cancel(taskId: String) {
            items.remove("orqen_recovery_$taskId")
        }
        override fun scheduledWork(): List<ScheduledRecoveryWork> = items.values.toList()
    }

    private class ScriptedProviderAdapter(
        private val replies: List<String>,
    ) : ProviderAdapter {
        var callCount = 0
            private set
        override val type: ProviderType = ProviderType.OPENAI_COMPATIBLE
        override val protocol: ApiProtocol = ApiProtocol.OPENAI_CHAT
        override suspend fun testConnection(config: ProviderConfig, apiKey: String): ConnectionTestResult =
            ConnectionTestResult(isSuccess = true, message = "ok")
        override suspend fun discoverModels(config: ProviderConfig, apiKey: String): List<ModelInfo> = emptyList()
        override suspend fun fetchOfficialQuota(config: ProviderConfig, apiKey: String): OfficialQuota =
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
            val idx = callCount.coerceAtMost(replies.lastIndex)
            callCount++
            val text = replies[idx]
            if (text.isNotEmpty()) {
                emit(AiStreamChunk(deltaText = text))
            }
        }
    }

    // ---- 1. Time Accounting & Incident T-619B2EE8 Reproduction ----

    @Test
    fun timeAccountingSixMinutesTwentyThreeSecondsAndRollingReset() {
        val start = 1_000_000L
        val sixMinTwentyThreeSecMs = (6 * 60 + 23) * 1_000L // 383,000ms
        val cycle = VerificationCycleBudget(
            budget = VerificationBudget(maxDurationMs = 3_600_000L),
            startedAtMillis = start,
        )

        // At 6m 23s, elapsed must be exactly 383,000ms and allowed to continue
        val snap = cycle.snapshot(nowMillis = start + sixMinTwentyThreeSecMs)
        assertEquals(383_000L, snap.elapsedMillis)
        assertTrue(cycle.canContinue(nowMillis = start + sixMinTwentyThreeSecMs).allowed)

        // Simulate stale timestamp / multi-hour run hitting 3,678,310ms -> escalates
        val afterCeiling = start + 3_678_310L
        val escalated = cycle.canContinue(nowMillis = afterCeiling)
        assertEquals(BudgetVerdict.ESCALATE, escalated.verdict)
        assertFalse(escalated.allowed)

        // Rolling checkpoint resets clock -> continues cleanly without terminal halt
        cycle.resetClock(nowMillis = afterCeiling)
        val resumed = cycle.canContinue(nowMillis = afterCeiling + 1_000L)
        assertEquals(BudgetVerdict.CONTINUE, resumed.verdict)
        assertTrue(resumed.allowed)
    }

    @Test
    fun verificationCycleResetForNewCycleClearsRepairAndExpansionCounters() {
        val start = 10_000L
        val cycle = VerificationCycleBudget(
            budget = VerificationBudget(
                maxRepairRounds = 1,
                maxReviewAttempts = 2,
                maxTaskExpansion = 2,
                maxDurationMs = 60_000L,
            ),
            startedAtMillis = start,
        )

        val finding = ActionableFinding(summary = "Fix null check in StateStore", file = "StateStore.kt")
        assertTrue(cycle.recordReview(approved = false, findings = listOf(finding), nowMillis = start + 1_000L).allowed)
        assertTrue(cycle.beginRepair(nowMillis = start + 1_000L).allowed)
        assertTrue(cycle.checkExpansion(2, nowMillis = start + 1_000L).allowed)
        assertFalse(cycle.beginRepair(nowMillis = start + 2_000L).allowed)

        // After approval or Supervisor auto-unblock, resetting restores full budget
        val newStart = start + 120_000L
        cycle.resetForNewCycle(nowMillis = newStart)
        assertTrue(cycle.canContinue(nowMillis = newStart + 5_000L).allowed)
        assertTrue(cycle.recordReview(approved = false, findings = listOf(finding), nowMillis = newStart + 5_000L).allowed)
        assertTrue(cycle.beginRepair(nowMillis = newStart + 5_000L).allowed)
        assertTrue(cycle.checkExpansion(2, nowMillis = newStart + 5_000L).allowed)
    }

    // ---- 2. Incomplete / Missing Final Assistant Response ----

    @Test
    fun emptyModelResponseIsMarkedIncompleteNeverVerifiedSuccess() = runBlocking {
        val ws = temp.newFolder("ws-empty")
        val adapter = ScriptedProviderAdapter(listOf(""))
        val cfg = ProviderConfig(id = "p1", name = "Test", type = ProviderType.OPENAI_COMPATIBLE, baseUrl = "http://localhost")
        val res = AgenticToolLoop.run(
            adapter = adapter,
            config = cfg,
            apiKey = "k",
            modelId = "m",
            systemInstruction = "sys",
            initialPrompt = "fix bug",
            imageAttachments = emptyList(),
            temperature = 0.0,
            maxTokens = 512,
            maxResponseBytes = 8192,
            executor = WorkspaceToolExecutor(ws, projectSlug = "test-empty"),
            workspaceDir = ws,
            extractFencedFiles = { _, _ -> emptyList() },
            maxTurns = 3,
        )
        assertTrue("Blank model response must be marked incomplete", res.isIncomplete)
        assertNotNull(res.incompleteReason)
        assertTrue(res.finalText.contains("not verified", ignoreCase = true))
    }

    @Test
    fun blankFinalTurnAfterToolCallRequestsFollowUpSummaryAndPreservesFiles() = runBlocking {
        val ws = temp.newFolder("ws-followup")
        val toolCallTurn = """[TOOL_CALL name="write_file" args={"path":"Hello.kt","content":"fun hi() = 1\n"}]"""
        val adapter = ScriptedProviderAdapter(
            listOf(
                toolCallTurn,
                "", // blank final turn after tool execution
                "Updated Hello.kt with hi() helper.", // follow-up summary turn
            ),
        )
        val cfg = ProviderConfig(id = "p1", name = "Test", type = ProviderType.OPENAI_COMPATIBLE, baseUrl = "http://localhost")
        val res = AgenticToolLoop.run(
            adapter = adapter,
            config = cfg,
            apiKey = "k",
            modelId = "m",
            systemInstruction = "sys",
            initialPrompt = "create Hello.kt",
            imageAttachments = emptyList(),
            temperature = 0.0,
            maxTokens = 512,
            maxResponseBytes = 8192,
            executor = WorkspaceToolExecutor(ws, projectSlug = "test-followup"),
            workspaceDir = ws,
            extractFencedFiles = { _, _ -> emptyList() },
            maxTurns = 4,
        )
        assertFalse("Follow-up summary should complete the turn cleanly", res.isIncomplete)
        assertTrue(res.finalText.contains("Updated Hello.kt"))
        assertTrue(File(ws, "Hello.kt").isFile)
        assertEquals(3, adapter.callCount)
    }

    // ---- 3. Recoverable BLOCKED Task (T-619B2EE8) vs Hard User-Intervention Block ----

    @Test
    fun startupReconciliationResumesBlockedT619B2EE8WithoutRepeatingCompletedSteps() {
        val ws = temp.newFolder("ws-t619")
        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(projectId = "p-orqen", projectName = "Orqen-Harness", workspacePath = ws.absolutePath)
        store.upsertProject(project)

        val task = TaskEntity(
            taskId = "T-619B2EE8",
            projectId = project.projectId,
            title = "Part 1 & 2 Review",
            description = "Complete Orqen-Harness verification",
            status = PersistentTaskStatus.BLOCKED,
            lastError = "Review cycle escalation: Verification cycle exceeded its 3600000ms ceiling (3678310ms elapsed).",
        )
        store.upsertTask(task)

        val step1 = TaskStepEntity(
            stepId = "step-1",
            taskId = task.taskId,
            sequenceNumber = 1,
            title = "Part 1 Implementation",
            description = "Done",
            assignedAgentId = "agent-02",
            status = StepStatus.COMPLETED,
        )
        val step2 = TaskStepEntity(
            stepId = "step-2",
            taskId = task.taskId,
            sequenceNumber = 2,
            title = "Part 1 Review & QA",
            description = "Review core engine",
            assignedAgentId = "agent-03",
            status = StepStatus.BLOCKED,
            retryCount = 3,
        )
        store.upsertStep(step1)
        store.upsertStep(step2)

        val scheduler = FakeRecoveryScheduler()
        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = scheduler,
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )

        val summary = coordinator.reconcileOnStartup(
            cause = InterruptionCause.UNEXPECTED_PROCESS_DEATH,
            nowMs = 5_000_000L,
        )

        assertTrue("T-619B2EE8 must be scheduled for recovery", "T-619B2EE8" in summary.scheduledTaskIds)
        assertEquals(PersistentTaskStatus.RECOVERING, store.getTask("T-619B2EE8")?.status)
        assertNull(store.getTask("T-619B2EE8")?.lastError)
        // Completed work is preserved; blocked step is reset to READY
        assertEquals(StepStatus.COMPLETED, store.getStep("step-1")?.status)
        assertEquals(StepStatus.READY, store.getStep("step-2")?.status)
        assertEquals(0, store.getStep("step-2")?.retryCount)
    }

    @Test
    fun hardUserInterventionBlocksAreNeverAutoScheduled() {
        val ws = temp.newFolder("ws-hard-block")
        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(projectId = "p-auth", projectName = "AuthTest", workspacePath = ws.absolutePath)
        store.upsertProject(project)

        val invalidKeyTask = TaskEntity(
            taskId = "T-INVALID-KEY",
            projectId = project.projectId,
            title = "Needs API key",
            description = "Test",
            status = PersistentTaskStatus.BLOCKED,
            lastError = "401 Unauthorized: Invalid API key provided",
        )
        store.upsertTask(invalidKeyTask)

        val scheduler = FakeRecoveryScheduler()
        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = scheduler,
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )

        val summary = coordinator.reconcileOnStartup(cause = InterruptionCause.BACKGROUND_TERMINATION)
        assertTrue("Invalid API key task must stay blocked for user", "T-INVALID-KEY" in summary.blockedTaskIds)
        assertFalse("T-INVALID-KEY" in summary.scheduledTaskIds)
    }

    // ---- 4. Concurrent Lease Ownership, Idempotency & State Machine ----

    @Test
    fun executionLeasePreventsConcurrentDuplicateWorkersAndReclaimsOnExpiry() {
        val store = InMemoryOrqenTaskStore()
        val monitor = ExecutionLivenessMonitor(store)

        val leaseA = monitor.tryAcquireLease("T-1", "S-1", ownerId = "worker-A", ttlMs = 10_000L, nowMs = 1_000L)
        assertNotNull(leaseA)

        val leaseBWhileActive = monitor.tryAcquireLease("T-1", "S-1", ownerId = "worker-B", ttlMs = 10_000L, nowMs = 5_000L)
        assertNull("Second worker must not acquire active lease", leaseBWhileActive)

        val leaseBAfterExpiry = monitor.tryAcquireLease("T-1", "S-1", ownerId = "worker-B", ttlMs = 10_000L, nowMs = 12_000L)
        assertNotNull("Second worker must reclaim expired lease", leaseBAfterExpiry)
        assertEquals("worker-B", leaseBAfterExpiry?.ownerId)
    }

    @Test
    fun idempotentStepIsMarkedCompletedInsteadOfReplayedOnRecovery() {
        val ws = temp.newFolder("ws-idem")
        val store = InMemoryOrqenTaskStore()
        store.upsertProject(ProjectEntity("p1", "P1", ws.absolutePath))
        store.upsertTask(TaskEntity(taskId = "T-IDEM", projectId = "p1", title = "Idem", description = "d", status = PersistentTaskStatus.RUNNING))
        val step = TaskStepEntity(
            stepId = "s-done",
            taskId = "T-IDEM",
            sequenceNumber = 1,
            title = "Write",
            description = "d",
            assignedAgentId = "agent-02",
            status = StepStatus.RUNNING,
        )
        store.upsertStep(step)
        store.recordIdempotency(
            IdempotencyRecordEntity(
                idempotencyKey = step.idempotencyKey,
                taskId = "T-IDEM",
                stepId = "s-done",
                operationType = "STEP_EXECUTION",
                resultSummary = "already done",
            ),
        )

        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = FakeRecoveryScheduler(),
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )
        coordinator.reconcileOnStartup(nowMs = 99_000L)
        assertEquals(StepStatus.COMPLETED, store.getStep("s-done")?.status)
    }

    @Test
    fun stateMachineAllowsBlockedToRecoveringAndBackoffWithJitterStaysBounded() {
        assertTrue(TaskStatusTransitionValidator.isValidTransition(PersistentTaskStatus.BLOCKED, PersistentTaskStatus.RECOVERING))
        assertFalse(TaskStatusTransitionValidator.isValidTransition(PersistentTaskStatus.COMPLETED, PersistentTaskStatus.RUNNING))

        val store = InMemoryOrqenTaskStore()
        val policy = RecoveryPolicy(baseRetryDelayMs = 10_000L, maxRetryDelayMs = 60_000L)
        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = FakeRecoveryScheduler(),
            policy = policy,
        )
        val d1 = coordinator.calculateRetryDelayMs(attempt = 1, jitterFraction = 0.2)
        val d4 = coordinator.calculateRetryDelayMs(attempt = 4, jitterFraction = 0.2)
        assertTrue("d1 ($d1) should be within [8000, 12000]", d1 in 8_000L..12_000L)
        assertTrue("d4 ($d4) should be capped at maxRetryDelayMs", d4 in 1_000L..60_000L)
    }
}

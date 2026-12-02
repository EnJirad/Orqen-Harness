package com.jarves.mh.multiagent

import com.jarves.mh.multiagent.collab.AgentCapabilityResolver
import com.jarves.mh.multiagent.collab.AgentProfileEntity
import com.jarves.mh.multiagent.engine.CheckpointManager
import com.jarves.mh.multiagent.engine.StructuredErrorClassifier
import com.jarves.mh.multiagent.locks.FileLockManager
import com.jarves.mh.multiagent.supervisor.AgentHealthMonitor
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
import com.jarves.mh.multiagent.supervisor.AutonomousRecoveryEngine
import com.jarves.mh.multiagent.supervisor.RecoveryLimitsConfig
import com.jarves.mh.multiagent.supervisor.RecoveryStrategyKind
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
import com.jarves.mh.runtime.ManagedProcessStatus
import com.jarves.mh.runtime.ProcessLifecycleManager
import com.jarves.mh.runtime.ToolExecutionWatchdog
import com.jarves.mh.runtime.ToolTimeoutPolicy
import com.jarves.mh.runtime.WatchdogVerdict
import com.jarves.mh.runtime.WorkspaceToolExecutor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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

/**
 * Deterministic P0 Agent Execution Reliability regression tests (no real 600s waits).
 */
class P0ExecutionReliabilityTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class FakeProcess(initiallyAlive: Boolean = true) : Process() {
        private val alive = AtomicBoolean(initiallyAlive)
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            alive.set(false)
            return 0
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive.get()
        override fun exitValue(): Int = if (alive.get()) throw IllegalThreadStateException("still alive") else 137
        override fun destroy() {
            // Simulate a process that ignores SIGTERM until destroyForcibly()
        }
        override fun destroyForcibly(): Process {
            alive.set(false)
            return this
        }
        override fun isAlive(): Boolean = alive.get()
    }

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

    private class ScriptedAdapter(private val replies: List<String>) : ProviderAdapter {
        var calls = 0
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
            val text = replies[calls.coerceAtMost(replies.lastIndex)]
            calls++
            if (text.isNotEmpty()) emit(AiStreamChunk(deltaText = text))
        }
    }

    // 1. Bash running > 600s with active progress MUST continue (never killed by fixed 600s timer)
    @Test
    fun test01_bashRunningOver600SecondsWithActiveProgressContinues() {
        val now = AtomicLong(1_000_000L)
        val watchdog = ToolExecutionWatchdog(
            policy = ToolTimeoutPolicy(
                toolInactivityTimeoutMs = 600_000L,
                hardSafetyLimitMs = 7_200_000L,
            ),
            clock = { now.get() },
        )
        watchdog.onToolStarted("Bash")

        // Advance 900 seconds (15 minutes) in 120s increments with real output & file updates
        for (i in 1..7) {
            now.addAndGet(120_000L)
            watchdog.onOutputBytes(512L)
            if (i % 2 == 0) watchdog.onWorkspaceChanged()
            val decision = watchdog.evaluate(processAlive = true)
            assertEquals("Active Bash at ${i * 120}s must CONTINUE", WatchdogVerdict.CONTINUE, decision.verdict)
            assertFalse(decision.shouldTerminate)
        }
        assertTrue("Elapsed should be past 600s", watchdog.evaluate(true).elapsedMs > 600_000L)

        // Configurable hard safety ceiling still protects against infinite runaway
        now.set(1_000_000L + 7_200_000L)
        watchdog.onOutputBytes(64L)
        val hardLimit = watchdog.evaluate(processAlive = true)
        assertEquals(WatchdogVerdict.HARD_LIMIT_EXCEEDED, hardLimit.verdict)
        assertTrue(hardLimit.shouldTerminate)
    }

    // 2. Bash stalled with zero progress MUST trigger STALLED_INACTIVITY
    @Test
    fun test02_bashStalledWithoutProgressTriggersInactivityTimeout() {
        val now = AtomicLong(10_000L)
        val watchdog = ToolExecutionWatchdog(
            policy = ToolTimeoutPolicy(toolInactivityTimeoutMs = 600_000L),
            clock = { now.get() },
        )
        watchdog.onToolStarted("Bash")

        now.addAndGet(300_000L)
        assertEquals(WatchdogVerdict.CONTINUE, watchdog.evaluate(true).verdict)

        now.addAndGet(300_000L) // 600s with zero stdout/stderr/workspace progress
        val stalled = watchdog.evaluate(true)
        assertEquals(WatchdogVerdict.STALLED_INACTIVITY, stalled.verdict)
        assertTrue(stalled.shouldTerminate)
        assertTrue(stalled.reason.contains("Bash"))
    }

    // 3. Process killed mid-tool execution confirms termination and updates registry
    @Test
    fun test03_processKilledMidToolExecutionConfirmsTerminationAndClearsRegistry() {
        val ws = temp.newFolder("ws-kill")
        val mgr = ProcessLifecycleManager()
        val proc = FakeProcess(initiallyAlive = true)
        val rec = mgr.registerExecution(
            process = proc,
            workspaceDir = ws,
            command = "gradle test",
            taskId = "T-KILL",
            stepId = "S-1",
            agentId = "agent-02",
            executionId = "exec-kill-1",
        )
        assertNotNull(rec)
        assertEquals(ManagedProcessStatus.RUNNING, mgr.getRecord("exec-kill-1")?.status)

        val confirmed = mgr.terminateAndConfirm("exec-kill-1", proc, ManagedProcessStatus.KILLED)
        assertTrue("Process termination must be confirmed", confirmed)
        assertFalse("Process must no longer be alive", proc.isAlive)
        assertEquals(ManagedProcessStatus.KILLED, mgr.getRecord("exec-kill-1")?.status)
        assertNull("Workspace slot must be released after confirmed exit", mgr.activeWorkspaceOwner(ws))
    }

    // 4. Android process killed during agent execution reconciles from checkpoint
    @Test
    fun test04_androidProcessKilledDuringAgentWorkReconcilesFromCheckpoint() {
        val ws = temp.newFolder("ws-proc-death")
        val store = InMemoryOrqenTaskStore()
        store.upsertProject(ProjectEntity("p1", "Orqen", ws.absolutePath))
        store.upsertTask(
            TaskEntity(
                taskId = "T-DEATH",
                projectId = "p1",
                title = "Long build",
                description = "Run tests",
                status = PersistentTaskStatus.RUNNING,
                executionLeaseOwner = "old-worker",
                lastHeartbeatAt = 1_000L,
            ),
        )
        store.upsertStep(TaskStepEntity("s1", "T-DEATH", 1, "Done", "d", "agent-02", status = StepStatus.COMPLETED))
        store.upsertStep(TaskStepEntity("s2", "T-DEATH", 2, "Running", "d", "agent-02", status = StepStatus.RUNNING))

        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = FakeRecoveryScheduler(),
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )
        val summary = coordinator.reconcileOnStartup(cause = InterruptionCause.BACKGROUND_TERMINATION, nowMs = 200_000L)
        assertTrue("T-DEATH" in summary.scheduledTaskIds)
        assertEquals(StepStatus.COMPLETED, store.getStep("s1")?.status)
        assertEquals(StepStatus.READY, store.getStep("s2")?.status)
    }

    // 5. Model ends after tool call with NO final response -> preserves modified files & marks incomplete
    @Test
    fun test05_modelEndsAfterToolCallWithoutFinalResponsePreservesFilesAndMarksIncomplete() = runBlocking {
        val ws = temp.newFolder("ws-no-final")
        val toolCall = """[TOOL_CALL name="write_file" args={"path":"App.kt","content":"fun main() {}\n"}]"""
        val adapter = ScriptedAdapter(listOf(toolCall, "", "")) // tool call -> blank -> follow-up also blank
        val cfg = ProviderConfig(id = "p1", name = "Test", type = ProviderType.OPENAI_COMPATIBLE, baseUrl = "http://localhost")
        val res = AgenticToolLoop.run(
            adapter = adapter,
            config = cfg,
            apiKey = "k",
            modelId = "m",
            systemInstruction = "sys",
            initialPrompt = "write App.kt",
            imageAttachments = emptyList(),
            temperature = 0.0,
            maxTokens = 512,
            maxResponseBytes = 8192,
            executor = WorkspaceToolExecutor(ws, projectSlug = "test-no-final"),
            workspaceDir = ws,
            extractFencedFiles = { _, _ -> emptyList() },
            maxTurns = 4,
        )
        assertTrue("File edit must be preserved", File(ws, "App.kt").isFile)
        assertTrue("Tool evidence must be preserved", res.toolEvidence.isNotEmpty())
        assertTrue("Modified files must be preserved", "App.kt" in res.modifiedFiles)
        assertTrue("Unverified blank turn after tool call must be marked incomplete", res.isIncomplete)
    }

    // 6. Dev agent fails -> Specialist/Tester remains healthy and can take over via recovery engine
    @Test
    fun test06_devAgentFailureReassignsToHealthySpecialistWithoutStoppingTeam() {
        val store = InMemoryOrqenTaskStore()
        val dev = AgentProfileEntity(
            agentId = "agent-02",
            displayName = "Dev",
            role = "Developer",
            capabilities = setOf("code", "debug"),
            providerId = "prov-a",
            modelId = "model-a",
            isEnabled = true,
        )
        val specialist = AgentProfileEntity(
            agentId = "agent-03",
            displayName = "Specialist",
            role = "Specialist",
            capabilities = setOf("code", "architecture", "test"),
            providerId = "prov-b",
            modelId = "model-b",
            isEnabled = true,
        )
        val engine = AutonomousRecoveryEngine(
            taskStore = store,
            healthMonitor = AgentHealthMonitor(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            fileLockManager = FileLockManager(),
            capabilityResolver = AgentCapabilityResolver(),
            modelPoolProvider = { emptyList() },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 0, maxModelSwitchesPerStep = 0),
        )
        val task = TaskEntity(taskId = "T-REASSIGN", projectId = "p1", title = "Fix", description = "d")
        val step = TaskStepEntity(stepId = "s-dev", taskId = "T-REASSIGN", sequenceNumber = 1, title = "Fix code", description = "d", assignedAgentId = "agent-02", retryCount = 2)
        val plan = engine.planRecovery(
            task = task,
            step = step,
            failedAgent = dev,
            executionId = "exec-1",
            error = StructuredErrorClassifier.classify("Agent crashed mid-turn", isTimeout = true),
            requiredCapabilities = setOf("code"),
            teamCandidates = listOf(dev, specialist),
        )
        assertEquals(RecoveryStrategyKind.REASSIGN_AGENT, plan.strategy)
        assertEquals("agent-03", plan.targetAgentId)
    }

    // 7. Supervisor resumes from checkpoint without duplicating already-completed steps
    @Test
    fun test07_supervisorResumesFromCheckpointWithoutDuplicatingCompletedSteps() {
        val ws = temp.newFolder("ws-idem-p0")
        val store = InMemoryOrqenTaskStore()
        store.upsertProject(ProjectEntity("p1", "P1", ws.absolutePath))
        store.upsertTask(TaskEntity(taskId = "T-IDEM-P0", projectId = "p1", title = "Resume", description = "d", status = PersistentTaskStatus.RUNNING))
        val s1 = TaskStepEntity("s1", "T-IDEM-P0", 1, "Write DB", "d", "agent-02", status = StepStatus.RUNNING)
        val s2 = TaskStepEntity("s2", "T-IDEM-P0", 2, "Verify", "d", "agent-03", status = StepStatus.PENDING)
        store.upsertStep(s1)
        store.upsertStep(s2)
        store.recordIdempotency(IdempotencyRecordEntity(s1.idempotencyKey, "T-IDEM-P0", "s1", "STEP_EXECUTION", "done"))

        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = FakeRecoveryScheduler(),
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )
        coordinator.reconcileOnStartup(nowMs = 50_000L)
        assertEquals("Idempotent step must be marked COMPLETED, not re-run", StepStatus.COMPLETED, store.getStep("s1")?.status)
        assertEquals(StepStatus.PENDING, store.getStep("s2")?.status)
    }

    // 8. Old process and new retry process MUST NOT mutate the same workspace concurrently
    @Test
    fun test08_oldProcessAndNewRetryCannotMutateSameWorkspaceConcurrently() {
        val ws = temp.newFolder("ws-mutex")
        val mgr = ProcessLifecycleManager()
        val oldProc = FakeProcess(initiallyAlive = true)
        val newProc = FakeProcess(initiallyAlive = true)

        val regOld = mgr.registerExecution(oldProc, ws, "bash build.sh", taskId = "T1", stepId = "S1", agentId = "dev", executionId = "exec-old")
        assertNotNull(regOld)

        // While oldProc is still alive, a retry in the same workspace MUST be rejected
        val regConcurrent = mgr.registerExecution(newProc, ws, "bash build.sh", taskId = "T1", stepId = "S1", agentId = "dev", executionId = "exec-new")
        assertNull("Retry must not start while old process is still alive in same workspace", regConcurrent)

        // Once oldProc is terminated and confirmed dead, retry can safely acquire workspace
        assertTrue(mgr.terminateAndConfirm("exec-old", oldProc, ManagedProcessStatus.TIMED_OUT))
        val regAfterConfirm = mgr.registerExecution(newProc, ws, "bash build.sh", taskId = "T1", stepId = "S1", agentId = "dev", executionId = "exec-new")
        assertNotNull("Retry should succeed after old process termination is confirmed", regAfterConfirm)
        mgr.terminateAndConfirm("exec-new", newProc, ManagedProcessStatus.EXITED)
    }

    // 9. Invalid API key MUST pause/block for user intervention and never auto-unblock
    @Test
    fun test09_invalidApiKeyRemainsBlockedForUserIntervention() {
        val ws = temp.newFolder("ws-bad-key")
        val store = InMemoryOrqenTaskStore()
        store.upsertProject(ProjectEntity("p1", "P1", ws.absolutePath))
        store.upsertTask(
            TaskEntity(
                taskId = "T-BAD-KEY",
                projectId = "p1",
                title = "API call",
                description = "d",
                status = PersistentTaskStatus.BLOCKED,
                lastError = "HTTP 401 invalid_api_key",
            ),
        )
        val coordinator = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = FakeRecoveryScheduler(),
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )
        val summary = coordinator.reconcileOnStartup()
        assertTrue("T-BAD-KEY" in summary.blockedTaskIds)
        assertFalse("T-BAD-KEY" in summary.scheduledTaskIds)
        assertEquals("HTTP 401 invalid_api_key", store.getTask("T-BAD-KEY")?.lastError)
    }

    // 10. Verified COMPLETED task MUST NOT revert to RUNNING without explicit user reopen
    @Test
    fun test10_verifiedCompletedTaskCannotRevertWithoutExplicitUserReopen() {
        assertFalse(TaskStatusTransitionValidator.isValidTransition(PersistentTaskStatus.COMPLETED, PersistentTaskStatus.RUNNING, explicitUserReopen = false))
        assertFalse(TaskStatusTransitionValidator.isValidTransition(PersistentTaskStatus.COMPLETED, PersistentTaskStatus.RECOVERING, explicitUserReopen = false))
        assertTrue(TaskStatusTransitionValidator.isValidTransition(PersistentTaskStatus.COMPLETED, PersistentTaskStatus.QUEUED, explicitUserReopen = true))
    }
}

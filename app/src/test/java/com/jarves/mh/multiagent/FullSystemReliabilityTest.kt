package com.jarves.mh.multiagent

import com.jarves.mh.multiagent.engine.CheckpointManager
import com.jarves.mh.multiagent.engine.ExecutionErrorCategory
import com.jarves.mh.multiagent.engine.StructuredErrorClassifier
import com.jarves.mh.multiagent.locks.FileLockManager
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.persistence.FileBackedOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.SecretSanitizer
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import com.jarves.mh.multiagent.recovery.ExecutionLivenessMonitor
import com.jarves.mh.multiagent.recovery.InterruptionCause
import com.jarves.mh.multiagent.recovery.ProcessRecoveryCoordinator
import com.jarves.mh.multiagent.recovery.RecoveryMode
import com.jarves.mh.multiagent.recovery.RecoveryPolicy
import com.jarves.mh.multiagent.recovery.RecoverySchedulerBackend
import com.jarves.mh.multiagent.recovery.ScheduledRecoveryWork
import com.jarves.mh.runtime.AgenticToolLoop
import com.jarves.mh.runtime.ManagedProcessStatus
import com.jarves.mh.runtime.ProcessLifecycleManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Phase 11 — Full-System Reliability Regression Suite (Sections A–F).
 */
class FullSystemReliabilityTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class DummyProc : Process() {
        private val alive = AtomicBoolean(true)
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 0
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive.get()
        override fun exitValue(): Int = 0
        override fun destroy() { alive.set(false) }
        override fun destroyForcibly(): Process { alive.set(false); return this }
        override fun isAlive(): Boolean = alive.get()
    }

    private class FakeScheduler : RecoverySchedulerBackend {
        private val map = linkedMapOf<String, ScheduledRecoveryWork>()
        override fun scheduleUnique(taskId: String, requireNetwork: Boolean, delayMs: Long): Boolean {
            map[taskId] = ScheduledRecoveryWork("orqen_recovery_$taskId", taskId, requireNetwork, delayMs)
            return true
        }
        override fun cancel(taskId: String) { map.remove(taskId) }
        override fun scheduledWork(): List<ScheduledRecoveryWork> = map.values.toList()
    }

    // A. Bounded process history & termination reason persistence (Phase 2 & 9)
    @Test
    fun processLifecycleManagerBoundsCompletedHistoryAndRecordsTerminationReason() {
        val ws = temp.newFolder("ws-bounded")
        val clock = AtomicLong(1_000L)
        val mgr = ProcessLifecycleManager(clock = { clock.get() }, maxRetainedCompletedRecords = 20)

        for (i in 1..40) {
            clock.addAndGet(100L)
            val p = DummyProc()
            val id = "exec-$i"
            assertNotNull(mgr.registerExecution(p, ws, "echo $i", executionId = id))
            mgr.terminateAndConfirm(id, p, ManagedProcessStatus.TIMED_OUT, terminationReason = "stalled-$i")
        }

        // Oldest records evicted; latest record retains terminationReason
        assertEquals("stalled-40", mgr.getRecord("exec-40")?.terminationReason)
        assertEquals(ManagedProcessStatus.TIMED_OUT, mgr.getRecord("exec-40")?.status)
        assertEquals(null, mgr.getRecord("exec-1"))
    }

    // B. Model communication error classification & malformed tool-call resilience (Phase 1)
    @Test
    fun errorClassifierDistinguishesAuthPermanentVsTransientRateLimitAnd5xx() {
        val auth401 = StructuredErrorClassifier.classify("OpenAI API HTTP 401: invalid_api_key", httpStatusCode = 401)
        assertEquals(ExecutionErrorCategory.AUTH_FAILURE, auth401.category)
        assertFalse("HTTP 401 must not be blindly retried", auth401.retryable)

        val rate429 = StructuredErrorClassifier.classify("HTTP 429 Too Many Requests", httpStatusCode = 429)
        assertEquals(ExecutionErrorCategory.RATE_LIMIT, rate429.category)
        assertTrue("HTTP 429 must be retryable", rate429.retryable)

        val srv500 = StructuredErrorClassifier.classify("HTTP 503 Service Unavailable", httpStatusCode = 503)
        assertTrue("HTTP 5xx must be retryable", srv500.retryable)

        // Malformed JSON inside tool call must not crash parser
        val parsed = AgenticToolLoop.parseToolCalls("""[TOOL_CALL name="read_file" args={broken json]""")
        assertTrue(parsed.isEmpty())
    }

    // C. Multi-agent file ownership locks & parallel separate-file safety (Phase 3)
    @Test
    fun fileLockManagerPreventsConcurrentSameFileEditsButAllowsParallelSeparateFiles() {
        val locks = FileLockManager()
        val devLock = locks.acquireLock("src/Engine.kt", AgentSlot.AGENT_2, "T-1")
        assertTrue("Dev should acquire lock on Engine.kt", devLock)

        val specialistConflict = locks.acquireLock("src/Engine.kt", AgentSlot.AGENT_3, "T-1")
        assertFalse("Specialist must be blocked from editing Engine.kt concurrently", specialistConflict)

        val specialistParallel = locks.acquireLock("src/Schema.kt", AgentSlot.AGENT_3, "T-1")
        assertTrue("Specialist should freely edit separate file Schema.kt in parallel", specialistParallel)

        locks.releaseAllForAgent(AgentSlot.AGENT_2)
        val specialistAfterRelease = locks.acquireLock("src/Engine.kt", AgentSlot.AGENT_3, "T-1")
        assertTrue("Specialist can acquire Engine.kt after Dev releases lock", specialistAfterRelease)
    }

    // D & E. Persistence across simulated app process death & restart (Phase 5)
    @Test
    fun fileBackedStoreSurvivesProcessRestartAndReconcilesUnfinishedTask() {
        val ws = temp.newFolder("ws-persist")
        val dbFile = File(temp.root, "orqen-restart-test.json")

        val storeBeforeCrash = FileBackedOrqenTaskStore(dbFile)
        storeBeforeCrash.upsertProject(ProjectEntity("proj-1", "Orqen", ws.absolutePath))
        storeBeforeCrash.upsertTask(
            TaskEntity(
                taskId = "T-CRASH-1",
                projectId = "proj-1",
                title = "Multi-part build",
                description = "Verify restart durability",
                status = PersistentTaskStatus.RUNNING,
                executionLeaseOwner = "dead-process",
                lastHeartbeatAt = 10_000L,
            ),
        )
        storeBeforeCrash.upsertStep(TaskStepEntity("s1", "T-CRASH-1", 1, "Part 1", "Done", "agent-02", status = StepStatus.COMPLETED))
        storeBeforeCrash.upsertStep(TaskStepEntity("s2", "T-CRASH-1", 2, "Part 2", "In progress", "agent-02", status = StepStatus.RUNNING))

        // Simulate fresh Android process launch reading the same persisted store
        val storeAfterRestart = FileBackedOrqenTaskStore(dbFile)
        val scheduler = FakeScheduler()
        val coordinator = ProcessRecoveryCoordinator(
            store = storeAfterRestart,
            checkpointManager = CheckpointManager(storeAfterRestart),
            livenessMonitor = ExecutionLivenessMonitor(storeAfterRestart),
            scheduler = scheduler,
            policy = RecoveryPolicy(mode = RecoveryMode.AUTOMATIC),
        )
        val summary = coordinator.reconcileOnStartup(cause = InterruptionCause.UNEXPECTED_PROCESS_DEATH, nowMs = 500_000L)
        assertTrue("T-CRASH-1" in summary.scheduledTaskIds)
        assertEquals(StepStatus.COMPLETED, storeAfterRestart.getStep("s1")?.status)
        assertEquals(StepStatus.READY, storeAfterRestart.getStep("s2")?.status)
    }

    // F. Security boundaries: secret redaction & workspace path traversal guard (Phase 10)
    @Test
    fun securityBoundariesRedactSecretsAndBlockPathTraversal() {
        val ws = temp.newFolder("ws-sec")
        val leaked = "Authorization: Bearer sk-live-1234567890abcdef and ghp_1234567890abcdefghij"
        val sanitized = SecretSanitizer.sanitize(leaked)
        assertFalse(sanitized.contains("sk-live-1234567890abcdef"))
        assertFalse(sanitized.contains("ghp_1234567890abcdefghij"))

        assertTrue(WorkspacePathValidator.isPathInsideRoot(ws, "app/src/Main.kt"))
        assertFalse(WorkspacePathValidator.isPathInsideRoot(ws, "../../etc/passwd"))
        assertFalse(WorkspacePathValidator.isPathInsideRoot(ws, "/etc/passwd"))
    }

    // G. Exclusive GitHub Actions build policy blocks ALL local Gradle invocations when enabled
    @Test
    fun githubOnlyBuildPolicyBlocksAllLocalGradleAndUpdatesWorkspacePrompt() {
        val prev = com.jarves.mh.runtime.BuildModePolicy.githubOnly
        try {
            com.jarves.mh.runtime.BuildModePolicy.githubOnly = true
            assertTrue(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("./gradlew assembleDebug"))
            assertTrue(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("gradle build"))
            assertTrue(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("timeout 15m gradle --no-daemon assembleOnlineDebug"))
            assertTrue(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("bash ./gradlew testDebugUnitTest"))
            assertTrue(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("git status && ./gradlew compileDebugKotlin"))

            // Non-Gradle inspection / GitHub CLI commands MUST remain allowed
            assertFalse(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("git add .github/workflows/gradle-build.yml"))
            assertFalse(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("gh run view --log-failed 12345"))
            assertFalse(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("cat app/build.gradle.kts"))
            assertFalse(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("grep -n assembleDebug app/build.gradle.kts"))

            // When githubOnly is false, local Gradle is permitted again
            com.jarves.mh.runtime.BuildModePolicy.githubOnly = false
            assertFalse(com.jarves.mh.runtime.BuildModePolicy.blocksLocalAndroidBuild("./gradlew assembleDebug"))
        } finally {
            com.jarves.mh.runtime.BuildModePolicy.githubOnly = prev
        }
    }

    // H. Full-Capability Mobile-Harness Parity: every AI role has equal full tools & 4-way parallelism
    @Test
    fun everyAgentRoleHasFullEqualCapabilitiesAndFourWayParallelism() {
        val requiredCaps = setOf("code", "fix", "review", "qa", "test", "build", "plan")
        com.jarves.mh.multiagent.model.AgentRoleType.entries.forEach { roleType ->
            val caps = com.jarves.mh.multiagent.collab.AgentProfileMapper.capabilitiesForRole(roleType)
            assertTrue("Role $roleType must have all full-stack capabilities", caps.containsAll(requiredCaps))
        }
        val defaultRole = com.jarves.mh.multiagent.model.AgentRole(
            type = com.jarves.mh.multiagent.model.AgentRoleType.SOFTWARE_ENGINEER,
            systemInstructions = "sys",
            responsibilities = emptyList(),
        )
        assertTrue(defaultRole.allowedTools.containsAll(setOf("read_file", "write_file", "edit_file", "delete_file", "list_dir", "search_files", "run_command", "mcp_call")))
        assertEquals(4, com.jarves.mh.multiagent.persistence.BudgetConfiguration().maxParallelAgents)
    }
}

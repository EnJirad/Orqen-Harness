package com.jarves.mh.multiagent

import com.jarves.mh.multiagent.collab.AgentCommunicationManager
import com.jarves.mh.multiagent.collab.AgentProfileEntity
import com.jarves.mh.multiagent.collab.InMemoryCollaborationStore
import com.jarves.mh.multiagent.engine.AIExecutionRuntime
import com.jarves.mh.multiagent.engine.DynamicAgentProfile
import com.jarves.mh.multiagent.engine.RuntimeCapabilities
import com.jarves.mh.multiagent.engine.RuntimeExecutionRequest
import com.jarves.mh.multiagent.engine.RuntimeExecutionResponse
import com.jarves.mh.multiagent.engine.RuntimeStepExecutionAdapter
import com.jarves.mh.multiagent.engine.StepExecutionInput
import com.jarves.mh.multiagent.engine.StructuredErrorClassifier
import com.jarves.mh.multiagent.persistence.FileBackedOrqenTaskStore
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskCompletionCriteria
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.AutonomousSupervisorEngine
import com.jarves.mh.multiagent.supervisor.ModelCandidate
import com.jarves.mh.multiagent.supervisor.RecoveryLimitsConfig
import com.jarves.mh.multiagent.supervisor.SupervisorDecisionRecord
import com.jarves.mh.multiagent.supervisor.SupervisorDecisionType
import com.jarves.mh.multiagent.supervisor.SupervisorOperationalStatus
import com.jarves.mh.multiagent.ui.UiDisplaySafety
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
import com.jarves.mh.runtime.AgentPermissionGuard
import com.jarves.mh.runtime.AgentSessionManager
import com.jarves.mh.runtime.AgenticToolLoop
import com.jarves.mh.runtime.ExecutionAgentRole
import com.jarves.mh.runtime.TestExecutionEvidence
import com.jarves.mh.runtime.TestExecutionOutcome
import com.jarves.mh.runtime.WorkspaceToolExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Part 3 End-to-End Integration & Fault-Injection Verification Suite:
 * - Persistent session & permission propagation across primary + helper sub-agents
 * - AgenticToolLoop malformed tool call handling, empty response rejection, & read-only fenced write blocking
 * - AutonomousSupervisorEngine HTTP 500 recovery, UiDisplaySafety formatting/redaction, and bounded snapshot memory
 * - Idempotent task submission & strict cross-project task/step isolation
 */
class ProductionReadinessIntegrationTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class ScriptedProviderAdapter(
        private val replies: List<String>,
    ) : ProviderAdapter {
        private var index = 0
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
            val reply = replies[index.coerceAtMost(replies.lastIndex)]
            index++
            if (reply.isNotEmpty()) {
                emit(AiStreamChunk(deltaText = reply))
            }
        }
    }

    @Test
    fun runtimeStepAdapterPropagatesPersistentSessionsToPrimaryAndHelperSubAgents(): Unit = runBlocking {
        val ws = temp.newFolder("ws-sessions")
        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(
            projectId = "proj-sess",
            projectName = "Session Test",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)
        val task = TaskEntity(
            taskId = "T-SESS",
            projectId = project.projectId,
            title = "Session Propagation",
            description = "Verify primary and helper sub-agent sessions",
        )
        val step = TaskStepEntity(
            stepId = "S-SESS-1",
            taskId = task.taskId,
            sequenceNumber = 1,
            title = "Implement integration",
            description = "Collaborate with helper",
            assignedAgentId = "agent-01",
            status = StepStatus.READY,
        )
        store.upsertTask(task)
        store.upsertStep(step)

        val sessionManager = AgentSessionManager(store)
        val commManager = AgentCommunicationManager(store)
        val capturedRequests = CopyOnWriteArrayList<RuntimeExecutionRequest>()
        val primaryTurnCount = AtomicInteger(0)

        val primaryProfile = DynamicAgentProfile(
            agentId = "agent-01",
            name = "Agent 01",
            roleTitle = "Developer",
            capabilities = setOf("code", "fix"),
        )
        val helperProfile = DynamicAgentProfile(
            agentId = "agent-02",
            name = "Agent 02",
            roleTitle = "Lead Architect",
            capabilities = setOf("lead", "architect"),
        )

        val capturingRuntime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                capturedRequests.add(request)
                return if (request.agentId == "agent-02") {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = "opencode",
                        modelId = "claude-sonnet",
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Checked build.gradle.kts; use testOnlineDebugUnitTest.",
                        sessionId = request.sessionId,
                    )
                } else {
                    val turn = primaryTurnCount.incrementAndGet()
                    val text = if (turn == 1) {
                        "[HELP to=agent-02] Inspect build.gradle.kts for test task name"
                    } else {
                        "Completed integration using helper guidance.\nREVIEW_APPROVED\nTESTS_PASSED"
                    }
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = "opencode",
                        modelId = "gpt-4o",
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = text,
                        testEvidence = listOf(
                            TestExecutionEvidence(
                                command = "./gradlew testOnlineDebugUnitTest",
                                startedAtMs = 0L,
                                completedAtMs = 5L,
                                exitCode = 0,
                                stdout = "ok",
                                stderr = "",
                                outcome = TestExecutionOutcome.TESTS_PASSED,
                                summary = "Passed",
                            ),
                        ),
                        sessionId = request.sessionId,
                    )
                }
            }

            override fun cancel(requestId: String): Boolean = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }

        val adapter = RuntimeStepExecutionAdapter(
            runtime = capturingRuntime,
            communicationManager = commManager,
            teamRosterProvider = { listOf(primaryProfile, helperProfile) },
            sessionManager = sessionManager,
        )

        val out = adapter.executeStep(
            StepExecutionInput(
                task = task,
                step = step,
                agent = primaryProfile,
                workspaceDir = ws,
                compactContext = "Wire session propagation",
                latestCheckpoint = null,
            ),
        )

        assertTrue(out.success)
        assertEquals(3, capturedRequests.size)
        val firstPrimary = capturedRequests[0]
        val helperReq = capturedRequests[1]
        val resumedPrimary = capturedRequests[2]

        // Primary session must be non-blank and reused identically on the resumed turn
        assertFalse(firstPrimary.sessionId.isNullOrBlank())
        assertEquals(firstPrimary.sessionId, resumedPrimary.sessionId)
        assertEquals("agent-01", firstPrimary.agentId)

        // Helper sub-agent must receive its own non-blank session and read-only REVIEWER permissions
        assertEquals("agent-02", helperReq.agentId)
        assertFalse(helperReq.sessionId.isNullOrBlank())
        assertNotEquals(firstPrimary.sessionId, helperReq.sessionId)
        assertTrue(helperReq.readOnlyTools)
        assertNotNull(helperReq.permissions)
        assertTrue(helperReq.permissions!!.readOnly)
        assertFalse(helperReq.permissions!!.allowFileDeletion)
    }

    @Test
    fun agenticToolLoopHandlesMalformedToolCallsEmptyReplyAndBlocksReadOnlyFencedWrites(): Unit = runBlocking {
        val ws = temp.newFolder("ws-loop-safety")
        File(ws, "existing.txt").writeText("keep me")
        val cfg = ProviderConfig(
            id = "opencode-test",
            name = "Test",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://127.0.0.1:9999",
        )
        val readOnlyPerms = AgentPermissionGuard.forTaskExecution(ExecutionAgentRole.REVIEWER)
        val readOnlyExecutor = WorkspaceToolExecutor(
            workspaceDir = ws,
            projectSlug = "loop-safety",
            permissions = readOnlyPerms,
        )

        // Case A: Malformed JSON tool call + fenced file escape attempt under read-only enforcement
        val malformedAndFencedReply = """
            [TOOL_CALL name="read_file"]{not-valid-json[/TOOL_CALL]
            ```file:escaped.kt
            fun shouldNotBeWritten() = Unit
            ```
            Done inspecting.
        """.trimIndent()
        val resA = AgenticToolLoop.run(
            adapter = ScriptedProviderAdapter(listOf(malformedAndFencedReply, "Summary after tool error.")),
            config = cfg,
            apiKey = "k",
            modelId = "m",
            systemInstruction = "sys",
            initialPrompt = "Inspect workspace safely",
            imageAttachments = emptyList(),
            temperature = 0.0,
            maxTokens = 256,
            maxResponseBytes = 8192,
            executor = readOnlyExecutor,
            workspaceDir = ws,
            extractFencedFiles = { _, _ -> emptyList() },
            maxTurns = 3,
            sessionId = "sess-loop-1",
        )
        assertFalse("Fenced file block must NEVER write to disk in read-only mode", File(ws, "escaped.kt").exists())
        assertTrue("Malformed tool call must be executed & captured as structured evidence without crashing", resA.toolEvidence.isNotEmpty())
        assertTrue(resA.modifiedFiles.isEmpty())

        // Case B: Empty model response must be marked incomplete (never silently passed)
        val resB = AgenticToolLoop.run(
            adapter = ScriptedProviderAdapter(listOf("")),
            config = cfg,
            apiKey = "k",
            modelId = "m",
            systemInstruction = "sys",
            initialPrompt = "Produce answer",
            imageAttachments = emptyList(),
            temperature = 0.0,
            maxTokens = 256,
            maxResponseBytes = 8192,
            executor = readOnlyExecutor,
            workspaceDir = ws,
            extractFencedFiles = { _, _ -> emptyList() },
            maxTurns = 3,
            sessionId = "sess-loop-2",
        )
        assertTrue(resB.isIncomplete)
        assertNotNull(resB.incompleteReason)
    }

    @Test
    fun supervisorRecoveryIntegratesWithUiDisplaySafetyAndBoundsSnapshotMemory(): Unit = runBlocking {
        val ws = temp.newFolder("ws-sup-bounds")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-sup",
            projectName = "Supervisor Bounds",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val stepExecCount = AtomicInteger(0)
        val faultInjectingRuntime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val attempt = stepExecCount.incrementAndGet()
                return if (attempt == 1) {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = "prov-a",
                        modelId = "model-a",
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "HTTP 500 Internal Server Error Bearer sk-secretTokenLeak123456",
                        error = StructuredErrorClassifier.classify(
                            message = "HTTP 500 Internal Server Error Bearer sk-secretTokenLeak123456",
                            httpStatusCode = 500,
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = "prov-a",
                        modelId = "model-a",
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Fixed and verified.\nREVIEW_APPROVED\nTESTS_PASSED",
                        testEvidence = listOf(
                            TestExecutionEvidence(
                                command = "./gradlew testOnlineDebugUnitTest",
                                startedAtMs = 0L,
                                completedAtMs = 5L,
                                exitCode = 0,
                                stdout = "ok",
                                stderr = "",
                                outcome = TestExecutionOutcome.TESTS_PASSED,
                                summary = "Passed",
                            ),
                        ),
                    )
                }
            }

            override fun cancel(requestId: String): Boolean = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }

        val engine = AutonomousSupervisorEngine(
            taskStore = store,
            collabStore = collab,
            runtime = faultInjectingRuntime,
            modelPoolProvider = {
                listOf(ModelCandidate("prov-a", "model-a", setOf("code", "fix", "review", "qa", "test"), priority = 10))
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 2),
            delayFn = {},
        )
        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Developer",
                role = "Developer",
                providerId = "prov-a",
                modelId = "model-a",
                capabilities = setOf("code", "fix"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Recovery Team",
            memberAgentIds = listOf(dev.agentId),
            requireIndependentReview = false,
        )

        val primaryTask = TaskEntity(
            taskId = "T-REC-MAIN",
            projectId = project.projectId,
            title = "Recoverable Task",
            description = "Recover from HTTP 500",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(primaryTask)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-REC-1",
                taskId = primaryTask.taskId,
                sequenceNumber = 1,
                title = "Implement module",
                description = "Write and test module",
                assignedAgentId = dev.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )

        val completed = engine.superviseTask(primaryTask.taskId, team)
        assertEquals(PersistentTaskStatus.COMPLETED, completed?.status)
        assertEquals(2, stepExecCount.get())

        val snapshot = engine.snapshotFor(primaryTask.taskId)
        assertNotNull(snapshot)
        assertEquals(SupervisorOperationalStatus.COMPLETED, snapshot!!.status)
        assertTrue(snapshot.recoveryHistory.isNotEmpty())

        // Verify UI safety helpers sanitize recovery history and format health badges without emojis
        val renderedHistory = UiDisplaySafety.boundLogWindow(
            snapshot.recoveryHistory.map { "${it.decisionType}: ${it.reason}" },
            maxLines = 40,
            maxCharsPerLine = 200,
        )
        assertFalse(renderedHistory.joinToString("\n").contains("sk-secretTokenLeak123456"))
        val badge = UiDisplaySafety.formatHealthBadgeLabel(AgentHealthState.RECOVERING, 1)
        assertEquals("Recovering (1)", badge)

        // Seed MAX_RETAINED_SNAPSHOTS + 4 terminal tasks to verify automatic eviction and trimCompletedTaskMemory
        val extraTaskIds = (1..(AutonomousSupervisorEngine.MAX_RETAINED_SNAPSHOTS + 4)).map { idx ->
            val tid = "T-TERM-$idx"
            store.upsertTask(
                TaskEntity(
                    taskId = tid,
                    projectId = project.projectId,
                    title = "Cancelled $idx",
                    description = "Cancelled $idx",
                    status = PersistentTaskStatus.CANCELLED,
                    ownerStopRequested = true,
                ),
            )
            engine.recoveryEngine.recordDecision(
                SupervisorDecisionRecord(
                    taskId = tid,
                    decisionType = SupervisorDecisionType.TASK_BLOCKED,
                    reason = "Terminal $idx",
                    evidence = "ok",
                    actionTaken = "stop",
                    result = "CANCELLED",
                ),
            )
            engine.superviseTask(tid, team)
            tid
        }

        assertTrue(
            "Snapshot map must stay bounded at <= ${AutonomousSupervisorEngine.MAX_RETAINED_SNAPSHOTS}",
            engine.snapshots.value.size <= AutonomousSupervisorEngine.MAX_RETAINED_SNAPSHOTS,
        )
        // Confirm at least the earliest terminal task had its audit trail cleaned up on eviction
        assertTrue(engine.recoveryEngine.auditTrail(extraTaskIds.first()).isEmpty())

        // Explicit memory-trim hook keeps only active/requested task IDs and clears the rest
        val keptId = extraTaskIds.last()
        val evicted = engine.trimCompletedTaskMemory(keepTaskIds = setOf(keptId))
        assertTrue(evicted > 0)
        assertNotNull(engine.snapshotFor(keptId))
        assertNull(engine.snapshotFor(primaryTask.taskId))
        assertTrue(engine.recoveryEngine.auditTrail(primaryTask.taskId).isEmpty())
    }

    @Test
    fun repeatedTaskSubmissionIsIdempotentAndProjectsStayIsolated(): Unit {
        val stateDir = temp.newFolder("store-isolation")
        val wsAlpha = temp.newFolder("ws-alpha")
        val wsBeta = temp.newFolder("ws-beta")
        val store = FileBackedOrqenTaskStore(File(stateDir, "tasks.json"))
        val collab = InMemoryCollaborationStore()

        val projAlpha = ProjectEntity(
            projectId = "proj-alpha",
            projectName = "Alpha",
            workspacePath = wsAlpha.absolutePath,
        )
        val projBeta = ProjectEntity(
            projectId = "proj-beta",
            projectName = "Beta",
            workspacePath = wsBeta.absolutePath,
        )
        store.upsertProject(projAlpha)
        store.upsertProject(projBeta)

        val dummyRuntime = object : AIExecutionRuntime {
            override suspend fun execute(request: RuntimeExecutionRequest, onProgress: suspend (String) -> Unit) =
                RuntimeExecutionResponse(request.requestId, "p", "m", 0L, 1L, true, "OK")
            override fun cancel(requestId: String) = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }
        val engine = AutonomousSupervisorEngine(taskStore = store, collabStore = collab, runtime = dummyRuntime, delayFn = {})
        val lead = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-01",
                displayName = "Lead",
                role = "Lead",
                providerId = "p",
                modelId = "m",
                capabilities = setOf("lead", "architect"),
            ),
        )
        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "p",
                modelId = "m",
                capabilities = setOf("code", "fix"),
            ),
        )
        val teamAlpha = engine.teamManager.createTeam(
            projectId = projAlpha.projectId,
            teamName = "Alpha Team",
            memberAgentIds = listOf(lead.agentId, dev.agentId),
        )
        val teamBeta = engine.teamManager.createTeam(
            projectId = projBeta.projectId,
            teamName = "Beta Team",
            memberAgentIds = listOf(lead.agentId, dev.agentId),
        )

        val alphaTask1 = engine.preparePlan(
            projectId = projAlpha.projectId,
            team = teamAlpha,
            objective = "Build authentication service",
        )
        val alphaTask2 = engine.preparePlan(
            projectId = projAlpha.projectId,
            team = teamAlpha,
            objective = "Build authentication service",
        )
        assertNotNull(alphaTask1)
        assertNotNull(alphaTask2)
        assertEquals("Repeated active objective must reuse existing taskId", alphaTask1!!.taskId, alphaTask2!!.taskId)
        assertEquals(1, store.listTasksForProject(projAlpha.projectId).size)

        val betaTask = engine.preparePlan(
            projectId = projBeta.projectId,
            team = teamBeta,
            objective = "Build billing dashboard",
        )
        assertNotNull(betaTask)
        assertNotEquals(alphaTask1.taskId, betaTask!!.taskId)

        val alphaTasks = store.listTasksForProject(projAlpha.projectId)
        val betaTasks = store.listTasksForProject(projBeta.projectId)
        assertEquals(listOf(alphaTask1.taskId), alphaTasks.map { it.taskId })
        assertEquals(listOf(betaTask.taskId), betaTasks.map { it.taskId })
    }
}

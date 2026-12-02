package com.jarves.mh.multiagent

import com.jarves.mh.multiagent.collab.AgentProfileEntity
import com.jarves.mh.multiagent.collab.InMemoryCollaborationStore
import com.jarves.mh.multiagent.engine.AIExecutionRuntime
import com.jarves.mh.multiagent.engine.ClassifiedError
import com.jarves.mh.multiagent.engine.ExecutionErrorCategory
import com.jarves.mh.multiagent.engine.RuntimeCapabilities
import com.jarves.mh.multiagent.engine.RuntimeExecutionRequest
import com.jarves.mh.multiagent.engine.RuntimeExecutionResponse
import com.jarves.mh.multiagent.engine.StructuredErrorClassifier
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskCompletionCriteria
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.supervisor.AgentHealthMonitor
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.AgentProgressEvent
import com.jarves.mh.multiagent.supervisor.AutonomousSupervisorEngine
import com.jarves.mh.multiagent.supervisor.ModelCandidate
import com.jarves.mh.multiagent.supervisor.ProgressEventType
import com.jarves.mh.multiagent.supervisor.RecoveryLimitsConfig
import com.jarves.mh.multiagent.supervisor.SupervisorDecisionType
import com.jarves.mh.provider.adapters.OpenAiCompatibleAdapter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

class ModelSwitchInstantResumeTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun modelSwitchVerificationDecisionLogicAndChangeDetection() {
        val baseRole = AgentRole(
            type = AgentRoleType.TEAM_LEADER,
            systemInstructions = "Lead",
            responsibilities = listOf("Plan"),
        )
        val initial = AgentConfig(
            slot = AgentSlot.AGENT_1,
            name = "SPV",
            role = baseRole,
            providerId = "preset-antigravity",
            modelId = "gemini-pro-orchestrator-argon",
        )
        val sameWithWhitespace = initial.copy(modelId = "  gemini-pro-orchestrator-argon  ")
        val switchedModel = initial.copy(modelId = "deepseek-v4.1-flash")
        val switchedProvider = initial.copy(providerId = "preset-deepseek")

        assertFalse(ModelSwitchVerification.didModelOrProviderChange(initial, sameWithWhitespace))
        assertTrue(ModelSwitchVerification.didModelOrProviderChange(initial, switchedModel))
        assertTrue(ModelSwitchVerification.didModelOrProviderChange(initial, switchedProvider))

        assertEquals("deepseek-v4.1-flash", ModelSwitchVerification.modelLabel(switchedModel))
        assertEquals(
            "preset-deepseek",
            ModelSwitchVerification.modelLabel(switchedProvider.copy(modelId = "   ")),
        )
        assertEquals(
            AgentSlot.AGENT_1.defaultName,
            ModelSwitchVerification.modelLabel(switchedProvider.copy(providerId = "", modelId = "")),
        )

        val checking = ModelSwitchVerification.checking(" deepseek-v4.1-flash ")
        assertEquals(ModelVerificationPhase.CHECKING, checking.phase)
        assertTrue(checking.isInProgress)
        assertFalse(checking.isTerminal)
        assertEquals("deepseek-v4.1-flash", checking.modelId)

        val ready = ModelSwitchVerification.resolve("deepseek-v4.1-flash", probeSucceeded = true, probeMessage = "200 OK")
        assertEquals(ModelVerificationPhase.READY, ready.phase)
        assertTrue(ready.isUsable)
        assertTrue(ready.isTerminal)
        assertEquals(ModelSwitchVerification.MESSAGE_MODEL_READY, ready.message)

        val unusableBlank = ModelSwitchVerification.resolve("bad-model", probeSucceeded = false, probeMessage = "   ")
        assertEquals(ModelVerificationPhase.UNUSABLE, unusableBlank.phase)
        assertFalse(unusableBlank.isUsable)
        assertTrue(unusableBlank.isTerminal)
        assertEquals(ModelSwitchVerification.MESSAGE_MODEL_UNAVAILABLE, unusableBlank.message)

        val unusableDetail = ModelSwitchVerification.resolve("bad-model", probeSucceeded = false, probeMessage = "HTTP 401 Invalid key")
        assertEquals("HTTP 401 Invalid key", unusableDetail.message)
    }

    @Test
    fun healthMonitorClearsRateLimitAndErrorsOnMarkHealthyAndProviderReset() {
        val store = InMemoryOrqenTaskStore()
        val monitor = AgentHealthMonitor(store)
        val now = 1_000_000L

        monitor.recordEvent(
            AgentProgressEvent(
                taskId = "T-1",
                subtaskId = "S-1",
                agentId = "agent-01",
                executionId = "exec-1",
                eventType = ProgressEventType.FAILED,
                details = "HTTP 429 rate limit exceeded",
                providerId = "prov-a",
                modelId = "model-a",
                errorCategory = ExecutionErrorCategory.RATE_LIMIT,
                retryAfterMs = 60_000L,
                timestampMs = now,
            ),
        )
        assertTrue(monitor.isProviderRateLimited("prov-a", now + 1_000L))
        assertEquals(AgentHealthState.RATE_LIMITED, monitor.getHealth("agent-01")?.healthState)

        monitor.clearProviderRateLimit("prov-a")
        assertFalse(monitor.isProviderRateLimited("prov-a", now + 1_000L))

        val healthy = monitor.markHealthy("agent-01", "prov-b", "deepseek-v4.1-flash", now + 2_000L)
        assertEquals(AgentHealthState.HEALTHY, healthy.healthState)
        assertEquals(0L, healthy.rateLimitedUntilMs)
        assertTrue(healthy.recentProviderErrors.isEmpty())
        assertEquals("deepseek-v4.1-flash", healthy.modelId)
    }

    @Test
    fun supervisorWakesImmediatelyFromQuotaResetWaitWhenUserSwitchesToVerifiedModel() = runBlocking {
        val ws = temp.newFolder("ws-quota-wake")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-quota-wake",
            projectName = "Quota Wake Test",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val enteredQuotaWait = CompletableDeferred<Unit>()
        val executedModels = CopyOnWriteArrayList<Pair<String, String>>()

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val reqProvider = request.agent.config.providerId
                val reqModel = request.agent.config.modelId
                executedModels.add(reqProvider to reqModel)
                return if (reqModel == "gemini-exhausted") {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = reqProvider,
                        modelId = reqModel,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.QUOTA_EXHAUSTED,
                            message = "Quota exhausted for gemini-exhausted; resets in 1h",
                            retryable = false,
                            retryAfterMs = 3_600_000L,
                            userExplanation = "Quota exhausted (resets in 1 hour)",
                            httpStatusCode = 429,
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = reqProvider,
                        modelId = reqModel,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Completed immediately on $reqModel.\nREVIEW_APPROVED\nTESTS_PASSED",
                    )
                }
            }

            override fun cancel(requestId: String): Boolean = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }

        val engine = AutonomousSupervisorEngine(
            taskStore = store,
            collabStore = collab,
            runtime = runtime,
            modelPoolProvider = {
                // Only the exhausted model is in the automatic pool so the supervisor enters WAIT_FOR_QUOTA_RESET.
                listOf(ModelCandidate("prov-old", "gemini-exhausted", setOf("lead", "review", "code"), priority = 10))
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 0),
            onStepLifecycleUpdate = { upd ->
                if (upd.phase == "RECOVERING" && upd.detail.contains("รอโควต้า")) {
                    enteredQuotaWait.complete(Unit)
                }
            },
            delayFn = { ms -> delay(ms) },
        )

        val spv = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-01",
                displayName = "SPV",
                role = "Team Leader",
                providerId = "prov-old",
                modelId = "gemini-exhausted",
                capabilities = setOf("lead", "review", "code"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Instant Resume Team",
            memberAgentIds = listOf(spv.agentId),
            requireIndependentReview = false,
        )

        val task = TaskEntity(
            taskId = "T-QUOTA-WAKE",
            projectId = project.projectId,
            title = "Independent Review & Verification",
            description = "Verify instant wake-up after manual model switch",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(task)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-QUOTA-1",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Independent Review",
                description = "Run review step",
                assignedAgentId = spv.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )

        val startMs = System.currentTimeMillis()
        val superviseDeferred = async(Dispatchers.Default) {
            engine.superviseTask(task.taskId, team)
        }

        // Wait until the supervisor actually enters the 1-hour WAIT_FOR_QUOTA_RESET sleep handle.
        withTimeout(5_000L) {
            enteredQuotaWait.await()
            while (!engine.hasActiveInterruptibleWait("agent-01")) {
                delay(10L)
            }
        }

        // Simulate the user switching SPV to a verified usable model and tapping Save.
        val woke = engine.notifyAgentModelVerifiedAndReady(
            agentId = "agent-01",
            providerId = "prov-new",
            modelId = "deepseek-v4.1-flash",
        )
        assertTrue("Expected sleeping WAIT_FOR_QUOTA_RESET loop to be woken immediately", woke)

        val result = withTimeout(5_000L) { superviseDeferred.await() }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNotNull(result)
        assertEquals(PersistentTaskStatus.COMPLETED, result!!.status)
        assertTrue("Expected instant wake-up (<5s), actual=${elapsedMs}ms", elapsedMs < 5_000L)
        assertEquals(
            listOf("prov-old" to "gemini-exhausted", "prov-new" to "deepseek-v4.1-flash"),
            executedModels.toList(),
        )
        assertEquals("deepseek-v4.1-flash", engine.registry.get("agent-01")?.modelId)
        assertTrue(
            engine.recoveryEngine.auditTrail(task.taskId).any {
                it.decisionType == SupervisorDecisionType.TASK_RESUMED && it.result == "RESUMED_IMMEDIATELY"
            },
        )
    }

    @Test
    fun supervisorWakesImmediatelyFromRetryBackoffWhenUserSwitchesToVerifiedModel() = runBlocking {
        val ws = temp.newFolder("ws-retry-wake")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-retry-wake",
            projectName = "Retry Wake Test",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val enteredRetryBackoff = CompletableDeferred<Unit>()
        val executedModels = CopyOnWriteArrayList<String>()

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val reqProvider = request.agent.config.providerId
                val reqModel = request.agent.config.modelId
                executedModels.add(reqModel)
                return if (reqModel == "slow-flaky-model") {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = reqProvider,
                        modelId = reqModel,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.NETWORK_ERROR,
                            message = "Transient upstream timeout",
                            retryable = true,
                            retryAfterMs = 60_000L,
                            userExplanation = "Temporary network error",
                            httpStatusCode = 503,
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = reqProvider,
                        modelId = reqModel,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Done on $reqModel",
                    )
                }
            }

            override fun cancel(requestId: String): Boolean = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }

        val engine = AutonomousSupervisorEngine(
            taskStore = store,
            collabStore = collab,
            runtime = runtime,
            modelPoolProvider = {
                listOf(ModelCandidate("prov-a", "slow-flaky-model", setOf("code"), priority = 10))
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 2),
            onStepLifecycleUpdate = { upd ->
                if (upd.phase == "RECOVERING") {
                    enteredRetryBackoff.complete(Unit)
                }
            },
            delayFn = { ms -> delay(ms) },
        )

        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "prov-a",
                modelId = "slow-flaky-model",
                capabilities = setOf("code"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Retry Wake Team",
            memberAgentIds = listOf(dev.agentId),
            requireIndependentReview = false,
        )

        val task = TaskEntity(
            taskId = "T-RETRY-WAKE",
            projectId = project.projectId,
            title = "Retry Wake Step",
            description = "Wake from 60s retry backoff immediately on model switch",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(task)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-RETRY-1",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Implement feature",
                description = "Run code step",
                assignedAgentId = dev.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )

        val startMs = System.currentTimeMillis()
        val superviseDeferred = async(Dispatchers.Default) {
            engine.superviseTask(task.taskId, team)
        }

        withTimeout(5_000L) {
            enteredRetryBackoff.await()
            while (!engine.hasActiveInterruptibleWait("agent-02")) {
                delay(10L)
            }
        }

        val woke = engine.notifyAgentModelVerifiedAndReady(
            agentId = "agent-02",
            providerId = "prov-b",
            modelId = "fast-verified-model",
        )
        assertTrue(woke)

        val result = withTimeout(5_000L) { superviseDeferred.await() }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(PersistentTaskStatus.COMPLETED, result?.status)
        assertTrue("Expected immediate wake-up from 60s backoff, actual=${elapsedMs}ms", elapsedMs < 5_000L)
        assertEquals(listOf("slow-flaky-model", "fast-verified-model"), executedModels.toList())
    }

    @Test
    fun openAiSseParserIgnoresJsonNullContentAndToolFields() {
        // Reasoning / tool-call chunks frequently carry `"content": null` which org.json.optString
        // would otherwise stringify into literal `"null"` ("nullnullnull...").
        val reasoningNullChunk = """{"choices":[{"delta":{"content":null,"reasoning_content":"thinking"},"finish_reason":null}]}"""
        assertTrue(OpenAiCompatibleAdapter.parseSseDataPayload(reasoningNullChunk).isEmpty())

        val realContentChunk = """{"choices":[{"delta":{"content":"Hello world"},"finish_reason":null}]}"""
        val realChunks = OpenAiCompatibleAdapter.parseSseDataPayload(realContentChunk)
        assertEquals(1, realChunks.size)
        assertEquals("Hello world", realChunks[0].deltaText)
        assertFalse(realChunks[0].isFinished)
        assertNull(realChunks[0].finishReason)

        val toolWithNullFields = """{"choices":[{"delta":{"content":null,"tool_calls":[{"index":0,"id":null,"function":{"name":null,"arguments":"{\"path\":\"a.kt\"}"}}]},"finish_reason":null}]}"""
        val toolChunks = OpenAiCompatibleAdapter.parseSseDataPayload(toolWithNullFields)
        assertEquals(1, toolChunks.size)
        assertEquals("", toolChunks[0].deltaText)
        val delta = toolChunks[0].toolCallDelta
        assertNotNull(delta)
        assertNull(delta!!.id)
        assertNull(delta.name)
        assertEquals("{\"path\":\"a.kt\"}", delta.argumentsFragment)
    }

    @Test
    fun structuredErrorClassifierMapsHttp402ZeroCreditAndDailyPassToQuotaExhausted() {
        val http402 = StructuredErrorClassifier.classify(
            "OpenAI API HTTP 402: Your credit is zero. Top up to continue.",
        )
        assertEquals(ExecutionErrorCategory.QUOTA_EXHAUSTED, http402.category)
        assertFalse(http402.retryable)
        assertEquals(402, http402.httpStatusCode)

        val dailyPass = StructuredErrorClassifier.classify(
            "Activate Daily Pass to use this model",
        )
        assertEquals(ExecutionErrorCategory.QUOTA_EXHAUSTED, dailyPass.category)
        assertFalse(dailyPass.retryable)

        val insufficientBalance = StructuredErrorClassifier.classify(
            "Insufficient balance for this request",
        )
        assertEquals(ExecutionErrorCategory.QUOTA_EXHAUSTED, insufficientBalance.category)
        assertFalse(insufficientBalance.retryable)
    }

    @Test
    fun parallelReviewHttp402SwitchesProviderInsteadOfRecordingFalseRejection() = runBlocking {
        val ws = temp.newFolder("ws-parallel-402-failover")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-parallel-402-failover",
            projectName = "Parallel 402 Failover",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val reviewerModels = CopyOnWriteArrayList<Pair<String, String>>()

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val aid = request.agentId ?: request.agent.config.slot.id
                val prov = request.agent.config.providerId
                val model = request.agent.config.modelId
                if (aid == "agent-03") {
                    reviewerModels.add(prov to model)
                    return if (model == "openai-zero-credit") {
                        RuntimeExecutionResponse(
                            requestId = request.requestId,
                            providerId = prov,
                            modelId = model,
                            startedAtMs = 0L,
                            completedAtMs = 5L,
                            success = false,
                            outputText = "OpenAI API HTTP 402: Your credit is zero. Top up to continue.",
                            error = StructuredErrorClassifier.classify(
                                "OpenAI API HTTP 402: Your credit is zero. Top up to continue.",
                            ),
                        )
                    } else {
                        RuntimeExecutionResponse(
                            requestId = request.requestId,
                            providerId = prov,
                            modelId = model,
                            startedAtMs = 0L,
                            completedAtMs = 5L,
                            success = true,
                            outputText = "Verified all changes.\nREVIEW_APPROVED",
                            testEvidence = listOf(
                                com.jarves.mh.runtime.TestExecutionEvidence(
                                    command = "unit-test",
                                    startedAtMs = 0L,
                                    completedAtMs = 5L,
                                    exitCode = 0,
                                    stdout = "OK",
                                    stderr = "",
                                    outcome = com.jarves.mh.runtime.TestExecutionOutcome.TESTS_PASSED,
                                    summary = "All tests passed",
                                ),
                            ),
                        )
                    }
                }
                return RuntimeExecutionResponse(
                    requestId = request.requestId,
                    providerId = prov,
                    modelId = model,
                    startedAtMs = 0L,
                    completedAtMs = 5L,
                    success = true,
                    outputText = "Implemented parallel coding step cleanly.",
                )
            }

            override fun cancel(requestId: String): Boolean = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }

        val engine = AutonomousSupervisorEngine(
            taskStore = store,
            collabStore = collab,
            runtime = runtime,
            modelPoolProvider = {
                listOf(
                    ModelCandidate("prov-openai", "openai-zero-credit", setOf("review", "qa"), priority = 10),
                    ModelCandidate("prov-gemini", "gemini-fallback", setOf("review", "qa"), priority = 8),
                )
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 2, maxAgentReassignments = 0),
            delayFn = { ms -> delay(ms) },
        )

        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "prov-dev",
                modelId = "dev-healthy",
                capabilities = setOf("code"),
            ),
        )
        val reviewer = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-03",
                displayName = "Reviewer",
                role = "QA Reviewer",
                providerId = "prov-openai",
                modelId = "openai-zero-credit",
                capabilities = setOf("review", "qa"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Parallel 402 Failover Team",
            memberAgentIds = listOf(dev.agentId, reviewer.agentId),
            maxConcurrentAgents = 2,
            requireIndependentReview = false,
        )

        val task = TaskEntity(
            taskId = "T-PARALLEL-402-FAILOVER",
            projectId = project.projectId,
            title = "Parallel Review HTTP 402 Failover",
            description = "Verify HTTP 402 on a parallel review step fails over to healthy model instead of recording false CHANGES_REQUESTED",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(task)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-PAR-CODE-1",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Parallel coding step",
                description = "Code independent module",
                assignedAgentId = dev.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-PAR-REVIEW-1",
                taskId = task.taskId,
                sequenceNumber = 2,
                title = "Part 3 Review & QA",
                description = "Verify completed part in parallel",
                assignedAgentId = reviewer.agentId,
                status = StepStatus.READY,
                requiresReview = true,
            ),
        )

        val result = withTimeout(5_000L) { engine.superviseTask(task.taskId, team) }

        assertNotNull(result)
        assertEquals(PersistentTaskStatus.COMPLETED, result!!.status)
        assertEquals(
            listOf("prov-openai" to "openai-zero-credit", "prov-gemini" to "gemini-fallback"),
            reviewerModels.toList(),
        )
        val reviews = collab.listReviewsForTask(task.taskId)
        assertTrue(
            "HTTP 402 provider outage must not create false CHANGES_REQUESTED reviews, got=$reviews",
            reviews.none { it.outcome == com.jarves.mh.multiagent.collab.ReviewOutcome.CHANGES_REQUESTED },
        )
        val steps = store.listStepsForTask(task.taskId)
        assertTrue(
            "HTTP 402 provider outage must not spawn bogus Fix review feedback steps",
            steps.none { it.title.startsWith("Fix review feedback:", ignoreCase = true) },
        )
        val evidence = store.listVerificationEvidenceForTask(task.taskId)
        assertTrue(
            "HTTP 402 transport failure must not persist fake REVIEW_REJECTED verification evidence",
            evidence.none { it.evidenceType == "REVIEW" && it.reviewVerdict == "REVIEW_REJECTED" },
        )
    }

    @Test
    fun parallelReviewQuotaWaitWakesImmediatelyOnModelSwitchWithoutFalseRejection() = runBlocking {
        val ws = temp.newFolder("ws-parallel-quota-wake")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-parallel-quota-wake",
            projectName = "Parallel Quota Wake",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val reviewerEnteredWait = CompletableDeferred<Unit>()
        val reviewerModels = CopyOnWriteArrayList<Pair<String, String>>()

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val aid = request.agentId ?: request.agent.config.slot.id
                val prov = request.agent.config.providerId
                val model = request.agent.config.modelId
                if (aid == "agent-03") {
                    reviewerModels.add(prov to model)
                    return if (model == "openai-zero-credit") {
                        RuntimeExecutionResponse(
                            requestId = request.requestId,
                            providerId = prov,
                            modelId = model,
                            startedAtMs = 0L,
                            completedAtMs = 5L,
                            success = false,
                            outputText = "OpenAI API HTTP 402: Your credit is zero. Quota resets in 1h.",
                            error = ClassifiedError(
                                category = ExecutionErrorCategory.QUOTA_EXHAUSTED,
                                message = "OpenAI API HTTP 402: Your credit is zero. Quota resets in 1h.",
                                retryable = false,
                                retryAfterMs = 3_600_000L,
                                userExplanation = "Provider credits exhausted",
                                httpStatusCode = 402,
                            ),
                        )
                    } else {
                        RuntimeExecutionResponse(
                            requestId = request.requestId,
                            providerId = prov,
                            modelId = model,
                            startedAtMs = 0L,
                            completedAtMs = 5L,
                            success = true,
                            outputText = "Verified all changes.\nREVIEW_APPROVED",
                            testEvidence = listOf(
                                com.jarves.mh.runtime.TestExecutionEvidence(
                                    command = "unit-test",
                                    startedAtMs = 0L,
                                    completedAtMs = 5L,
                                    exitCode = 0,
                                    stdout = "OK",
                                    stderr = "",
                                    outcome = com.jarves.mh.runtime.TestExecutionOutcome.TESTS_PASSED,
                                    summary = "All tests passed",
                                ),
                            ),
                        )
                    }
                }
                return RuntimeExecutionResponse(
                    requestId = request.requestId,
                    providerId = prov,
                    modelId = model,
                    startedAtMs = 0L,
                    completedAtMs = 5L,
                    success = true,
                    outputText = "Implemented parallel coding step cleanly.",
                )
            }

            override fun cancel(requestId: String): Boolean = true
            override fun getProviderCapabilities(providerId: String) = RuntimeCapabilities(true, false, true, true)
        }

        val engine = AutonomousSupervisorEngine(
            taskStore = store,
            collabStore = collab,
            runtime = runtime,
            modelPoolProvider = {
                listOf(
                    ModelCandidate("prov-openai", "openai-zero-credit", setOf("review", "qa"), priority = 10),
                )
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 2, maxAgentReassignments = 0),
            onStepLifecycleUpdate = { upd ->
                if (upd.agentId == "agent-03" && upd.phase == "RECOVERING") {
                    reviewerEnteredWait.complete(Unit)
                }
            },
            delayFn = { ms -> delay(ms) },
        )

        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "prov-dev",
                modelId = "dev-healthy",
                capabilities = setOf("code"),
            ),
        )
        val reviewer = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-03",
                displayName = "Reviewer",
                role = "QA Reviewer",
                providerId = "prov-openai",
                modelId = "openai-zero-credit",
                capabilities = setOf("review", "qa"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Parallel Quota Wake Team",
            memberAgentIds = listOf(dev.agentId, reviewer.agentId),
            maxConcurrentAgents = 2,
            requireIndependentReview = false,
        )

        val task = TaskEntity(
            taskId = "T-PARALLEL-QUOTA-WAKE",
            projectId = project.projectId,
            title = "Parallel Review Quota Wait Wake",
            description = "Verify parallel WAIT_FOR_QUOTA_RESET wakes immediately on model switch",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(task)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-PAR-CODE-2",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Parallel coding step",
                description = "Code independent module",
                assignedAgentId = dev.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-PAR-REVIEW-2",
                taskId = task.taskId,
                sequenceNumber = 2,
                title = "Part 3 Review & QA",
                description = "Verify completed part in parallel",
                assignedAgentId = reviewer.agentId,
                status = StepStatus.READY,
                requiresReview = true,
            ),
        )

        val startMs = System.currentTimeMillis()
        val superviseDeferred = async(Dispatchers.Default) {
            engine.superviseTask(task.taskId, team)
        }

        withTimeout(5_000L) {
            reviewerEnteredWait.await()
            while (!engine.hasActiveInterruptibleWait("agent-03")) {
                delay(10L)
            }
        }

        // User switches reviewer to a healthy model and taps Save -> wakes immediately!
        val woke = engine.notifyAgentModelVerifiedAndReady(
            agentId = "agent-03",
            providerId = "prov-gemini",
            modelId = "gemini-verified",
        )
        assertTrue("Expected parallel WAIT_FOR_QUOTA_RESET to wake immediately", woke)

        val result = withTimeout(5_000L) { superviseDeferred.await() }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNotNull(result)
        assertEquals(PersistentTaskStatus.COMPLETED, result!!.status)
        assertTrue("Expected instant parallel wake-up (<5s), actual=${elapsedMs}ms", elapsedMs < 5_000L)
        assertEquals(
            listOf("prov-openai" to "openai-zero-credit", "prov-gemini" to "gemini-verified"),
            reviewerModels.toList(),
        )
        assertTrue(
            collab.listReviewsForTask(task.taskId).none {
                it.outcome == com.jarves.mh.multiagent.collab.ReviewOutcome.CHANGES_REQUESTED
            },
        )
        assertTrue(
            store.listStepsForTask(task.taskId).none {
                it.title.startsWith("Fix review feedback:", ignoreCase = true)
            },
        )
        assertTrue(
            store.listVerificationEvidenceForTask(task.taskId).none {
                it.evidenceType == "REVIEW" && it.reviewVerdict == "REVIEW_REJECTED"
            },
        )
        assertTrue(
            engine.recoveryEngine.auditTrail(task.taskId).any {
                it.decisionType == SupervisorDecisionType.TASK_RESUMED && it.result == "RESUMED_IMMEDIATELY"
            },
        )
    }
}

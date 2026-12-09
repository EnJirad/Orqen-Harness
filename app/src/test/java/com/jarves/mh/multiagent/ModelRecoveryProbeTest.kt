package com.jarves.mh.multiagent

import com.jarves.mh.multiagent.collab.AgentProfileEntity
import com.jarves.mh.multiagent.collab.InMemoryCollaborationStore
import com.jarves.mh.multiagent.engine.AIExecutionRuntime
import com.jarves.mh.multiagent.engine.ClassifiedError
import com.jarves.mh.multiagent.engine.ExecutionErrorCategory
import com.jarves.mh.multiagent.engine.RuntimeCapabilities
import com.jarves.mh.multiagent.engine.RuntimeExecutionRequest
import com.jarves.mh.multiagent.engine.RuntimeExecutionResponse
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentActivityState
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.HealthBannerTone
import com.jarves.mh.multiagent.model.ModelHealthStatusResolver
import com.jarves.mh.multiagent.model.ModelProbeDiagnosis
import com.jarves.mh.multiagent.model.ModelProbeRawResult
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.model.ModelVerificationTrigger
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
import com.jarves.mh.multiagent.supervisor.ModelConnectionState
import com.jarves.mh.multiagent.supervisor.ModelProbeExecutor
import com.jarves.mh.multiagent.supervisor.ModelRecoveryProbeConfig
import com.jarves.mh.multiagent.supervisor.ModelRecoveryProbeEngine
import com.jarves.mh.multiagent.supervisor.ProgressEventType
import com.jarves.mh.multiagent.supervisor.RecoveryLimitsConfig
import com.jarves.mh.multiagent.supervisor.SupervisorDecisionType
import com.jarves.mh.multiagent.supervisor.SupervisorOperationalStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ModelRecoveryProbeTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun testRole(type: AgentRoleType = AgentRoleType.SOFTWARE_ENGINEER): AgentRole = AgentRole(
        type = type,
        systemInstructions = "Test",
        responsibilities = listOf("Code"),
    )

    @Test
    fun resolveRetestDistinguishesAppReconnectFromGenuineModelErrors() {
        val networkErr = ClassifiedError(
            category = ExecutionErrorCategory.NETWORK_ERROR,
            retryable = true,
            message = "Socket reset",
            userExplanation = "Transient network error",
        )
        val (appRecovered, appClassified) = ModelSwitchVerification.resolveRetest(
            providerId = "prov-a",
            modelId = "gemini-3.8-flash",
            probeResult = ModelProbeRawResult(isSuccess = true, message = "200 OK", latencyMs = 42L),
            trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
            previousError = networkErr,
            resumedImmediately = true,
            checkedAtMs = 10_000L,
        )
        assertEquals(ModelVerificationPhase.READY, appRecovered.phase)
        assertTrue(appRecovered.isUsable)
        assertTrue(appRecovered.isGreenConnected)
        assertTrue(appRecovered.resumedImmediately)
        assertEquals(ModelProbeDiagnosis.APP_RECONNECT_RECOVERED, appRecovered.diagnosis)
        assertTrue(appRecovered.message.contains("42ms"))
        assertNull(appClassified)

        val (manualReady, _) = ModelSwitchVerification.resolveRetest(
            providerId = "prov-a",
            modelId = "gemini-3.8-flash",
            probeResult = ModelProbeRawResult(isSuccess = true, message = "OK", latencyMs = 15L),
            trigger = ModelVerificationTrigger.MANUAL_RETEST,
            previousError = null,
            resumedImmediately = true,
        )
        assertEquals(ModelProbeDiagnosis.RECONNECTED_USABLE, manualReady.diagnosis)

        val (quotaFail, quotaErr) = ModelSwitchVerification.resolveRetest(
            providerId = "prov-a",
            modelId = "gemini-3.8-flash",
            probeResult = ModelProbeRawResult(
                isSuccess = false,
                message = "Your credit is zero",
                httpStatusCode = 402,
            ),
            trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
        )
        assertEquals(ModelVerificationPhase.UNUSABLE, quotaFail.phase)
        assertFalse(quotaFail.isGreenConnected)
        assertEquals(ModelProbeDiagnosis.QUOTA_OR_RATE_LIMITED, quotaFail.diagnosis)
        assertEquals(ExecutionErrorCategory.QUOTA_EXHAUSTED, quotaErr?.category)

        val (authFail, authErr) = ModelSwitchVerification.resolveRetest(
            providerId = "prov-a",
            modelId = "gemini-3.8-flash",
            probeResult = ModelProbeRawResult(
                isSuccess = false,
                message = "Unauthorized sk-secret1234567890abcdef",
                httpStatusCode = 401,
            ),
            trigger = ModelVerificationTrigger.MANUAL_RETEST,
        )
        assertEquals(ModelProbeDiagnosis.AUTH_REQUIRED, authFail.diagnosis)
        assertEquals(ExecutionErrorCategory.AUTH_FAILURE, authErr?.category)
        assertFalse(authFail.message.contains("sk-secret1234567890abcdef"))

        val (invalidModelFail, _) = ModelSwitchVerification.resolveRetest(
            providerId = "prov-a",
            modelId = "nonexistent-model",
            probeResult = ModelProbeRawResult(isSuccess = false, message = "Model not found"),
            trigger = ModelVerificationTrigger.MANUAL_RETEST,
        )
        assertEquals(ModelProbeDiagnosis.INVALID_MODEL, invalidModelFail.diagnosis)

        val (unreachableFail, _) = ModelSwitchVerification.resolveRetest(
            providerId = "prov-a",
            modelId = "gemini-3.8-flash",
            probeResult = ModelProbeRawResult(isSuccess = false, message = "Unable to resolve host"),
            trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
        )
        assertEquals(ModelProbeDiagnosis.PROVIDER_UNREACHABLE, unreachableFail.diagnosis)
    }

    @Test
    fun healthStatusResolverReconcilesAgentAndTurnsBannerGreenWhenRecovered() {
        val devAgent = AgentState(
            config = AgentConfig(
                slot = AgentSlot.AGENT_2,
                name = "Dev",
                role = testRole(),
                providerId = "prov-dev",
                modelId = "model-dev",
            ),
            activityState = AgentActivityState(
                activity = ActivityType.ERROR,
                lastAction = "HTTP 503",
                errorDetail = "Service unavailable",
            ),
            lifecycleState = AgentLifecycleState.BLOCKED,
            isWorking = false,
            isPaused = true,
        )
        val qaAgent = AgentState(
            config = AgentConfig(
                slot = AgentSlot.AGENT_3,
                name = "QA",
                role = testRole(AgentRoleType.TESTER),
                providerId = "prov-qa",
                modelId = "model-qa",
            ),
            activityState = AgentActivityState(activity = ActivityType.WAITING),
        )

        val reconciledDev = ModelHealthStatusResolver.reconcileAgentAfterSuccessfulProbe(
            agent = devAgent,
            isThai = true,
        )
        assertFalse(reconciledDev.isPaused)
        assertEquals(AgentLifecycleState.IDLE, reconciledDev.lifecycleState)
        assertEquals(ActivityType.WAITING, reconciledDev.activityState.activity)
        assertNull(reconciledDev.activityState.errorDetail)
        assertTrue(reconciledDev.activityState.lastAction.contains("model-dev"))

        // When Dev is READY and QA has no error, banner turns GREEN and clears stale error banner.
        val greenSummary = ModelHealthStatusResolver.resolveTeamHealth(
            agents = listOf(reconciledDev, qaAgent),
            verificationStates = mapOf(
                AgentSlot.AGENT_2.id to ModelVerificationState(
                    phase = ModelVerificationPhase.READY,
                    modelId = "model-dev",
                    message = ModelSwitchVerification.MESSAGE_MODEL_RECONNECTED,
                    resumedImmediately = true,
                ),
            ),
            previousBannerError = "Dev had stale error",
            isThai = true,
        )
        assertEquals(HealthBannerTone.GREEN_HEALTHY, greenSummary.tone)
        assertTrue(greenSummary.shouldClearStaleErrorBanner)
        assertNull(greenSummary.detail)
        assertEquals(listOf(AgentSlot.AGENT_2.id), greenSummary.reconnectedAgentIds)
        assertTrue(greenSummary.failingAgentIds.isEmpty())

        // When QA is still failing, banner stays RED and lists ONLY QA (never Dev).
        val qaUnusable = ModelVerificationState(
            phase = ModelVerificationPhase.UNUSABLE,
            modelId = "model-qa",
            message = "HTTP 402 Quota exhausted",
        )
        val partialRedSummary = ModelHealthStatusResolver.resolveTeamHealth(
            agents = listOf(reconciledDev, qaAgent),
            verificationStates = mapOf(
                AgentSlot.AGENT_2.id to ModelVerificationState(phase = ModelVerificationPhase.READY, modelId = "model-dev"),
                AgentSlot.AGENT_3.id to qaUnusable,
            ),
            isThai = true,
        )
        assertEquals(HealthBannerTone.RED_ISSUE, partialRedSummary.tone)
        assertFalse(partialRedSummary.shouldClearStaleErrorBanner)
        assertEquals(listOf(AgentSlot.AGENT_3.id), partialRedSummary.failingAgentIds)
        assertTrue(partialRedSummary.detail.orEmpty().contains("QA"))
        assertFalse(partialRedSummary.detail.orEmpty().contains("Dev"))
    }

    @Test
    fun healthMonitorClearsStaleErrorsAndPeerAgentsOnRecovery() {
        val store = InMemoryOrqenTaskStore()
        val monitor = AgentHealthMonitor(store)
        val now = 10_000L

        monitor.recordEvent(
            AgentProgressEvent(
                taskId = "T-H",
                subtaskId = "S-1",
                agentId = "agent-02",
                executionId = "exec-1",
                eventType = ProgressEventType.FAILED,
                details = "HTTP 503 network glitch",
                providerId = "prov-shared",
                modelId = "shared-model",
                errorCategory = ExecutionErrorCategory.NETWORK_ERROR,
                timestampMs = now,
            ),
        )
        monitor.recordEvent(
            AgentProgressEvent(
                taskId = "T-H",
                subtaskId = "S-2",
                agentId = "agent-03",
                executionId = "exec-2",
                eventType = ProgressEventType.FAILED,
                details = "HTTP 429 rate limited",
                providerId = "prov-shared",
                modelId = "shared-model",
                errorCategory = ExecutionErrorCategory.RATE_LIMIT,
                retryAfterMs = 60_000L,
                timestampMs = now,
            ),
        )
        assertEquals(AgentHealthState.PROVIDER_ERROR, monitor.getHealth("agent-02")?.healthState)
        assertEquals(ModelConnectionState.DISCONNECTED, monitor.getHealth("agent-02")?.connectionState)
        assertEquals(AgentHealthState.RATE_LIMITED, monitor.getHealth("agent-03")?.healthState)

        // Marking agent-02's model recovered must also clear peer agent-03 sharing (prov-shared, shared-model).
        monitor.markModelRecovered("agent-02", "prov-shared", "shared-model", now + 1_000L)
        val h2 = monitor.getHealth("agent-02")!!
        val h3 = monitor.getHealth("agent-03")!!
        assertEquals(AgentHealthState.HEALTHY, h2.healthState)
        assertEquals(ModelConnectionState.CONNECTED, h2.connectionState)
        assertTrue(h2.recentProviderErrors.isEmpty())
        assertEquals(0, h2.consecutiveFailures)

        assertEquals(AgentHealthState.HEALTHY, h3.healthState)
        assertEquals(ModelConnectionState.CONNECTED, h3.connectionState)
        assertTrue(h3.recentProviderErrors.isEmpty())
        assertEquals(0L, h3.rateLimitedUntilMs)

        // Subsequent FAILED -> PROGRESS transition must clear recentProviderErrors & restore CONNECTED.
        monitor.recordEvent(
            AgentProgressEvent(
                taskId = "T-H",
                subtaskId = "S-1",
                agentId = "agent-02",
                executionId = "exec-3",
                eventType = ProgressEventType.FAILED,
                details = "Transient error",
                providerId = "prov-shared",
                modelId = "shared-model",
                errorCategory = ExecutionErrorCategory.NETWORK_ERROR,
                timestampMs = now + 2_000L,
            ),
        )
        monitor.recordEvent(
            AgentProgressEvent(
                taskId = "T-H",
                subtaskId = "S-1",
                agentId = "agent-02",
                executionId = "exec-4",
                eventType = ProgressEventType.PROGRESS,
                details = "Streaming code",
                providerId = "prov-shared",
                modelId = "shared-model",
                timestampMs = now + 3_000L,
            ),
        )
        val afterProg = monitor.getHealth("agent-02")!!
        assertEquals(AgentHealthState.BUSY, afterProg.healthState)
        assertEquals(ModelConnectionState.CONNECTED, afterProg.connectionState)
        assertTrue(afterProg.recentProviderErrors.isEmpty())
        assertEquals(0, afterProg.consecutiveFailures)
    }

    @Test
    fun probeEngineEnforcesBudgetThrottleDeduplicationAndTimeout() = runBlocking {
        val clock = AtomicLong(10_000L)
        val executorCalls = AtomicInteger(0)
        val probeStarted = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val failWithTimeout = AtomicBoolean(false)

        val engine = ModelRecoveryProbeEngine(
            probeExecutor = ModelProbeExecutor { _, modelId, _ ->
                executorCalls.incrementAndGet()
                probeStarted.complete(Unit)
                if (failWithTimeout.get()) {
                    delay(2_000L)
                } else {
                    gate.await()
                }
                ModelProbeRawResult(isSuccess = modelId == "healthy-model", message = "ok")
            },
            config = ModelRecoveryProbeConfig(
                autoProbeOnError = true,
                probeTimeoutMs = 500L,
                maxAutoProbesPerStep = 2,
                minAutoProbeIntervalMs = 5_000L,
                periodicWaitProbeIntervalMs = 30_000L,
            ),
            nowProvider = { clock.get() },
        )

        val err = ClassifiedError(
            category = ExecutionErrorCategory.NETWORK_ERROR,
            retryable = true,
            message = "socket closed",
            userExplanation = "network error",
        )

        // Concurrent probes for the same (agentId, providerId, modelId) coalesce into a single executor call.
        // Use UNDISPATCHED so p1 deterministically holds the in-flight slot and p2 joins it before gate release.
        val p1 = async(start = CoroutineStart.UNDISPATCHED) {
            engine.probeModel("agent-02", "prov-a", "healthy-model", ModelVerificationTrigger.ERROR_AUTO_RETEST, err, "S-1")
        }
        probeStarted.await()
        val p2 = async(start = CoroutineStart.UNDISPATCHED) {
            engine.probeModel("agent-02", "prov-a", "healthy-model", ModelVerificationTrigger.ERROR_AUTO_RETEST, err, "S-1")
        }
        gate.complete(Unit)
        val results = awaitAll(p1, p2)
        assertEquals(1, executorCalls.get())
        assertTrue(results.any { !it.deduplicated } && results.any { it.deduplicated })
        assertTrue(results.all { it.verificationState.isUsable })

        // Interval throttling blocks immediate second auto-probe, then allows once interval elapses.
        assertFalse(engine.shouldAutoProbeForError("S-1", "agent-02", "prov-a", "healthy-model", err, clock.get() + 1_000L))
        clock.addAndGet(6_000L)
        assertTrue(engine.shouldAutoProbeForError("S-1", "agent-02", "prov-a", "healthy-model", err, clock.get()))

        // Second auto-probe reaches maxAutoProbesPerStep = 2 -> future auto-probes blocked until step cleared.
        failWithTimeout.set(true)
        val timedOutOutcome = engine.probeModel("agent-02", "prov-a", "healthy-model", ModelVerificationTrigger.ERROR_AUTO_RETEST, err, "S-1")
        assertEquals(ModelVerificationPhase.UNUSABLE, timedOutOutcome.verificationState.phase)
        assertEquals(ModelProbeDiagnosis.PROVIDER_UNREACHABLE, timedOutOutcome.diagnosis)

        clock.addAndGet(10_000L)
        assertFalse(engine.shouldAutoProbeForError("S-1", "agent-02", "prov-a", "healthy-model", err, clock.get()))

        // Manual retest bypasses auto-probe step budget.
        failWithTimeout.set(false)
        engine.clearStepBudget("S-1")
        assertTrue(engine.shouldAutoProbeForError("S-1", "agent-02", "prov-a", "healthy-model", err, clock.get()))
    }

    @Test
    fun sequentialFailureTriggersAutoRetestAndResumesImmediatelyWhenModelIsUsable() = runBlocking {
        val ws = temp.newFolder("ws-seq-retest-pass")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-seq-retest",
            projectName = "Seq Retest",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val execCount = AtomicInteger(0)
        val probeCount = AtomicInteger(0)
        val lifecyclePhases = CopyOnWriteArrayList<String>()

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val n = execCount.incrementAndGet()
                return if (n == 1) {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "Idle stream stalled",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.IDLE_STREAM,
                            retryable = true,
                            retryAfterMs = 60_000L, // Would have waited 60s without auto-retest!
                            message = "Idle stream timeout",
                            userExplanation = "Model stream became idle",
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Step finished cleanly after reconnect.",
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
                listOf(ModelCandidate("prov-a", "gemini-dev", setOf("code"), priority = 10))
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 2),
            onStepLifecycleUpdate = { lifecyclePhases.add(it.phase) },
            delayFn = { ms -> delay(ms) },
            modelProbeExecutor = ModelProbeExecutor { providerId, modelId, _ ->
                probeCount.incrementAndGet()
                ModelProbeRawResult(
                    isSuccess = true,
                    message = "Connected to $providerId/$modelId",
                    latencyMs = 20L,
                    httpStatusCode = 200,
                )
            },
        )

        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "prov-a",
                modelId = "gemini-dev",
                capabilities = setOf("code"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Auto Retest Team",
            memberAgentIds = listOf(dev.agentId),
            requireIndependentReview = false,
        )
        val task = TaskEntity(
            taskId = "T-SEQ-RETEST",
            projectId = project.projectId,
            title = "Sequential Auto Retest",
            description = "Verify instant resume when retest passes",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(task)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-SEQ-1",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Implement feature",
                description = "Code step",
                assignedAgentId = dev.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )

        val startMs = System.currentTimeMillis()
        val result = withTimeout(5_000L) { engine.superviseTask(task.taskId, team) }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNotNull(result)
        assertEquals(PersistentTaskStatus.COMPLETED, result!!.status)
        assertTrue("Expected immediate continuation without 60s wait, actual=${elapsedMs}ms", elapsedMs < 5_000L)
        assertEquals(1, probeCount.get())
        assertEquals(2, execCount.get())
        assertTrue("MODEL_RECONNECTED" in lifecyclePhases)

        val audit = engine.recoveryEngine.auditTrail(task.taskId)
        assertTrue(audit.any { it.decisionType == SupervisorDecisionType.MODEL_RETEST_STARTED })
        assertTrue(audit.any { it.decisionType == SupervisorDecisionType.MODEL_RETEST_PASSED && it.result == "RESUMED_IMMEDIATELY" })

        val snap = engine.snapshotFor(task.taskId)!!
        assertEquals(HealthBannerTone.GREEN_HEALTHY, snap.healthBannerTone)
        assertEquals(ModelConnectionState.CONNECTED, snap.devConnectionState)
        assertEquals(ModelVerificationPhase.READY, engine.modelRecoveryProbeEngine.stateFor("agent-02").phase)
    }

    @Test
    fun sequentialFailureFailsOverWhenAutoRetestConfirmsModelBroken() = runBlocking {
        val ws = temp.newFolder("ws-seq-retest-fail")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-seq-failover",
            projectName = "Seq Failover",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val executedModels = CopyOnWriteArrayList<String>()
        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val model = request.agent.config.modelId
                executedModels.add(model)
                return if (model == "broken-model") {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = model,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "HTTP 402: Credit is zero",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.QUOTA_EXHAUSTED,
                            retryable = false,
                            httpStatusCode = 402,
                            message = "HTTP 402: Credit is zero",
                            userExplanation = "Quota exhausted",
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = model,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Completed on fallback model $model",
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
                listOf(
                    ModelCandidate("prov-a", "broken-model", setOf("code"), priority = 10),
                    ModelCandidate("prov-b", "healthy-fallback", setOf("code"), priority = 8),
                )
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 0),
            delayFn = { ms -> delay(ms) },
            modelProbeExecutor = ModelProbeExecutor { _, modelId, _ ->
                if (modelId == "broken-model") {
                    ModelProbeRawResult(isSuccess = false, message = "HTTP 402 Credit is zero", httpStatusCode = 402)
                } else {
                    ModelProbeRawResult(isSuccess = true, message = "OK", httpStatusCode = 200)
                }
            },
        )

        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "prov-a",
                modelId = "broken-model",
                capabilities = setOf("code"),
            ),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Failover Team",
            memberAgentIds = listOf(dev.agentId),
            requireIndependentReview = false,
        )
        val task = TaskEntity(
            taskId = "T-SEQ-FAILOVER",
            projectId = project.projectId,
            title = "Retest Fails Then Failover",
            description = "Verify failed probe triggers normal failover",
            completionCriteria = TaskCompletionCriteria(
                requireReviewerApproval = false,
                requireTestsPass = false,
                requireDeliverableVerification = false,
            ),
        )
        store.upsertTask(task)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-FO-1",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Implement feature",
                description = "Code step",
                assignedAgentId = dev.agentId,
                status = StepStatus.READY,
                requiresReview = false,
            ),
        )

        val result = withTimeout(5_000L) { engine.superviseTask(task.taskId, team) }
        assertEquals(PersistentTaskStatus.COMPLETED, result?.status)
        assertEquals(listOf("broken-model", "healthy-fallback"), executedModels.toList())
        val audit = engine.recoveryEngine.auditTrail(task.taskId)
        assertTrue(audit.any { it.decisionType == SupervisorDecisionType.MODEL_RETEST_FAILED })
        assertTrue(audit.any { it.decisionType == SupervisorDecisionType.PROVIDER_CHANGED })
    }

    @Test
    fun parallelBatchFailureAutoRetestsAndResumesImmediately() = runBlocking {
        val ws = temp.newFolder("ws-par-retest")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity(
            projectId = "proj-par-retest",
            projectName = "Parallel Retest",
            workspacePath = ws.absolutePath,
        )
        store.upsertProject(project)

        val devAttempts = AtomicInteger(0)
        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val aid = request.agentId ?: request.agent.config.slot.id
                if (aid == "agent-02" && devAttempts.incrementAndGet() == 1) {
                    return RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "Connection reset by peer",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.NETWORK_ERROR,
                            retryable = true,
                            retryAfterMs = 60_000L,
                            message = "Connection reset by peer",
                            userExplanation = "Network error",
                        ),
                    )
                }
                return RuntimeExecutionResponse(
                    requestId = request.requestId,
                    providerId = request.agent.config.providerId,
                    modelId = request.agent.config.modelId,
                    startedAtMs = 0L,
                    completedAtMs = 5L,
                    success = true,
                    outputText = "Parallel step done",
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
                    ModelCandidate("prov-a", "dev-model", setOf("code"), priority = 10),
                    ModelCandidate("prov-b", "spec-model", setOf("code"), priority = 10),
                )
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 2),
            delayFn = { ms -> delay(ms) },
            modelProbeExecutor = ModelProbeExecutor { _, _, _ ->
                ModelProbeRawResult(isSuccess = true, message = "Reconnected", latencyMs = 12L, httpStatusCode = 200)
            },
        )

        val dev = engine.registry.register(
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "prov-a",
                modelId = "dev-model",
                capabilities = setOf("code"),
            ),
        )
        val spec = engine.registry.register(
            AgentProfileEntity("agent-03", displayName = "Spec", role = "Specialist", providerId = "prov-b", modelId = "spec-model", capabilities = setOf("code")),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Parallel Retest Team",
            memberAgentIds = listOf(dev.agentId, spec.agentId),
            maxConcurrentAgents = 2,
            requireIndependentReview = false,
        )
        val task = TaskEntity(
            taskId = "T-PAR-RETEST",
            projectId = project.projectId,
            title = "Parallel Auto Retest",
            description = "Verify parallel worker auto-retest resumes immediately",
            completionCriteria = TaskCompletionCriteria(false, false, false),
        )
        store.upsertTask(task)
        store.upsertStep(TaskStepEntity("S-P1", task.taskId, 1, "Part A", "Work A", dev.agentId, status = StepStatus.READY))
        store.upsertStep(TaskStepEntity("S-P2", task.taskId, 2, "Part B", "Work B", spec.agentId, status = StepStatus.READY))

        val startMs = System.currentTimeMillis()
        val result = withTimeout(5_000L) { engine.superviseTask(task.taskId, team) }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(PersistentTaskStatus.COMPLETED, result?.status)
        assertTrue("Expected parallel instant resume (<5s), actual=${elapsedMs}ms", elapsedMs < 5_000L)
        assertTrue(engine.recoveryEngine.auditTrail(task.taskId).any { it.decisionType == SupervisorDecisionType.MODEL_RETEST_PASSED })
        assertEquals(HealthBannerTone.GREEN_HEALTHY, engine.snapshotFor(task.taskId)?.healthBannerTone)
    }

    @Test
    fun periodicWaitProbeWakesQuotaWaitEarlyWhenModelRecovers() = runBlocking {
        val ws = temp.newFolder("ws-periodic-wake")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity("proj-periodic", "Periodic Wake", ws.absolutePath)
        store.upsertProject(project)

        val clock = AtomicLong(1_000L)
        val modelHealthy = AtomicBoolean(false)
        val execCount = AtomicInteger(0)
        val probeCount = AtomicInteger(0)

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                val n = execCount.incrementAndGet()
                return if (n == 1) {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "Quota reached; resets in 1h",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.QUOTA_EXHAUSTED,
                            retryable = false,
                            retryAfterMs = 3_600_000L,
                            message = "Quota reached; resets in 1h",
                            userExplanation = "Quota exhausted",
                            httpStatusCode = 402,
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Recovered and finished via periodic probe",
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
                listOf(ModelCandidate("prov-a", "quota-model", setOf("code"), priority = 10))
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 0),
            delayFn = {
                // Advance synthetic clock by 5s per wait slice and delay minimally in wall-clock time
                clock.addAndGet(5_000L)
                delay(15L)
            },
            nowProvider = { clock.get() },
            modelProbeConfig = ModelRecoveryProbeConfig(
                autoProbeOnError = true,
                periodicWaitProbeIntervalMs = 10_000L,
                minAutoProbeIntervalMs = 0L,
            ),
            modelProbeExecutor = ModelProbeExecutor { _, _, _ ->
                val p = probeCount.incrementAndGet()
                // First probe (auto on error) + second probe (periodic) fail; third probe succeeds!
                if (p >= 3 || modelHealthy.get()) {
                    modelHealthy.set(true)
                    ModelProbeRawResult(isSuccess = true, message = "Model recovered", httpStatusCode = 200)
                } else {
                    ModelProbeRawResult(isSuccess = false, message = "Quota reached", httpStatusCode = 402)
                }
            },
        )

        val dev = engine.registry.register(
            AgentProfileEntity("agent-02", displayName = "Dev", role = "Developer", providerId = "prov-a", modelId = "quota-model", capabilities = setOf("code")),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Periodic Probe Team",
            memberAgentIds = listOf(dev.agentId),
            requireIndependentReview = false,
        )
        val task = TaskEntity(
            taskId = "T-PERIODIC-PROBE",
            projectId = project.projectId,
            title = "Periodic Wait Probe",
            description = "Wake from 1h wait when periodic probe succeeds",
            completionCriteria = TaskCompletionCriteria(false, false, false),
        )
        store.upsertTask(task)
        store.upsertStep(TaskStepEntity("S-PER-1", task.taskId, 1, "Implement", "Work", dev.agentId, status = StepStatus.READY))

        val startMs = System.currentTimeMillis()
        val result = withTimeout(5_000L) { engine.superviseTask(task.taskId, team) }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(PersistentTaskStatus.COMPLETED, result?.status)
        assertTrue("Expected periodic probe wake (<5s), actual=${elapsedMs}ms", elapsedMs < 5_000L)
        assertTrue(probeCount.get() >= 3)
        assertTrue(engine.recoveryEngine.auditTrail(task.taskId).any { it.decisionType == SupervisorDecisionType.MODEL_RETEST_PASSED })
        assertEquals(HealthBannerTone.GREEN_HEALTHY, engine.snapshotFor(task.taskId)?.healthBannerTone)
    }

    @Test
    fun manualRetestWakesWaitingLoopAndUnblocksBlockedTaskWithGreenStatus() = runBlocking {
        val ws = temp.newFolder("ws-manual-retest")
        val store = InMemoryOrqenTaskStore()
        val collab = InMemoryCollaborationStore()
        val project = ProjectEntity("proj-manual", "Manual Retest", ws.absolutePath)
        store.upsertProject(project)

        val enteredWait = CompletableDeferred<Unit>()
        val allowProbePass = AtomicBoolean(false)

        val runtime = object : AIExecutionRuntime {
            override suspend fun execute(
                request: RuntimeExecutionRequest,
                onProgress: suspend (String) -> Unit,
            ): RuntimeExecutionResponse {
                return if (!allowProbePass.get()) {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = false,
                        outputText = "Quota reached; resets in 1h",
                        error = ClassifiedError(
                            category = ExecutionErrorCategory.QUOTA_EXHAUSTED,
                            retryable = false,
                            retryAfterMs = 3_600_000L,
                            message = "Quota reached; resets in 1h",
                            userExplanation = "Quota exhausted",
                            httpStatusCode = 402,
                        ),
                    )
                } else {
                    RuntimeExecutionResponse(
                        requestId = request.requestId,
                        providerId = request.agent.config.providerId,
                        modelId = request.agent.config.modelId,
                        startedAtMs = 0L,
                        completedAtMs = 5L,
                        success = true,
                        outputText = "Finished immediately after manual retest",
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
                listOf(ModelCandidate("prov-a", "manual-model", setOf("code"), priority = 10))
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 0),
            onStepLifecycleUpdate = { upd ->
                if (upd.phase == "RECOVERING" && upd.detail.contains("รอโควต้า")) {
                    enteredWait.complete(Unit)
                }
            },
            delayFn = { ms -> delay(ms) },
            modelProbeConfig = ModelRecoveryProbeConfig(
                autoProbeOnError = false, // Let task enter WAIT_FOR_QUOTA_RESET cleanly for manual retest
                periodicWaitProbeIntervalMs = 0L,
            ),
            modelProbeExecutor = ModelProbeExecutor { _, _, _ ->
                if (allowProbePass.get()) {
                    ModelProbeRawResult(isSuccess = true, message = "Model usable", latencyMs = 9L, httpStatusCode = 200)
                } else {
                    ModelProbeRawResult(isSuccess = false, message = "Still failing", httpStatusCode = 402)
                }
            },
        )

        val dev = engine.registry.register(
            AgentProfileEntity("agent-02", displayName = "Dev", role = "Developer", providerId = "prov-a", modelId = "manual-model", capabilities = setOf("code")),
        )
        val team = engine.teamManager.createTeam(
            projectId = project.projectId,
            teamName = "Manual Retest Team",
            memberAgentIds = listOf(dev.agentId),
            requireIndependentReview = false,
        )
        val task = TaskEntity(
            taskId = "T-MANUAL-RETEST",
            projectId = project.projectId,
            title = "Manual Retest Wake",
            description = "Wake waiting task immediately on manual retest",
            completionCriteria = TaskCompletionCriteria(false, false, false),
        )
        store.upsertTask(task)
        store.upsertStep(TaskStepEntity("S-MAN-1", task.taskId, 1, "Implement", "Work", dev.agentId, status = StepStatus.READY))

        val superviseDeferred = async(Dispatchers.Default) {
            engine.superviseTask(task.taskId, team)
        }
        withTimeout(5_000L) {
            enteredWait.await()
            while (!engine.hasActiveInterruptibleWait("agent-02")) {
                delay(10L)
            }
        }

        // 1. Manual retest while still failing keeps issue state RED.
        val failOutcome = engine.retestAgentModelAndResumeNow("agent-02", taskId = task.taskId, stepId = "S-MAN-1")
        assertFalse(failOutcome.verificationState.isUsable)
        assertEquals(HealthBannerTone.RED_ISSUE, engine.snapshotFor(task.taskId)?.healthBannerTone)

        // 2. Model becomes usable -> manual retest wakes sleeping wait immediately & turns status GREEN.
        allowProbePass.set(true)
        val passOutcome = engine.retestAgentModelAndResumeNow("agent-02", taskId = task.taskId, stepId = "S-MAN-1")
        assertTrue(passOutcome.verificationState.isUsable)
        assertTrue(passOutcome.resumedWorkImmediately)
        assertTrue(passOutcome.wokeSleepingWait)
        assertEquals(HealthBannerTone.GREEN_HEALTHY, engine.snapshotFor(task.taskId)?.healthBannerTone)

        val result = withTimeout(5_000L) { superviseDeferred.await() }
        assertEquals(PersistentTaskStatus.COMPLETED, result?.status)

        // 3. Also verify manual retest unblocks a recoverable BLOCKED task/step.
        val blockedTask = TaskEntity(
            taskId = "T-BLOCKED-RETEST",
            projectId = project.projectId,
            title = "Blocked Task",
            description = "Unblock on manual retest",
            status = PersistentTaskStatus.BLOCKED,
            lastError = "Transient upstream outage",
        )
        store.upsertTask(blockedTask)
        store.upsertStep(
            TaskStepEntity(
                stepId = "S-BLK-1",
                taskId = blockedTask.taskId,
                sequenceNumber = 1,
                title = "Blocked step",
                description = "Work",
                assignedAgentId = dev.agentId,
                status = StepStatus.BLOCKED,
                retryCount = 2,
            ),
        )
        val unblockOutcome = engine.retestAgentModelAndResumeNow("agent-02", taskId = blockedTask.taskId, stepId = "S-BLK-1")
        assertTrue(unblockOutcome.verificationState.isUsable)
        val refreshedTask = store.getTask(blockedTask.taskId)!!
        val refreshedStep = store.getStep("S-BLK-1")!!
        assertEquals(PersistentTaskStatus.RECOVERING, refreshedTask.status)
        assertNull(refreshedTask.lastError)
        assertEquals(StepStatus.READY, refreshedStep.status)
        assertEquals(0, refreshedStep.retryCount)
    }
}

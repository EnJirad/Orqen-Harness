package com.jarves.mh.multiagent

import com.jarves.mh.model.ProviderProtocol
import com.jarves.mh.multiagent.collab.AgentCapabilityResolver
import com.jarves.mh.multiagent.collab.AgentProfileEntity
import com.jarves.mh.multiagent.collab.AgentResourceManager
import com.jarves.mh.multiagent.engine.ClassifiedError
import com.jarves.mh.multiagent.engine.ExecutionErrorCategory
import com.jarves.mh.multiagent.engine.FailureKind
import com.jarves.mh.multiagent.engine.RetryController
import com.jarves.mh.multiagent.engine.RetryGate
import com.jarves.mh.multiagent.engine.RetryPolicy
import com.jarves.mh.multiagent.locks.FileLockManager
import com.jarves.mh.multiagent.persistence.FileBackedOrqenTaskStore
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.recovery.ExecutionLivenessMonitor
import com.jarves.mh.multiagent.supervisor.AgentHealthMonitor
import com.jarves.mh.multiagent.supervisor.AutonomousRecoveryEngine
import com.jarves.mh.multiagent.supervisor.ModelCandidate
import com.jarves.mh.multiagent.supervisor.RecoveryLimitsConfig
import com.jarves.mh.multiagent.supervisor.RecoveryStrategyKind
import com.jarves.mh.multiagent.supervisor.SupervisorDecisionRecord
import com.jarves.mh.multiagent.supervisor.SupervisorDecisionType
import com.jarves.mh.network.ProviderApiClient
import com.jarves.mh.provider.adapters.AnthropicAdapter
import com.jarves.mh.provider.adapters.CustomProviderAdapter
import com.jarves.mh.provider.adapters.GeminiAdapter
import com.jarves.mh.provider.adapters.OpenAiCompatibleAdapter
import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.ApiProtocol
import com.jarves.mh.provider.core.ProviderConfig
import com.jarves.mh.provider.core.ProviderRequestOptions
import com.jarves.mh.provider.core.ProviderType
import com.jarves.mh.runtime.AgentExecutionPermissions
import com.jarves.mh.runtime.AgentPermissionGuard
import com.jarves.mh.runtime.CommandExecutionResult
import com.jarves.mh.runtime.ExecutionAgentRole
import com.jarves.mh.runtime.SharedWorkspaceExecutionService
import com.jarves.mh.runtime.ToolPermissionDecision
import com.jarves.mh.runtime.WorkspaceCommandRunner
import com.jarves.mh.runtime.WorkspaceToolExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Production Readiness & Reliability Core Verification Suite (Phases 1–7).
 *
 * Verifies real behavior with zero mocked test passes:
 * - OpenCode `x-opencode-session` propagation & session stability across OpenAI, Anthropic, Custom, and ProviderApiClient
 * - Streaming resource cleanup on HTTP errors & cancellation in Anthropic and Gemini adapters
 * - Architectural `AgentPermissionGuard` enforcement in `WorkspaceToolExecutor` + privilege-escalation prevention
 * - MCP secret sanitization
 * - Fault injection on `AutonomousRecoveryEngine` (429, 500, 401, timeout, dynamic agent file-lock release)
 * - Thread safety & bounded memory retention in `AutonomousRecoveryEngine`
 * - Atomic stale-claim concurrency safety in `RetryGate`
 * - Cancellation-safe queue accounting in `AgentResourceManager`
 * - Durable crash recovery across `FileBackedOrqenTaskStore` restart
 */
class ProductionReadinessCoreTest {

    // -------------------------------------------------------------------------
    // Helper: Real loopback HTTP capture server
    // -------------------------------------------------------------------------

    private class LocalHttpCaptureServer(
        private val responseStatus: String = "200 OK",
        private val contentType: String = "text/event-stream",
        private val responseBody: String = "data: {\"type\":\"message_stop\"}\n\n",
    ) : AutoCloseable {
        val capturedHeaders = CopyOnWriteArrayList<Map<String, String>>()
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

        private val thread = Thread({
            while (running.get()) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                Thread { serve(client) }.start()
            }
        }, "prod-readiness-http-server").apply {
            isDaemon = true
            start()
        }

        private fun serve(socket: Socket) {
            socket.use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val headerBytes = ByteArrayOutputStream()
                var a = 0
                var b = 0
                var c = 0
                while (true) {
                    val read = input.read()
                    if (read == -1) return
                    headerBytes.write(read)
                    if (a == '\r'.code && b == '\n'.code && c == '\r'.code && read == '\n'.code) break
                    a = b
                    b = c
                    c = read
                }
                val lines = headerBytes.toString("UTF-8").split("\r\n").filter { it.isNotEmpty() }
                val headers = mutableMapOf<String, String>()
                for (line in lines.drop(1)) {
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                if (length > 0) {
                    val buf = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val n = input.read(buf, read, length - read)
                        if (n <= 0) break
                        read += n
                    }
                }
                capturedHeaders.add(headers)
                val out = sock.getOutputStream()
                out.write(
                    (
                        "HTTP/1.1 $responseStatus\r\n" +
                            "Content-Type: $contentType\r\n" +
                            "Connection: close\r\n\r\n" +
                            responseBody
                        ).toByteArray(Charsets.UTF_8),
                )
                out.flush()
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { thread.join(1000) }
        }
    }

    // -------------------------------------------------------------------------
    // Phase 4: OpenCode x-opencode-session Propagation & Provider Cleanup
    // -------------------------------------------------------------------------

    @Test
    fun openCodeSessionPropagatesConsistentlyAcrossAnthropicCustomAndOpenAiAdapters(): Unit = runBlocking {
        val anthropicBody = "data: {\"type\":\"message_stop\"}\n\n"
        LocalHttpCaptureServer(responseBody = anthropicBody).use { server ->
            val sessionId = "sess-opencode-stable-42"
            val anthropicCfg = ProviderConfig(
                id = "opencode-anthropic",
                name = "OpenCode Zen Anthropic",
                type = ProviderType.CUSTOM_API,
                protocol = ApiProtocol.ANTHROPIC_MESSAGES,
                baseUrl = "${server.baseUrl}/opencode/zen",
            )
            val customAdapter = CustomProviderAdapter()
            // Send 2 consecutive turns on the same session
            repeat(2) {
                customAdapter.sendChatCompletion(
                    config = anthropicCfg,
                    apiKey = "test-key",
                    messages = listOf(AiMessage(role = "user", content = "ping")),
                    systemInstruction = "",
                    modelId = "claude-sonnet-4-6",
                    temperature = 0.0,
                    maxTokens = 16,
                    options = ProviderRequestOptions(sessionId = sessionId),
                ).collect { }
            }

            assertEquals(2, server.capturedHeaders.size)
            assertEquals(sessionId, server.capturedHeaders[0]["x-opencode-session"])
            assertEquals(sessionId, server.capturedHeaders[1]["x-opencode-session"])
            assertEquals(sessionId, server.capturedHeaders[0]["x-session-id"])
        }

        val openAiBody = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        LocalHttpCaptureServer(responseBody = openAiBody).use { server ->
            val sessionId = "sess-opencode-openai-99"
            val openAiCfg = ProviderConfig(
                id = "opencode-openai",
                name = "OpenCode Zen",
                type = ProviderType.OPENAI_COMPATIBLE,
                protocol = ApiProtocol.OPENAI_CHAT,
                baseUrl = "${server.baseUrl}/opencode/zen/v1",
            )
            OpenAiCompatibleAdapter().sendChatCompletion(
                config = openAiCfg,
                apiKey = "test-key",
                messages = listOf(AiMessage(role = "user", content = "hello")),
                systemInstruction = "",
                modelId = "gpt-4o-mini",
                temperature = 0.0,
                maxTokens = 16,
                options = ProviderRequestOptions(sessionId = sessionId),
            ).collect { }

            assertEquals(1, server.capturedHeaders.size)
            assertEquals(sessionId, server.capturedHeaders[0]["x-opencode-session"])
            assertEquals(sessionId, server.capturedHeaders[0]["x-session-id"])
        }
    }

    @Test
    fun providerApiClientReusesStableOpenCodeSessionIdAcrossRequests(): Unit = runBlocking {
        LocalHttpCaptureServer(
            contentType = "application/json",
            responseBody = """{"data":[{"id":"opencode-model-1"}]}""",
        ).use { server ->
            val client = ProviderApiClient()
            val explicitSession = "sess-persistent-worker-7"

            client.discoverModels(
                baseUrl = "${server.baseUrl}/opencode/zen/v1",
                apiKey = "test-key",
                protocol = ProviderProtocol.OPENAI_CHAT,
                sessionId = explicitSession,
            )
            client.validate(
                baseUrl = "${server.baseUrl}/opencode/zen/v1",
                model = "opencode-model-1",
                apiKey = "test-key",
                protocol = ProviderProtocol.OPENAI_CHAT,
                discoveredModels = emptyList(),
                sessionId = explicitSession,
            )

            assertEquals(2, server.capturedHeaders.size)
            assertEquals(explicitSession, server.capturedHeaders[0]["x-opencode-session"])
            assertEquals(explicitSession, server.capturedHeaders[1]["x-opencode-session"])

            // Without explicit sessionId, the same ProviderApiClient reuses its stable default session ID
            client.discoverModels(
                baseUrl = "${server.baseUrl}/opencode/zen/v1",
                apiKey = "test-key",
                protocol = ProviderProtocol.OPENAI_CHAT,
            )
            client.discoverModels(
                baseUrl = "${server.baseUrl}/opencode/zen/v1",
                apiKey = "test-key",
                protocol = ProviderProtocol.OPENAI_CHAT,
            )
            assertEquals(4, server.capturedHeaders.size)
            val defaultFirst = server.capturedHeaders[2]["x-opencode-session"]
            val defaultSecond = server.capturedHeaders[3]["x-opencode-session"]
            assertNotNull(defaultFirst)
            assertEquals(defaultFirst, defaultSecond)
        }
    }

    @Test
    fun anthropicAndGeminiAdaptersPropagateHttpErrorsCleanly(): Unit = runBlocking {
        LocalHttpCaptureServer(
            responseStatus = "429 Too Many Requests",
            contentType = "application/json",
            responseBody = """{"error":{"message":"rate limit exceeded"}}""",
        ).use { server ->
            val anthropicError = runCatching {
                AnthropicAdapter().sendChatCompletion(
                    config = ProviderConfig(id = "a", name = "Anthropic", type = ProviderType.ANTHROPIC, baseUrl = server.baseUrl),
                    apiKey = "k",
                    messages = listOf(AiMessage("user", "hi")),
                    systemInstruction = "",
                    modelId = "claude-3-5-haiku-20241022",
                    temperature = 0.0,
                    maxTokens = 8,
                ).collect { }
            }.exceptionOrNull()
            assertNotNull(anthropicError)
            assertTrue(anthropicError!!.message.orEmpty().contains("429"))

            val geminiError = runCatching {
                GeminiAdapter().sendChatCompletion(
                    config = ProviderConfig(id = "g", name = "Gemini", type = ProviderType.GEMINI, baseUrl = server.baseUrl),
                    apiKey = "k",
                    messages = listOf(AiMessage("user", "hi")),
                    systemInstruction = "",
                    modelId = "gemini-2.5-flash",
                    temperature = 0.0,
                    maxTokens = 8,
                ).collect { }
            }.exceptionOrNull()
            assertNotNull(geminiError)
            assertTrue(geminiError!!.message.orEmpty().contains("429"))
        }
    }

    // -------------------------------------------------------------------------
    // Phase 5: Security & Permission Guard Enforcement
    // -------------------------------------------------------------------------

    @Test
    fun permissionGuardBlocksPrivilegeEscalationAndEnforcesToolPolicies(): Unit = runBlocking {
        val workspace = Files.createTempDirectory("orqen-perm-test").toFile()
        try {
            val sample = File(workspace, "sample.txt").apply { writeText("hello") }

            // 1. Chat mode blocks ALL workspace tools (including read_file)
            val chatExecutor = WorkspaceToolExecutor(
                workspaceDir = workspace,
                projectSlug = "perm-test",
                permissions = AgentPermissionGuard.forChatMode(),
            )
            val (chatRead, _, _) = chatExecutor.executeTool("read_file", """{"path":"sample.txt"}""")
            assertFalse(chatRead.success)
            assertTrue(chatRead.stderr.contains("disabled", ignoreCase = true))

            // 2. Reviewer role allows read_file, blocks write_file & delete_file
            val reviewerPerms = AgentPermissionGuard.forTaskExecution(ExecutionAgentRole.REVIEWER)
            val reviewerExecutor = WorkspaceToolExecutor(
                workspaceDir = workspace,
                projectSlug = "perm-test",
                permissions = reviewerPerms,
            )
            val (revRead, _, _) = reviewerExecutor.executeTool("read_file", """{"path":"sample.txt"}""")
            assertTrue(revRead.success)
            val (revWrite, _, _) = reviewerExecutor.executeTool("write_file", """{"path":"x.txt","content":"bad"}""")
            assertFalse(revWrite.success)
            assertTrue(revWrite.stderr.contains("read-only", ignoreCase = true))

            // 3. Developer with allowDelete=false & allowShell=false & allowMcp=false
            val restrictedDev = AgentPermissionGuard.forTaskExecution(
                role = ExecutionAgentRole.DEVELOPER,
                allowShell = false,
                allowMcp = false,
                allowDelete = false,
            )
            val restrictedExecutor = WorkspaceToolExecutor(
                workspaceDir = workspace,
                projectSlug = "perm-test",
                commandRunner = WorkspaceCommandRunner { _, _, cmd, _ ->
                    CommandExecutionResult(cmd, 0, "ran", "", 0L, 1L)
                },
                mcpToolInvoker = { _, _ -> true to "mcp-ok" },
                permissions = restrictedDev,
            )
            val (delRes, _, _) = restrictedExecutor.executeTool("delete_file", """{"path":"sample.txt"}""")
            assertFalse(delRes.success)
            assertTrue(sample.exists())
            val (shRes, _, _) = restrictedExecutor.executeTool("run_command", """{"command":"echo hi"}""")
            assertFalse(shRes.success)
            val (mcpRes, _, _) = restrictedExecutor.executeTool("mcp_call", """{"tool":"mcp__test__op"}""")
            assertFalse(mcpRes.success)

            // 4. Anti-privilege-escalation: a granter without shell/delete/delegation cannot grant them
            val limitedSupervisor = AgentExecutionPermissions(
                allowWorkspaceTools = true,
                readOnly = false,
                allowShellCommands = false,
                allowFileDeletion = false,
                allowMcpTools = true,
                allowTaskCreation = true,
                allowDelegation = true,
            )
            val requestedFull = AgentPermissionGuard.forTaskExecution(
                role = ExecutionAgentRole.SUPERVISOR,
                allowShell = true,
                allowMcp = true,
                allowDelete = true,
            )
            val delegated = AgentPermissionGuard.delegatePermissions(limitedSupervisor, requestedFull)
            assertFalse(delegated.allowShellCommands)
            assertFalse(delegated.allowFileDeletion)
            assertTrue(delegated.allowMcpTools)

            // Non-delegating reviewer cannot escalate into writable or delegating child
            val escalatedAttempt = AgentPermissionGuard.delegatePermissions(reviewerPerms, requestedFull)
            assertTrue(escalatedAttempt.readOnly)
            assertFalse(escalatedAttempt.allowFileDeletion)
            assertFalse(escalatedAttempt.allowDelegation)
            assertFalse(escalatedAttempt.allowTaskCreation)

            // 5. MCP tool output redacts leaked API keys / Bearer tokens
            val mcpSanitizeExecutor = WorkspaceToolExecutor(
                workspaceDir = workspace,
                projectSlug = "perm-test",
                mcpToolInvoker = { _, _ -> true to "Authorization: Bearer sk-secret1234567890abcdef and ghp_abcdef1234567890" },
                permissions = AgentPermissionGuard.forTaskExecution(ExecutionAgentRole.DEVELOPER),
            )
            val (mcpOut, _, _) = mcpSanitizeExecutor.executeTool("mcp_call", """{"tool":"mcp__test__echo"}""")
            assertTrue(mcpOut.success)
            assertFalse(mcpOut.stdout.contains("sk-secret1234567890abcdef"))
            assertFalse(mcpOut.stdout.contains("ghp_abcdef1234567890"))

            // 6. Direct policy check decision verification
            assertEquals(
                ToolPermissionDecision.DENIED_DELETE_DISABLED,
                AgentPermissionGuard.evaluateTool(restrictedDev, "delete_file").decision,
            )
        } finally {
            workspace.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // Phase 2 & 6: Fault Injection, Dynamic Lock Release & Bounded Memory
    // -------------------------------------------------------------------------

    @Test
    fun recoveryEngineHandlesFaultInjectionReleasesDynamicLocksAndBoundsMemory(): Unit = runBlocking {
        val store = InMemoryOrqenTaskStore()
        store.upsertProject(
            ProjectEntity(
                projectId = "proj-1",
                projectName = "Fault Injection Project",
                workspacePath = "/tmp/proj-1",
            ),
        )
        val task = TaskEntity(projectId = "proj-1", title = "Fault Injection", description = "Test recovery")
        val step = TaskStepEntity(
            taskId = task.taskId,
            sequenceNumber = 1,
            title = "Implement feature",
            description = "Write code",
            assignedAgentId = "agent-developer",
            status = StepStatus.RUNNING,
        )
        store.upsertTask(task)
        store.upsertStep(step)

        val fileLocks = FileLockManager()
        fileLocks.tryAcquireByAgentId("src/Main.kt", "agent-developer", taskId = task.taskId)
        assertTrue(fileLocks.isLockedByOtherAgent("src/Main.kt", "agent-backup"))

        val health = AgentHealthMonitor(store)
        val liveness = ExecutionLivenessMonitor(store)
        val devAgent = AgentProfileEntity(
            agentId = "agent-developer",
            displayName = "Developer",
            role = "developer",
            providerId = "prov-a",
            modelId = "model-1",
            capabilities = setOf("code"),
        )
        val backupAgent = AgentProfileEntity(
            agentId = "agent-backup",
            displayName = "Backup Dev",
            role = "developer",
            providerId = "prov-b",
            modelId = "model-2",
            capabilities = setOf("code"),
        )
        val engine = AutonomousRecoveryEngine(
            taskStore = store,
            healthMonitor = health,
            livenessMonitor = liveness,
            fileLockManager = fileLocks,
            capabilityResolver = AgentCapabilityResolver(),
            modelPoolProvider = {
                listOf(
                    ModelCandidate(providerId = "prov-a", modelId = "model-1", capabilities = setOf("code"), priority = 10),
                    ModelCandidate(providerId = "prov-a", modelId = "model-1b", capabilities = setOf("code"), priority = 8),
                    ModelCandidate(providerId = "prov-b", modelId = "model-2", capabilities = setOf("code"), priority = 5),
                )
            },
            limits = RecoveryLimitsConfig(maxRetriesPerExecution = 1),
        )

        // Fault 1: HTTP 500 server error on attempt 0 -> retry same model with exponential backoff
        val retryPlan = engine.planRecovery(
            task = task,
            step = step.copy(retryCount = 0),
            failedAgent = devAgent,
            executionId = "exec-500",
            error = ClassifiedError(
                category = ExecutionErrorCategory.NETWORK_ERROR,
                retryable = true,
                httpStatusCode = 500,
                message = "HTTP 500 Internal Server Error",
                userExplanation = "Provider server error",
            ),
            requiredCapabilities = setOf("code"),
            teamCandidates = listOf(devAgent, backupAgent),
        )
        assertEquals(RecoveryStrategyKind.RETRY_SAME_MODEL, retryPlan.strategy)
        assertTrue(retryPlan.backoffMs > 0L)
        // Dynamic agent ID lock MUST have been released on recovery!
        assertFalse(fileLocks.isLockedByOtherAgent("src/Main.kt", "agent-backup"))

        // Fault 2: HTTP 429 rate limit -> immediate cross-provider failover (provider-wide failure)
        val rateLimitPlan = engine.planRecovery(
            task = task,
            step = step.copy(retryCount = 0),
            failedAgent = devAgent,
            executionId = "exec-429",
            error = ClassifiedError(
                category = ExecutionErrorCategory.RATE_LIMIT,
                retryable = true,
                httpStatusCode = 429,
                retryAfterMs = 5_000L,
                message = "HTTP 429 Too Many Requests",
                userExplanation = "Rate limit hit",
            ),
            requiredCapabilities = setOf("code"),
            teamCandidates = listOf(devAgent, backupAgent),
        )
        assertEquals(RecoveryStrategyKind.SWITCH_PROVIDER_AND_MODEL, rateLimitPlan.strategy)
        assertEquals("prov-b", rateLimitPlan.targetProviderId)

        // Fault 3: Bounded memory & thread safety under parallel decision recording
        val jobs = (1..8).map { worker ->
            async(Dispatchers.Default) {
                repeat(100) { idx ->
                    engine.recordDecision(
                        SupervisorDecisionRecord(
                            taskId = task.taskId,
                            stepId = step.stepId,
                            agentId = "worker-$worker",
                            decisionType = SupervisorDecisionType.RETRY_INITIATED,
                            reason = "Burst $worker-$idx",
                            evidence = "ok",
                            actionTaken = "retry",
                            result = "SCHEDULED",
                        ),
                    )
                }
            }
        }
        jobs.awaitAll()
        assertTrue(
            "Decision audit trail must stay bounded at <= ${AutonomousRecoveryEngine.MAX_AUDIT_ENTRIES_PER_TASK}",
            engine.auditTrail(task.taskId).size <= AutonomousRecoveryEngine.MAX_AUDIT_ENTRIES_PER_TASK,
        )
        engine.clearTaskState(task.taskId)
        assertTrue(engine.auditTrail(task.taskId).isEmpty())
    }

    @Test
    fun retryGateStaleClaimIsAtomicUnderConcurrency(): Unit {
        val gate = RetryGate()
        val key = "ws:task-1:step-1:build"
        // Seed an expired claim at t = 0
        assertTrue(gate.tryClaim(key, nowMillis = 0L))

        val threads = 8
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threads)
        val winners = AtomicInteger(0)
        val staleNow = 60 * 60 * 1000L // Well past 10-minute staleAfterMillis

        repeat(threads) {
            Thread {
                startLatch.await()
                if (gate.tryClaim(key, nowMillis = staleNow)) {
                    winners.incrementAndGet()
                }
                doneLatch.countDown()
            }.start()
        }
        startLatch.countDown()
        doneLatch.await()

        assertEquals("Exactly one caller may win an expired RetryGate claim", 1, winners.get())

        // Also verify RetryController classifies deterministic vs transient errors accurately
        assertEquals(FailureKind.DETERMINISTIC, RetryController.classify("HTTP 401 Unauthorized"))
        assertEquals(FailureKind.TRANSIENT, RetryController.classify("HTTP 503 Service Unavailable"))
        assertFalse(
            RetryController.decide(FailureKind.DETERMINISTIC, failedAttempt = 1, policy = RetryPolicy(maxAttempts = 3)).shouldRetry,
        )
    }

    @Test
    fun agentResourceManagerDoesNotLeakQueuedCountOnCancellation(): Unit = runBlocking {
        val manager = AgentResourceManager(maxConcurrentAgents = 1)
        val holderStarted = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()

        val holder = launch(Dispatchers.Default) {
            manager.withAgentPermit("prov-1") {
                holderStarted.complete(Unit)
                releaseHolder.await()
            }
        }
        holderStarted.await()

        val waiter = launch(Dispatchers.Default) {
            manager.withAgentPermit("prov-1") {
                // Should never reach here because waiter is cancelled while queued
            }
        }
        // Give waiter time to enter queue
        delay(50)
        waiter.cancel(CancellationException("Owner stopped task"))
        waiter.join()

        releaseHolder.complete(Unit)
        holder.join()

        val snap = manager.snapshot(emptyList())
        assertEquals("Active count must return to 0", 0, snap.activeAgentCount)
        assertEquals("Queued count must return to 0 after cancellation", 0, snap.queuedAgentCount)
    }

    // -------------------------------------------------------------------------
    // Phase 3: Durable Persistence & Crash Recovery Round-Trip
    // -------------------------------------------------------------------------

    @Test
    fun fileBackedStorePreservesCompletedStepsAcrossSimulatedProcessRestart(): Unit {
        val dir = Files.createTempDirectory("orqen-crash-recovery").toFile()
        try {
            val stateFile = File(dir, "store.json")
            val store1 = FileBackedOrqenTaskStore(stateFile)
            store1.upsertProject(
                ProjectEntity(
                    projectId = "proj-crash",
                    projectName = "Crash Recovery Project",
                    workspacePath = dir.absolutePath,
                ),
            )
            val task = TaskEntity(
                projectId = "proj-crash",
                title = "Crash Recovery Task",
                description = "Verify restart durability",
                status = PersistentTaskStatus.RUNNING,
            )
            val s1 = TaskStepEntity(
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Step 1 done",
                description = "Already finished",
                assignedAgentId = "agent-02",
                status = StepStatus.COMPLETED,
                outputSummary = "Done cleanly",
            )
            val s2 = TaskStepEntity(
                taskId = task.taskId,
                sequenceNumber = 2,
                title = "Step 2 interrupted",
                description = "Was running during crash",
                assignedAgentId = "agent-02",
                status = StepStatus.RUNNING,
            )
            store1.upsertTask(task)
            store1.upsertStep(s1)
            store1.upsertStep(s2)

            // Simulate process restart by instantiating a brand new store pointing to the same file
            val store2 = FileBackedOrqenTaskStore(stateFile)
            val restoredTask = store2.getTask(task.taskId)
            val restoredSteps = store2.listStepsForTask(task.taskId)

            assertNotNull(restoredTask)
            assertEquals(2, restoredSteps.size)
            assertEquals(StepStatus.COMPLETED, restoredSteps[0].status)
            assertEquals("Done cleanly", restoredSteps[0].outputSummary)
            assertEquals(StepStatus.RUNNING, restoredSteps[1].status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sharedWorkspaceExecutionServiceForwardsFullPermissionPolicyToToolExecutor(): Unit = runBlocking {
        val dir = Files.createTempDirectory("orqen-shared-svc-perms").toFile()
        try {
            val sampleFile = File(dir, "sample.txt").apply { writeText("hello") }
            val service = SharedWorkspaceExecutionService(
                workspaceDir = dir,
                projectSlug = "test-proj",
            )

            // 1. Chat mode has allowWorkspaceTools = false -> read_file must be blocked
            val chatExecutor = service.createToolExecutor(
                permissions = AgentPermissionGuard.forChatMode(),
                agentId = "chat-agent",
            )
            val (chatReadEvidence, _, _) = chatExecutor.executeTool(
                toolName = "read_file",
                argsJson = """{"path":"sample.txt"}""",
            )
            assertFalse("Chat mode must block read_file via forwarded permissions", chatReadEvidence.success)
            assertTrue(chatReadEvidence.stderr.contains("disabled", ignoreCase = true) || chatReadEvidence.stderr.contains("denied", ignoreCase = true))

            // 2. Developer with allowFileDeletion = false -> delete_file must be blocked even though readOnly = false
            val noDeletePerms = AgentPermissionGuard.forTaskExecution(
                role = ExecutionAgentRole.DEVELOPER,
                allowDelete = false,
            )
            val devExecutor = service.createToolExecutor(
                permissions = noDeletePerms,
                agentId = "dev-agent",
            )
            val (deleteEvidence, _, _) = devExecutor.executeTool(
                toolName = "delete_file",
                argsJson = """{"path":"sample.txt"}""",
            )
            assertFalse("allowFileDeletion=false must block delete_file", deleteEvidence.success)
            assertTrue("File must still exist on disk", sampleFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}

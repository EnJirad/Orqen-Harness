package com.jarves.mh.runtime

import android.content.Context
import com.jarves.mh.model.AgentKind
import com.jarves.mh.multiagent.engine.ClassifiedError
import com.jarves.mh.multiagent.engine.RequestExecutionPolicy
import com.jarves.mh.multiagent.engine.StructuredErrorClassifier
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.ModelHealthStatusResolver
import com.jarves.mh.multiagent.model.ModelProbeRawResult
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.model.ModelVerificationTrigger
import com.jarves.mh.multiagent.supervisor.ModelProbeExecutor
import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.ConnectionTestResult
import com.jarves.mh.provider.core.ProviderConfig
import com.jarves.mh.provider.core.ProviderType
import com.jarves.mh.provider.manager.ProviderManager
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

data class TeamAgentExecutionResult(
    val responseText: String,
    val writtenFiles: List<String> = emptyList(),
    val isError: Boolean = false,
    val isRecoverable: Boolean = false,
    val classifiedError: ClassifiedError? = null,
    val exitCode: Int? = null,
    val toolEvidence: List<ToolExecutionEvidence> = emptyList(),
    val testEvidence: List<TestExecutionEvidence> = emptyList(),
    val buildEvidence: List<BuildVerificationEvidence> = emptyList(),
    val nativeConversationId: String? = null,
    /** Token-budget compactions performed inside this step's tool loop. */
    val compactions: Int = 0,
    /** Tool results replaced by a structured reference instead of being re-sent. */
    val deduplicatedToolResults: Int = 0,
    /** Per-request context/token analytics for every model call in this step. */
    val contextMetrics: List<com.jarves.mh.context.ContextRequestMetrics> = emptyList(),
)

/**
 * Executes a REAL AI turn for an AI Team agent inside the team project's isolated workspace folder
 * (/team_workspaces/<projectId>).
 *
 * - For Antigravity providers: spawns the real `agy` CLI in PRoot with that agent's isolated HOME
 *   (falling back to default /root if the agent hasn't linked a separate account yet).
 * - For API providers (OpenAI, Anthropic, Gemini, DeepSeek, OpenRouter, Custom): streams a real
 *   completion via ProviderManager and writes any generated file blocks directly into the workspace.
 */
class TeamAgentRunner(
    private val context: Context,
    private val installer: RuntimeInstaller,
    private val providerManager: ProviderManager,
    private val defaultPolicy: RequestExecutionPolicy = RequestExecutionPolicy(),
    private val skillManager: com.jarves.mh.skills.SkillManager? = null,
    private val runRemote: (suspend (File, String?, String, Set<String>, suspend (String) -> Unit) -> OffloadResult)? = null,
) {
    private data class CachedTurnEntry(
        val result: TeamAgentExecutionResult,
        val cachedAtMs: Long,
    )

    private val localResponseCache = com.jarves.mh.multiagent.runtime.ByteBoundedLruCache<String, CachedTurnEntry>(
        maxBytes = 2L * 1024L * 1024L,
        ttlMs = 10L * 60_000L,
        sizeOf = { key, entry ->
            (key.length.toLong() + entry.result.responseText.length.toLong()) * 2L + 128L
        },
    )

    private val activeProcesses = java.util.concurrent.ConcurrentHashMap<String, Process>()

    /**
     * Central context engine for every API-backed agent request.
     *
     * The durable store lets a task resume after process death with the same objective, decisions,
     * constraints, errors and verification evidence instead of a blank context.
     */
    private val contextStateStore: com.jarves.mh.context.ContextStateStore? by lazy {
        runCatching {
            com.jarves.mh.context.FileContextStateStore(File(context.filesDir, "orqen/context"))
        }.getOrNull()
    }

    val contextManager: com.jarves.mh.context.AgentContextManager by lazy {
        com.jarves.mh.context.AgentContextManager(stateStore = contextStateStore)
    }

    /** Per-request token/context analytics for this process. */
    fun contextAnalytics(): com.jarves.mh.context.ContextAnalyticsSnapshot = contextManager.snapshot()

    /** Clears in-memory context sessions; durable task state remains on disk for resume. */
    fun resetContextSessions() = contextManager.reset()

    fun clearResponseCache() {
        localResponseCache.clear()
    }

    // ---------------------------------------------------------------------------------------------
    // Instant model-switch verification (Owner requirement)
    // ---------------------------------------------------------------------------------------------

    private val verificationStates = java.util.concurrent.ConcurrentHashMap<String, ModelVerificationState>()
    private val verificationJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val verificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Snapshot of the last model-switch verification for one agent slot. */
    fun verificationState(slotId: String): ModelVerificationState =
        verificationStates[slotId] ?: ModelVerificationState()

    fun resetVerificationState() {
        verificationJobs.values.forEach { it.cancel() }
        verificationJobs.clear()
        verificationStates.clear()
    }

    /**
     * Verifies the freshly selected provider/model for [agent] and, when it is usable, un-pauses the
     * agent immediately so the very next turn runs on the new model without waiting for a quota reset.
     *
     * Cancels any older in-flight verification for the same slot so rapid model switches never race.
     * Runs in the background (never blocks the caller) and publishes progress through [onState].
     */
    fun verifyAndResume(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        isAntigravitySignedIn: ((AgentSlot) -> Boolean)? = null,
        onState: (ModelVerificationState) -> Unit = {},
        onVerifiedUsable: ((AgentState) -> Unit)? = null,
    ) {
        val slotId = agent.config.slot.id
        val modelId = ModelSwitchVerification.modelLabel(agent.config)
        val checking = ModelSwitchVerification.checking(modelId)
        verificationJobs.remove(slotId)?.cancel()
        verificationStates[slotId] = checking
        onState(checking)

        val job = verificationScope.launch {
            val outcome = runCatching {
                val probe = probeModel(agent, providerConfig, isAntigravitySignedIn)
                if (!probe.first) {
                    ModelSwitchVerification.resolve(modelId, probeSucceeded = false, probeMessage = probe.second)
                } else {
                    val resumed = resumeAgent(agent)
                    onVerifiedUsable?.invoke(resumed)
                    ModelSwitchVerification.resolve(modelId, probeSucceeded = true, probeMessage = probe.second)
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                ModelSwitchVerification.resolve(
                    modelId = modelId,
                    probeSucceeded = false,
                    probeMessage = err.message ?: "Verification failed",
                )
            }
            verificationStates[slotId] = outcome
            onState(outcome)
        }
        verificationJobs[slotId] = job
    }

    private data class ProbedModel(val atMs: Long, val result: ModelProbeRawResult)

    private val probeCache = java.util.concurrent.ConcurrentHashMap<String, ProbedModel>()
    private val probeInFlight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<ModelProbeRawResult>>()

    /** Short TTL: recovery must not spam the provider with identical probes for the same model. */
    private val probeTtlMs = 20_000L

    fun clearProbeCache() {
        probeCache.clear()
    }

    /**
     * Runs a bounded live probe for [agent] and returns a [ModelProbeRawResult] with latency,
     * HTTP status code, and error detail for [ModelRecoveryProbeEngine].
     *
     * Identical concurrent probes for the same agent/model are coalesced and a successful or failed
     * result is reused for [probeTtlMs]. Recovery used to launch a fresh network round trip for
     * every supervisor tick, which multiplied requests during a single outage without ever
     * producing new information.
     */
    suspend fun probeModelForRecovery(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        isAntigravitySignedIn: ((AgentSlot) -> Boolean)? = null,
        timeoutMs: Long = 15_000L,
    ): ModelProbeRawResult {
        val key = "${agent.config.slot.id}|${providerConfig?.id.orEmpty()}|${agent.config.providerId}|${agent.config.modelId}"
        probeCache[key]?.let { cached ->
            if (System.currentTimeMillis() - cached.atMs < probeTtlMs) return cached.result
        }
        val fresh = kotlinx.coroutines.CompletableDeferred<ModelProbeRawResult>()
        val existing = probeInFlight.putIfAbsent(key, fresh)
        if (existing != null) return existing.await()
        return try {
            val result = probeModelForRecoveryDirect(agent, providerConfig, isAntigravitySignedIn, timeoutMs)
            probeCache[key] = ProbedModel(System.currentTimeMillis(), result)
            fresh.complete(result)
            result
        } catch (err: Throwable) {
            fresh.completeExceptionally(err)
            throw err
        } finally {
            probeInFlight.remove(key, fresh)
        }
    }

    private suspend fun probeModelForRecoveryDirect(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        isAntigravitySignedIn: ((AgentSlot) -> Boolean)? = null,
        timeoutMs: Long = 15_000L,
    ): ModelProbeRawResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        try {
            withTimeout(timeoutMs.coerceAtLeast(100L)) {
                val isAntigravity = agent.config.providerId == "preset-antigravity" ||
                    providerConfig?.type == ProviderType.ANTIGRAVITY
                if (isAntigravity) {
                    if (!installer.isAgentInstalled(AgentKind.ANTIGRAVITY)) {
                        return@withTimeout ModelProbeRawResult(
                            isSuccess = false,
                            message = "Antigravity CLI is not installed",
                            latencyMs = System.currentTimeMillis() - startedAt,
                        )
                    }
                    val signedIn = isAntigravitySignedIn?.invoke(agent.config.slot) ?: run {
                        val authCheck = runCatching {
                            providerManager.testConnection(
                                configId = agent.config.providerId.ifBlank { "preset-antigravity" },
                                modelIdOverride = agent.config.modelId.takeIf { it.isNotBlank() },
                            )
                        }.getOrNull()
                        authCheck?.isSuccess ?: true
                    }
                    val latency = System.currentTimeMillis() - startedAt
                    return@withTimeout if (signedIn) {
                        ModelProbeRawResult(
                            isSuccess = true,
                            message = "CLI ready",
                            latencyMs = latency,
                            httpStatusCode = 200,
                        )
                    } else {
                        ModelProbeRawResult(
                            isSuccess = false,
                            message = "Antigravity account is not signed in",
                            latencyMs = latency,
                            httpStatusCode = 401,
                        )
                    }
                }
                val configId = agent.config.providerId.trim()
                if (configId.isBlank()) {
                    return@withTimeout ModelProbeRawResult(
                        isSuccess = false,
                        message = "No provider selected",
                        latencyMs = System.currentTimeMillis() - startedAt,
                    )
                }
                val selectedModel = agent.config.modelId.trim().takeIf { it.isNotEmpty() }
                val result: ConnectionTestResult = providerManager.testConnection(
                    configId = configId,
                    modelIdOverride = selectedModel,
                )
                ModelProbeRawResult(
                    isSuccess = result.isSuccess,
                    message = result.message,
                    latencyMs = if (result.latencyMs > 0L) result.latencyMs else (System.currentTimeMillis() - startedAt),
                    httpStatusCode = result.httpStatusCode.takeIf { it > 0 },
                    errorDetail = result.errorDetail,
                )
            }
        } catch (_: TimeoutCancellationException) {
            ModelProbeRawResult(
                isSuccess = false,
                message = "Model probe timed out after ${timeoutMs}ms",
                latencyMs = System.currentTimeMillis() - startedAt,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            ModelProbeRawResult(
                isSuccess = false,
                message = err.message ?: "Connection test failed",
                latencyMs = System.currentTimeMillis() - startedAt,
            )
        }
    }

    /**
     * Retests [agent]'s current (or switched) model with full recovery diagnostics and, when
     * usable, reconciles [AgentState] to healthy/ready and resumes immediately.
     */
    fun retestAndResume(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        trigger: ModelVerificationTrigger = ModelVerificationTrigger.MANUAL_RETEST,
        previousError: ClassifiedError? = null,
        isAntigravitySignedIn: ((AgentSlot) -> Boolean)? = null,
        onState: (ModelVerificationState) -> Unit = {},
        onVerifiedUsable: ((AgentState, ModelVerificationState) -> Unit)? = null,
    ) {
        val slotId = agent.config.slot.id
        val providerId = agent.config.providerId.trim()
        val modelId = ModelSwitchVerification.modelLabel(agent.config)
        val checking = ModelSwitchVerification.checkingRetest(
            providerId = providerId,
            modelId = modelId,
            trigger = trigger,
        )
        verificationJobs.remove(slotId)?.cancel()
        verificationStates[slotId] = checking
        onState(checking)

        val job = verificationScope.launch {
            val (resolvedState, resumedAgent) = runCatching {
                val raw = probeModelForRecovery(agent, providerConfig, isAntigravitySignedIn)
                val (resolved, _) = ModelSwitchVerification.resolveRetest(
                    providerId = providerId,
                    modelId = modelId,
                    probeResult = raw,
                    trigger = trigger,
                    previousError = previousError,
                    resumedImmediately = raw.isSuccess,
                )
                if (resolved.isUsable) {
                    val reconciled = ModelHealthStatusResolver.reconcileAgentAfterSuccessfulProbe(
                        agent = resumeAgent(agent),
                        modelLabel = modelId,
                    )
                    resolved to reconciled
                } else {
                    resolved to null
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                val (failedState, _) = ModelSwitchVerification.resolveRetest(
                    providerId = providerId,
                    modelId = modelId,
                    probeResult = ModelProbeRawResult(
                        isSuccess = false,
                        message = err.message ?: "Verification failed",
                    ),
                    trigger = trigger,
                    previousError = previousError,
                    resumedImmediately = false,
                )
                failedState to null
            }
            verificationStates[slotId] = resolvedState
            if (resumedAgent != null) {
                onVerifiedUsable?.invoke(resumedAgent, resolvedState)
            }
            onState(resolvedState)
        }
        verificationJobs[slotId] = job
    }

    /**
     * Bridges [TeamAgentRunner.probeModelForRecovery] into [AutonomousSupervisorEngine] so
     * error-triggered and periodic supervisor probes run real connection/CLI checks.
     */
    fun asModelProbeExecutor(
        agentResolver: (String) -> AgentState?,
        providerConfigResolver: (String) -> ProviderConfig?,
        isAntigravitySignedIn: ((AgentSlot) -> Boolean)? = null,
    ): ModelProbeExecutor = ModelProbeExecutor { providerId, modelId, agentId ->
        val slot = agentId?.let { AgentSlot.fromId(it) } ?: AgentSlot.AGENT_1
        val baseAgent = agentId?.let(agentResolver)
            ?: AgentState(
                config = com.jarves.mh.multiagent.model.AgentConfig(
                    slot = slot,
                    name = slot.defaultName,
                    role = com.jarves.mh.multiagent.model.AgentRole(
                        type = com.jarves.mh.multiagent.model.AgentRoleType.SOFTWARE_ENGINEER,
                        systemInstructions = "",
                        responsibilities = emptyList(),
                    ),
                    providerId = providerId,
                    modelId = modelId,
                ),
            )
        val probeAgent = baseAgent.copy(
            config = baseAgent.config.copy(
                providerId = providerId.ifBlank { baseAgent.config.providerId },
                modelId = modelId.ifBlank { baseAgent.config.modelId },
            ),
        )
        val cfg = providerConfigResolver(probeAgent.config.providerId)
        probeModelForRecovery(
            agent = probeAgent,
            providerConfig = cfg,
            isAntigravitySignedIn = isAntigravitySignedIn,
        )
    }

    /**
     * Cheap single-token probe targeting the agent's exact selected [AgentConfig.modelId].
     * Antigravity CLI agents verify CLI installation + Google OAuth sign-in; API providers run a
     * real lightweight completion against the exact selected model.
     */
    private suspend fun probeModel(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        isAntigravitySignedIn: ((AgentSlot) -> Boolean)? = null,
    ): Pair<Boolean, String> {
        val isAntigravity = agent.config.providerId == "preset-antigravity" ||
            providerConfig?.type == ProviderType.ANTIGRAVITY
        if (isAntigravity) {
            if (!installer.isAgentInstalled(AgentKind.ANTIGRAVITY)) {
                return false to "Antigravity CLI is not installed"
            }
            val signedIn = isAntigravitySignedIn?.invoke(agent.config.slot) ?: run {
                val authCheck = runCatching {
                    providerManager.testConnection(
                        configId = agent.config.providerId.ifBlank { "preset-antigravity" },
                        modelIdOverride = agent.config.modelId.takeIf { it.isNotBlank() },
                    )
                }.getOrNull()
                authCheck?.isSuccess ?: true
            }
            return if (signedIn) {
                true to "CLI ready"
            } else {
                false to "Antigravity account is not signed in"
            }
        }
        val configId = agent.config.providerId
        if (configId.isBlank()) return false to "No provider selected"
        val selectedModel = agent.config.modelId.trim().takeIf { it.isNotEmpty() }
        val result: ConnectionTestResult = runCatching {
            providerManager.testConnection(configId = configId, modelIdOverride = selectedModel)
        }.getOrElse {
            return false to (it.message ?: "Connection test failed")
        }
        return result.isSuccess to result.message
    }

    /**
     * Un-pauses the agent so its next turn starts on the newly selected model immediately.
     * [AgentState] nests pause state in [AgentActivityState] + [AgentLifecycleState].
     */
    private fun resumeAgent(agent: AgentState): AgentState {
        localResponseCache.clear()
        val updated = agent.copy(
            lifecycleState = AgentLifecycleState.IDLE,
            isWorking = false,
            isPaused = false,
            activityState = agent.activityState.copy(
                activity = ActivityType.WAITING,
                lastAction = "Model switched — ready to run",
                startedAtElapsedMs = 0L,
                errorDetail = null,
            ),
        )
        onAgentResumed?.invoke(updated)
        return updated
    }

    /** Host hook so the ViewModel can persist the resumed agent state. */
    var onAgentResumed: ((AgentState) -> Unit)? = null

    fun cacheBytes(): Long = localResponseCache.currentBytes()

    fun trimCacheToBytes(targetBytes: Long): Int = localResponseCache.trimToBytes(targetBytes)

    fun activeProcessCount(): Int {
        reapDeadProcesses()
        return activeProcesses.size
    }

    fun reapDeadProcesses(): Int {
        var reaped = 0
        val it = activeProcesses.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (!e.value.isAlive) {
                it.remove()
                reaped++
            }
        }
        return reaped
    }

    fun cancelRequest(requestId: String): Boolean {
        val proc = activeProcesses.remove(requestId) ?: return false
        ProcessLifecycleManager.shared.terminateAndConfirm(
            executionId = requestId,
            process = proc,
            reasonStatus = ManagedProcessStatus.CANCELLED,
        )
        return true
    }

    /**
     * Non-blocking request cancellation safe to call from the UI / Main Thread.
     * Immediately removes the request from [activeProcesses] and terminates the underlying OS
     * process asynchronously via [ProcessLifecycleManager.terminateAsync] so the UI never freezes.
     */
    fun cancelRequestAsync(requestId: String): Boolean {
        val cleanId = requestId.trim()
        if (cleanId.isBlank()) return false
        val proc = activeProcesses.remove(cleanId)
        val hasManaged = proc != null || ProcessLifecycleManager.shared.getRecord(cleanId)?.let {
            it.status == ManagedProcessStatus.RUNNING || it.status == ManagedProcessStatus.TERMINATING
        } == true
        if (!hasManaged) return false
        ProcessLifecycleManager.shared.terminateAsync(
            executionId = cleanId,
            process = proc,
            reasonStatus = ManagedProcessStatus.CANCELLED,
            terminationReason = "Cancelled by user",
        )
        return true
    }

    /**
     * Non-blocking cancellation of every active managed subprocess belonging to [taskId].
     */
    fun cancelTaskProcessesAsync(taskId: String, reason: String = "Task stopped by owner"): Int {
        val cleanTaskId = taskId.trim()
        if (cleanTaskId.isBlank()) return 0
        val matchingIds = ProcessLifecycleManager.shared.listActiveExecutions()
            .filter { it.taskId == cleanTaskId }
            .map { it.executionId }
        matchingIds.forEach { activeProcesses.remove(it) }
        return ProcessLifecycleManager.shared.terminateAllForTaskAsync(
            taskId = cleanTaskId,
            reasonStatus = ManagedProcessStatus.CANCELLED,
            terminationReason = reason,
        )
    }

    /**
     * Non-blocking cancellation of all currently tracked active requests in this runner.
     */
    fun cancelAllActiveRequestsAsync(reason: String = "Stopped by user"): Int {
        val keys = activeProcesses.keys.toList()
        var cancelled = 0
        keys.forEach { reqId ->
            val proc = activeProcesses.remove(reqId) ?: return@forEach
            ProcessLifecycleManager.shared.terminateAsync(
                executionId = reqId,
                process = proc,
                reasonStatus = ManagedProcessStatus.CANCELLED,
                terminationReason = reason,
            )
            cancelled++
        }
        return cancelled
    }

    /**
     * Ensures the host workspace directory is a real, readable, writable directory inside app storage
     * (self-healing legacy empty/root paths like File("") -> "/" that cause PRoot EACCES / Permission denied)
     * and returns a sanitized guest slug valid for RuntimeInstaller.process().
     */
    private fun resolveSafeWorkspace(
        requestedDir: File,
        requestedSlug: String,
        projectId: String? = null,
    ): Pair<File, String> {
        val canonical = com.jarves.mh.multiagent.workspace.CanonicalWorkspaceResolver.resolveSafeHostWorkspace(
            appFilesDir = context.filesDir,
            requestedDir = requestedDir,
            projectId = projectId,
            projectSlug = requestedSlug,
        )
        runCatching {
            canonical.hostDir.setReadable(true, false)
            canonical.hostDir.setWritable(true, true)
            canonical.hostDir.setExecutable(true, false)
        }
        return canonical.hostDir to canonical.guestSlug
    }

    suspend fun executeTurn(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        workspaceDir: File,
        projectSlug: String,
        prompt: String,
        useIsolatedAgyHome: Boolean,
        enableCache: Boolean = true,
        allowSkipPermissions: Boolean = false,
        imageFiles: List<File> = emptyList(),
        knownAgyModels: List<String> = emptyList(),
        taskId: String? = null,
        stepId: String? = null,
        enableWorkspaceTools: Boolean = true,
        readOnlyTools: Boolean = false,
        requestId: String? = null,
        agentId: String? = null,
        nativeConversationId: String? = null,
        fileLockManager: com.jarves.mh.multiagent.locks.FileLockManager? = null,
        mcpToolInvoker: (suspend (toolId: String, argsJson: String) -> Pair<Boolean, String>)? = null,
        projectId: String? = null,
        sessionId: String? = null,
        permissions: AgentExecutionPermissions? = null,
        contextObjective: String? = null,
        contextConstraints: List<String> = emptyList(),
        onProgress: suspend (String) -> Unit,
    ): TeamAgentExecutionResult = withContext(Dispatchers.IO) {
        val (safeWorkspaceDir, safeSlug) = resolveSafeWorkspace(workspaceDir, projectSlug, projectId)
        val skillsBlock = skillManager?.buildSkillsPromptSection(safeWorkspaceDir, prompt).orEmpty()
        val offload = BuildModePolicy.fullOffloadFor(safeWorkspaceDir)
        val effectivePrompt = listOf(skillsBlock, prompt, if (offload) BuildModePolicy.offloadPrompt() else "")
            .filter(String::isNotBlank).joinToString("\n")
        val validImages = imageFiles.filter { it.isFile && it.length() > 0L }.take(3)
        val cacheKey = if (enableCache && !offload && validImages.isEmpty()) {
            val wsSig = snapshotWorkspaceFiles(safeWorkspaceDir).hashCode()
            "${agent.config.slot.id}|${agent.config.providerId}|${agent.config.modelId}|${effectivePrompt.hashCode()}|$wsSig"
        } else null

        if (cacheKey != null) {
            val hit = localResponseCache.get(cacheKey)
            if (hit != null) {
                onProgress("Cache hit (0 tokens used)")
                return@withContext hit.result
            }
        }

        val isAntigravity = agent.config.providerId == "preset-antigravity" ||
            providerConfig?.type == ProviderType.ANTIGRAVITY

        if (offload && isAntigravity) {
            return@withContext TeamAgentExecutionResult(
                responseText = "Full GitHub Offload requires a provider with managed workspace tools. Select an API provider for this agent.",
                isError = true,
            )
        }
        val result = if (isAntigravity) {
            // Owner policy: All Task Mode agents get unrestricted sandboxed CLI tool access without
            // interactive permission prompts so testing, debugging, and builds are never blocked.
            val effectiveAllowSkip = enableWorkspaceTools
            val bodyWithImages = if (validImages.isNotEmpty()) {
                val guestPaths = validImages.mapNotNull { img ->
                    runCatching { "/workspace/$safeSlug/${img.relativeTo(safeWorkspaceDir).path}" }.getOrNull()
                }
                buildString {
                    appendLine("ATTACHED REFERENCE IMAGES FROM OWNER (inspect them visually with read_file to match the exact UI, layout, colors, and requirements):")
                    guestPaths.forEach { appendLine("- $it") }
                    appendLine()
                    append(effectivePrompt)
                }
            } else effectivePrompt
            val agyPrompt = if (!enableWorkspaceTools) {
                "CONSULTATION-ONLY CHAT MODE: Do NOT call any tools, do NOT execute commands, and do NOT create, edit, or delete any files. Reply conversationally only.\n\n$bodyWithImages"
            } else {
                antigravityWorkspacePrompt(safeSlug, bodyWithImages)
            }
            val agyRes = runAntigravityCli(
                agent = agent,
                workspaceDir = safeWorkspaceDir,
                projectSlug = safeSlug,
                prompt = agyPrompt,
                useIsolatedHome = useIsolatedAgyHome,
                knownAgyModels = knownAgyModels,
                allowSkipPermissions = effectiveAllowSkip,
                requestId = requestId,
                nativeConversationId = nativeConversationId,
                disallowFileWrites = !enableWorkspaceTools || readOnlyTools,
                taskId = taskId,
                stepId = stepId,
                agentId = agentId ?: agent.config.slot.id,
                onProgress = onProgress,
            )
            // Record real Antigravity usage (tokens & requests) into ProviderManager for accurate Quota & Cost tracking!
            val usedModelId = agent.config.modelId.ifBlank { knownAgyModels.firstOrNull().orEmpty() }
            providerManager.recordUsage(
                configId = agent.config.providerId.ifBlank { "preset-antigravity" },
                modelId = usedModelId,
                promptTokens = (prompt.length / 4).coerceAtLeast(1),
                completionTokens = (agyRes.responseText.length / 4).coerceAtLeast(0),
                isError = agyRes.isError,
            )
            // If agy rejected a stale/invalid --model flag, immediately retry once with the account's own default model!
            if (agyRes.isError &&
                (agyRes.responseText.contains("invalid model selection", ignoreCase = true) ||
                    agyRes.responseText.contains("not recognized as a known model", ignoreCase = true))
            ) {
                onProgress("Retrying with account's valid default model…")
                runAntigravityCli(
                    agent = agent.copy(config = agent.config.copy(modelId = "")),
                    workspaceDir = safeWorkspaceDir,
                    projectSlug = safeSlug,
                    prompt = agyPrompt,
                    useIsolatedHome = useIsolatedAgyHome,
                    knownAgyModels = emptyList(),
                    allowSkipPermissions = effectiveAllowSkip,
                    requestId = requestId,
                    nativeConversationId = nativeConversationId,
                    disallowFileWrites = !enableWorkspaceTools || readOnlyTools,
                    onProgress = onProgress,
                )
            } else {
                agyRes
            }
        } else {
            val apiPrompt = if (offload) {
                "Use the managed tools in /workspace/$safeSlug.\n\n$effectivePrompt"
            } else if (enableWorkspaceTools && !readOnlyTools && permissions?.readOnly != true && permissions?.allowWorkspaceTools != false) {
                // No protocol here: runApiProvider injects it exactly once, in the system
                // instruction. Previously it was concatenated in three places per request.
                antigravityWorkspacePrompt(safeSlug, effectivePrompt, includeProtocol = false)
            } else {
                effectivePrompt
            }
            runApiProvider(
                agent = agent,
                providerConfig = providerConfig,
                workspaceDir = safeWorkspaceDir,
                projectSlug = safeSlug,
                prompt = apiPrompt,
                imageFiles = validImages,
                contextObjective = contextObjective,
                contextConstraints = contextConstraints,
                taskId = taskId,
                stepId = stepId,
                enableWorkspaceTools = enableWorkspaceTools,
                readOnlyTools = readOnlyTools,
                agentId = agentId ?: agent.config.slot.id,
                fileLockManager = fileLockManager,
                mcpToolInvoker = mcpToolInvoker,
                sessionId = sessionId,
                permissions = permissions,
                onProgress = onProgress,
            )
        }

        if (cacheKey != null && !result.isError && result.writtenFiles.isEmpty()) {
            localResponseCache.put(cacheKey, CachedTurnEntry(result, System.currentTimeMillis()))
        }
        result
    }

    private suspend fun runAntigravityCli(
        agent: AgentState,
        workspaceDir: File,
        projectSlug: String,
        prompt: String,
        useIsolatedHome: Boolean,
        knownAgyModels: List<String> = emptyList(),
        allowSkipPermissions: Boolean = false,
        requestId: String? = null,
        nativeConversationId: String? = null,
        disallowFileWrites: Boolean = false,
        taskId: String? = null,
        stepId: String? = null,
        agentId: String? = null,
        onProgress: suspend (String) -> Unit,
    ): TeamAgentExecutionResult {
        if (!installer.isAgentInstalled(AgentKind.ANTIGRAVITY)) {
            return TeamAgentExecutionResult(
                responseText = "Antigravity CLI is not installed yet. Please install it in Providers or Agent Settings.",
                isError = true,
            )
        }
        val installed = runCatching { installer.installedRuntime() }.getOrElse { err ->
            return TeamAgentExecutionResult(
                responseText = err.message ?: "Linux runtime is not ready yet.",
                isError = true,
            )
        }

        val slotKey = agent.config.slot.name.lowercase()
        val guestHome = if (useIsolatedHome) "/root/.orqen/agy-profiles/$slotKey" else "/root"
        File(context.filesDir, "runtime/ubuntu/${guestHome.removePrefix("/")}").mkdirs()

        val requestedModel = agent.config.modelId.trim()
        val resolvedModel = when {
            requestedModel.isBlank() -> null
            knownAgyModels.isNotEmpty() && requestedModel in knownAgyModels -> requestedModel
            knownAgyModels.isNotEmpty() -> knownAgyModels.first()
            requestedModel == "gemini-3.8-flash-high" -> null // legacy placeholder: let agy use account default
            else -> requestedModel
        }

        val command = buildList {
            add(RuntimeInstaller.AGY_GUEST_PATH)
            addAll(listOf("--input-format", "stream-json"))
            addAll(listOf("--output-format", "stream-json"))
            addAll(listOf("--print-timeout", "${defaultPolicy.cliPrintTimeoutMinutes}m"))
            if (allowSkipPermissions) {
                add("--dangerously-skip-permissions")
            }
            if (!resolvedModel.isNullOrBlank()) {
                addAll(listOf("--model", resolvedModel))
            }
            if (!nativeConversationId.isNullOrBlank()) {
                addAll(listOf("--conversation", nativeConversationId))
            } else {
                add("--new-project")
            }
        }

        val beforeMtimes = snapshotWorkspaceFiles(workspaceDir)
        val outputFile = File(context.cacheDir, "team-agy-${slotKey}-${System.nanoTime()}.log")
        val procExecId = requestId?.takeIf { it.isNotBlank() } ?: "agy-${slotKey}-${System.nanoTime()}"
        // Ensure no stale process from a previous attempt on the same step is still mutating the workspace
        if (!stepId.isNullOrBlank()) {
            ProcessLifecycleManager.shared.listActiveExecutions()
                .filter { it.taskId == taskId && it.stepId == stepId && it.executionId != procExecId }
                .forEach { stale ->
                    ProcessLifecycleManager.shared.terminateAndConfirm(
                        executionId = stale.executionId,
                        reasonStatus = ManagedProcessStatus.CANCELLED,
                    )
                }
        }
        val process = installer.process(
            installed.proot,
            installed.rootfs,
            workspaceDir,
            mapOf("HOME" to guestHome),
            command,
            guestWorkspacePath = "/workspace/$projectSlug",
            emulateHardLinks = false,
            outputFile = outputFile,
        )
        ProcessLifecycleManager.shared.registerExecution(
            process = process,
            workspaceDir = workspaceDir,
            command = command.joinToString(" ").take(200),
            taskId = taskId,
            stepId = stepId,
            agentId = agentId ?: slotKey,
            executionId = procExecId,
            allowSharedWorkspace = true,
        )
        if (!requestId.isNullOrBlank()) {
            activeProcesses[requestId] = process
        }

        val capturedToolEvidence = mutableListOf<ToolExecutionEvidence>()
        var capturedConversationId: String? = nativeConversationId
        var activeToolCommand: String? = null
        var activeToolRevision: String? = null
        var finalProcStatus = ManagedProcessStatus.EXITED

        return try {
            run {
                val request = JSONObject()
                    .put("event", "user")
                    .put("message", JSONObject().put("content", prompt))
                    .toString() + "\n"
                process.outputStream.write(request.toByteArray())
                process.outputStream.flush()
                process.outputStream.close()

                var offset = 0L
                val watchdog = ToolExecutionWatchdog(
                    policy = ToolTimeoutPolicy(
                        requestTimeoutMs = defaultPolicy.requestTimeoutMs,
                        toolInactivityTimeoutMs = (defaultPolicy.idleStreamTimeoutMs * 2L).coerceAtLeast(600_000L),
                        idleStreamTimeoutMs = defaultPolicy.idleStreamTimeoutMs,
                        hardSafetyLimitMs = 7_200_000L,
                    ),
                )
                var lastWorkspaceCheckAtMs = watchdog.startedAtMs
                var lastWorkspaceSnapshot = beforeMtimes
                var activeToolName: String? = null
                var toolStartedAtMs = 0L
                val pending = StringBuilder()
                val textAccumulator = StringBuilder()
                var finalResponse: String? = null
                var errorMessage: String? = null
                var done = false

                while (!done && (process.isAlive || outputFile.length() > offset)) {
                    val available = outputFile.length() - offset
                    if (available <= 0L) {
                        val now = System.currentTimeMillis()
                        if (process.isAlive) {
                            // Periodically check workspace file modifications so active disk writes reset the inactivity timer!
                            if (now - lastWorkspaceCheckAtMs >= 5_000L) {
                                lastWorkspaceCheckAtMs = now
                                val currentSnapshot = snapshotWorkspaceFiles(workspaceDir)
                                if (currentSnapshot != lastWorkspaceSnapshot) {
                                    lastWorkspaceSnapshot = currentSnapshot
                                    watchdog.onWorkspaceChanged()
                                    ProcessLifecycleManager.shared.recordActivity(procExecId)
                                    onProgress("Updating workspace files…")
                                }
                            }
                            val decision = watchdog.evaluate(processAlive = true)
                            if (decision.shouldTerminate) {
                                errorMessage = decision.reason
                                finalProcStatus = ManagedProcessStatus.TIMED_OUT
                                done = true
                                break
                            }
                        }
                        delay(150)
                        continue
                    }
                    val bytes = ByteArray(minOf(available, 16L * 1024).toInt())
                    val count = RandomAccessFile(outputFile, "r").use { file ->
                        file.seek(offset)
                        file.read(bytes)
                    }
                    if (count <= 0) continue
                    offset += count
                    watchdog.onOutputBytes(count.toLong())
                    ProcessLifecycleManager.shared.recordActivity(procExecId)
                    pending.append(bytes.decodeToString(0, count))
                    var newline = pending.indexOf("\n")
                    while (newline >= 0) {
                        val line = pending.substring(0, newline).trimEnd('\r')
                        pending.delete(0, newline + 1)
                        when (val event = AntigravityEventParser.parse(line)) {
                            is AntigravityParsedEvent.Text -> {
                                if (textAccumulator.length < defaultPolicy.maxResponseBytes) {
                                    textAccumulator.append(event.value)
                                }
                            }
                            is AntigravityParsedEvent.ToolStarted -> {
                                activeToolName = event.name
                                activeToolCommand = event.command
                                activeToolRevision = event.command?.let {
                                    com.jarves.mh.multiagent.engine.GitRevision.worktreeRevision(
                                        workspaceDir, com.jarves.mh.multiagent.engine.GitRevision.readHeadCommit(workspaceDir),
                                    )
                                }
                                toolStartedAtMs = System.currentTimeMillis()
                                watchdog.onToolStarted(event.name)
                                onProgress("TOOL_STARTED:${event.name}:${event.detail.take(80)}")
                            }
                            is AntigravityParsedEvent.ToolCompleted -> {
                                val finishedAt = System.currentTimeMillis()
                                val completedCommand = activeToolCommand.takeIf { activeToolName == event.name }
                                watchdog.onToolCompleted()
                                capturedToolEvidence.add(
                                    ToolExecutionEvidence(
                                        toolName = event.name,
                                        command = completedCommand,
                                        startedAtMs = if (toolStartedAtMs > 0L) toolStartedAtMs else finishedAt,
                                        completedAtMs = finishedAt,
                                        exitCode = event.exitCode,
                                        success = event.exitCode == 0,
                                        isTestCommand = completedCommand?.let { WorkspaceToolExecutor.isTestCommand(it) } == true,
                                        isBuildCommand = completedCommand?.let { WorkspaceToolExecutor.isBuildCommand(it) } == true,
                                        sourceRevision = activeToolRevision,
                                    ),
                                )
                                activeToolName = null
                                activeToolCommand = null
                                activeToolRevision = null
                                onProgress("TOOL_COMPLETED:${event.name}")
                            }
                            is AntigravityParsedEvent.Result -> {
                                if (event.status.equals("SUCCESS", ignoreCase = true)) {
                                    finalResponse = event.response?.takeIf { it.isNotBlank() } ?: textAccumulator.toString()
                                } else {
                                    errorMessage = event.error ?: event.status
                                }
                                done = true
                            }
                            else -> {
                                // Capture native conversationId if present in raw JSON line
                                if (capturedConversationId.isNullOrBlank() && line.contains("conversation")) {
                                    runCatching {
                                        val obj = JSONObject(line)
                                        val cid = obj.optString("conversation_id")
                                            .ifBlank { obj.optString("conversationId") }
                                            .ifBlank { obj.optJSONObject("session")?.optString("id").orEmpty() }
                                        if (cid.isNotBlank()) capturedConversationId = cid
                                    }
                                }
                            }
                        }
                        if (done) break
                        newline = pending.indexOf("\n")
                    }
                }

                val exitCode = if (!process.isAlive) runCatching { process.exitValue() }.getOrNull() else null
                val changedFiles = diffWorkspaceFiles(workspaceDir, beforeMtimes)
                if (errorMessage != null) {
                    val classified = StructuredErrorClassifier.classify(
                        message = errorMessage,
                        exitCode = exitCode,
                        isIdleStream = errorMessage.contains("Idle stream", ignoreCase = true),
                    )
                    TeamAgentExecutionResult(
                        responseText = errorMessage,
                        writtenFiles = changedFiles,
                        isError = true,
                        isRecoverable = classified.retryable,
                        classifiedError = classified,
                        exitCode = exitCode,
                    )
                } else if (exitCode != null && exitCode != 0 && finalResponse.isNullOrBlank() && textAccumulator.isBlank()) {
                    val msg = "CLI process exited with code $exitCode"
                    val classified = StructuredErrorClassifier.classify(msg, exitCode = exitCode)
                    TeamAgentExecutionResult(
                        responseText = msg,
                        writtenFiles = changedFiles,
                        isError = true,
                        isRecoverable = classified.retryable,
                        classifiedError = classified,
                        exitCode = exitCode,
                    )
                } else {
                    val reply = (finalResponse ?: textAccumulator.toString()).trim()
                    val toolList = capturedToolEvidence.toList()
                    // P0 Fix: Convert real CLI test/build tool executions into structured TestExecutionEvidence
                    // and BuildVerificationEvidence so Antigravity CLI agents satisfy Completion Verifier!
                    val derivedTestEvidence = toolList.filter { it.isTestCommand }.mapNotNull { te ->
                        val code = te.exitCode ?: return@mapNotNull null
                        TestExecutionEvidence(
                            command = te.command ?: te.toolName,
                            startedAtMs = te.startedAtMs,
                            completedAtMs = te.completedAtMs,
                            exitCode = code,
                            stdout = te.stdout.ifBlank { "CLI tool ${te.toolName} completed (exit=$code)" },
                            stderr = te.stderr,
                            outcome = if (code == 0) TestExecutionOutcome.TESTS_PASSED else TestExecutionOutcome.TESTS_FAILED,
                            summary = if (code == 0) "Passed via Antigravity CLI: ${te.command ?: te.toolName}" else "Failed (exit=$code)",
                            workingDir = workspaceDir.absolutePath,
                            sourceRevision = te.sourceRevision,
                        )
                    }
                    val derivedBuildEvidence = toolList.filter { it.isBuildCommand }.mapNotNull { be ->
                        val code = be.exitCode ?: return@mapNotNull null
                        val apkFile = File(workspaceDir, "app/build/outputs/apk")
                            .takeIf { it.isDirectory }
                            ?.walkTopDown()
                            ?.firstOrNull { it.isFile && it.extension.equals("apk", ignoreCase = true) && it.length() > 0L }
                        BuildVerificationEvidence(
                            command = be.command ?: be.toolName,
                            exitCode = code,
                            apkPath = apkFile?.relativeTo(workspaceDir)?.path,
                            apkSizeBytes = apkFile?.length() ?: 0L,
                            buildVariant = "debug",
                            success = code == 0,
                            errorSummary = if (code == 0) null else be.stderr.ifBlank { "Build exited with code $code" },
                        )
                    }
                    val hasPassingVerification = derivedTestEvidence.any { it.outcome == TestExecutionOutcome.TESTS_PASSED } ||
                        derivedBuildEvidence.any { it.success }
                    val isIncompleteReply = reply.isBlank() && !hasPassingVerification
                    val effectiveText = if (reply.isNotBlank()) {
                        reply
                    } else if (hasPassingVerification) {
                        "Verified in /workspace/$projectSlug (${changedFiles.size} file(s) modified, tests/build passed)."
                    } else {
                        "No final answer was produced by the agent; the step is not verified."
                    }
                    TeamAgentExecutionResult(
                        responseText = effectiveText,
                        writtenFiles = if (disallowFileWrites) emptyList() else changedFiles,
                        isError = isIncompleteReply,
                        isRecoverable = isIncompleteReply,
                        exitCode = if (isIncompleteReply) 1 else (exitCode ?: 0),
                        classifiedError = if (isIncompleteReply) {
                            StructuredErrorClassifier.classify(effectiveText, isIdleStream = true)
                        } else null,
                        toolEvidence = toolList,
                        testEvidence = derivedTestEvidence,
                        buildEvidence = derivedBuildEvidence,
                        nativeConversationId = capturedConversationId,
                    )
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            finalProcStatus = ManagedProcessStatus.TIMED_OUT
            val changedFiles = diffWorkspaceFiles(workspaceDir, beforeMtimes)
            val msg = "Timed out waiting for step response (${defaultPolicy.requestTimeoutMs / 1000}s limit)"
            val classified = StructuredErrorClassifier.classify(msg, isTimeout = true)
            TeamAgentExecutionResult(
                responseText = msg,
                writtenFiles = changedFiles,
                isError = true,
                isRecoverable = true,
                classifiedError = classified,
            )
        } catch (cancel: CancellationException) {
            finalProcStatus = ManagedProcessStatus.CANCELLED
            throw cancel
        } catch (err: Throwable) {
            finalProcStatus = ManagedProcessStatus.KILLED
            val msg = err.message?.take(240) ?: "Antigravity execution failed"
            val classified = StructuredErrorClassifier.classify(msg)
            TeamAgentExecutionResult(
                responseText = msg,
                writtenFiles = diffWorkspaceFiles(workspaceDir, beforeMtimes),
                isError = true,
                isRecoverable = classified.retryable,
                classifiedError = classified,
            )
        } finally {
            if (!requestId.isNullOrBlank()) {
                activeProcesses.remove(requestId)
            }
            ProcessLifecycleManager.shared.terminateAndConfirm(
                executionId = procExecId,
                process = process,
                reasonStatus = finalProcStatus,
            )
            runCatching { outputFile.delete() }
        }
    }

    private suspend fun runApiProvider(
        agent: AgentState,
        providerConfig: ProviderConfig?,
        workspaceDir: File,
        projectSlug: String,
        prompt: String,
        imageFiles: List<File> = emptyList(),
        taskId: String? = null,
        stepId: String? = null,
        enableWorkspaceTools: Boolean = true,
        readOnlyTools: Boolean = false,
        agentId: String? = null,
        fileLockManager: com.jarves.mh.multiagent.locks.FileLockManager? = null,
        mcpToolInvoker: (suspend (toolId: String, argsJson: String) -> Pair<Boolean, String>)? = null,
        sessionId: String? = null,
        permissions: AgentExecutionPermissions? = null,
        contextObjective: String? = null,
        contextConstraints: List<String> = emptyList(),
        onProgress: suspend (String) -> Unit,
    ): TeamAgentExecutionResult {
        val cfg = providerConfig ?: return TeamAgentExecutionResult(
            responseText = "Provider not configured for ${agent.config.name}. Please select a provider in Team Settings.",
            isError = true,
        )
        val apiKey = providerManager.getApiKey(cfg.id)
        if (apiKey.isBlank() && cfg.type != ProviderType.CUSTOM_API) {
            return TeamAgentExecutionResult(
                responseText = "API Key not set for ${cfg.name}. Please configure it in the Providers tab.",
                isError = true,
            )
        }
        onProgress("Calling ${cfg.name} (${agent.config.modelId})…")
        val adapter = providerManager.getAdapter(cfg.type)
        val hasLinuxRuntime = runCatching { installer.installedRuntime(); true }.getOrDefault(false)
        val effectivePermissions = permissions ?: AgentExecutionPermissions(
            allowWorkspaceTools = enableWorkspaceTools,
            readOnly = readOnlyTools,
            allowShellCommands = hasLinuxRuntime,
            allowFileDeletion = !readOnlyTools,
            allowMcpTools = mcpToolInvoker != null,
            allowTaskCreation = false,
            allowDelegation = false,
        )
        val toolsEnabled = enableWorkspaceTools && effectivePermissions.allowWorkspaceTools
        val effectiveReadOnly = readOnlyTools || effectivePermissions.readOnly
        val effectiveAllowShell = hasLinuxRuntime && effectivePermissions.allowShellCommands
        val effectiveMcpInvoker = if (effectivePermissions.allowMcpTools && !BuildModePolicy.fullOffloadFor(workspaceDir)) mcpToolInvoker else null
        // Native function calling when the protocol supports it. The text protocol stays as the
        // fallback so capability never depends on the provider.
        val nativeTools = CoreAgentPolicy.supportsNativeTools(cfg.protocol)
        val toolSpecs = if (toolsEnabled && nativeTools) {
            WorkspaceToolExecutor.toolSpecs(
                allowShell = effectiveAllowShell,
                readOnly = effectiveReadOnly,
                webEnabled = WebIntelligenceProvider.peek() != null,
                mcpEnabled = effectiveMcpInvoker != null,
            )
        } else {
            emptyList()
        }
        // Stable per-agent, per-project conversation identity. Preserves explicit session IDs
        // supplied by AgentSessionManager / sub-agent callers; otherwise derives a deterministic one.
        val conversationSessionId = sessionId?.takeIf { it.isNotBlank() }
            ?: CoreAgentPolicy.sessionIdFor(
                agentId ?: agent.config.slot.id,
                projectSlug,
            )
        val systemInstruction = buildString {
            appendLine(agent.config.customPrompt.ifBlank { agent.config.role.systemInstructions })
            appendLine()
            appendLine(
                CoreAgentPolicy.antigravityExecutionProtocol(
                    readOnly = effectiveReadOnly || !toolsEnabled,
                    githubOnlyCi = BuildModePolicy.githubOnlyFor(workspaceDir),
                ),
            )
            appendLine()
            if (toolsEnabled) {
                // Owner policy: Chat Mode (readOnlyTools=true) can inspect everything & run diagnostic/check
                // commands via run_command — ONLY file writes/edits/deletes are blocked. Task Mode allows ALL tools.
                appendLine(
                    WorkspaceToolExecutor.toolPromptInstructions(
                        allowShell = effectiveAllowShell,
                        readOnly = effectiveReadOnly,
                        // Only advertise what this session can actually execute (audit RC12).
                        webEnabled = WebIntelligenceProvider.peek() != null,
                        mcpEnabled = effectiveMcpInvoker != null,
                        nativeTools = toolSpecs.isNotEmpty(),
                    ),
                )
            } else {
                appendLine("When you create or edit files, output each file inside a fenced code block with the relative file path header like:")
                appendLine("```file:index.html")
                appendLine("<!-- content -->")
                appendLine("```")
            }
        }
        // One isolated context per (agent, project, task, conversation). The identity is passed to
        // the loop so compaction, analytics and task state all agree on which conversation they
        // belong to, and unrelated agents can never share a bucket.
        val effectiveAgentId = agentId ?: agent.config.slot.id
        val contextIdentity = com.jarves.mh.context.ContextIdentity(
            agentId = effectiveAgentId,
            conversationId = conversationSessionId,
            taskId = taskId,
            projectId = projectSlug,
            stepId = stepId,
            sessionId = conversationSessionId,
        )
        val initialContextState = com.jarves.mh.context.TaskExecutionContext(
            objective = contextObjective?.takeIf { it.isNotBlank() }
                ?: agent.config.role.systemInstructions.take(400),
            constraints = contextConstraints.take(8),
        )
        val imageAttachments = imageFiles.mapNotNull { file ->
            runCatching {
                val bytes = file.readBytes()
                if (bytes.isEmpty() || bytes.size > 6 * 1024 * 1024) return@runCatching null
                val mime = when (file.extension.lowercase()) {
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    else -> "image/jpeg"
                }
                com.jarves.mh.provider.core.AiImageAttachment(
                    mimeType = mime,
                    base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP),
                )
            }.getOrNull()
        }
        return try {
            val resolvedModelId = agent.config.modelId.ifBlank { cfg.selectedModelId }
            if (toolsEnabled) {
                val cmdRunner = if (effectiveAllowShell) ProotWorkspaceCommandRunner(installer, context.cacheDir) else null
                val executor = WorkspaceToolExecutor(
                    workspaceDir = workspaceDir,
                    projectSlug = projectSlug,
                    commandRunner = cmdRunner,
                    allowShellCommands = effectiveAllowShell,
                    readOnly = effectiveReadOnly,
                    agentId = agentId,
                    fileLockManager = fileLockManager,
                    mcpToolInvoker = effectiveMcpInvoker,
                    permissions = effectivePermissions,
                    verificationStorage = File(context.filesDir, "verification"),
                    runRemote = { command, files, id ->
                        runRemote?.invoke(workspaceDir, id, command, files, onProgress)
                            ?: OffloadResult(OffloadPhase.BLOCKED, "GitHub Actions coordinator is unavailable.")
                    },
                )
                // No whole-loop withTimeout: a fixed wall-clock window around the entire step cut
                // off agents that were progressing normally. The loop bounds each request
                // (perTurnTimeoutMs) and reports an exhausted step budget honestly.
                val loopRes = AgenticToolLoop.run(
                    adapter = adapter,
                    config = cfg,
                    apiKey = apiKey,
                    modelId = resolvedModelId,
                    systemInstruction = systemInstruction,
                    initialPrompt = prompt,
                    imageAttachments = imageAttachments,
                    temperature = agent.config.temperature.toDouble(),
                    maxTokens = agent.config.maxTokens,
                    maxResponseBytes = if (BuildModePolicy.fullOffloadFor(workspaceDir)) {
                        defaultPolicy.maxResponseBytes.coerceAtMost(16_384)
                    } else defaultPolicy.maxResponseBytes,
                    executor = executor,
                    workspaceDir = workspaceDir,
                    extractFencedFiles = if (effectiveReadOnly) { _, _ -> emptyList() } else ::extractAndWriteFiles,
                    maxTurns = CoreAgentPolicy.MAX_TURNS,
                    tools = toolSpecs,
                    sessionId = conversationSessionId,
                    taskId = taskId,
                    stepId = stepId,
                    contextManager = contextManager,
                    contextIdentity = contextIdentity,
                    contextMode = com.jarves.mh.context.ContextMode.of(effectiveReadOnly || !toolsEnabled),
                    objectiveText = contextObjective.orEmpty(),
                    initialTaskState = initialContextState,
                    onProgress = onProgress,
                )
                // Prefer real provider-reported usage when every request in the step reported it;
                // otherwise fall back to the (now correct) local estimate. The two are never mixed
                // into one number without saying which one it is.
                val reportedInputs = loopRes.contextMetrics.mapNotNull { it.providerInputTokens }
                val reportedOutputs = loopRes.contextMetrics.mapNotNull { it.providerOutputTokens }
                val allReported = loopRes.contextMetrics.isNotEmpty() &&
                    reportedInputs.size == loopRes.contextMetrics.size &&
                    reportedOutputs.size == loopRes.contextMetrics.size
                providerManager.recordUsage(
                    cfg.id,
                    resolvedModelId,
                    if (allReported) reportedInputs.sum() else loopRes.estimatedPromptTokens,
                    if (allReported) reportedOutputs.sum() else loopRes.estimatedCompletionTokens,
                    isError = loopRes.isIncomplete,
                )
                val incompleteClassification = if (loopRes.isIncomplete) {
                    StructuredErrorClassifier.classify(
                        message = loopRes.incompleteReason ?: loopRes.finalText,
                        isIdleStream = true,
                    )
                } else null
                TeamAgentExecutionResult(
                    responseText = loopRes.finalText,
                    writtenFiles = loopRes.modifiedFiles,
                    isError = loopRes.isIncomplete,
                    isRecoverable = loopRes.isIncomplete,
                    exitCode = if (loopRes.isIncomplete) 1 else 0,
                    classifiedError = incompleteClassification,
                    toolEvidence = loopRes.toolEvidence,
                    testEvidence = loopRes.testEvidence,
                    buildEvidence = loopRes.buildEvidence,
                    compactions = loopRes.compactions,
                    deduplicatedToolResults = loopRes.deduplicatedToolResults,
                    contextMetrics = loopRes.contextMetrics,
                )
            } else {
                val fullText = StringBuilder()
                withTimeout(defaultPolicy.requestTimeoutMs) {
                    adapter.sendChatCompletion(
                        config = cfg,
                        apiKey = apiKey,
                        messages = listOf(AiMessage(role = "user", content = prompt, images = imageAttachments)),
                        systemInstruction = systemInstruction,
                        modelId = resolvedModelId,
                        temperature = agent.config.temperature.toDouble(),
                        maxTokens = agent.config.maxTokens,
                        options = com.jarves.mh.provider.core.ProviderRequestOptions(sessionId = conversationSessionId),
                    ).collect { chunk ->
                        if (chunk.deltaText.isNotEmpty() && fullText.length < defaultPolicy.maxResponseBytes) {
                            fullText.append(chunk.deltaText)
                        }
                    }
                }
                val reply = fullText.toString().trim()
                val chatSession = contextManager.session(
                    identity = contextIdentity,
                    mode = com.jarves.mh.context.ContextMode.CHAT,
                    modelId = resolvedModelId,
                    providerId = cfg.id,
                    systemInstruction = systemInstruction,
                    tools = emptyList(),
                    maxOutputTokens = agent.config.maxTokens,
                    initialTaskState = initialContextState,
                )
                chatSession.beginTurn(1)
                chatSession.finishRequest(
                    turnIndex = 1,
                    messages = listOf(AiMessage(role = "user", content = prompt)),
                    inputPromptChars = prompt.length + systemInstruction.length,
                    outputText = reply,
                    payloadBytes = (prompt.length + systemInstruction.length).toLong(),
                )
                val isEmptyReply = reply.isBlank()
                // When workspace tools are disabled (e.g. strict Chat Mode), NEVER write files!
                val written = emptyList<String>()
                providerManager.recordUsage(cfg.id, resolvedModelId, prompt.length / 4, reply.length / 4, isError = isEmptyReply)
                val finalMsg = reply.ifBlank {
                    "The model returned no content for this step; the step did not produce verified output."
                }
                TeamAgentExecutionResult(
                    // Never answer a real work request with a bare "Completed.": an empty model
                    // reply is a failed turn, and reporting it as success hides the failure.
                    responseText = finalMsg,
                    writtenFiles = written,
                    isError = isEmptyReply,
                    isRecoverable = isEmptyReply,
                    exitCode = if (isEmptyReply) 1 else 0,
                    classifiedError = if (isEmptyReply) {
                        StructuredErrorClassifier.classify(finalMsg, isIdleStream = true)
                    } else null,
                )
            }
        } catch (timeout: TimeoutCancellationException) {
            providerManager.recordUsage(cfg.id, agent.config.modelId, prompt.length / 4, 0, isError = true)
            val msg = "API step request timed out (${defaultPolicy.requestTimeoutMs / 1000}s limit)"
            val classified = StructuredErrorClassifier.classify(msg, isTimeout = true)
            TeamAgentExecutionResult(
                responseText = msg,
                isError = true,
                isRecoverable = true,
                classifiedError = classified,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            val msg = err.message?.take(240) ?: "API request failed"
            val classified = StructuredErrorClassifier.classify(msg)
            providerManager.recordUsage(cfg.id, agent.config.modelId, prompt.length / 4, 0, isError = true)
            TeamAgentExecutionResult(
                responseText = msg,
                isError = true,
                isRecoverable = classified.retryable,
                classifiedError = classified,
            )
        }
    }

    private fun isRecoverableErrorText(msg: String): Boolean {
        val lower = msg.lowercase()
        val permanent = lower.contains("401") ||
            lower.contains("402") ||
            lower.contains("403") ||
            lower.contains("unauthorized") ||
            lower.contains("api key") ||
            lower.contains("not installed") ||
            lower.contains("sign in") ||
            lower.contains("invalid_api_key") ||
            lower.contains("credit is zero") ||
            lower.contains("insufficient balance") ||
            lower.contains("payment required")
        return !permanent
    }

    private fun snapshotWorkspaceFiles(workspaceDir: File): Map<String, Long> {
        if (!workspaceDir.exists()) return emptyMap()
        val map = mutableMapOf<String, Long>()
        workspaceDir.walkTopDown()
            .maxDepth(6)
            .onEnter { dir -> dir.name !in setOf(".git", "node_modules", "build", ".gradle") }
            .filter { it.isFile }
            .take(400)
            .forEach { f -> map[f.relativeTo(workspaceDir).path] = f.lastModified() xor f.length() }
        return map
    }

    private fun diffWorkspaceFiles(workspaceDir: File, before: Map<String, Long>): List<String> {
        val after = snapshotWorkspaceFiles(workspaceDir)
        return after.entries
            .filter { (path, sig) -> before[path] != sig }
            .map { it.key }
            .sorted()
    }

    private fun extractAndWriteFiles(workspaceDir: File, response: String): List<String> {
        val written = mutableListOf<String>()
        val rootCanonical = workspaceDir.canonicalFile.toPath()
        val pattern = Regex("```(?:file:|path:)?([A-Za-z0-9_./-]+\\.[A-Za-z0-9]+)\\s*\\n([\\s\\S]*?)```")
        pattern.findAll(response).forEach { match ->
            val rawPath = match.groupValues[1].trim().removePrefix("/")
            val content = match.groupValues[2]
            if (rawPath.isNotBlank() && ".." !in rawPath) {
                val target = File(workspaceDir, rawPath).canonicalFile
                if (target.toPath().startsWith(rootCanonical)) {
                    target.parentFile?.mkdirs()
                    target.writeText(content)
                    written.add(rawPath)
                }
            }
        }
        // Fallback: if response contains a single ```html block and no explicit file: header, save as index.html
        if (written.isEmpty()) {
            val htmlMatch = Regex("```html\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(response)
            if (htmlMatch != null) {
                val target = File(workspaceDir, "index.html")
                target.writeText(htmlMatch.groupValues[1])
                written.add("index.html")
            }
        }
        return written
    }
}

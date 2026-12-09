package com.jarves.mh.multiagent.supervisor

import com.jarves.mh.multiagent.collab.*
import com.jarves.mh.multiagent.engine.*
import com.jarves.mh.multiagent.locks.FileLockManager
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.HealthBannerTone
import com.jarves.mh.multiagent.model.LockAcquisitionResult
import com.jarves.mh.multiagent.model.ModelProbeDiagnosis
import com.jarves.mh.multiagent.model.ModelProbeOutcome
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.model.ModelVerificationTrigger
import com.jarves.mh.multiagent.persistence.*
import com.jarves.mh.multiagent.recovery.ExecutionLivenessMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.jarves.mh.runtime.BuildModePolicy
import com.jarves.mh.runtime.OffloadPhase
import com.jarves.mh.runtime.OffloadResult
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class SupervisorOperationalStatus {
    IDLE,
    PLANNING,
    SUPERVISING,
    RECOVERING,
    REASSIGNING,
    VERIFYING,
    COMPLETED,
    BLOCKED,
    PAUSED,
    CANCELLED,
}

data class SupervisorUiSnapshot(
    val taskId: String,
    val status: SupervisorOperationalStatus,
    val statusDetail: String,
    val agentHealth: Map<String, AgentHealthRecord>,
    val recoveryHistory: List<SupervisorDecisionRecord>,
    val completedSteps: Int,
    val totalSteps: Int,
    val activeAgentId: String? = null,
    val activeAgentName: String? = null,
    val activeStepTitle: String? = null,
    val activePhase: String = status.name,
    val efficiencyMetrics: TaskEfficiencyMetrics = TaskEfficiencyMetrics(),
    val spvConnectionState: ModelConnectionState = ModelConnectionState.CONNECTED,
    val devConnectionState: ModelConnectionState = ModelConnectionState.CONNECTED,
    val modelVerificationStates: Map<String, ModelVerificationState> = emptyMap(),
    val healthBannerTone: HealthBannerTone = HealthBannerTone.GREEN_HEALTHY,
)

data class StepLifecycleUpdate(
    val projectId: String,
    val taskId: String,
    val stepId: String,
    val stepTitle: String,
    val agentId: String,
    val agentDisplayName: String,
    val phase: String, // PLANNED, STARTED, PROGRESS, COMPLETED, REVIEW_REJECTED, FAILED, RECOVERING
    val detail: String = "",
    val modifiedFiles: List<String> = emptyList(),
    val stepNumber: Int = 0,
    val totalSteps: Int = 0,
)

/**
 * AI Supervisor Advisory Layer (strictly separated from the Deterministic Control Layer).
 * If the primary Supervisor model fails or times out, the Deterministic Control Layer
 * preserves all task state and falls back to the next eligible Supervisor model.
 */
interface SupervisorAdvisor {
    suspend fun evaluateMissingRequirements(
        supervisorModel: ModelCandidate,
        task: TaskEntity,
        completedSteps: List<TaskStepEntity>,
        workspaceDir: File,
    ): List<PlannedStep>
}

object DeterministicNoOpAdvisor : SupervisorAdvisor {
    override suspend fun evaluateMissingRequirements(
        supervisorModel: ModelCandidate,
        task: TaskEntity,
        completedSteps: List<TaskStepEntity>,
        workspaceDir: File,
    ): List<PlannedStep> = emptyList()
}

/**
 * ORQEN-Harness PART A.2 — Autonomous Supervisor Engine.
 *
 * Continuously owns the user's objective until verified complete or safely blocked:
 * - Deterministic Control Layer: persistence, leases, file locks, watchdog, recovery limits,
 *   pause/resume/cancel, owner-approval boundary enforcement, duplicate-execution guard.
 * - AI Execution & Failover: executes steps through real [AIExecutionRuntime], monitors health
 *   and idle streams via [AgentHealthMonitor] + [TaskWatchdog], recovers via [AutonomousRecoveryEngine]
 *   (retry -> same-provider model switch -> cross-provider failover -> agent reassignment),
 *   handles reviewer rejection & test failure correction loops, and verifies final deliverables
 *   with automatic follow-up subtask creation when requirements remain missing.
 */
class AutonomousSupervisorEngine(
    private val taskStore: OrqenTaskStore,
    private val collabStore: CollaborationStore,
    private val runtime: AIExecutionRuntime,
    private val checkpointManager: CheckpointManager = CheckpointManager(taskStore),
    private val fileLockManager: FileLockManager = FileLockManager(),
    private val livenessMonitor: ExecutionLivenessMonitor = ExecutionLivenessMonitor(taskStore),
    private val planner: DynamicTeamPlanCompiler = DynamicTeamPlanCompiler(),
    private val timeoutPolicy: GranularTimeoutPolicy = GranularTimeoutPolicy(),
    private val limits: RecoveryLimitsConfig = RecoveryLimitsConfig(),
    private val modelPoolProvider: () -> List<ModelCandidate> = { emptyList() },
    private val providerConfigResolver: (providerId: String) -> com.jarves.mh.provider.core.ProviderConfig? = { null },
    private val supervisorModelPoolProvider: () -> List<ModelCandidate> = { emptyList() },
    private val unavailableProviders: () -> Set<String> = { emptySet() },
    val resourceManager: com.jarves.mh.multiagent.runtime.AgentResourceManager? = null,
    private val advisor: SupervisorAdvisor = DeterministicNoOpAdvisor,
    private val hasPendingOwnerApproval: (taskId: String) -> Boolean = { tid ->
        collabStore.listApprovalsForTask(tid).any { it.status == ApprovalStatus.PENDING }
    },
    private val chatProjectionSink: TeamChatProjectionSink? = null,
    private val onStepLifecycleUpdate: (StepLifecycleUpdate) -> Unit = {},
    private val mcpManager: com.jarves.mh.mcp.McpConnectionManager? = null,
    private val delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val modelProbeExecutor: ModelProbeExecutor? = null,
    private val modelProbeConfig: ModelRecoveryProbeConfig = ModelRecoveryProbeConfig(),
    private val verificationStorage: File? = null,
    private val remoteVerification: (suspend (File, String?, String, Set<String>) -> OffloadResult)? = null,
    private val ciMetadataLookup: suspend (File, String, String) -> CiVerificationMetadata? = { _, _, _ -> null },
) {
    val registry = AgentRegistry(collabStore)
    val teamManager = AgentTeamManager(collabStore, registry)
    val capabilityResolver = AgentCapabilityResolver(unavailableProviders)
    val delegationManager = AgentDelegationManager(collabStore, taskStore, capabilityResolver)
    val communicationManager = AgentCommunicationManager(taskStore)
    val reviewManager = AgentReviewManager(collabStore, taskStore)
    val failureManager = AgentFailureManager(collabStore, taskStore, capabilityResolver)
    val healthMonitor = AgentHealthMonitor(taskStore)
    val watchdog = TaskWatchdog(healthMonitor, timeoutPolicy)
    val assignmentLedger = AssignmentResultLedger()
    val memoryManager = com.jarves.mh.multiagent.session.HierarchicalMemoryManager(taskStore)
    val intelligenceCoordinator = com.jarves.mh.multiagent.intelligence.DeveloperIntelligenceCoordinator(taskStore)
    val recoveryEngine = AutonomousRecoveryEngine(
        taskStore = taskStore,
        healthMonitor = healthMonitor,
        livenessMonitor = livenessMonitor,
        fileLockManager = fileLockManager,
        capabilityResolver = capabilityResolver,
        modelPoolProvider = modelPoolProvider,
        unavailableProviders = unavailableProviders,
        limits = limits,
    )
    val modelRecoveryProbeEngine = ModelRecoveryProbeEngine(
        probeExecutor = modelProbeExecutor,
        config = modelProbeConfig,
        nowProvider = nowProvider,
    )
    val modelVerificationStates: StateFlow<Map<String, ModelVerificationState>>
        get() = modelRecoveryProbeEngine.verificationStates

    private val activeSupervisedTasks = ConcurrentHashMap.newKeySet<String>()
    private val snapshotLock = Any()
    private val _snapshots = MutableStateFlow<Map<String, SupervisorUiSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, SupervisorUiSnapshot>> = _snapshots.asStateFlow()
    private val efficiencyMetricsByTask = ConcurrentHashMap<String, TaskEfficiencyMetrics>()
    private val spvConnectionStates = ConcurrentHashMap<String, ModelConnectionState>()
    private val devConnectionStates = ConcurrentHashMap<String, ModelConnectionState>()
    private val modelSwitchVersionByAgent = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val globalModelSwitchVersion = java.util.concurrent.atomic.AtomicLong(0L)
    private val activeWaitWakeups = java.util.concurrent.CopyOnWriteArrayList<Pair<String?, CompletableDeferred<Unit>>>()

    companion object {
        const val MAX_RETAINED_SNAPSHOTS = 32

        private val TERMINAL_SNAPSHOT_STATUSES = setOf(
            SupervisorOperationalStatus.COMPLETED,
            SupervisorOperationalStatus.CANCELLED,
            SupervisorOperationalStatus.BLOCKED,
        )
    }

    fun snapshotFor(taskId: String): SupervisorUiSnapshot? = _snapshots.value[taskId]

    /**
     * Evicts completed/cancelled/blocked task snapshots and their recovery audit trails from RAM
     * while preserving active tasks and any explicitly requested [keepTaskIds].
     */
    fun trimCompletedTaskMemory(keepTaskIds: Set<String> = emptySet()): Int {
        val evictedIds = mutableListOf<String>()
        synchronized(snapshotLock) {
            val next = LinkedHashMap(_snapshots.value)
            val it = next.entries.iterator()
            while (it.hasNext()) {
                val (tid, snap) = it.next()
                if (snap.status in TERMINAL_SNAPSHOT_STATUSES &&
                    tid !in keepTaskIds &&
                    tid !in activeSupervisedTasks
                ) {
                    it.remove()
                    evictedIds.add(tid)
                }
            }
            if (evictedIds.isNotEmpty()) {
                _snapshots.value = next
            }
        }
        evictedIds.forEach { evictTaskAuxiliaryState(it) }
        return evictedIds.size
    }

    private fun evictTaskAuxiliaryState(taskId: String) {
        efficiencyMetricsByTask.remove(taskId)
        spvConnectionStates.remove(taskId)
        devConnectionStates.remove(taskId)
        recoveryEngine.clearTaskState(taskId)
    }

    /**
     * Agent-Swarm-inspired Heartbeat Recovery Sweep:
     * Detects stalled/orphaned RUNNING tasks and steps whose lease expired (e.g. after worker crash
     * or Android process death), releases stale file locks, preserves all COMPLETED steps and valid
     * checkpoints, and transitions unfinished steps back to READY so [superviseProjectQueue] can
     * autonomously resume without duplicating completed work.
     */
    fun sweepStalledAndOrphanedTasks(
        projectId: String,
        staleThresholdMs: Long = 120_000L,
    ): Int {
        val now = nowProvider()
        val stalledTasks = taskStore.listTasksForProject(projectId).filter { t ->
            t.status == PersistentTaskStatus.RUNNING &&
                !t.ownerStopRequested &&
                !t.pauseRequested &&
                t.taskId !in activeSupervisedTasks &&
                (now - t.lastHeartbeatAt) >= staleThresholdMs
        }
        var recoveredCount = 0
        stalledTasks.forEach { task ->
            val steps = taskStore.listStepsForTask(task.taskId)
            val staleSteps = steps.filter { it.status == StepStatus.RUNNING }
            taskStore.runInTransaction {
                staleSteps.forEach { st ->
                    st.targetFiles.forEach { path ->
                        fileLockManager.releaseByAgentId(path, st.assignedAgentId)
                    }
                    livenessMonitor.releaseLease(task.taskId, st.stepId, st.assignedAgentId)
                    taskStore.upsertStep(
                        st.copy(
                            status = StepStatus.READY,
                            retryCount = st.retryCount + 1,
                        ),
                    )
                }
                taskStore.upsertTask(
                    task.copy(
                        status = PersistentTaskStatus.RECOVERING,
                        executionLeaseOwner = null,
                        lastHeartbeatAt = now,
                        updatedAt = now,
                    ),
                )
                taskStore.insertTaskEvent(
                    TaskEventEntity(
                        taskId = task.taskId,
                        eventType = "STALLED_TASK_RECOVERED",
                        eventPayload = "Heartbeat sweep recovered ${staleSteps.size} stalled step(s) while preserving ${steps.count { it.status == StepStatus.COMPLETED }} completed step(s).",
                    ),
                )
            }
            memoryManager.distillFromDecision(
                projectId = projectId,
                taskId = task.taskId,
                decisionTitle = "Heartbeat Stall Recovery",
                reason = "Detected orphaned RUNNING task (${task.taskId}) after ${staleThresholdMs}ms without heartbeat",
                actionTaken = "Released ${staleSteps.size} stale lock(s)/lease(s) and re-queued unfinished steps",
                result = "RECOVERING",
            )
            recoveredCount++
        }
        return recoveredCount
    }

    fun efficiencyMetricsFor(taskId: String): TaskEfficiencyMetrics =
        efficiencyMetricsByTask[taskId] ?: TaskEfficiencyMetrics()

    fun connectionStateFor(taskId: String, isSupervisor: Boolean): ModelConnectionState =
        if (isSupervisor) spvConnectionStates[taskId] ?: ModelConnectionState.CONNECTED
        else devConnectionStates[taskId] ?: ModelConnectionState.CONNECTED

    private fun computeBannerTone(
        status: SupervisorOperationalStatus,
        spvConn: ModelConnectionState,
        devConn: ModelConnectionState,
        allHealth: Map<String, AgentHealthRecord>,
        verStates: Map<String, ModelVerificationState>,
    ): HealthBannerTone {
        if (verStates.values.any { it.phase == ModelVerificationPhase.CHECKING }) {
            return HealthBannerTone.AMBER_CHECKING
        }
        val anyHealthIssue = allHealth.values.any { rec ->
            rec.healthState in setOf(
                AgentHealthState.PROVIDER_ERROR,
                AgentHealthState.RATE_LIMITED,
                AgentHealthState.TIMEOUT,
                AgentHealthState.UNAVAILABLE,
            ) || rec.connectionState == ModelConnectionState.DISCONNECTED
        }
        if (status == SupervisorOperationalStatus.BLOCKED ||
            spvConn == ModelConnectionState.DISCONNECTED ||
            devConn == ModelConnectionState.DISCONNECTED ||
            verStates.values.any { it.phase == ModelVerificationPhase.UNUSABLE } ||
            anyHealthIssue
        ) {
            return HealthBannerTone.RED_ISSUE
        }
        return HealthBannerTone.GREEN_HEALTHY
    }

    /**
     * Marks an agent as healthy/connected (e.g. after a successful Chat Consultation reply or
     * recovery probe) and refreshes active snapshots so the Supervisor UI flips back to green and
     * never displays stale disconnect/error badges.
     */
    fun markAgentConnected(
        agentId: String,
        providerId: String = "",
        modelId: String = "",
        statusMessage: String? = null,
    ) {
        val now = nowProvider()
        if (providerId.isNotBlank() || modelId.isNotBlank()) {
            healthMonitor.markModelRecovered(agentId, providerId, modelId, now)
        } else {
            healthMonitor.markHealthy(agentId, providerId, modelId, now)
        }
        val isSpv = agentId == AgentSlot.AGENT_1.id
        val allHealth = healthMonitor.snapshotAll()
        val verStates = modelRecoveryProbeEngine.verificationStates.value
        val hasRemainingIssue = verStates.values.any { it.phase == ModelVerificationPhase.UNUSABLE } ||
            allHealth.values.any { rec ->
                rec.healthState in setOf(
                    AgentHealthState.PROVIDER_ERROR,
                    AgentHealthState.RATE_LIMITED,
                    AgentHealthState.TIMEOUT,
                    AgentHealthState.UNAVAILABLE,
                ) || rec.connectionState == ModelConnectionState.DISCONNECTED
            }
        synchronized(snapshotLock) {
            val current = LinkedHashMap(_snapshots.value)
            current.keys.forEach { tid ->
                if (isSpv) spvConnectionStates[tid] = ModelConnectionState.CONNECTED
                else devConnectionStates[tid] = ModelConnectionState.CONNECTED
                val snap = current[tid] ?: return@forEach
                val nextSpv = spvConnectionStates[tid] ?: snap.spvConnectionState
                val nextDev = devConnectionStates[tid] ?: snap.devConnectionState
                val shouldClearRecoveryBanner = !hasRemainingIssue && (
                    snap.status == SupervisorOperationalStatus.RECOVERING ||
                        snap.status == SupervisorOperationalStatus.BLOCKED ||
                        snap.activePhase == "WAITING_QUOTA_RESET" ||
                        snap.activePhase == "TESTING_MODEL" ||
                        snap.healthBannerTone != HealthBannerTone.GREEN_HEALTHY
                    )
                val nextStatus = when {
                    !shouldClearRecoveryBanner -> snap.status
                    tid in activeSupervisedTasks -> SupervisorOperationalStatus.SUPERVISING
                    snap.status in TERMINAL_SNAPSHOT_STATUSES && snap.status != SupervisorOperationalStatus.BLOCKED -> snap.status
                    else -> SupervisorOperationalStatus.IDLE
                }
                val nextPhase = if (shouldClearRecoveryBanner) "CONNECTED" else snap.activePhase
                val nextDetail = if (shouldClearRecoveryBanner) {
                    statusMessage?.takeIf { it.isNotBlank() }
                        ?: "เชื่อมต่อโมเดล ${modelId.ifBlank { agentId }} สำเร็จ — พร้อมทำงานต่อ"
                } else {
                    snap.statusDetail
                }
                val nextTone = computeBannerTone(nextStatus, nextSpv, nextDev, allHealth, verStates)
                current[tid] = snap.copy(
                    status = nextStatus,
                    statusDetail = nextDetail,
                    activePhase = nextPhase,
                    agentHealth = allHealth,
                    spvConnectionState = nextSpv,
                    devConnectionState = nextDev,
                    modelVerificationStates = verStates,
                    healthBannerTone = nextTone,
                )
            }
            _snapshots.value = current
        }
    }

    /**
     * Called when a model retest probe succeeds (either automatic after an error, periodic during
     * quota wait, or manual). Clears all stale error/cooldown/block state for [agentId], flips
     * health/connection banners to GREEN, unblocks recoverable tasks/steps, and wakes any active
     * sleeping wait loop immediately.
     */
    fun notifyAgentModelRetestPassed(
        agentId: String,
        providerId: String,
        modelId: String,
        latencyMs: Long = 0L,
        diagnosis: ModelProbeDiagnosis = ModelProbeDiagnosis.RECONNECTED_USABLE,
        stepId: String? = null,
        trigger: ModelVerificationTrigger = ModelVerificationTrigger.MANUAL_RETEST,
    ): Boolean {
        val cleanProvider = providerId.trim()
        val cleanModel = modelId.trim()
        val now = nowProvider()
        if (cleanProvider.isNotEmpty() || cleanModel.isNotEmpty()) {
            registry.get(agentId)?.let { existing ->
                registry.register(
                    existing.copy(
                        providerId = cleanProvider.ifBlank { existing.providerId },
                        modelId = cleanModel.ifBlank { existing.modelId },
                        updatedAt = now,
                    ),
                )
            }
        }
        recoveryEngine.onModelRetestVerified(cleanProvider, cleanModel, stepId)
        healthMonitor.clearProviderRateLimit(cleanProvider)
        modelRecoveryProbeEngine.markExternalVerified(
            agentId = agentId,
            providerId = cleanProvider,
            modelId = cleanModel,
            trigger = trigger,
            diagnosis = diagnosis,
            latencyMs = latencyMs,
            resumedImmediately = true,
        )
        val label = cleanModel.ifBlank { cleanProvider }.ifBlank { agentId }
        val greenMsg = "เชื่อมต่อโมเดล $label สำเร็จ — กลับมาทำงานต่อทันที"
        markAgentConnected(agentId, cleanProvider, cleanModel, statusMessage = greenMsg)

        // Unblock any recoverable BLOCKED tasks/steps waiting on this agent so execution can resume immediately
        taskStore.listAllTasks().forEach { task ->
            if (!task.ownerStopRequested && !task.pauseRequested && !isHardOwnerBlock(task)) {
                val steps = taskStore.listStepsForTask(task.taskId)
                val agentStepsToReset = steps.filter {
                    it.assignedAgentId == agentId &&
                        (it.status == StepStatus.BLOCKED || it.status == StepStatus.FAILED)
                }
                if (task.status == PersistentTaskStatus.BLOCKED && agentStepsToReset.isNotEmpty()) {
                    taskStore.runInTransaction {
                        agentStepsToReset.forEach { st ->
                            taskStore.upsertStep(st.copy(status = StepStatus.READY, retryCount = 0))
                        }
                        taskStore.upsertTask(
                            task.copy(
                                status = PersistentTaskStatus.RECOVERING,
                                lastError = null,
                                executionLeaseOwner = null,
                                updatedAt = now,
                            ),
                        )
                    }
                } else if (!task.lastError.isNullOrBlank() &&
                    task.status in setOf(PersistentTaskStatus.RUNNING, PersistentTaskStatus.RECOVERING)
                ) {
                    taskStore.upsertTask(task.copy(lastError = null, updatedAt = now))
                }
            }
        }

        modelSwitchVersionByAgent
            .computeIfAbsent(agentId) { java.util.concurrent.atomic.AtomicLong(0L) }
            .incrementAndGet()
        globalModelSwitchVersion.incrementAndGet()

        var wokeAny = false
        activeWaitWakeups.forEach { (watchedAgentId, deferred) ->
            if (watchedAgentId == null || watchedAgentId == agentId) {
                if (deferred.complete(Unit)) {
                    wokeAny = true
                }
            }
        }
        return wokeAny
    }

    /**
     * Called immediately after a user-selected model/provider for [agentId] passes live verification.
     * Updates the registered profile, clears stale provider/model cooldowns and quota-reset blocks,
     * marks the agent healthy/connected, and wakes any sleeping quota-reset or retry backoff wait
     * loops immediately so execution resumes on the verified model without waiting.
     *
     * @return true if at least one active sleeping wait loop was woken immediately.
     */
    fun notifyAgentModelVerifiedAndReady(
        agentId: String,
        providerId: String,
        modelId: String,
    ): Boolean = notifyAgentModelRetestPassed(
        agentId = agentId,
        providerId = providerId,
        modelId = modelId,
        trigger = ModelVerificationTrigger.MANUAL_SWITCH,
        diagnosis = ModelProbeDiagnosis.RECONNECTED_USABLE,
    )

    /**
     * On-demand manual or recovery retest for [agentId]'s active (or specified) model.
     * Probes the model immediately, updates [modelVerificationStates] and [AgentHealthMonitor],
     * records audit decisions, wakes any waiting recovery loop, and flips banners to green on pass.
     */
    suspend fun retestAgentModelAndResumeNow(
        agentId: String,
        providerId: String? = null,
        modelId: String? = null,
        trigger: ModelVerificationTrigger = ModelVerificationTrigger.MANUAL_RETEST,
        previousError: ClassifiedError? = null,
        taskId: String? = null,
        stepId: String? = null,
    ): ModelProbeOutcome {
        val registered = registry.get(agentId)
        val effectiveProvider = providerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: registered?.providerId.orEmpty()
        val effectiveModel = modelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: registered?.modelId.orEmpty()

        val outcome = modelRecoveryProbeEngine.probeModel(
            agentId = agentId,
            providerId = effectiveProvider,
            modelId = effectiveModel,
            trigger = trigger,
            previousError = previousError,
            stepId = stepId,
        )

        val resolvedTaskId = taskId ?: activeSupervisedTasks.firstOrNull()
        val resolvedTask = resolvedTaskId?.let { taskStore.getTask(it) }

        if (outcome.verificationState.isUsable) {
            val woke = notifyAgentModelRetestPassed(
                agentId = agentId,
                providerId = effectiveProvider,
                modelId = effectiveModel,
                latencyMs = outcome.verificationState.latencyMs,
                diagnosis = outcome.diagnosis,
                stepId = stepId,
                trigger = trigger,
            )
            if (resolvedTaskId != null) {
                recoveryEngine.recordDecision(
                    SupervisorDecisionRecord(
                        taskId = resolvedTaskId,
                        stepId = stepId,
                        agentId = agentId,
                        decisionType = SupervisorDecisionType.MODEL_RETEST_PASSED,
                        reason = outcome.verificationState.message,
                        evidence = "trigger=$trigger, diagnosis=${outcome.diagnosis}, latencyMs=${outcome.verificationState.latencyMs}, wokeWait=$woke",
                        actionTaken = "Reconnected $effectiveProvider/$effectiveModel and resumed immediately",
                        result = "RESUMED_IMMEDIATELY",
                    ),
                )
                if (resolvedTask != null) {
                    onStepLifecycleUpdate(
                        StepLifecycleUpdate(
                            projectId = resolvedTask.projectId,
                            taskId = resolvedTaskId,
                            stepId = stepId.orEmpty(),
                            stepTitle = resolvedTask.title,
                            agentId = agentId,
                            agentDisplayName = registered?.displayName ?: agentId,
                            phase = "MODEL_RECONNECTED",
                            detail = "ทดสอบโมเดล ${effectiveModel.ifBlank { effectiveProvider }} ผ่านแล้ว — เชื่อมต่อสำเร็จและพร้อมทำงานต่อทันที",
                        ),
                    )
                }
            }
            return outcome.copy(
                resumedWorkImmediately = true,
                wokeSleepingWait = woke,
                verificationState = outcome.verificationState.copy(resumedImmediately = true),
            )
        }

        if (resolvedTaskId != null) {
            recoveryEngine.recordDecision(
                SupervisorDecisionRecord(
                    taskId = resolvedTaskId,
                    stepId = stepId,
                    agentId = agentId,
                    decisionType = SupervisorDecisionType.MODEL_RETEST_FAILED,
                    reason = outcome.verificationState.message,
                    evidence = "trigger=$trigger, diagnosis=${outcome.diagnosis}",
                    actionTaken = "Model probe failed; keeping issue state for fallback/recovery",
                    result = "PROBE_FAILED",
                ),
            )
            updateSnapshot(
                taskId = resolvedTaskId,
                status = snapshotFor(resolvedTaskId)?.status ?: SupervisorOperationalStatus.RECOVERING,
                detail = "ทดสอบโมเดล ${effectiveModel.ifBlank { effectiveProvider }} ยังไม่ผ่าน: ${outcome.verificationState.message}",
            )
        }
        return outcome
    }

    private fun modelSwitchVersionFor(agentId: String?): Long =
        if (agentId == null) globalModelSwitchVersion.get()
        else modelSwitchVersionByAgent[agentId]?.get() ?: 0L

    internal fun hasActiveInterruptibleWait(agentId: String? = null): Boolean =
        activeWaitWakeups.any { (watched, _) -> agentId == null || watched == null || watched == agentId }

    /**
     * Sleeps up to [waitMs] in bounded slices, waking immediately (<1ms) whenever
     * [notifyAgentModelVerifiedAndReady] or [notifyAgentModelRetestPassed] fires for
     * [watchedAgentId] (or any agent when null).
     *
     * @return true if woken early by a verified model switch/retest; false if the wait completed
     * or [onSliceElapsed] requested an early stop.
     */
    private suspend fun interruptibleWait(
        waitMs: Long,
        watchedAgentId: String? = null,
        sliceMs: Long = 5_000L,
        onSliceElapsed: (suspend () -> Boolean)? = null,
    ): Boolean {
        if (waitMs <= 0L) return false
        val startVersion = modelSwitchVersionFor(watchedAgentId)
        var remainingMs = waitMs
        while (remainingMs > 0L && currentCoroutineContext().isActive) {
            if (modelSwitchVersionFor(watchedAgentId) != startVersion) return true
            val slice = minOf(remainingMs, sliceMs)
            val wakeSignal = CompletableDeferred<Unit>()
            val entry = watchedAgentId to wakeSignal
            activeWaitWakeups.add(entry)
            try {
                if (modelSwitchVersionFor(watchedAgentId) != startVersion) return true
                val woken = coroutineScope {
                    val delayJob = launch {
                        delayFn(slice)
                    }
                    val wakeJob = launch {
                        wakeSignal.await()
                        delayJob.cancel()
                    }
                    try {
                        delayJob.join()
                        modelSwitchVersionFor(watchedAgentId) != startVersion || wakeSignal.isCompleted
                    } finally {
                        wakeJob.cancel()
                    }
                }
                if (woken) return true
            } finally {
                activeWaitWakeups.remove(entry)
            }
            remainingMs -= slice
            if (onSliceElapsed != null && !onSliceElapsed()) {
                return modelSwitchVersionFor(watchedAgentId) != startVersion
            }
        }
        return modelSwitchVersionFor(watchedAgentId) != startVersion
    }

    private fun updateMetrics(taskId: String, transform: (TaskEfficiencyMetrics) -> TaskEfficiencyMetrics) {
        efficiencyMetricsByTask.compute(taskId) { _, cur ->
            transform(cur ?: TaskEfficiencyMetrics())
        }
    }

    /**
     * Phase 2 (Part A.5): Creates and persists the task + plan BEFORE execution starts,
     * with idempotent duplicate-submission protection for active tasks on the same project.
     */
    fun preparePlan(
        projectId: String,
        team: AgentTeamEntity,
        objective: String,
        requestedSubtasks: List<String> = emptyList(),
        acceptanceCriteria: List<String> = emptyList(),
        attachmentPaths: List<String> = emptyList(),
        budget: BudgetConfiguration = BudgetConfiguration(),
        completionCriteria: TaskCompletionCriteria = TaskCompletionCriteria(
            requireReviewerApproval = team.requireIndependentReview,
            requireTestsPass = true,
            requireDeliverableVerification = true,
            acceptanceChecks = acceptanceCriteria,
        ),
        parallelSwarmEnabled: Boolean = false,
    ): TaskEntity? {
        val planStartMs = nowProvider()
        val project = taskStore.getProject(projectId) ?: return null
        val allTeamMembers = teamManager.getTeamProfiles(team.teamId, onlyEnabled = false)
        val candidates = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
        if (candidates.isEmpty()) return null

        val normalizedObj = objective.trim()
        // Idempotency guard: if an active non-terminal task for the exact same project & objective
        // already exists, reuse it (merging any new attachment paths) instead of creating duplicate tasks!
        val existingActive = taskStore.listTasksForProject(projectId).firstOrNull { existing ->
            existing.description.trim().equals(normalizedObj, ignoreCase = true) &&
                existing.status in setOf(
                    PersistentTaskStatus.QUEUED,
                    PersistentTaskStatus.PLANNING,
                    PersistentTaskStatus.READY,
                    PersistentTaskStatus.RUNNING,
                    PersistentTaskStatus.RECOVERING,
                )
        }
        if (existingActive != null) {
            if (attachmentPaths.isNotEmpty()) {
                val merged = existingActive.copy(
                    taskMemory = TaskAttachmentCodec.encodeIntoTaskMemory(existingActive.taskMemory, attachmentPaths),
                    updatedAt = nowProvider(),
                )
                taskStore.upsertTask(merged)
                return merged
            }
            return existingActive
        }

        // Phase 4: SPV inspects the real workspace, creates `.orqen/plan/overview.md` + `part_N_*.md`,
        // and strictly verifies plan integrity BEFORE creating or delegating any SQLite steps!
        val wsDir = File(project.workspacePath).apply { mkdirs() }
        val isAndroid = File(wsDir, "app/build.gradle.kts").isFile ||
            File(wsDir, "app/build.gradle").isFile ||
            normalizedObj.contains("android", ignoreCase = true) ||
            normalizedObj.contains("apk", ignoreCase = true)
        val leaderAgentId = candidates.firstOrNull { "lead" in it.capabilities || "architect" in it.capabilities }?.agentId
            ?: candidates.first().agentId
        // Strict Role Ownership: In a multi-agent team, never silently fall back to SPV when all
        // Developer members are disabled — fail explicitly with an actionable assignment error.
        val hasDisabledDeveloper = allTeamMembers.any {
            !it.isEnabled && it.agentId != leaderAgentId && ("code" in it.capabilities || it.role.contains("dev", ignoreCase = true))
        }
        val nonLeaderDev = capabilityResolver.selectBestAgent(candidates, setOf("code"), excludeAgentIds = setOf(leaderAgentId))
            ?: candidates.firstOrNull { it.agentId != leaderAgentId && ("code" in it.capabilities || it.role.contains("dev", ignoreCase = true)) }
        if (nonLeaderDev == null && hasDisabledDeveloper) {
            throw IllegalStateException(
                "Role assignment error: No enabled Developer agent is available in team '${team.teamName}'. " +
                    "Enable a Developer agent instead of silently assigning implementation to SPV ($leaderAgentId).",
            )
        }
        // Unified 1-to-N Workspace: when only 1 AI agent is enabled in a true 1-agent workspace,
        // let that single AI act seamlessly as the all-in-one Solo + Lead Engineer.
        val isSingleAiMode = allTeamMembers.size == 1 && candidates.size == 1
        val devAgentId = if (isSingleAiMode) {
            candidates.first().agentId
        } else {
            nonLeaderDev?.agentId
                ?: capabilityResolver.selectBestAgent(candidates, setOf("code"))?.agentId
                ?: candidates.firstOrNull { it.agentId != leaderAgentId }?.agentId
                ?: candidates.first().agentId
        }
        val coderAgentIds = when {
            isSingleAiMode -> listOf(candidates.first().agentId)
            parallelSwarmEnabled && candidates.size >= 2 -> {
                // Parallel Swarm Mode: every enabled agent joins the disjoint parallel build pool for maximum speed!
                val workersFirst = candidates.filter { it.agentId != leaderAgentId }.map { it.agentId }
                (workersFirst + leaderAgentId).distinct()
            }
            else -> candidates
                .filter { it.agentId != leaderAgentId && ("code" in it.capabilities || it.role.contains("dev", ignoreCase = true) || it.role.contains("engineer", ignoreCase = true) || it.role.contains("specialist", ignoreCase = true)) }
                .map { it.agentId }
                .distinct()
                .ifEmpty { listOf(devAgentId) }
        }
        // 2-Agent Team Rule: Manager acts as Planner + Supervisor + Independent QA when only Manager + Dev exist.
        val qaAgentId = capabilityResolver.selectBestAgent(candidates, setOf("review", "qa"), excludeAgentIds = setOf(devAgentId))?.agentId
            ?: capabilityResolver.selectBestAgent(candidates, setOf("review", "qa"))?.agentId
            ?: candidates.firstOrNull { it.agentId != devAgentId }?.agentId
            ?: candidates.last().agentId

        val preTaskId = "T-${UUID.randomUUID().toString().take(8).uppercase()}"
        val existingValidPlan = MultiPartPlanManager.loadPlan(wsDir)?.takeIf { existing ->
            existing.objective.equals(normalizedObj, ignoreCase = true) &&
                MultiPartPlanManager.verifyPlanIntegrity(wsDir, existing).valid
        }
        val mpPlan = existingValidPlan ?: MultiPartPlanManager.createPlan(
            projectId = projectId,
            taskId = preTaskId,
            projectName = project.projectName,
            objective = normalizedObj,
            workspaceDir = wsDir,
            explicitSubtasks = requestedSubtasks,
            isAndroidProject = isAndroid,
            leaderAgentId = leaderAgentId,
            devAgentId = devAgentId,
            qaAgentId = qaAgentId,
            coderAgentIds = coderAgentIds,
            forceParallelAllAgents = parallelSwarmEnabled && coderAgentIds.size >= 2,
        )
        val planValidation = if (existingValidPlan != null) {
            MultiPartPlanManager.verifyPlanIntegrity(wsDir, mpPlan)
        } else {
            MultiPartPlanManager.persistPlan(wsDir, mpPlan)
        }
        require(planValidation.valid) {
            "SPV refused delegation because plan verification failed: ${planValidation.errors.joinToString("; ")}"
        }

        // Independent review is mandatory when the team asks for it or when the Owner's completion
        // criteria require a reviewer approval. Only when neither does may a simple task run as a
        // single agent; the optimisation never overrides an explicit requirement.
        val independentReviewRequired = team.requireIndependentReview ||
            completionCriteria.requireReviewerApproval ||
            LeanExecutionPolicy.requiresIndependentReview(
                LeanExecutionPolicy.classify(normalizedObj, requestedSubtasks),
            )
        val rawPlan = planner.planFromMultiPart(project, mpPlan, wsDir, independentReviewRequired)
        val workloads = mutableMapOf<String, Int>()
        val enabledById = candidates.associateBy { it.agentId }
        val assignedSteps = rawPlan.steps.map { step ->
            val preAssigned = if (!step.requiresReview && step.assignedAgentId in coderAgentIds) {
                enabledById[step.assignedAgentId]
            } else null
            val exclude = when {
                step.requiresReview -> setOf(devAgentId)
                candidates.size > 1 -> setOf(leaderAgentId)
                else -> emptySet()
            }
            val selected = preAssigned
                ?: capabilityResolver.selectBestAgent(
                    candidates = candidates,
                    requiredCapabilities = step.requiredCapabilities,
                    excludeAgentIds = exclude,
                    activeWorkloads = workloads,
                ) ?: capabilityResolver.selectBestAgent(candidates, step.requiredCapabilities, activeWorkloads = workloads)
                ?: candidates.firstOrNull { it.agentId == if (step.requiresReview) qaAgentId else devAgentId }
                ?: candidates.first()
            workloads[selected.agentId] = (workloads[selected.agentId] ?: 0) + 1
            step.copy(assignedAgentId = selected.agentId)
        }
        val plannedTask = planner.persistPlan(
            store = taskStore,
            projectId = projectId,
            plan = rawPlan.copy(steps = assignedSteps),
            budget = budget,
            planId = mpPlan.planId,
            planVersion = mpPlan.version,
        ).let { t ->
            val updated = t.copy(
                completionCriteria = completionCriteria,
                taskMemory = TaskAttachmentCodec.encodeIntoTaskMemory(t.taskMemory, attachmentPaths),
            )
            taskStore.upsertTask(updated)
            updated
        }
        // P0 Fix: Mandatory post-persist validation before leaving PLANNING or delegating Step 1.
        val persistedSteps = taskStore.listStepsForTask(plannedTask.taskId)
        require(persistedSteps.isNotEmpty() && persistedSteps.size == assignedSteps.size) {
            "Plan persistence verification failed for task ${plannedTask.taskId}: expected ${assignedSteps.size} step(s), found ${persistedSteps.size}."
        }
        require(persistedSteps.all { it.taskId == plannedTask.taskId }) {
            "Plan persistence verification failed: persisted step taskId mismatch for ${plannedTask.taskId}."
        }
        require(persistedSteps.any { it.status == StepStatus.READY || it.dependencies.isEmpty() }) {
            "Plan persistence verification failed: no dispatchable Step 1 found for ${plannedTask.taskId}."
        }
        val planElapsedMs = (nowProvider() - planStartMs).coerceAtLeast(0L)
        updateMetrics(plannedTask.taskId) { it.copy(planningDurationMs = it.planningDurationMs + planElapsedMs) }
        spvConnectionStates[plannedTask.taskId] = ModelConnectionState.CONNECTED
        devConnectionStates[plannedTask.taskId] = ModelConnectionState.CONNECTED
        updateSnapshot(
            taskId = plannedTask.taskId,
            status = SupervisorOperationalStatus.PLANNING,
            detail = "Plan approved with ${persistedSteps.size} steps — handing off Step 1",
            activeAgentId = leaderAgentId,
            activeAgentName = candidates.firstOrNull { it.agentId == leaderAgentId }?.displayName ?: "SPV",
            activeStepTitle = plannedTask.title,
            activePhase = "PLANNING",
        )
        val ownerPlanBrief = SpvPlanResponseFormatter.formatOwnerPlanBrief(
            objective = normalizedObj,
            assignedSteps = assignedSteps,
            candidates = candidates,
            requestedSubtasks = requestedSubtasks,
            parallelSwarmEnabled = parallelSwarmEnabled,
        )
        onStepLifecycleUpdate(
            StepLifecycleUpdate(
                projectId = projectId,
                taskId = plannedTask.taskId,
                stepId = assignedSteps.firstOrNull()?.stepId.orEmpty(),
                stepTitle = plannedTask.title,
                agentId = candidates.first().agentId,
                agentDisplayName = candidates.first().displayName,
                phase = "PLANNED",
                detail = ownerPlanBrief,
            ),
        )
        return plannedTask
    }

    /**
     * Submits a user objective once, creates a validated persistent plan, publishes the Task ID
     * via [onTaskCreated] BEFORE execution starts, and runs the autonomous supervision loop
     * until verified COMPLETED, PAUSED, CANCELLED, or BLOCKED.
     */
    suspend fun submitAndSupervise(
        projectId: String,
        team: AgentTeamEntity,
        objective: String,
        requestedSubtasks: List<String> = emptyList(),
        acceptanceCriteria: List<String> = emptyList(),
        requiredDeliverableFiles: List<String> = emptyList(),
        attachmentPaths: List<String> = emptyList(),
        budget: BudgetConfiguration = BudgetConfiguration(),
        completionCriteria: TaskCompletionCriteria = TaskCompletionCriteria(
            requireReviewerApproval = team.requireIndependentReview,
            requireTestsPass = true,
            requireDeliverableVerification = true,
            acceptanceChecks = acceptanceCriteria,
        ),
        parallelSwarmEnabled: Boolean = false,
        onTaskCreated: (TaskEntity) -> Unit = {},
    ): TaskEntity? {
        val plannedTask = preparePlan(
            projectId = projectId,
            team = team,
            objective = objective,
            requestedSubtasks = requestedSubtasks,
            acceptanceCriteria = acceptanceCriteria,
            attachmentPaths = attachmentPaths,
            budget = budget,
            completionCriteria = completionCriteria,
            parallelSwarmEnabled = parallelSwarmEnabled,
        ) ?: return null

        onTaskCreated(plannedTask)

        return superviseTask(
            taskId = plannedTask.taskId,
            team = team,
            requiredDeliverableFiles = requiredDeliverableFiles,
            parallelSwarmEnabled = parallelSwarmEnabled,
        )
    }

    /**
     * Phase 1 (Part A.5.1): Persistent Autonomous Project Queue Continuation.
     *
     * Automatically drains all eligible QUEUED / READY / RECOVERING tasks for [projectId]
     * from [OrqenTaskStore] in deterministic order (priority DESC, createdAt ASC) without
     * requiring another user message. Never restarts COMPLETED, CANCELLED, PAUSED, BLOCKED,
     * FAILED, or owner-stopped tasks.
     */
    suspend fun superviseProjectQueue(
        projectId: String,
        team: AgentTeamEntity,
        requiredDeliverableFilesByTask: Map<String, List<String>> = emptyMap(),
        onTaskStarted: (TaskEntity) -> Unit = {},
        onTaskFinished: (TaskEntity) -> Unit = {},
    ): List<TaskEntity> {
        val processed = mutableListOf<TaskEntity>()
        val attemptedIds = mutableSetOf<String>()
        while (currentCoroutineContext().isActive) {
            val nextEligible = taskStore.listTasksForProject(projectId)
                .filter { task ->
                    !task.ownerStopRequested &&
                        !task.pauseRequested &&
                        task.taskId !in activeSupervisedTasks &&
                        task.taskId !in attemptedIds &&
                        task.status in setOf(
                            PersistentTaskStatus.QUEUED,
                            PersistentTaskStatus.READY,
                            PersistentTaskStatus.RECOVERING,
                        )
                }
                .sortedWith(compareByDescending<TaskEntity> { it.priority }.thenBy { it.createdAt })
                .firstOrNull() ?: break

            attemptedIds.add(nextEligible.taskId)
            onTaskStarted(nextEligible)
            val outcome = superviseTask(
                taskId = nextEligible.taskId,
                team = team,
                requiredDeliverableFiles = requiredDeliverableFilesByTask[nextEligible.taskId].orEmpty(),
            ) ?: continue
            processed.add(outcome)
            onTaskFinished(outcome)
        }
        return processed
    }

    /**
     * Event-driven, persistent Autonomous Supervisor Control Loop.
     * Can be called after initial submission OR after Android process recreation / restart
     * to resume an existing active task without requiring a new user prompt.
     */
    suspend fun superviseTask(
        taskId: String,
        team: AgentTeamEntity,
        requiredDeliverableFiles: List<String> = emptyList(),
        parallelSwarmEnabled: Boolean = false,
    ): TaskEntity? {
        if (!activeSupervisedTasks.add(taskId)) {
            taskStore.insertTaskEvent(
                TaskEventEntity(
                    taskId = taskId,
                    eventType = "DUPLICATE_SUPERVISION_PREVENTED",
                    eventPayload = "Task $taskId is already actively supervised.",
                ),
            )
            return taskStore.getTask(taskId)
        }

        val loopStartedAt = nowProvider()
        var windowStartedAt = loopStartedAt
        var sessionActiveExecutionMs = 0L
        // SIVE Phase 1.5: the repair ceiling is enforced by a real cycle controller that also rejects
        // an unstructured rejection and refuses to repair the same finding twice. The local counter
        // stays as a secondary guard.
        val verificationCycle = VerificationCycleBudget(
            budget = VerificationBudget(
                maxRepairRounds = limits.maxReviewCycles,
                maxReviewAttempts = limits.maxReviewCycles + 1,
            ),
            startedAtMillis = nowProvider(),
        )
        // SIVE Phase 1.4: bounded, classified retries; prevents duplicate repairs of one task.
        // (The scope key is bound below, once the workspace path is resolved.)
        val retryGate = RetryGate()
        var currentVerificationPartKey: String? = null
        var replanAttempts = 0
        var lastReplanProgressSignature: String? = null
        var consecutiveAutoUnblocks = 0
        var lastUnblockProgressSignature: String? = null
        val emittedStartedSteps = mutableSetOf<String>()

        try {
            val initialTask = taskStore.getTask(taskId) ?: return null
            val project = taskStore.getProject(initialTask.projectId) ?: return initialTask
            val workspaceDir = File(project.workspacePath).apply { mkdirs() }
            val retryScopeKey = "${workspaceDir.absolutePath}|$taskId|review-repair"

            // Transactional start check respecting owner cancel/pause
            val startedTask = taskStore.runInTransaction {
                val fresh = taskStore.getTask(taskId) ?: return@runInTransaction null
                if (fresh.ownerStopRequested || fresh.status == PersistentTaskStatus.CANCELLED ||
                    fresh.pauseRequested || fresh.status == PersistentTaskStatus.PAUSED
                ) {
                    return@runInTransaction fresh
                }
                val running = fresh.copy(
                    status = PersistentTaskStatus.RUNNING,
                    startedAt = fresh.startedAt ?: nowProvider(),
                    lastHeartbeatAt = nowProvider(),
                    updatedAt = nowProvider(),
                )
                taskStore.upsertTask(running)
                running
            } ?: return null

            if (startedTask.ownerStopRequested || startedTask.status == PersistentTaskStatus.CANCELLED) {
                updateSnapshot(taskId, SupervisorOperationalStatus.CANCELLED, "Owner cancelled")
                return startedTask
            }
            if (startedTask.pauseRequested || startedTask.status == PersistentTaskStatus.PAUSED) {
                updateSnapshot(taskId, SupervisorOperationalStatus.PAUSED, "Owner paused")
                return startedTask
            }

            while (currentCoroutineContext().isActive) {
                val task = taskStore.getTask(taskId) ?: break

                // 1. Respect owner cancellation & pause
                if (task.ownerStopRequested || task.status == PersistentTaskStatus.CANCELLED) {
                    updateSnapshot(taskId, SupervisorOperationalStatus.CANCELLED, "Cancelled by owner")
                    return task
                }
                if (task.pauseRequested || task.status == PersistentTaskStatus.PAUSED) {
                    updateSnapshot(taskId, SupervisorOperationalStatus.PAUSED, "Paused by owner")
                    return task
                }

                // 2. Respect existing security & owner-approval boundaries (autonomy never bypasses approvals!)
                if (hasPendingOwnerApproval(taskId)) {
                    return blockTask(task, "Awaiting required owner approval for sensitive operation.")
                }

                // 3. Respect budget & total duration limits
                if (task.budgetConfiguration.autoPauseOnBudgetExceeded &&
                    task.actualCostUsd >= task.budgetConfiguration.maxTaskBudgetUsd
                ) {
                    val paused = task.copy(
                        status = PersistentTaskStatus.PAUSED,
                        pauseRequested = true,
                        lastError = "Task budget limit reached ($${String.format("%.4f", task.actualCostUsd)}).",
                        updatedAt = nowProvider(),
                    )
                    taskStore.upsertTask(paused)
                    updateSnapshot(taskId, SupervisorOperationalStatus.PAUSED, paused.lastError.orEmpty())
                    return paused
                }
                val wallClockElapsedMs = (nowProvider() - loopStartedAt).coerceAtLeast(0L)
                val windowElapsedMs = (nowProvider() - windowStartedAt).coerceAtLeast(0L)
                updateMetrics(taskId) { it.copy(wallClockDurationMs = wallClockElapsedMs) }
                val activeBudgetExceeded = sessionActiveExecutionMs > limits.maxActiveExecutionBudgetMs
                val wallClockBudgetExceeded = windowElapsedMs > limits.maxTotalTaskDurationMs
                if (activeBudgetExceeded || wallClockBudgetExceeded) {
                    if (limits.autoContinueAfterCheckpoint) {
                        // Continuous Rolling Execution: persist durable checkpoint, refresh lease/heartbeat,
                        // reset slice window, and keep executing seamlessly past 1 hour with zero wasted tokens!
                        val rolloverCheckpoint = checkpointManager.buildCheckpoint(
                            taskId = taskId,
                            stepId = task.currentStepId ?: "rolling-checkpoint",
                            workspaceDir = workspaceDir,
                            modifiedFiles = emptyList(),
                            contextSummary = "Rolling execution checkpoint (sliceActive=${sessionActiveExecutionMs}ms, totalWall=${wallClockElapsedMs}ms). Continuing autonomously.",
                        )
                        taskStore.insertCheckpoint(rolloverCheckpoint)
                        taskStore.upsertTask(task.copy(lastHeartbeatAt = nowProvider(), updatedAt = nowProvider()))
                        taskStore.insertTaskEvent(
                            TaskEventEntity(
                                taskId = taskId,
                                eventType = "TASK_CHECKPOINT_ROLLOVER",
                                eventPayload = "Auto-checkpointed after ${windowElapsedMs}ms slice (totalWall=${wallClockElapsedMs}ms); continuing execution window.",
                            ),
                        )
                        sessionActiveExecutionMs = 0L
                        windowStartedAt = nowProvider()
                        verificationCycle.resetClock(nowProvider())
                    } else if (limits.pauseOnDurationBudgetExceeded) {
                        val budgetCheckpoint = checkpointManager.buildCheckpoint(
                            taskId = taskId,
                            stepId = task.currentStepId ?: "budget-checkpoint",
                            workspaceDir = workspaceDir,
                            modifiedFiles = emptyList(),
                            contextSummary = "Safe execution budget checkpoint (active=${sessionActiveExecutionMs}ms, wall=${wallClockElapsedMs}ms). Resume continues from latest step.",
                        )
                        taskStore.insertCheckpoint(budgetCheckpoint)
                        val paused = task.copy(
                            status = PersistentTaskStatus.PAUSED,
                            pauseRequested = false,
                            executionLeaseOwner = null,
                            lastError = "Execution budget checkpoint reached (active=${sessionActiveExecutionMs}ms, wall=${wallClockElapsedMs}ms). Safe to resume from latest step.",
                            updatedAt = nowProvider(),
                        )
                        taskStore.upsertTask(paused)
                        taskStore.insertTaskEvent(
                            TaskEventEntity(
                                taskId = taskId,
                                eventType = "TASK_CHECKPOINT_PAUSED",
                                eventPayload = paused.lastError.orEmpty(),
                            ),
                        )
                        updateSnapshot(taskId, SupervisorOperationalStatus.PAUSED, paused.lastError.orEmpty(), activePhase = "PAUSED")
                        return paused
                    } else {
                        return blockTask(task, "Exceeded maximum autonomous task duration (${limits.maxTotalTaskDurationMs}ms).")
                    }
                }

                // 4. Load steps & self-recover if an active task ever lost its steps ("No steps planned" guard!)
                var allSteps = taskStore.listStepsForTask(taskId)
                if (allSteps.isEmpty() && replanAttempts < limits.maxReplanAttempts) {
                    replanAttempts++
                    val recoveredMp = MultiPartPlanManager.loadPlan(workspaceDir)
                        ?: MultiPartPlanManager.migrateLegacyPlanIfNeeded(workspaceDir, project.projectId, taskId, project.projectName)
                        ?: MultiPartPlanManager.createPlan(
                            projectId = project.projectId,
                            taskId = taskId,
                            projectName = project.projectName,
                            objective = task.description.ifBlank { task.title },
                            workspaceDir = workspaceDir,
                            isAndroidProject = task.completionCriteria.requireBuildPass,
                        ).also { MultiPartPlanManager.persistPlan(workspaceDir, it) }
                    val repairedPlan = planner.planFromMultiPart(project, recoveredMp)
                    appendFollowUpSteps(task, team, emptyList(), repairedPlan.steps, "Recovered missing planned steps from persistent Multi-Part plan")
                    allSteps = taskStore.listStepsForTask(taskId)
                }
                // Guard against circular step dependencies before scheduling
                if (DependencyResolver.hasCycle(allSteps.associate { it.stepId to it.dependencies })) {
                    return blockTask(task, "Circular dependency detected in task step graph.")
                }

                val completedIds = allSteps.filter { it.status == StepStatus.COMPLETED || it.status == StepStatus.SKIPPED }
                    .map { it.stepId }
                    .toSet()

                val runnableSteps = allSteps.filter { step ->
                    (step.status == StepStatus.PENDING || step.status == StepStatus.READY) &&
                        step.dependencies.all { it in completedIds }
                }

                // Resource-aware adaptive concurrency: scales dynamically under device memory/CPU
                // pressure without permanently reducing the user's configured team size.
                val requestedConcurrency = if (parallelSwarmEnabled) {
                    maxOf(team.maxConcurrentAgents, teamManager.getTeamProfiles(team.teamId, onlyEnabled = true).size)
                } else {
                    team.maxConcurrentAgents
                }
                var adaptiveLimit = resourceManager?.recommendedConcurrency(requestedConcurrency)
                    ?: requestedConcurrency
                if (adaptiveLimit <= 0 && resourceManager != null) {
                    resourceManager.triggerMemoryRelief()
                    kotlinx.coroutines.delay(250L)
                    adaptiveLimit = resourceManager.recommendedConcurrency(requestedConcurrency).coerceAtLeast(1)
                }
                val enabledTeamProfiles = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
                val enabledCoderIds = if (parallelSwarmEnabled) {
                    enabledTeamProfiles.map { it.agentId }
                } else {
                    enabledTeamProfiles
                        .filter { "code" in it.capabilities || it.role.contains("dev", ignoreCase = true) || it.role.contains("specialist", ignoreCase = true) }
                        .map { it.agentId }
                        .ifEmpty { enabledTeamProfiles.map { it.agentId } }
                }
                // Work-stealing rebalance: when multiple ready coding steps share one agent while
                // another capable agent is idle, redistribute them so the wave runs truly in parallel.
                val rebalancedRunnable = if (runnableSteps.size > 1 && enabledCoderIds.size >= 2) {
                    val rebalanced = ParallelBatchPlanner.rebalanceForIdleCoders(
                        eligibleSteps = runnableSteps,
                        availableCoderIds = enabledCoderIds,
                    )
                    rebalanced.zip(runnableSteps).forEach { (updated, original) ->
                        if (updated.assignedAgentId != original.assignedAgentId) {
                            taskStore.upsertStep(updated)
                        }
                    }
                    rebalanced
                } else {
                    runnableSteps
                }

                // Parallel Swarm floor: when the Owner turned swarm on, do not silently collapse to
                // sequential just because the concurrency estimate is conservative. Memory pressure
                // still wins once it reports a single available slot AND the device is under load.
                if (parallelSwarmEnabled && adaptiveLimit < 2 && rebalancedRunnable.size > 1) {
                    val agentsAvailable = rebalancedRunnable.map { it.assignedAgentId }.distinct().size
                    if (agentsAvailable >= 2) adaptiveLimit = 2
                }

                // Execute independent coding & review subtasks concurrently up to adaptiveLimit
                // using critical-path fan-out priority + conflict-free file scoping.
                val parallelBatch = if (!BuildModePolicy.fullOffloadFor(workspaceDir) && rebalancedRunnable.size > 1 && adaptiveLimit > 1) {
                    val completedIdempotencyKeys = rebalancedRunnable
                        .filter { taskStore.findIdempotency(it.idempotencyKey) != null }
                        .map { it.idempotencyKey }
                        .toSet()
                    ParallelBatchPlanner.selectOptimalParallelBatch(
                        allSteps = allSteps,
                        eligibleSteps = rebalancedRunnable,
                        maxConcurrency = adaptiveLimit,
                        alreadyCompletedIdempotencyKeys = completedIdempotencyKeys,
                    )
                } else emptyList()

                if (parallelBatch.size > 1) {
                    val teamProfiles = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
                    val accessibleImages = TaskAttachmentCodec.resolveAccessibleFiles(task.taskMemory, workspaceDir)
                    val parallelNames = parallelBatch.mapNotNull { st ->
                        teamProfiles.firstOrNull { it.agentId == st.assignedAgentId }?.displayName ?: st.assignedAgentId
                    }.distinct().joinToString(" + ")
                    updateSnapshot(
                        taskId = taskId,
                        status = SupervisorOperationalStatus.SUPERVISING,
                        detail = "กำลังรันเขียนโค้ดแบบขนาน (${parallelBatch.size} ส่วนพร้อมกัน: $parallelNames)",
                        activeAgentId = parallelBatch.first().assignedAgentId,
                        activeAgentName = parallelNames,
                        activeStepTitle = parallelBatch.joinToString(" | ") { it.title }.take(120),
                        activePhase = "PARALLEL_EXECUTING",
                    )
                    var anyLaunched = false
                    val parallelRecoveryMutex = kotlinx.coroutines.sync.Mutex()
                    coroutineScope {
                        parallelBatch.map { pStep ->
                            async {
                                val prof = teamProfiles.firstOrNull { it.agentId == pStep.assignedAgentId }
                                    ?: teamProfiles.firstOrNull() ?: return@async
                                val execId = "exec-${UUID.randomUUID().toString().take(10)}"
                                val lease = livenessMonitor.tryAcquireLease(taskId, pStep.stepId, prof.agentId, timeoutPolicy.agentExecutionTimeoutMs, nowProvider())
                                    ?: return@async
                                val locked = mutableListOf<String>()
                                for (path in pStep.targetFiles) {
                                    if (fileLockManager.tryAcquireByAgentId(path, prof.agentId, taskId = taskId, reason = "Parallel ${pStep.title}") is LockAcquisitionResult.Success) {
                                        locked.add(path)
                                    } else {
                                        locked.forEach { fileLockManager.releaseByAgentId(it, prof.agentId) }
                                        livenessMonitor.releaseLease(taskId, pStep.stepId, prof.agentId)
                                        return@async
                                    }
                                }
                                anyLaunched = true
                                try {
                                    val beforeSnap = checkpointManager.snapshotWorkspace(workspaceDir)
                                    val runStep = pStep.copy(status = StepStatus.RUNNING, startedAt = nowProvider())
                                    val execRec = AgentExecutionEntity(execId, taskId, pStep.stepId, prof.agentId, prof.providerId, prof.modelId, "RUNNING")
                                    taskStore.runInTransaction {
                                        taskStore.upsertStep(runStep)
                                        taskStore.insertExecution(execRec)
                                    }
                                    healthMonitor.markHealthy(prof.agentId, prof.providerId, prof.modelId, nowProvider())
                                    val shouldEmitParallelStart = synchronized(emittedStartedSteps) {
                                        emittedStartedSteps.add("${runStep.stepId}:${prof.agentId}")
                                    }
                                    if (shouldEmitParallelStart) {
                                        onStepLifecycleUpdate(
                                            StepLifecycleUpdate(
                                                projectId = project.projectId,
                                                taskId = taskId,
                                                stepId = runStep.stepId,
                                                stepTitle = runStep.title,
                                                agentId = prof.agentId,
                                                agentDisplayName = prof.displayName,
                                                phase = "STARTED",
                                                detail = "Parallel coding: ${runStep.title}",
                                                stepNumber = runStep.sequenceNumber,
                                                totalSteps = allSteps.size,
                                            ),
                                        )
                                    }
                                    val ctx = TaskContextBuilder.buildAgentStepContext(
                                        project = project,
                                        task = task,
                                        step = runStep,
                                        allSteps = allSteps,
                                        latestCheckpoint = taskStore.getLatestCheckpoint(taskId),
                                        communicationManager = communicationManager,
                                        reviewFeedback = collabStore.listReviewsForTask(taskId),
                                        memoryManager = memoryManager,
                                        intelligenceCoordinator = intelligenceCoordinator,
                                    )
                                    val pAdapter = RuntimeStepExecutionAdapter(
                                        runtime = runtime,
                                        providerConfigResolver = providerConfigResolver,
                                        communicationManager = communicationManager,
                                        stepTimeoutMs = timeoutPolicy.forProvider(prof.providerId).agentExecutionTimeoutMs,
                                        mcpManager = mcpManager,
                                        teamRosterProvider = {
                                            teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
                                                .map(AgentProfileMapper::toDynamicProfile)
                                        },
                                        priorTestEvidenceLookup = { id, deps -> priorPassingTestEvidence(id, deps + runStep.stepId, workspaceDir) },
                                        onProgress = { _, _, _, prog ->
                                            onStepLifecycleUpdate(
                                                StepLifecycleUpdate(
                                                    projectId = project.projectId,
                                                    taskId = taskId,
                                                    stepId = runStep.stepId,
                                                    stepTitle = runStep.title,
                                                    agentId = prof.agentId,
                                                    agentDisplayName = prof.displayName,
                                                    phase = "PROGRESS",
                                                    detail = prog,
                                                    stepNumber = runStep.sequenceNumber,
                                                    totalSteps = allSteps.size,
                                                ),
                                            )
                                        },
                                    )
                                    val stepInput = StepExecutionInput(
                                        task = task,
                                        step = runStep,
                                        agent = AgentProfileMapper.toDynamicProfile(prof),
                                        workspaceDir = workspaceDir,
                                        compactContext = ctx,
                                        latestCheckpoint = taskStore.getLatestCheckpoint(taskId),
                                        imageFiles = accessibleImages,
                                    )
                                    val out = executeVerificationAware(stepInput, pAdapter::executeStep)
                                    val afterSnap = checkpointManager.snapshotWorkspace(workspaceDir)
                                    val changed = (out.modifiedFiles + checkpointManager.diffSnapshots(beforeSnap, afterSnap)).distinct()
                                    val hasFailingTest = out.testEvidence.any {
                                        !it.passedVerification()
                                    }
                                    val verOutcome = verifyStepOutput(runStep, out, workspaceDir)
                                    // A review step that rejected the work must not be recorded as a
                                    // completed parallel step: doing so silently discards the rejection
                                    // (no dev fix, no re-review, no REVISION_REQUESTED audit entry) and
                                    // lets the task complete on work the reviewer refused.
                                    // Test evidence takes precedence over the verdict: a reviewer that ran
                                    // the suite and recorded a failure has produced a test failure, which
                                    // must drive the fix-and-retest path rather than a "review again" loop.
                                    // Only treat a review step as rejected when the provider call actually
                                    // succeeded (out.success == true). A transport/quota failure such as
                                    // HTTP 402/429/timeout leaves reviewApproved=false by default and must
                                    // enter recovery (model failover / WAIT_FOR_QUOTA_RESET) rather than
                                    // spawning fake CHANGES_REQUESTED rework loops.
                                    val reviewRejected = out.success && runStep.requiresReview && !out.reviewApproved && !hasFailingTest
                                    val passed = out.success && !reviewRejected && (verOutcome == null || verOutcome.passed)
                                    persistStepVerificationEvidence(taskId, runStep, out, changed, workspaceDir)
                                    if (passed) {
                                        updatePartVerification(runStep, out, changed, workspaceDir)
                                        val cp = checkpointManager.buildCheckpoint(taskId, runStep.stepId, workspaceDir, changed, out.summary)
                                        val latestT = taskStore.getTask(taskId) ?: task
                                        taskStore.completeStepTransactionally(
                                            task = latestT.copy(
                                                totalInputTokens = latestT.totalInputTokens + out.inputTokens,
                                                totalOutputTokens = latestT.totalOutputTokens + out.outputTokens,
                                                actualCostUsd = latestT.actualCostUsd + out.actualCostUsd,
                                                lastHeartbeatAt = nowProvider(),
                                                updatedAt = nowProvider(),
                                            ),
                                            step = runStep.copy(status = StepStatus.COMPLETED, outputSummary = out.summary, completedAt = nowProvider(), checkpointId = cp.checkpointId),
                                            execution = execRec.copy(executionStatus = "COMPLETED", completedAt = nowProvider(), inputTokens = out.inputTokens, outputTokens = out.outputTokens, estimatedCostUsd = out.actualCostUsd),
                                            checkpoint = cp,
                                            event = TaskEventEntity(taskId = taskId, stepId = runStep.stepId, eventType = "PARALLEL_STEP_COMPLETED", eventPayload = "Parallel step '${runStep.title}' completed by ${prof.agentId}"),
                                            idempotency = IdempotencyRecordEntity(runStep.idempotencyKey, taskId, runStep.stepId, "STEP_EXECUTION", out.summary.take(500)),
                                        )
                                        healthMonitor.markHealthy(prof.agentId, prof.providerId, prof.modelId, nowProvider())
                                        recoveryEngine.resetProviderFailures(prof.providerId)
                                        modelRecoveryProbeEngine.clearStepBudget(runStep.stepId)
                                        if (prof.agentId == AgentSlot.AGENT_1.id || runStep.requiresReview) {
                                            spvConnectionStates[taskId] = ModelConnectionState.CONNECTED
                                        } else {
                                            devConnectionStates[taskId] = ModelConnectionState.CONNECTED
                                        }
                                        memoryManager.distillFromCompletedStep(
                                            projectId = project.projectId,
                                            taskId = taskId,
                                            step = runStep,
                                            modifiedFiles = changed,
                                            summary = out.summary,
                                        )
                                        onStepLifecycleUpdate(
                                            StepLifecycleUpdate(
                                                projectId = project.projectId,
                                                taskId = taskId,
                                                stepId = runStep.stepId,
                                                stepTitle = runStep.title,
                                                agentId = prof.agentId,
                                                agentDisplayName = prof.displayName,
                                                phase = "COMPLETED",
                                                detail = out.summary.take(300),
                                                modifiedFiles = changed,
                                                stepNumber = runStep.sequenceNumber,
                                                totalSteps = allSteps.size,
                                            ),
                                        )
                                    } else if (reviewRejected) {
                                        // Schedule the Dev fix + Re-verify steps directly inside the mutex
                                        // and mark this rejected review step COMPLETED so it NEVER loops
                                        // back into parallelBatch endlessly (Step 8 -> Step 10 -> Step 8 -> ...).
                                        parallelRecoveryMutex.withLock {
                                            val feedbackBody = (out.reviewFeedback ?: out.summary).ifBlank { "Address reviewer findings" }
                                            val baseTitle = stripReviewTitlePrefixes(runStep.title)
                                            val currentSteps = taskStore.listStepsForTask(taskId)
                                            val existingFixCount = currentSteps.count {
                                                stripReviewTitlePrefixes(it.title).equals(baseTitle, ignoreCase = true) &&
                                                    it.title.startsWith("Fix review feedback:", ignoreCase = true)
                                            }
                                            if (existingFixCount >= limits.maxReviewCycles) {
                                                // Bound repeated rejections per review target: complete with warning
                                                // instead of spinning forever on the same review step.
                                                taskStore.upsertStep(
                                                    runStep.copy(
                                                        status = StepStatus.COMPLETED,
                                                        outputSummary = "REVIEW_COMPLETED_AFTER_MAX_CYCLES: ${feedbackBody.take(400)}",
                                                        completedAt = nowProvider(),
                                                    ),
                                                )
                                                taskStore.updateExecution(execRec.copy(executionStatus = "REVIEW_MAX_CYCLES", completedAt = nowProvider()))
                                            } else {
                                                val devFixAgent = capabilityResolver.selectBestAgent(
                                                    candidates = teamProfiles,
                                                    requiredCapabilities = setOf("code"),
                                                    excludeAgentIds = setOf(prof.agentId),
                                                ) ?: prof
                                                val nextSeq = (currentSteps.maxOfOrNull { it.sequenceNumber } ?: runStep.sequenceNumber) + 1
                                                val fixStep = TaskStepEntity(
                                                    taskId = taskId,
                                                    sequenceNumber = nextSeq,
                                                    title = "Fix review feedback: $baseTitle",
                                                    description = feedbackBody,
                                                    assignedAgentId = devFixAgent.agentId,
                                                    status = StepStatus.READY,
                                                    dependencies = listOf(runStep.stepId),
                                                    targetFiles = runStep.targetFiles,
                                                    requiresReview = false,
                                                    partId = runStep.partId,
                                                )
                                                val reReviewStep = TaskStepEntity(
                                                    taskId = taskId,
                                                    sequenceNumber = nextSeq + 1,
                                                    title = "Re-verify: $baseTitle",
                                                    description = if (BuildModePolicy.githubOnlyFor(workspaceDir)) {
                                                        "Independently verify fixes for $baseTitle and confirm GitHub Actions CI build/tests pass (do not run local Gradle)."
                                                    } else {
                                                        "Independently verify fixes and run real tests for $baseTitle"
                                                    },
                                                    assignedAgentId = runStep.assignedAgentId,
                                                    status = StepStatus.PENDING,
                                                    dependencies = listOf(fixStep.stepId),
                                                    targetFiles = runStep.targetFiles,
                                                    requiresReview = true,
                                                    partId = runStep.partId,
                                                )
                                                reviewManager.submitReview(
                                                    taskId = taskId,
                                                    reviewerAgentId = prof.agentId,
                                                    implementingAgentId = devFixAgent.agentId,
                                                    reviewedExecutionId = execId,
                                                    reviewedStepId = runStep.stepId,
                                                    outcome = ReviewOutcome.CHANGES_REQUESTED,
                                                    findings = listOf(feedbackBody.take(600)),
                                                    severity = ReviewSeverity.HIGH,
                                                    requiredChanges = listOf(feedbackBody.take(600)),
                                                    requireIndependentReviewer = (prof.agentId != devFixAgent.agentId),
                                                )
                                                recoveryEngine.recordDecision(
                                                    SupervisorDecisionRecord(
                                                        taskId = taskId,
                                                        stepId = runStep.stepId,
                                                        agentId = devFixAgent.agentId,
                                                        executionId = execId,
                                                        decisionType = SupervisorDecisionType.REVISION_REQUESTED,
                                                        reason = "Reviewer ${prof.displayName} rejected work in parallel batch: ${feedbackBody.take(300)}",
                                                        evidence = out.summary.take(200),
                                                        actionTaken = "Scheduled fix step for ${devFixAgent.agentId} + re-review for ${prof.agentId}",
                                                        result = "SCHEDULED",
                                                    ),
                                                )
                                                taskStore.runInTransaction {
                                                    taskStore.upsertStep(
                                                        runStep.copy(
                                                            status = StepStatus.COMPLETED,
                                                            outputSummary = "REJECTED: ${feedbackBody.take(500)}",
                                                            completedAt = nowProvider(),
                                                        ),
                                                    )
                                                    taskStore.updateExecution(execRec.copy(executionStatus = "REVIEW_REJECTED", completedAt = nowProvider()))
                                                    taskStore.upsertStep(fixStep)
                                                    taskStore.upsertStep(reReviewStep)
                                                }
                                            }
                                        }
                                    } else if (hasFailingTest) {
                                        // Real failing test evidence is a code defect, not a provider
                                        // failure. Rotating models would re-run the reviewer against the
                                        // same broken code and never schedule the fix, so the developer
                                        // fix + retest steps are created directly, mirroring the
                                        // sequential path and recording TEST_FAILED for the audit trail.
                                        parallelRecoveryMutex.withLock {
                                            if (changed.isNotEmpty()) {
                                                val partialCp = checkpointManager.buildCheckpoint(
                                                    taskId = taskId,
                                                    stepId = runStep.stepId,
                                                    workspaceDir = workspaceDir,
                                                    modifiedFiles = changed,
                                                    contextSummary = "Partial progress preserved before test-failure repair: ${changed.joinToString()}",
                                                )
                                                taskStore.insertCheckpoint(partialCp)
                                            }
                                            val lastTestEv = out.testEvidence.lastOrNull()
                                            val detailedFailure = buildString {
                                                appendLine("Fix test failures reported by ${prof.displayName} on '${runStep.title}':")
                                                if (lastTestEv != null) {
                                                    appendLine("Command: ${lastTestEv.command}")
                                                    appendLine("Exit code: ${lastTestEv.exitCode}")
                                                    if (lastTestEv.stderr.isNotBlank()) appendLine("STDERR: ${lastTestEv.stderr.take(600)}")
                                                    if (lastTestEv.stdout.isNotBlank()) appendLine("STDOUT: ${lastTestEv.stdout.take(600)}")
                                                } else {
                                                    appendLine(verOutcome?.details ?: out.summary.take(500))
                                                }
                                            }.trim()
                                            val nextSeq = (taskStore.listStepsForTask(taskId).maxOfOrNull { it.sequenceNumber } ?: runStep.sequenceNumber) + 1
                                            val leaderForFix = teamProfiles.firstOrNull {
                                                "lead" in it.capabilities || "architect" in it.capabilities
                                            }?.agentId
                                            val fixAgent = capabilityResolver.selectBestAgent(
                                                candidates = teamProfiles,
                                                requiredCapabilities = setOf("code"),
                                                excludeAgentIds = setOfNotNull(prof.agentId, leaderForFix),
                                            ) ?: capabilityResolver.selectBestAgent(
                                                candidates = teamProfiles,
                                                requiredCapabilities = setOf("code"),
                                                excludeAgentIds = setOf(prof.agentId),
                                            ) ?: prof
                                            val fixStep = TaskStepEntity(
                                                taskId = taskId,
                                                sequenceNumber = nextSeq,
                                                title = "Fix failing tests: ${runStep.title}",
                                                description = detailedFailure,
                                                assignedAgentId = fixAgent.agentId,
                                                status = StepStatus.READY,
                                                dependencies = listOf(runStep.stepId),
                                                targetFiles = runStep.targetFiles,
                                                requiresReview = false,
                                                partId = runStep.partId,
                                            )
                                            val retestStep = TaskStepEntity(
                                                taskId = taskId,
                                                sequenceNumber = nextSeq + 1,
                                                title = "Re-run verification tests",
                                                description = "Run REAL tests via run_command and verify exit code 0 for ${task.title}",
                                                assignedAgentId = prof.agentId,
                                                status = StepStatus.PENDING,
                                                dependencies = listOf(fixStep.stepId),
                                                targetFiles = runStep.targetFiles,
                                                requiresReview = runStep.requiresReview,
                                                partId = runStep.partId,
                                            )
                                            recoveryEngine.recordDecision(
                                                SupervisorDecisionRecord(
                                                    taskId = taskId,
                                                    stepId = runStep.stepId,
                                                    agentId = fixAgent.agentId,
                                                    executionId = execId,
                                                    decisionType = SupervisorDecisionType.TEST_FAILED,
                                                    reason = "Automated tests failed on '${runStep.title}'; scheduling automatic fix & retest.",
                                                    evidence = out.summary.take(240),
                                                    actionTaken = "Assign fix step to ${fixAgent.agentId} and re-run verification",
                                                    result = "SCHEDULED",
                                                ),
                                            )
                                            communicationManager.sendDirect(
                                                taskId = taskId,
                                                fromAgentId = prof.agentId,
                                                toAgentId = fixAgent.agentId,
                                                type = AgentMessageKind.CHANGE_REQUEST,
                                                content = detailedFailure,
                                                relatedStepId = runStep.stepId,
                                            )
                                            taskStore.runInTransaction {
                                                taskStore.upsertStep(
                                                    runStep.copy(
                                                        status = StepStatus.COMPLETED,
                                                        outputSummary = "TESTS_FAILED: ${out.summary}",
                                                        completedAt = nowProvider(),
                                                    ),
                                                )
                                                taskStore.updateExecution(
                                                    execRec.copy(executionStatus = "TESTS_FAILED", completedAt = nowProvider()),
                                                )
                                                taskStore.upsertStep(fixStep)
                                                taskStore.upsertStep(retestStep)
                                            }
                                        }
                                    } else {
                                        val err = parallelRecoveryMutex.withLock {
                                            if (changed.isNotEmpty()) {
                                                val partialCp = checkpointManager.buildCheckpoint(
                                                    taskId = taskId,
                                                    stepId = runStep.stepId,
                                                    workspaceDir = workspaceDir,
                                                    modifiedFiles = changed,
                                                    contextSummary = "Partial progress preserved before parallel recovery: ${changed.joinToString()}",
                                                )
                                                taskStore.insertCheckpoint(partialCp)
                                            }
                                            val classifiedErr = out.error ?: StructuredErrorClassifier.classify(
                                                verOutcome?.details ?: out.summary.ifBlank { "Execution failed" },
                                            )
                                            healthMonitor.recordEvent(
                                                AgentProgressEvent(
                                                    taskId = taskId,
                                                    subtaskId = runStep.stepId,
                                                    agentId = prof.agentId,
                                                    executionId = execId,
                                                    eventType = ProgressEventType.FAILED,
                                                    details = classifiedErr.message,
                                                    providerId = prof.providerId,
                                                    modelId = prof.modelId,
                                                    errorCategory = classifiedErr.category,
                                                    retryAfterMs = classifiedErr.retryAfterMs,
                                                    timestampMs = nowProvider(),
                                                ),
                                            )
                                            taskStore.updateExecution(
                                                execRec.copy(
                                                    executionStatus = "FAILED",
                                                    completedAt = nowProvider(),
                                                    errorType = classifiedErr.category.name,
                                                    errorMessage = classifiedErr.message,
                                                ),
                                            )
                                            classifiedErr
                                        }
                                        var autoRetestRecovered = false
                                        if (modelRecoveryProbeEngine.shouldAutoProbeForError(
                                                stepId = runStep.stepId,
                                                agentId = prof.agentId,
                                                providerId = prof.providerId,
                                                modelId = prof.modelId,
                                                error = err,
                                                nowMs = nowProvider(),
                                            )
                                        ) {
                                            recoveryEngine.recordDecision(
                                                SupervisorDecisionRecord(
                                                    taskId = taskId,
                                                    stepId = runStep.stepId,
                                                    agentId = prof.agentId,
                                                    executionId = execId,
                                                    decisionType = SupervisorDecisionType.MODEL_RETEST_STARTED,
                                                    reason = "Testing ${prof.providerId}/${prof.modelId} immediately after ${err.category}",
                                                    evidence = err.message.take(200),
                                                    actionTaken = "Probe model before falling back or waiting",
                                                    result = "PROBING",
                                                ),
                                            )
                                            val probeOutcome = modelRecoveryProbeEngine.probeModel(
                                                agentId = prof.agentId,
                                                providerId = prof.providerId,
                                                modelId = prof.modelId,
                                                trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
                                                previousError = err,
                                                stepId = runStep.stepId,
                                            )
                                            if (probeOutcome.verificationState.isUsable) {
                                                notifyAgentModelRetestPassed(
                                                    agentId = prof.agentId,
                                                    providerId = prof.providerId,
                                                    modelId = prof.modelId,
                                                    latencyMs = probeOutcome.verificationState.latencyMs,
                                                    diagnosis = probeOutcome.diagnosis,
                                                    stepId = runStep.stepId,
                                                    trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
                                                )
                                                recoveryEngine.recordDecision(
                                                    SupervisorDecisionRecord(
                                                        taskId = taskId,
                                                        stepId = runStep.stepId,
                                                        agentId = prof.agentId,
                                                        executionId = execId,
                                                        decisionType = SupervisorDecisionType.MODEL_RETEST_PASSED,
                                                        reason = probeOutcome.verificationState.message,
                                                        evidence = "diagnosis=${probeOutcome.diagnosis}, latencyMs=${probeOutcome.verificationState.latencyMs}",
                                                        actionTaken = "Model healthy; re-queued parallel step for immediate continuation without wait",
                                                        result = "RESUMED_IMMEDIATELY",
                                                    ),
                                                )
                                                onStepLifecycleUpdate(
                                                    StepLifecycleUpdate(
                                                        projectId = project.projectId,
                                                        taskId = taskId,
                                                        stepId = runStep.stepId,
                                                        stepTitle = runStep.title,
                                                        agentId = prof.agentId,
                                                        agentDisplayName = prof.displayName,
                                                        phase = "MODEL_RECONNECTED",
                                                        detail = "ทดสอบโมเดล ${prof.modelId} ผ่านแล้ว — เชื่อมต่อสำเร็จและกลับมาทำงานต่อทันที",
                                                    ),
                                                )
                                                parallelRecoveryMutex.withLock {
                                                    updateMetrics(taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
                                                    taskStore.upsertStep(runStep.copy(status = StepStatus.READY, retryCount = 0))
                                                }
                                                autoRetestRecovered = true
                                            } else {
                                                recoveryEngine.recordDecision(
                                                    SupervisorDecisionRecord(
                                                        taskId = taskId,
                                                        stepId = runStep.stepId,
                                                        agentId = prof.agentId,
                                                        executionId = execId,
                                                        decisionType = SupervisorDecisionType.MODEL_RETEST_FAILED,
                                                        reason = probeOutcome.verificationState.message,
                                                        evidence = "diagnosis=${probeOutcome.diagnosis}",
                                                        actionTaken = "Proceeding to normal recovery/failover",
                                                        result = "PROBE_FAILED",
                                                    ),
                                                )
                                            }
                                        }
                                        val plannedRecovery = if (autoRetestRecovered) {
                                            null
                                        } else {
                                            parallelRecoveryMutex.withLock {
                                                val requiredCaps = inferRequiredCapabilities(runStep)
                                                val recoveryPlan = recoveryEngine.planRecovery(
                                                    task = task,
                                                    step = runStep,
                                                    failedAgent = prof,
                                                    executionId = execId,
                                                    error = err,
                                                    requiredCapabilities = requiredCaps,
                                                    teamCandidates = teamProfiles,
                                                    preservedFiles = changed,
                                                    nowMs = nowProvider(),
                                                )
                                                when (recoveryPlan.strategy) {
                                                    RecoveryStrategyKind.RETRY_SAME_MODEL -> {
                                                        updateMetrics(taskId) { it.copy(retryCount = it.retryCount + 1, recoveryCount = it.recoveryCount + 1) }
                                                        recoveryPlan
                                                    }
                                                    RecoveryStrategyKind.WAIT_FOR_QUOTA_RESET -> {
                                                        updateMetrics(taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
                                                        recoveryPlan
                                                    }
                                                    RecoveryStrategyKind.SWITCH_MODEL_SAME_PROVIDER,
                                                    RecoveryStrategyKind.SWITCH_PROVIDER_AND_MODEL -> {
                                                        updateMetrics(taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
                                                        registry.register(
                                                            prof.copy(
                                                                providerId = recoveryPlan.targetProviderId,
                                                                modelId = recoveryPlan.targetModelId,
                                                                updatedAt = nowProvider(),
                                                            ),
                                                        )
                                                        taskStore.upsertStep(
                                                            runStep.copy(
                                                                status = StepStatus.READY,
                                                                retryCount = 0,
                                                                inputContext = buildRecoveryHandoffContext(runStep.inputContext, recoveryPlan),
                                                            ),
                                                        )
                                                        null
                                                    }
                                                    RecoveryStrategyKind.REASSIGN_AGENT -> {
                                                        updateMetrics(taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
                                                        taskStore.upsertStep(
                                                            runStep.copy(
                                                                assignedAgentId = recoveryPlan.targetAgentId,
                                                                status = StepStatus.READY,
                                                                retryCount = 0,
                                                                inputContext = buildRecoveryHandoffContext(runStep.inputContext, recoveryPlan),
                                                            ),
                                                        )
                                                        null
                                                    }
                                                    else -> {
                                                        taskStore.upsertStep(runStep.copy(status = StepStatus.READY, retryCount = runStep.retryCount + 1))
                                                        null
                                                    }
                                                }
                                            }
                                        }
                                        // Perform interruptible waits OUTSIDE parallelRecoveryMutex so sibling
                                        // workers in the batch are never blocked while one agent waits for backoff
                                        // or quota reset (and wakes immediately on user model-switch or recovery probe).
                                        when (plannedRecovery?.strategy) {
                                            RecoveryStrategyKind.RETRY_SAME_MODEL -> {
                                                val wokenByModelSwitch = if (plannedRecovery.backoffMs > 0L) {
                                                    interruptibleWait(waitMs = plannedRecovery.backoffMs, watchedAgentId = prof.agentId)
                                                } else false
                                                val nextRetries = if (wokenByModelSwitch) 0 else runStep.retryCount + 1
                                                parallelRecoveryMutex.withLock {
                                                    taskStore.upsertStep(runStep.copy(status = StepStatus.READY, retryCount = nextRetries))
                                                }
                                            }
                                            RecoveryStrategyKind.WAIT_FOR_QUOTA_RESET -> {
                                                val waitMs = plannedRecovery.backoffMs.coerceAtLeast(1_000L)
                                                val waitMins = waitMs / 60_000L
                                                val waitSecs = (waitMs % 60_000L) / 1000L
                                                val waitMsg = "โควต้าโมเดลทุกตัวหมดชั่วคราว — ระบบจะรอโควต้าของ ${plannedRecovery.targetModelId} รีเซ็ต (อีก ${waitMins} นาที ${waitSecs} วินาที) แล้วปลุกทีมกลับมาทำงานต่อให้อัตโนมัติทันทีครับ"
                                                onStepLifecycleUpdate(
                                                    StepLifecycleUpdate(
                                                        projectId = project.projectId,
                                                        taskId = taskId,
                                                        stepId = runStep.stepId,
                                                        stepTitle = runStep.title,
                                                        agentId = prof.agentId,
                                                        agentDisplayName = prof.displayName,
                                                        phase = "RECOVERING",
                                                        detail = waitMsg,
                                                    ),
                                                )
                                                var wokenByPeriodicProbe = false
                                                val wokenByModelSwitch = interruptibleWait(
                                                    waitMs = waitMs,
                                                    watchedAgentId = prof.agentId,
                                                    sliceMs = 5_000L,
                                                    onSliceElapsed = {
                                                        val latest = taskStore.getTask(taskId)
                                                        if (latest == null || latest.ownerStopRequested || latest.pauseRequested ||
                                                            latest.status == PersistentTaskStatus.CANCELLED || latest.status == PersistentTaskStatus.PAUSED
                                                        ) {
                                                            false
                                                        } else {
                                                            taskStore.upsertTask(latest.copy(lastHeartbeatAt = nowProvider(), updatedAt = nowProvider()))
                                                            if (modelRecoveryProbeEngine.shouldRunPeriodicWaitProbe(
                                                                    providerId = plannedRecovery.targetProviderId,
                                                                    modelId = plannedRecovery.targetModelId,
                                                                    nowMs = nowProvider(),
                                                                )
                                                            ) {
                                                                val probeOutcome = modelRecoveryProbeEngine.probeModel(
                                                                    agentId = prof.agentId,
                                                                    providerId = plannedRecovery.targetProviderId,
                                                                    modelId = plannedRecovery.targetModelId,
                                                                    trigger = ModelVerificationTrigger.PERIODIC_RECOVERY_PROBE,
                                                                    stepId = runStep.stepId,
                                                                )
                                                                if (probeOutcome.verificationState.isUsable) {
                                                                    wokenByPeriodicProbe = true
                                                                    notifyAgentModelRetestPassed(
                                                                        agentId = prof.agentId,
                                                                        providerId = plannedRecovery.targetProviderId,
                                                                        modelId = plannedRecovery.targetModelId,
                                                                        latencyMs = probeOutcome.verificationState.latencyMs,
                                                                        diagnosis = probeOutcome.diagnosis,
                                                                        stepId = runStep.stepId,
                                                                        trigger = ModelVerificationTrigger.PERIODIC_RECOVERY_PROBE,
                                                                    )
                                                                    recoveryEngine.recordDecision(
                                                                        SupervisorDecisionRecord(
                                                                            taskId = taskId,
                                                                            stepId = runStep.stepId,
                                                                            agentId = prof.agentId,
                                                                            decisionType = SupervisorDecisionType.MODEL_RETEST_PASSED,
                                                                            reason = probeOutcome.verificationState.message,
                                                                            evidence = "Periodic wait probe passed (latencyMs=${probeOutcome.verificationState.latencyMs})",
                                                                            actionTaken = "Cancelled remaining quota wait and resumed immediately",
                                                                            result = "RESUMED_IMMEDIATELY",
                                                                        ),
                                                                    )
                                                                    false
                                                                } else {
                                                                    true
                                                                }
                                                            } else {
                                                                true
                                                            }
                                                        }
                                                    },
                                                )
                                                parallelRecoveryMutex.withLock {
                                                    recoveryEngine.clearFailedModelsForStep(runStep.stepId)
                                                    val latestProfile = registry.get(prof.agentId)
                                                    val userSwitchedModel = wokenByModelSwitch || wokenByPeriodicProbe || (
                                                        latestProfile != null && (
                                                            latestProfile.providerId != prof.providerId ||
                                                                latestProfile.modelId != prof.modelId
                                                            )
                                                        )
                                                    if (userSwitchedModel && latestProfile != null) {
                                                        val resumedMsg = if (wokenByPeriodicProbe) {
                                                            "ทดสอบโมเดล ${latestProfile.modelId} ผ่านแล้ว — เชื่อมต่อสำเร็จและเริ่มทำงานต่อทันที"
                                                        } else {
                                                            "ตรวจพบการเปลี่ยนโมเดลเป็น ${latestProfile.modelId} ที่พร้อมใช้งาน — ข้ามเวลารอโควต้าและเริ่มทำงานต่อทันที"
                                                        }
                                                        onStepLifecycleUpdate(
                                                            StepLifecycleUpdate(
                                                                projectId = project.projectId,
                                                                taskId = taskId,
                                                                stepId = runStep.stepId,
                                                                stepTitle = runStep.title,
                                                                agentId = latestProfile.agentId,
                                                                agentDisplayName = latestProfile.displayName,
                                                                phase = if (wokenByPeriodicProbe) "MODEL_RECONNECTED" else "PROGRESS",
                                                                detail = resumedMsg,
                                                            ),
                                                        )
                                                        if (!wokenByPeriodicProbe) {
                                                            recoveryEngine.recordDecision(
                                                                SupervisorDecisionRecord(
                                                                    taskId = taskId,
                                                                    stepId = runStep.stepId,
                                                                    agentId = latestProfile.agentId,
                                                                    decisionType = SupervisorDecisionType.TASK_RESUMED,
                                                                    reason = "User switched agent to verified model ${latestProfile.providerId}/${latestProfile.modelId} during parallel quota wait",
                                                                    evidence = "wokenByModelSwitch=$wokenByModelSwitch",
                                                                    actionTaken = "Cancelled remaining quota wait and resumed immediately on ${latestProfile.modelId}",
                                                                    result = "RESUMED_IMMEDIATELY",
                                                                ),
                                                            )
                                                        }
                                                    } else {
                                                        registry.register(
                                                            prof.copy(
                                                                providerId = plannedRecovery.targetProviderId,
                                                                modelId = plannedRecovery.targetModelId,
                                                                updatedAt = nowProvider(),
                                                            ),
                                                        )
                                                    }
                                                    taskStore.upsertStep(runStep.copy(status = StepStatus.READY, retryCount = 0))
                                                }
                                            }
                                            else -> Unit
                                        }
                                    }
                                } finally {
                                    locked.forEach { fileLockManager.releaseByAgentId(it, prof.agentId) }
                                    livenessMonitor.releaseLease(taskId, pStep.stepId, prof.agentId)
                                }
                            }
                        }.awaitAll()
                    }
                    updateSnapshot(taskId, SupervisorOperationalStatus.SUPERVISING, "อัปเดตความคืบหน้าหลังทำงานแบบขนานเสร็จสิ้น")
                    if (!anyLaunched) kotlinx.coroutines.delay(150)
                    continue
                }

                // A review step that a parallel worker already rejected must not be re-run: asking the
                // reviewer again lets a later "approved" answer silently erase the rejection. Its
                // persisted verdict is delivered to the sequential rejection path, which schedules the
                // developer fix and records REVISION_REQUESTED. It is preferred over any other runnable
                // step so the rejection is resolved before the batch moves on.
                val persistedRejection = runnableSteps.firstOrNull {
                    it.requiresReview && it.outputSummary.orEmpty().startsWith("REVIEW_REJECTED:")
                }
                val nextStep = persistedRejection ?: runnableSteps.firstOrNull()

                if (nextStep == null) {
                    // All currently planned steps finished -> run Independent Completion Verifier!
                    updateSnapshot(taskId, SupervisorOperationalStatus.VERIFYING, "Verifying deliverables, reviews, and tests")
                    val missing = evaluateCompletionGaps(task, allSteps, workspaceDir, requiredDeliverableFiles)
                    if (missing.isEmpty()) {
                        // Also consult AI Supervisor Advisor (with failover!) for any remaining semantic gaps
                        val advisorFollowUps = if (currentCiEvidence(taskId, allSteps, workspaceDir).isNotEmpty()) {
                            emptyList()
                        } else runAdvisorWithFailover(task, allSteps, workspaceDir)
                        if (advisorFollowUps.isEmpty()) {
                            val completedAt = nowProvider()
                            val completed = task.copy(
                                status = PersistentTaskStatus.COMPLETED,
                                completedAt = completedAt,
                                currentStepId = null,
                                executionLeaseOwner = null,
                                updatedAt = completedAt,
                            )
                            val allEvidence = taskStore.listVerificationEvidenceForTask(taskId)
                            val structuredSummary = TaskCompletionSummaryBuilder.build(
                                task = completed,
                                steps = allSteps,
                                evidence = allEvidence,
                                workspaceRoot = workspaceDir,
                                completedAtMs = completedAt,
                            )
                            val renderedSummary = structuredSummary.renderMarkdown()

                            // 1. Commit terminal COMPLETED state to SQLite and clear active task pointers
                            taskStore.upsertTask(completed)
                            // 2. Permanently commit workspace `.orqen/state/execution.json` & `parts.json`
                            //    as COMPLETED with the summary BEFORE notifying completion so reopening
                            //    the project never resurrects finished work as pending.
                            runCatching {
                                MultiPartPlanManager.markExecutionCompleted(
                                    workspaceDir = workspaceDir,
                                    planIdFallback = task.planId.orEmpty().ifBlank { "plan-${task.taskId}" },
                                    completionSummary = renderedSummary,
                                )
                            }
                            // 3. Clear in-memory active tracking & lingering locks BEFORE emitting completion
                            activeSupervisedTasks.remove(taskId)
                            AgentSlot.entries.forEach { fileLockManager.releaseAllForAgent(it) }

                            recoveryEngine.recordDecision(
                                SupervisorDecisionRecord(
                                    taskId = taskId,
                                    decisionType = SupervisorDecisionType.TASK_COMPLETED,
                                    reason = "All deliverables, reviews, tests, and acceptance criteria verified.",
                                    evidence = "${allSteps.size} steps completed, ${requiredDeliverableFiles.size} deliverable(s) verified",
                                    actionTaken = "Transition task to COMPLETED and purged active state",
                                    result = "COMPLETED",
                                ),
                            )
                            memoryManager.distillFromDecision(
                                projectId = project.projectId,
                                taskId = taskId,
                                decisionTitle = "Task Completed: ${task.title.take(64)}",
                                reason = "All ${allSteps.size} steps, reviews, and tests passed verification",
                                actionTaken = "Marked task COMPLETED and persisted learnings",
                                result = "COMPLETED",
                            )
                            updateSnapshot(taskId, SupervisorOperationalStatus.COMPLETED, "Verified complete")
                            val leader = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
                                .firstOrNull { it.role.contains("manager", ignoreCase = true) || it.role.contains("supervisor", ignoreCase = true) }
                            onStepLifecycleUpdate(
                                StepLifecycleUpdate(
                                    projectId = project.projectId,
                                    taskId = taskId,
                                    stepId = "",
                                    stepTitle = completed.title,
                                    agentId = leader?.agentId ?: "agent-01",
                                    agentDisplayName = leader?.displayName ?: "SPV",
                                    phase = "COMPLETED",
                                    detail = renderedSummary,
                                ),
                            )
                            return completed
                        } else if (replanAttempts < limits.maxReplanAttempts) {
                            replanAttempts++
                            appendFollowUpSteps(task, team, allSteps, advisorFollowUps, "Advisor identified missing requirements")
                            continue
                        } else if (limits.autoRecoverFromBlocks && consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks) {
                            val currentSig = computeTaskProgressSignature(taskId, allSteps)
                            if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                consecutiveAutoUnblocks = 0
                            }
                            lastUnblockProgressSignature = currentSig
                            consecutiveAutoUnblocks++
                            val unblocked = performAutonomousUnblock(
                                task = task,
                                project = project,
                                workspaceDir = workspaceDir,
                                reason = "Exceeded max replan attempts (${limits.maxReplanAttempts}) with remaining missing requirements.",
                                attempt = consecutiveAutoUnblocks,
                                verificationCycle = verificationCycle,
                                retryGate = retryGate,
                                retryScopeKey = retryScopeKey,
                            )
                            if (unblocked) {
                                replanAttempts = 0
                                lastReplanProgressSignature = null
                                appendFollowUpSteps(
                                    task,
                                    team,
                                    allSteps,
                                    advisorFollowUps,
                                    "Supervisor auto-unblock #$consecutiveAutoUnblocks: addressing remaining missing requirements",
                                )
                                continue
                            }
                            return blockTask(task, "Exceeded max replan attempts (${limits.maxReplanAttempts}) with remaining missing requirements.")
                        } else {
                            return blockTask(task, "Exceeded max replan attempts (${limits.maxReplanAttempts}) with remaining missing requirements.")
                        }
                    }

                    // Deterministic Completion Verifier found missing deliverables/tests/reviews -> auto-replan!
                    val progressSignature = "${allSteps.count { it.status == StepStatus.COMPLETED }}:${taskStore.listVerificationEvidenceForTask(taskId).size}:${collabStore.listReviewsForTask(taskId).size}"
                    if (replanAttempts > 0 && lastReplanProgressSignature == progressSignature) {
                        if (limits.autoRecoverFromBlocks && consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks) {
                            val currentSig = computeTaskProgressSignature(taskId, allSteps)
                            if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                consecutiveAutoUnblocks = 0
                            }
                            lastUnblockProgressSignature = currentSig
                            consecutiveAutoUnblocks++
                            val unblocked = performAutonomousUnblock(
                                task = task,
                                project = project,
                                workspaceDir = workspaceDir,
                                reason = "Zero forward progress across replan cycles. Remaining gaps: ${missing.joinToString(" | ")}",
                                attempt = consecutiveAutoUnblocks,
                                verificationCycle = verificationCycle,
                                retryGate = retryGate,
                                retryScopeKey = retryScopeKey,
                            )
                            if (unblocked) {
                                replanAttempts = 0
                                lastReplanProgressSignature = null
                                val followUpSteps = buildRemediationSteps(task, team, allSteps, missing, requiredDeliverableFiles)
                                if (followUpSteps.isNotEmpty()) {
                                    appendFollowUpSteps(
                                        task,
                                        team,
                                        allSteps,
                                        followUpSteps,
                                        "Supervisor auto-unblock #$consecutiveAutoUnblocks (root-cause diagnosis required): ${missing.joinToString("; ")}",
                                    )
                                    continue
                                }
                            }
                        }
                        return blockTask(task, "Stopped safely: zero forward progress across consecutive recovery/replan cycles. Remaining gaps: ${missing.joinToString(" | ")}")
                    }
                    if (replanAttempts < limits.maxReplanAttempts) {
                        replanAttempts++
                        lastReplanProgressSignature = progressSignature
                        updateMetrics(taskId) { it.copy(replanCount = it.replanCount + 1) }
                        val followUpSteps = buildRemediationSteps(task, team, allSteps, missing, requiredDeliverableFiles)
                        if (followUpSteps.isNotEmpty()) {
                            appendFollowUpSteps(task, team, allSteps, followUpSteps, "Missing completion criteria: ${missing.joinToString("; ")}")
                            continue
                        }
                    }
                    if (limits.autoRecoverFromBlocks && consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks) {
                        val currentSig = computeTaskProgressSignature(taskId, allSteps)
                        if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                            consecutiveAutoUnblocks = 0
                        }
                        lastUnblockProgressSignature = currentSig
                        consecutiveAutoUnblocks++
                        val unblocked = performAutonomousUnblock(
                            task = task,
                            project = project,
                            workspaceDir = workspaceDir,
                            reason = "Verification incomplete: ${missing.joinToString(" | ")}",
                            attempt = consecutiveAutoUnblocks,
                            verificationCycle = verificationCycle,
                            retryGate = retryGate,
                            retryScopeKey = retryScopeKey,
                        )
                        if (unblocked) {
                            replanAttempts = 0
                            lastReplanProgressSignature = null
                            val followUpSteps = buildRemediationSteps(task, team, allSteps, missing, requiredDeliverableFiles)
                            if (followUpSteps.isNotEmpty()) {
                                appendFollowUpSteps(
                                    task,
                                    team,
                                    allSteps,
                                    followUpSteps,
                                    "Supervisor auto-unblock #$consecutiveAutoUnblocks: ${missing.joinToString("; ")}",
                                )
                                continue
                            }
                        }
                    }
                    return blockTask(task, "Verification incomplete: ${missing.joinToString(" | ")}")
                }

                // 5. Idempotency skip (never repeat already-completed side effects on restart!)
                val existingIdem = taskStore.findIdempotency(nextStep.idempotencyKey)
                if (existingIdem != null) {
                    taskStore.upsertStep(
                        nextStep.copy(
                            status = StepStatus.COMPLETED,
                            outputSummary = existingIdem.resultSummary,
                            completedAt = existingIdem.completedAt,
                        ),
                    )
                    continue
                }

                // 6. Resolve active agent profile with Strict Role Ownership Enforcement
                val teamProfiles = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
                val leaderProfile = teamProfiles.firstOrNull { "lead" in it.capabilities || "architect" in it.capabilities }
                var effectiveStep = nextStep
                if (!parallelSwarmEnabled && !effectiveStep.requiresReview && leaderProfile != null && effectiveStep.assignedAgentId == leaderProfile.agentId && teamProfiles.size > 1) {
                    val enforcedDev = capabilityResolver.selectBestAgent(
                        candidates = teamProfiles,
                        requiredCapabilities = setOf("code"),
                        excludeAgentIds = setOf(leaderProfile.agentId),
                    ) ?: teamProfiles.firstOrNull { it.agentId != leaderProfile.agentId && ("code" in it.capabilities || it.role.contains("dev", ignoreCase = true)) }
                    if (enforcedDev != null) {
                        effectiveStep = effectiveStep.copy(assignedAgentId = enforcedDev.agentId)
                        taskStore.upsertStep(effectiveStep)
                        taskStore.insertTaskEvent(
                            TaskEventEntity(
                                taskId = taskId,
                                stepId = effectiveStep.stepId,
                                eventType = "ROLE_ENFORCEMENT_REDIRECTED",
                                eventPayload = "Implementation step '${effectiveStep.title}' redirected from SPV (${leaderProfile.agentId}) to Developer (${enforcedDev.agentId}).",
                            ),
                        )
                    }
                }
                val agentProfile = teamProfiles.firstOrNull { it.agentId == effectiveStep.assignedAgentId }
                    ?: teamProfiles.firstOrNull()
                    ?: return blockTask(task, "No enabled agents available in team '${team.teamName}'.")

                // 7. Acquire exclusive execution lease & file locks
                val executionId = "exec-${UUID.randomUUID().toString().take(10)}"
                val lease = livenessMonitor.tryAcquireLease(taskId, nextStep.stepId, agentProfile.agentId, ttlMs = timeoutPolicy.agentExecutionTimeoutMs, nowMs = nowProvider())
                if (lease == null) {
                    delayFn(100L)
                    continue
                }

                val lockSlot = AgentSlot.fromId(agentProfile.agentId) ?: AgentSlot.AGENT_1
                val acquiredLocks = mutableListOf<String>()
                var lockError: String? = null
                for (path in nextStep.targetFiles) {
                    when (val res = fileLockManager.tryAcquire(path, lockSlot, taskId, "Step ${nextStep.title}")) {
                        is LockAcquisitionResult.Success -> acquiredLocks.add(path)
                        is LockAcquisitionResult.Conflict -> {
                            lockError = "File '$path' locked by ${res.lockedBy.defaultName}"
                            break
                        }
                        is LockAcquisitionResult.Error -> {
                            lockError = res.message
                            break
                        }
                    }
                }
                if (lockError != null) {
                    acquiredLocks.forEach { fileLockManager.release(it, lockSlot) }
                    livenessMonitor.releaseLease(taskId, nextStep.stepId, agentProfile.agentId)
                    delayFn(100L)
                    continue
                }

                // 8. Execute step via real RuntimeStepExecutionAdapter with HealthMonitor + Watchdog
                val assignmentEnvelope = TaskAssignmentEnvelope(
                    taskId = taskId,
                    planId = task.planId ?: "plan-$taskId",
                    planVersion = task.planVersion,
                    partId = nextStep.partId ?: "part-${nextStep.sequenceNumber}",
                    stepId = nextStep.stepId,
                    assignmentId = "asgn-${nextStep.stepId}-r${nextStep.retryCount}",
                    assignedAgentId = agentProfile.agentId,
                    specificationPath = ".orqen/plan/overview.md",
                    specificationContent = nextStep.description,
                    immutableUserGoal = task.description.ifBlank { task.title },
                    currentScope = nextStep.title,
                    expectedDeliverables = nextStep.targetFiles,
                    dependencies = nextStep.dependencies,
                )
                if (!assignmentLedger.registerAssignment(assignmentEnvelope)) {
                    acquiredLocks.forEach { fileLockManager.release(it, lockSlot) }
                    livenessMonitor.releaseLease(taskId, nextStep.stepId, agentProfile.agentId)
                    delayFn(100L)
                    continue
                }
                if (!nextStep.requiresReview && !nextStep.partId.isNullOrBlank()) {
                    runCatching {
                        MultiPartPlanManager.loadPlan(workspaceDir)?.let { mpPlan ->
                            MultiPartPlanManager.beginPartExecution(workspaceDir, mpPlan, nextStep.partId)
                        }
                    }
                }
                val totalPlannedSteps = allSteps.size.coerceAtLeast(nextStep.sequenceNumber)
                val retrySuffix = if (nextStep.retryCount > 0) " (ลองใหม่รอบที่ ${nextStep.retryCount + 1})" else ""
                val stepOperationalStatus = if (effectiveStep.requiresReview) {
                    SupervisorOperationalStatus.VERIFYING
                } else {
                    SupervisorOperationalStatus.SUPERVISING
                }
                val stepPhase = if (effectiveStep.requiresReview) "REVIEW" else "IMPLEMENTATION"
                updateSnapshot(
                    taskId = taskId,
                    status = stepOperationalStatus,
                    detail = "ขั้นตอน ${effectiveStep.sequenceNumber}/$totalPlannedSteps: ${effectiveStep.title}$retrySuffix (${agentProfile.displayName} / ${agentProfile.modelId})",
                    activeAgentId = agentProfile.agentId,
                    activeAgentName = agentProfile.displayName,
                    activeStepTitle = effectiveStep.title,
                    activePhase = stepPhase,
                )
                val startKey = "${effectiveStep.stepId}:${agentProfile.agentId}"
                if (emittedStartedSteps.add(startKey)) {
                    onStepLifecycleUpdate(
                        StepLifecycleUpdate(
                            projectId = task.projectId,
                            taskId = taskId,
                            stepId = effectiveStep.stepId,
                            stepTitle = effectiveStep.title,
                            agentId = agentProfile.agentId,
                            agentDisplayName = agentProfile.displayName,
                            phase = "STARTED",
                            detail = "เริ่มขั้นตอนที่ ${effectiveStep.sequenceNumber}/$totalPlannedSteps: ${effectiveStep.title}$retrySuffix (ใช้โมเดล ${agentProfile.modelId})",
                            stepNumber = effectiveStep.sequenceNumber,
                            totalSteps = totalPlannedSteps,
                        ),
                    )
                }
                val runningStep = effectiveStep.copy(status = StepStatus.RUNNING, startedAt = effectiveStep.startedAt ?: nowProvider())
                val execRecord = AgentExecutionEntity(
                    executionId = executionId,
                    taskId = taskId,
                    stepId = nextStep.stepId,
                    agentId = agentProfile.agentId,
                    providerId = agentProfile.providerId,
                    modelId = agentProfile.modelId,
                    executionStatus = "RUNNING",
                )
                taskStore.runInTransaction {
                    taskStore.upsertStep(runningStep)
                    taskStore.insertExecution(execRecord)
                    taskStore.upsertTask(task.copy(currentStepId = runningStep.stepId, lastHeartbeatAt = nowProvider(), updatedAt = nowProvider()))
                }

                healthMonitor.recordEvent(
                    AgentProgressEvent(
                        taskId = taskId,
                        subtaskId = runningStep.stepId,
                        agentId = agentProfile.agentId,
                        executionId = executionId,
                        eventType = ProgressEventType.STARTED,
                        details = "Started '${runningStep.title}'",
                        providerId = agentProfile.providerId,
                        modelId = agentProfile.modelId,
                        timestampMs = nowProvider(),
                    ),
                )

                val beforeSnap = checkpointManager.snapshotWorkspace(workspaceDir)
                val latestCheckpoint = taskStore.getLatestCheckpoint(taskId)
                val compactContext = TaskContextBuilder.buildAgentStepContext(
                    project = project,
                    task = task,
                    step = runningStep,
                    allSteps = allSteps,
                    latestCheckpoint = latestCheckpoint,
                    communicationManager = communicationManager,
                    reviewFeedback = collabStore.listReviewsForTask(taskId),
                    memoryManager = memoryManager,
                    intelligenceCoordinator = intelligenceCoordinator,
                )

                val adapter = RuntimeStepExecutionAdapter(
                    runtime = runtime,
                    providerConfigResolver = providerConfigResolver,
                    communicationManager = communicationManager,
                    stepTimeoutMs = timeoutPolicy.forProvider(agentProfile.providerId).agentExecutionTimeoutMs,
                    mcpManager = mcpManager,
                    teamRosterProvider = {
                        teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
                            .map(AgentProfileMapper::toDynamicProfile)
                    },
                    priorTestEvidenceLookup = { id, deps -> priorPassingTestEvidence(id, deps + runningStep.stepId, workspaceDir) },
                    onProgress = { tid, sid, aid, prog ->
                        val (evType, toolName, cleanDetails) = when {
                            prog.startsWith("TOOL_STARTED:") -> {
                                val parts = prog.removePrefix("TOOL_STARTED:").split(":", limit = 2)
                                Triple(ProgressEventType.TOOL_STARTED, parts[0].trim(), parts.getOrElse(1) { "" }.take(200))
                            }
                            prog.startsWith("TOOL_COMPLETED:") -> {
                                val tName = prog.removePrefix("TOOL_COMPLETED:").trim()
                                Triple(ProgressEventType.TOOL_COMPLETED, tName, "Tool completed: $tName")
                            }
                            prog.startsWith("HEARTBEAT") -> {
                                Triple(ProgressEventType.HEARTBEAT, null, prog.take(200))
                            }
                            else -> Triple(ProgressEventType.PROGRESS, null, prog.take(200))
                        }
                        healthMonitor.recordEvent(
                            AgentProgressEvent(
                                taskId = tid,
                                subtaskId = sid,
                                agentId = aid,
                                executionId = executionId,
                                eventType = evType,
                                details = cleanDetails,
                                toolName = toolName,
                                providerId = agentProfile.providerId,
                                modelId = agentProfile.modelId,
                                timestampMs = nowProvider(),
                            ),
                        )
                        onStepLifecycleUpdate(
                            StepLifecycleUpdate(
                                projectId = task.projectId,
                                taskId = tid,
                                stepId = sid,
                                stepTitle = runningStep.title,
                                agentId = aid,
                                agentDisplayName = agentProfile.displayName,
                                phase = "PROGRESS",
                                detail = cleanDetails,
                            ),
                        )
                    },
                )

                val stepExecStartMs = nowProvider()
                val accessibleImages = TaskAttachmentCodec.resolveAccessibleFiles(task.taskMemory, workspaceDir)
                // A verdict already produced by a parallel worker is delivered, not re-asked. Asking
                // the reviewer again would let a later approval erase a recorded rejection.
                val persistedReviewVerdict = runningStep
                    .takeIf { it.requiresReview }
                    ?.outputSummary
                    ?.takeIf { it.startsWith("REVIEW_REJECTED:") }
                val output = try {
                    if (persistedReviewVerdict != null) {
                        StepExecutionOutput(
                            success = true,
                            summary = persistedReviewVerdict,
                            reviewApproved = false,
                            reviewFeedback = persistedReviewVerdict.removePrefix("REVIEW_REJECTED:").trim(),
                        )
                    } else {
                        val stepInput = StepExecutionInput(
                            task = task,
                            step = runningStep,
                            agent = AgentProfileMapper.toDynamicProfile(agentProfile),
                            workspaceDir = workspaceDir,
                            compactContext = compactContext,
                            latestCheckpoint = latestCheckpoint,
                            imageFiles = accessibleImages,
                        )
                        executeVerificationAware(stepInput, adapter::executeStep)
                    }
                } catch (cancel: CancellationException) {
                    assignmentLedger.releaseActive(assignmentEnvelope.assignmentId)
                    healthMonitor.recordEvent(
                        AgentProgressEvent(
                            taskId = taskId,
                            subtaskId = runningStep.stepId,
                            agentId = agentProfile.agentId,
                            executionId = executionId,
                            eventType = ProgressEventType.CANCELLED,
                            details = "Cancelled",
                            timestampMs = nowProvider(),
                        ),
                    )
                    throw cancel
                } finally {
                    acquiredLocks.forEach { fileLockManager.release(it, lockSlot) }
                    livenessMonitor.releaseLease(taskId, runningStep.stepId, agentProfile.agentId)
                }
                val stepElapsedMs = (nowProvider() - stepExecStartMs).coerceAtLeast(0L)
                sessionActiveExecutionMs += stepElapsedMs
                val isSpvStep = (leaderProfile != null && agentProfile.agentId == leaderProfile.agentId) || runningStep.requiresReview
                updateMetrics(taskId) { m ->
                    m.copy(
                        activeExecutionDurationMs = m.activeExecutionDurationMs + stepElapsedMs,
                        reviewDurationMs = if (runningStep.requiresReview) m.reviewDurationMs + stepElapsedMs else m.reviewDurationMs,
                        totalInputTokens = m.totalInputTokens + output.inputTokens,
                        totalOutputTokens = m.totalOutputTokens + output.outputTokens,
                    )
                }
                if (output.remoteBlocked) {
                    taskStore.upsertStep(runningStep.copy(status = StepStatus.READY, outputSummary = output.summary))
                    assignmentLedger.releaseActive(assignmentEnvelope.assignmentId)
                    return blockTask(task, output.summary)
                }
                if (output.success) {
                    if (isSpvStep) spvConnectionStates[taskId] = ModelConnectionState.CONNECTED
                    else devConnectionStates[taskId] = ModelConnectionState.CONNECTED
                }

                val afterSnap = checkpointManager.snapshotWorkspace(workspaceDir)
                val changedFiles = (output.modifiedFiles + checkpointManager.diffSnapshots(beforeSnap, afterSnap)).distinct().sorted()
                persistStepVerificationEvidence(taskId, runningStep, output, changedFiles, workspaceDir)
                val verificationOutcome = verifyStepOutput(runningStep, output, workspaceDir)
                val verificationFailed = output.success && verificationOutcome != null && !verificationOutcome.passed

                // P0 Fix: Explicit REVIEW_REJECTED must always route to the Developer fix + Re-Review
                // cycle even if tests failed or were not yet passing (verificationFailed == true).
                // A reviewer that ran the tests and recorded a FAILING result has produced a test
                // failure, not a review verdict: the evidence must drive the fix-and-retest path below.
                // Treating it as a review rejection would hide the real failing test behind a "please
                // review differently" loop that can never make the suite pass.
                val hasFailingTestEvidence = output.testEvidence.any {
                    !it.passedVerification()
                }
                val isExplicitReviewRejection = output.success && runningStep.requiresReview &&
                    !output.reviewApproved && !hasFailingTestEvidence
                if (output.success && (!verificationFailed || isExplicitReviewRejection)) {
                    assignmentLedger.validateAndComplete(
                        assignmentId = assignmentEnvelope.assignmentId,
                        partId = assignmentEnvelope.partId,
                        stepId = assignmentEnvelope.stepId,
                    )
                    recoveryEngine.resetProviderFailures(agentProfile.providerId)
                    modelRecoveryProbeEngine.clearStepBudget(runningStep.stepId)
                    healthMonitor.recordEvent(
                        AgentProgressEvent(
                            taskId = taskId,
                            subtaskId = runningStep.stepId,
                            agentId = agentProfile.agentId,
                            executionId = executionId,
                            eventType = ProgressEventType.COMPLETED,
                            details = "Completed (${changedFiles.size} modified file(s))",
                            providerId = agentProfile.providerId,
                            modelId = agentProfile.modelId,
                            timestampMs = nowProvider(),
                        ),
                    )

                    // Handle Reviewer Rejection -> schedule corrective Dev fix + Re-Review!
                    if (runningStep.requiresReview && !output.reviewApproved) {
                        val stepPartKey = runningStep.partId ?: runningStep.stepId
                        if (currentVerificationPartKey != null && currentVerificationPartKey != stepPartKey) {
                            verificationCycle.resetForNewCycle(nowProvider())
                        }
                        currentVerificationPartKey = stepPartKey

                        // A reviewer that says "approved" but supplies no real test evidence is not a
                        // code defect: there is nothing for the developer to fix. Scheduling a dev
                        // repair round would find no file to change, waste the entire repair budget
                        // and end with a misleading "repair round limit reached" explanation. The
                        // truthful diagnosis is that verification evidence is missing.
                        val missingEvidenceReason = missingTestEvidenceReason(verificationOutcome, output.summary)
                        if (missingEvidenceReason != null) {
                            var evidenceRecheck = verificationCycle.beginEvidenceRecheck(nowProvider())
                            if (!evidenceRecheck.allowed && (limits.autoRecoverFromBlocks || limits.autoContinueAfterCheckpoint) &&
                                consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks
                            ) {
                                val currentSig = computeTaskProgressSignature(taskId, allSteps)
                                if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                    consecutiveAutoUnblocks = 0
                                }
                                lastUnblockProgressSignature = currentSig
                                consecutiveAutoUnblocks++
                                val unblocked = performAutonomousUnblock(
                                    task = task,
                                    project = project,
                                    workspaceDir = workspaceDir,
                                    reason = "$missingEvidenceReason Escalated: ${evidenceRecheck.reason}",
                                    attempt = consecutiveAutoUnblocks,
                                    verificationCycle = verificationCycle,
                                    retryGate = retryGate,
                                    retryScopeKey = retryScopeKey,
                                )
                                if (unblocked) {
                                    evidenceRecheck = verificationCycle.beginEvidenceRecheck(nowProvider())
                                }
                            }
                            if (!evidenceRecheck.allowed) {
                                taskStore.upsertStep(
                                    runningStep.copy(
                                        status = StepStatus.BLOCKED,
                                        outputSummary = "MISSING_TEST_EVIDENCE: $missingEvidenceReason",
                                        completedAt = nowProvider(),
                                    ),
                                )
                                return blockTask(task, "$missingEvidenceReason Escalated: ${evidenceRecheck.reason}")
                            }
                            val nextSeq = (allSteps.maxOfOrNull { it.sequenceNumber } ?: 0) + 1
                            val recheckStep = TaskStepEntity(
                                taskId = taskId,
                                sequenceNumber = nextSeq,
                                title = "Run real verification tests: ${runningStep.title}",
                                description = "The previous review approved the work but produced no real test " +
                                    "execution evidence. Run the actual test command and report its exit code. " +
                                    "Prose 'TESTS_PASSED' is never accepted as proof.",
                                assignedAgentId = agentProfile.agentId,
                                status = StepStatus.PENDING,
                                dependencies = listOf(runningStep.stepId),
                                targetFiles = runningStep.targetFiles,
                                requiresReview = runningStep.requiresReview,
                                partId = runningStep.partId,
                            )
                            taskStore.runInTransaction {
                                taskStore.upsertStep(
                                    runningStep.copy(
                                        status = StepStatus.COMPLETED,
                                        outputSummary = "MISSING_TEST_EVIDENCE: $missingEvidenceReason",
                                        completedAt = nowProvider(),
                                    ),
                                )
                                taskStore.updateExecution(execRecord.copy(executionStatus = "MISSING_TEST_EVIDENCE", completedAt = nowProvider()))
                                taskStore.upsertStep(recheckStep)
                                taskStore.insertTaskEvent(
                                    TaskEventEntity(
                                        taskId = taskId,
                                        stepId = runningStep.stepId,
                                        eventType = "VERIFICATION_EVIDENCE_MISSING",
                                        eventPayload = missingEvidenceReason,
                                    ),
                                )
                            }
                            retryGate.release(retryScopeKey)
                            continue
                        }
                        val finding = ActionableFinding(
                            summary = (output.reviewFeedback ?: output.summary).take(600),
                            file = runningStep.targetFiles.firstOrNull(),
                            blocking = true,
                        )
                        var rejectionRecord = verificationCycle.recordReview(
                            approved = false,
                            findings = listOf(finding),
                            nowMillis = nowProvider(),
                        )
                        if (!rejectionRecord.allowed && (limits.autoRecoverFromBlocks || limits.autoContinueAfterCheckpoint) &&
                            consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks
                        ) {
                            val currentSig = computeTaskProgressSignature(taskId, allSteps)
                            if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                consecutiveAutoUnblocks = 0
                            }
                            lastUnblockProgressSignature = currentSig
                            consecutiveAutoUnblocks++
                            val unblocked = performAutonomousUnblock(
                                task = task,
                                project = project,
                                workspaceDir = workspaceDir,
                                reason = "Review cycle escalation: ${rejectionRecord.reason}",
                                attempt = consecutiveAutoUnblocks,
                                verificationCycle = verificationCycle,
                                retryGate = retryGate,
                                retryScopeKey = retryScopeKey,
                            )
                            if (unblocked) {
                                rejectionRecord = verificationCycle.recordReview(
                                    approved = false,
                                    findings = listOf(finding),
                                    nowMillis = nowProvider(),
                                )
                            }
                        }
                        if (!rejectionRecord.allowed) {
                            return blockTask(task, "Review cycle escalation: ${rejectionRecord.reason}")
                        }
                        if (!retryGate.tryClaim(retryScopeKey)) {
                            retryGate.release(retryScopeKey)
                            if (!retryGate.tryClaim(retryScopeKey)) {
                                return blockTask(
                                    task,
                                    "A review repair for this task is already in flight; refusing to start a duplicate retry.",
                                )
                            }
                        }
                        var repairReservation = verificationCycle.beginRepair(nowProvider())
                        if (!repairReservation.allowed && (limits.autoRecoverFromBlocks || limits.autoContinueAfterCheckpoint) &&
                            consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks
                        ) {
                            val currentSig = computeTaskProgressSignature(taskId, allSteps)
                            if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                consecutiveAutoUnblocks = 0
                            }
                            lastUnblockProgressSignature = currentSig
                            consecutiveAutoUnblocks++
                            val unblocked = performAutonomousUnblock(
                                task = task,
                                project = project,
                                workspaceDir = workspaceDir,
                                reason = "Review cycle escalation: ${repairReservation.reason}",
                                attempt = consecutiveAutoUnblocks,
                                verificationCycle = verificationCycle,
                                retryGate = retryGate,
                                retryScopeKey = retryScopeKey,
                            )
                            if (unblocked) {
                                verificationCycle.recordReview(
                                    approved = false,
                                    findings = listOf(finding),
                                    nowMillis = nowProvider(),
                                )
                                retryGate.tryClaim(retryScopeKey)
                                repairReservation = verificationCycle.beginRepair(nowProvider())
                            }
                        }
                        if (!repairReservation.allowed) {
                            retryGate.release(retryScopeKey)
                            return blockTask(task, "Review cycle escalation: ${repairReservation.reason}")
                        }
                        var expansion = verificationCycle.checkExpansion(2, nowProvider())
                        if (!expansion.allowed && (limits.autoRecoverFromBlocks || limits.autoContinueAfterCheckpoint) &&
                            consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks
                        ) {
                            val currentSig = computeTaskProgressSignature(taskId, allSteps)
                            if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                consecutiveAutoUnblocks = 0
                            }
                            lastUnblockProgressSignature = currentSig
                            consecutiveAutoUnblocks++
                            val unblocked = performAutonomousUnblock(
                                task = task,
                                project = project,
                                workspaceDir = workspaceDir,
                                reason = "Review cycle escalation: ${expansion.reason}",
                                attempt = consecutiveAutoUnblocks,
                                verificationCycle = verificationCycle,
                                retryGate = retryGate,
                                retryScopeKey = retryScopeKey,
                            )
                            if (unblocked) {
                                verificationCycle.recordReview(
                                    approved = false,
                                    findings = listOf(finding),
                                    nowMillis = nowProvider(),
                                )
                                retryGate.tryClaim(retryScopeKey)
                                verificationCycle.beginRepair(nowProvider())
                                expansion = verificationCycle.checkExpansion(2, nowProvider())
                            }
                        }
                        if (!expansion.allowed) {
                            retryGate.release(retryScopeKey)
                            return blockTask(task, "Review cycle escalation: ${expansion.reason}")
                        }
                        val leaderId = teamProfiles.firstOrNull { "lead" in it.capabilities || "architect" in it.capabilities }?.agentId
                        val devAgent = capabilityResolver.selectBestAgent(
                            candidates = teamProfiles,
                            requiredCapabilities = setOf("code"),
                            excludeAgentIds = setOfNotNull(agentProfile.agentId, leaderId),
                        ) ?: capabilityResolver.selectBestAgent(
                            candidates = teamProfiles,
                            requiredCapabilities = setOf("code"),
                            excludeAgentIds = setOf(agentProfile.agentId),
                        ) ?: agentProfile

                        reviewManager.submitReview(
                            taskId = taskId,
                            reviewerAgentId = agentProfile.agentId,
                            implementingAgentId = devAgent.agentId,
                            reviewedExecutionId = executionId,
                            reviewedStepId = runningStep.stepId,
                            outcome = ReviewOutcome.CHANGES_REQUESTED,
                            findings = listOf(output.reviewFeedback ?: output.summary),
                            severity = ReviewSeverity.HIGH,
                            requiredChanges = listOf(output.reviewFeedback ?: "Address reviewer findings"),
                            requireIndependentReviewer = (agentProfile.agentId != devAgent.agentId),
                        )
                        recoveryEngine.recordDecision(
                            SupervisorDecisionRecord(
                                taskId = taskId,
                                stepId = runningStep.stepId,
                                agentId = devAgent.agentId,
                                executionId = executionId,
                                decisionType = SupervisorDecisionType.REVISION_REQUESTED,
                                reason = "Reviewer ${agentProfile.displayName} rejected work: ${output.reviewFeedback.orEmpty()}",
                                evidence = output.summary.take(200),
                                actionTaken = "Scheduled fix step for ${devAgent.agentId} + re-review for ${agentProfile.agentId}",
                                result = "SCHEDULED",
                            ),
                        )
                        val nextSeq = (allSteps.maxOfOrNull { it.sequenceNumber } ?: 0) + 1
                        val feedbackBody = output.reviewFeedback ?: "Address reviewer findings"
                        communicationManager.sendDirect(
                            taskId = taskId,
                            fromAgentId = agentProfile.agentId,
                            toAgentId = devAgent.agentId,
                            type = AgentMessageKind.CHANGE_REQUEST,
                            content = "REVIEW_REJECTED on '${runningStep.title}': $feedbackBody",
                            relatedStepId = runningStep.stepId,
                        )
                        val baseStepTitle = stripReviewTitlePrefixes(runningStep.title)
                        val fixStep = TaskStepEntity(
                            taskId = taskId,
                            sequenceNumber = nextSeq,
                            title = "Fix review feedback: $baseStepTitle",
                            description = feedbackBody,
                            assignedAgentId = devAgent.agentId,
                            status = StepStatus.READY,
                            dependencies = listOf(runningStep.stepId),
                            targetFiles = runningStep.targetFiles,
                            requiresReview = false,
                            partId = runningStep.partId,
                        )
                        val reReviewStep = TaskStepEntity(
                            taskId = taskId,
                            sequenceNumber = nextSeq + 1,
                            title = "Re-verify: $baseStepTitle",
                            description = "Independently verify fixes and run real tests for $baseStepTitle",
                            assignedAgentId = runningStep.assignedAgentId,
                            status = StepStatus.PENDING,
                            dependencies = listOf(fixStep.stepId),
                            targetFiles = runningStep.targetFiles,
                            requiresReview = true,
                            partId = runningStep.partId,
                        )
                        taskStore.runInTransaction {
                            taskStore.upsertStep(runningStep.copy(status = StepStatus.COMPLETED, outputSummary = "REJECTED: ${output.reviewFeedback}", completedAt = nowProvider()))
                            taskStore.updateExecution(execRecord.copy(executionStatus = "REVIEW_REJECTED", completedAt = nowProvider()))
                            taskStore.upsertStep(fixStep)
                            taskStore.upsertStep(reReviewStep)
                        }
                        onStepLifecycleUpdate(
                            StepLifecycleUpdate(
                                projectId = project.projectId,
                                taskId = taskId,
                                stepId = runningStep.stepId,
                                stepTitle = runningStep.title,
                                agentId = agentProfile.agentId,
                                agentDisplayName = agentProfile.displayName,
                                phase = "REVIEW_REJECTED",
                                detail = "ตรวจสอบ '${runningStep.title}' เสร็จแล้วครับ พบปัญหาที่ต้องแก้ไข:\n${feedbackBody.take(360)}\n\nกำลังส่งต่อให้ ${devAgent.displayName} แก้ไขและจะตรวจสอบซ้ำอีกครั้งครับ",
                                modifiedFiles = changedFiles,
                                stepNumber = runningStep.sequenceNumber,
                                totalSteps = allSteps.size + 2,
                            ),
                        )
                        // The scheduled fix + re-review steps are themselves the in-flight marker, so
                        // the concurrency claim is released here. Holding it would refuse every later
                        // rejection as a "duplicate" and block the task for the wrong reason.
                        retryGate.release(retryScopeKey)
                        continue
                    }

                    // Record review approval if review step passed
                    if (runningStep.requiresReview && output.reviewApproved) {
                        // A review passed: reset the verification cycle budget & auto-unblock counter
                        // so subsequent parts start with a clean cycle clock and repair budget.
                        verificationCycle.resetForNewCycle(nowProvider())
                        currentVerificationPartKey = null
                        consecutiveAutoUnblocks = 0
                        val implAgentId = allSteps.lastOrNull { it.stepId in runningStep.dependencies && it.assignedAgentId != agentProfile.agentId }?.assignedAgentId
                            ?: teamProfiles.firstOrNull { "code" in it.capabilities && it.agentId != agentProfile.agentId }?.agentId
                            ?: "agent-02"
                        reviewManager.submitReview(
                            taskId = taskId,
                            reviewerAgentId = agentProfile.agentId,
                            implementingAgentId = implAgentId,
                            reviewedExecutionId = executionId,
                            reviewedStepId = runningStep.stepId,
                            outcome = ReviewOutcome.APPROVED,
                            findings = listOf(output.summary.take(300)),
                            severity = ReviewSeverity.INFO,
                            evidenceReferences = changedFiles,
                            requireIndependentReviewer = (agentProfile.agentId != implAgentId),
                        )
                    }

                    // Commit checkpoint + completed step atomically
                    val checkpoint = checkpointManager.buildCheckpoint(
                        taskId = taskId,
                        stepId = runningStep.stepId,
                        workspaceDir = workspaceDir,
                        modifiedFiles = changedFiles,
                        contextSummary = output.summary,
                    )
                    val latestTask = taskStore.getTask(taskId) ?: task
                    taskStore.completeStepTransactionally(
                        task = latestTask.copy(
                            totalInputTokens = latestTask.totalInputTokens + output.inputTokens,
                            totalOutputTokens = latestTask.totalOutputTokens + output.outputTokens,
                            actualCostUsd = latestTask.actualCostUsd + output.actualCostUsd,
                            lastError = null,
                            lastHeartbeatAt = nowProvider(),
                            updatedAt = nowProvider(),
                        ),
                        step = runningStep.copy(
                            status = StepStatus.COMPLETED,
                            outputSummary = output.summary,
                            completedAt = nowProvider(),
                            checkpointId = checkpoint.checkpointId,
                        ),
                        execution = execRecord.copy(
                            executionStatus = "COMPLETED",
                            completedAt = nowProvider(),
                            inputTokens = output.inputTokens,
                            outputTokens = output.outputTokens,
                            estimatedCostUsd = output.actualCostUsd,
                        ),
                        checkpoint = checkpoint,
                        event = TaskEventEntity(
                            taskId = taskId,
                            stepId = runningStep.stepId,
                            eventType = "STEP_COMPLETED",
                            eventPayload = "Step #${runningStep.sequenceNumber} completed (${changedFiles.size} file(s))",
                        ),
                        idempotency = IdempotencyRecordEntity(
                            idempotencyKey = runningStep.idempotencyKey,
                            taskId = taskId,
                            stepId = runningStep.stepId,
                            operationType = "STEP_EXECUTION",
                            resultSummary = output.summary.take(500),
                        ),
                    )
                    if (!BuildModePolicy.githubOnlyFor(workspaceDir)) {
                        MultiPartPlanManager.syncUnifiedReports(
                            workspaceDir,
                            taskStore.getTask(taskId) ?: latestTask,
                            taskStore.listStepsForTask(taskId),
                            taskStore.listVerificationEvidenceForTask(taskId),
                        )
                    }
                    updatePartVerification(runningStep, output, changedFiles, workspaceDir)
                    val completedTotalSteps = allSteps.size.coerceAtLeast(runningStep.sequenceNumber)
                    val nextPendingStep = allSteps.firstOrNull {
                        it.sequenceNumber > runningStep.sequenceNumber && it.status != StepStatus.COMPLETED
                    }
                    val completionDetail = buildString {
                        appendLine("ทำขั้นตอนที่ ${runningStep.sequenceNumber}/$completedTotalSteps เสร็จแล้ว: ${runningStep.title}")
                        if (changedFiles.isNotEmpty()) {
                            appendLine("ไฟล์ที่อัปเดต (${changedFiles.size}): ${changedFiles.take(4).joinToString(", ")}")
                        }
                        val cleanOut = output.summary.trim().take(320)
                        if (cleanOut.isNotBlank()) {
                            appendLine(cleanOut)
                        }
                        if (nextPendingStep != null) {
                            append("ขั้นตอนถัดไป (#${nextPendingStep.sequenceNumber}/$completedTotalSteps): ${nextPendingStep.title}")
                        } else {
                            append("ส่งต่อให้ Supervisor ตรวจสอบความครบถ้วนและผลทดสอบครับ")
                        }
                    }
                    onStepLifecycleUpdate(
                        StepLifecycleUpdate(
                            projectId = task.projectId,
                            taskId = taskId,
                            stepId = runningStep.stepId,
                            stepTitle = runningStep.title,
                            agentId = agentProfile.agentId,
                            agentDisplayName = agentProfile.displayName,
                            phase = "COMPLETED",
                            detail = completionDetail,
                            modifiedFiles = changedFiles,
                            stepNumber = runningStep.sequenceNumber,
                            totalSteps = completedTotalSteps,
                        ),
                    )
                } else {
                    assignmentLedger.releaseActive(assignmentEnvelope.assignmentId)
                    // Failure OR Failed Test Verification!
                    val hasActualFailedTestCommand = output.testEvidence.any { it.exitCode != 0 }
                    if (verificationFailed && output.verificationSpec?.mode == VerificationMode.TEST_VERIFICATION && hasActualFailedTestCommand) {
                        // Failed tests trigger automatic correction + retest cycle!
                        if (replanAttempts < limits.maxReplanAttempts) {
                            replanAttempts++
                            val leaderId = teamProfiles.firstOrNull { "lead" in it.capabilities || "architect" in it.capabilities }?.agentId
                            val devAgent = capabilityResolver.selectBestAgent(teamProfiles, setOf("code"), excludeAgentIds = setOfNotNull(agentProfile.agentId, leaderId))
                                ?: capabilityResolver.selectBestAgent(teamProfiles, setOf("code"), excludeAgentIds = setOf(agentProfile.agentId))
                                ?: agentProfile
                            recoveryEngine.recordDecision(
                                SupervisorDecisionRecord(
                                    taskId = taskId,
                                    stepId = runningStep.stepId,
                                    agentId = devAgent.agentId,
                                    executionId = executionId,
                                    decisionType = SupervisorDecisionType.TEST_FAILED,
                                    reason = "Automated tests failed on '${runningStep.title}'; scheduling automatic fix & retest.",
                                    evidence = output.summary.take(240),
                                    actionTaken = "Assign fix step to ${devAgent.agentId} and re-run verification",
                                    result = "SCHEDULED",
                                ),
                            )
                            val nextSeq = (allSteps.maxOfOrNull { it.sequenceNumber } ?: 0) + 1
                            val lastTestEv = output.testEvidence.lastOrNull()
                            val detailedFailure = buildString {
                                appendLine("Fix test failures reported by ${agentProfile.displayName} on '${runningStep.title}':")
                                if (lastTestEv != null) {
                                    appendLine("Command: ${lastTestEv.command}")
                                    appendLine("Exit code: ${lastTestEv.exitCode}")
                                    if (lastTestEv.stderr.isNotBlank()) appendLine("STDERR: ${lastTestEv.stderr.take(600)}")
                                    if (lastTestEv.stdout.isNotBlank()) appendLine("STDOUT: ${lastTestEv.stdout.take(600)}")
                                } else {
                                    appendLine(verificationOutcome?.details ?: output.summary.take(500))
                                }
                            }.trim()
                            communicationManager.sendDirect(
                                taskId = taskId,
                                fromAgentId = agentProfile.agentId,
                                toAgentId = devAgent.agentId,
                                type = AgentMessageKind.CHANGE_REQUEST,
                                content = detailedFailure,
                                relatedStepId = runningStep.stepId,
                            )
                            val fixStep = TaskStepEntity(
                                taskId = taskId,
                                sequenceNumber = nextSeq,
                                title = "Fix failing tests: ${runningStep.title}",
                                description = detailedFailure,
                                assignedAgentId = devAgent.agentId,
                                status = StepStatus.READY,
                                dependencies = listOf(runningStep.stepId),
                                targetFiles = runningStep.targetFiles,
                                requiresReview = false,
                                partId = runningStep.partId,
                            )
                            val retestStep = TaskStepEntity(
                                taskId = taskId,
                                sequenceNumber = nextSeq + 1,
                                title = "Re-run verification tests",
                                description = "Run REAL tests via run_command and verify exit code 0 for ${task.title}",
                                assignedAgentId = agentProfile.agentId,
                                status = StepStatus.PENDING,
                                dependencies = listOf(fixStep.stepId),
                                targetFiles = runningStep.targetFiles,
                                requiresReview = runningStep.requiresReview,
                                partId = runningStep.partId,
                            )
                            taskStore.runInTransaction {
                                taskStore.upsertStep(runningStep.copy(status = StepStatus.COMPLETED, outputSummary = "TESTS_FAILED: ${output.summary}", completedAt = nowProvider()))
                                taskStore.updateExecution(execRecord.copy(executionStatus = "TESTS_FAILED", completedAt = nowProvider()))
                                taskStore.upsertStep(fixStep)
                                taskStore.upsertStep(retestStep)
                            }
                            continue
                        }
                    }

                    // Preserve partial progress checkpoint before recovery!
                    if (changedFiles.isNotEmpty()) {
                        val partialCp = checkpointManager.buildCheckpoint(
                            taskId = taskId,
                            stepId = runningStep.stepId,
                            workspaceDir = workspaceDir,
                            modifiedFiles = changedFiles,
                            contextSummary = "Partial progress preserved before recovery: ${changedFiles.joinToString()}",
                        )
                        taskStore.insertCheckpoint(partialCp)
                    }

                    val err = output.error ?: StructuredErrorClassifier.classify(
                        verificationOutcome?.details ?: output.summary.ifBlank { "Execution failed" },
                    )
                    healthMonitor.recordEvent(
                        AgentProgressEvent(
                            taskId = taskId,
                            subtaskId = runningStep.stepId,
                            agentId = agentProfile.agentId,
                            executionId = executionId,
                            eventType = ProgressEventType.FAILED,
                            details = err.message,
                            providerId = agentProfile.providerId,
                            modelId = agentProfile.modelId,
                            errorCategory = err.category,
                            retryAfterMs = err.retryAfterMs,
                            timestampMs = nowProvider(),
                        ),
                    )
                    taskStore.updateExecution(
                        execRecord.copy(
                            executionStatus = "FAILED",
                            completedAt = nowProvider(),
                            errorType = err.category.name,
                            errorMessage = err.message,
                        ),
                    )

                    updateSnapshot(taskId, SupervisorOperationalStatus.RECOVERING, "Recovering from ${err.category} on ${agentProfile.displayName}")
                    onStepLifecycleUpdate(
                        StepLifecycleUpdate(
                            projectId = task.projectId,
                            taskId = taskId,
                            stepId = runningStep.stepId,
                            stepTitle = runningStep.title,
                            agentId = agentProfile.agentId,
                            agentDisplayName = agentProfile.displayName,
                            phase = "RECOVERING",
                            detail = "${err.category}: ${err.userExplanation}",
                        ),
                    )
                    if (modelRecoveryProbeEngine.shouldAutoProbeForError(
                            stepId = runningStep.stepId,
                            agentId = agentProfile.agentId,
                            providerId = agentProfile.providerId,
                            modelId = agentProfile.modelId,
                            error = err,
                            nowMs = nowProvider(),
                        )
                    ) {
                        recoveryEngine.recordDecision(
                            SupervisorDecisionRecord(
                                taskId = taskId,
                                stepId = runningStep.stepId,
                                agentId = agentProfile.agentId,
                                executionId = executionId,
                                decisionType = SupervisorDecisionType.MODEL_RETEST_STARTED,
                                reason = "Testing ${agentProfile.providerId}/${agentProfile.modelId} immediately after ${err.category}",
                                evidence = err.message.take(200),
                                actionTaken = "Probe model before failover or waiting",
                                result = "PROBING",
                            ),
                        )
                        updateSnapshot(
                            taskId = taskId,
                            status = SupervisorOperationalStatus.RECOVERING,
                            detail = "กำลังทดสอบโมเดล ${agentProfile.modelId} อีกครั้ง...",
                            activeAgentId = agentProfile.agentId,
                            activeAgentName = agentProfile.displayName,
                            activeStepTitle = runningStep.title,
                            activePhase = "TESTING_MODEL",
                        )
                        val probeOutcome = modelRecoveryProbeEngine.probeModel(
                            agentId = agentProfile.agentId,
                            providerId = agentProfile.providerId,
                            modelId = agentProfile.modelId,
                            trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
                            previousError = err,
                            stepId = runningStep.stepId,
                        )
                        if (probeOutcome.verificationState.isUsable) {
                            notifyAgentModelRetestPassed(
                                agentId = agentProfile.agentId,
                                providerId = agentProfile.providerId,
                                modelId = agentProfile.modelId,
                                latencyMs = probeOutcome.verificationState.latencyMs,
                                diagnosis = probeOutcome.diagnosis,
                                stepId = runningStep.stepId,
                                trigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
                            )
                            recoveryEngine.recordDecision(
                                SupervisorDecisionRecord(
                                    taskId = taskId,
                                    stepId = runningStep.stepId,
                                    agentId = agentProfile.agentId,
                                    executionId = executionId,
                                    decisionType = SupervisorDecisionType.MODEL_RETEST_PASSED,
                                    reason = probeOutcome.verificationState.message,
                                    evidence = "diagnosis=${probeOutcome.diagnosis}, latencyMs=${probeOutcome.verificationState.latencyMs}",
                                    actionTaken = "Model healthy; re-queued step immediately with zero wait",
                                    result = "RESUMED_IMMEDIATELY",
                                ),
                            )
                            updateMetrics(taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
                            updateSnapshot(
                                taskId = taskId,
                                status = SupervisorOperationalStatus.SUPERVISING,
                                detail = "ต่อโมเดล ${agentProfile.modelId} สำเร็จ — ทำงานต่อทันที",
                                activeAgentId = agentProfile.agentId,
                                activeAgentName = agentProfile.displayName,
                                activeStepTitle = runningStep.title,
                                activePhase = "CONNECTED",
                            )
                            onStepLifecycleUpdate(
                                StepLifecycleUpdate(
                                    projectId = task.projectId,
                                    taskId = taskId,
                                    stepId = runningStep.stepId,
                                    stepTitle = runningStep.title,
                                    agentId = agentProfile.agentId,
                                    agentDisplayName = agentProfile.displayName,
                                    phase = "MODEL_RECONNECTED",
                                    detail = "ทดสอบโมเดล ${agentProfile.modelId} ผ่านแล้ว — เชื่อมต่อสำเร็จและกลับมาทำงานต่อทันที",
                                ),
                            )
                            taskStore.upsertStep(runningStep.copy(status = StepStatus.READY, retryCount = 0))
                            continue
                        } else {
                            recoveryEngine.recordDecision(
                                SupervisorDecisionRecord(
                                    taskId = taskId,
                                    stepId = runningStep.stepId,
                                    agentId = agentProfile.agentId,
                                    executionId = executionId,
                                    decisionType = SupervisorDecisionType.MODEL_RETEST_FAILED,
                                    reason = probeOutcome.verificationState.message,
                                    evidence = "diagnosis=${probeOutcome.diagnosis}",
                                    actionTaken = "Proceeding to normal recovery/failover",
                                    result = "PROBE_FAILED",
                                ),
                            )
                        }
                    }
                    val requiredCaps = inferRequiredCapabilities(runningStep)
                    val recoveryPlan = recoveryEngine.planRecovery(
                        task = task,
                        step = runningStep,
                        failedAgent = agentProfile,
                        executionId = executionId,
                        error = err,
                        requiredCapabilities = requiredCaps,
                        teamCandidates = teamProfiles,
                        preservedFiles = changedFiles,
                        nowMs = nowProvider(),
                    )

                    val recoveryStartMs = nowProvider()
                    when (recoveryPlan.strategy) {
                        RecoveryStrategyKind.RETRY_SAME_MODEL -> {
                            if (isSpvStep) spvConnectionStates[taskId] = ModelConnectionState.RETRYING
                            else devConnectionStates[taskId] = ModelConnectionState.RETRYING
                            updateMetrics(taskId) { it.copy(retryCount = it.retryCount + 1, recoveryCount = it.recoveryCount + 1) }
                            val wokenByModelSwitch = if (recoveryPlan.backoffMs > 0L) {
                                interruptibleWait(waitMs = recoveryPlan.backoffMs, watchedAgentId = agentProfile.agentId)
                            } else false
                            updateMetrics(taskId) { it.copy(recoveryDurationMs = it.recoveryDurationMs + (nowProvider() - recoveryStartMs).coerceAtLeast(0L)) }
                            val nextRetries = if (wokenByModelSwitch) 0 else runningStep.retryCount + 1
                            taskStore.upsertStep(runningStep.copy(status = StepStatus.READY, retryCount = nextRetries))
                        }

                        RecoveryStrategyKind.SWITCH_MODEL_SAME_PROVIDER,
                        RecoveryStrategyKind.SWITCH_PROVIDER_AND_MODEL -> {
                            if (isSpvStep) spvConnectionStates[taskId] = ModelConnectionState.FAILOVER
                            else devConnectionStates[taskId] = ModelConnectionState.FAILOVER
                            updateMetrics(taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
                            val updatedProfile = agentProfile.copy(
                                providerId = recoveryPlan.targetProviderId,
                                modelId = recoveryPlan.targetModelId,
                                updatedAt = nowProvider(),
                            )
                            registry.register(updatedProfile)
                            taskStore.upsertStep(
                                runningStep.copy(
                                    status = StepStatus.READY,
                                    retryCount = 0,
                                    inputContext = buildRecoveryHandoffContext(runningStep.inputContext, recoveryPlan),
                                ),
                            )
                        }

                        RecoveryStrategyKind.REASSIGN_AGENT -> {
                            updateSnapshot(taskId, SupervisorOperationalStatus.REASSIGNING, "Reassigned to ${recoveryPlan.targetAgentId}")
                            // Wire existing AgentFailureManager directly into the real failure/reassignment path!
                            val existingDelegation = collabStore.listDelegationsForTask(taskId)
                                .lastOrNull { it.parentStepId == runningStep.stepId && it.status != DelegationStatus.COMPLETED }
                                ?: delegationManager.delegate(
                                    team = team,
                                    candidates = listOf(agentProfile),
                                    taskId = taskId,
                                    parentStepId = runningStep.stepId,
                                    delegatingAgentId = "supervisor",
                                    objective = runningStep.description,
                                    requiredCapabilities = requiredCaps,
                                    currentDepth = 1,
                                )
                            failureManager.recordFailureAndReassign(
                                delegationId = existingDelegation.delegationId,
                                failedAgentId = agentProfile.agentId,
                                reason = "${err.category}: ${err.message}",
                                candidates = teamProfiles,
                            )
                            taskStore.upsertStep(
                                runningStep.copy(
                                    assignedAgentId = recoveryPlan.targetAgentId,
                                    status = StepStatus.READY,
                                    retryCount = 0,
                                    inputContext = buildRecoveryHandoffContext(runningStep.inputContext, recoveryPlan),
                                ),
                            )
                            communicationManager.sendDirect(
                                taskId = taskId,
                                fromAgentId = "supervisor",
                                toAgentId = recoveryPlan.targetAgentId,
                                type = AgentMessageKind.TASK_DELEGATION,
                                content = "Continuing unfinished step '${runningStep.title}' (from ${agentProfile.agentId}, prevExec=$executionId). Preserved files: ${recoveryPlan.preservedModifiedFiles.joinToString()}",
                                relatedStepId = runningStep.stepId,
                            )
                        }

                        RecoveryStrategyKind.WAIT_FOR_QUOTA_RESET -> {
                            if (isSpvStep) spvConnectionStates[taskId] = ModelConnectionState.RETRYING
                            else devConnectionStates[taskId] = ModelConnectionState.RETRYING
                            val waitMs = recoveryPlan.backoffMs.coerceAtLeast(1_000L)
                            val waitMins = waitMs / 60_000L
                            val waitSecs = (waitMs % 60_000L) / 1000L
                            val waitMsg = "โควต้าโมเดลทุกตัวหมดชั่วคราว — ระบบจะรอโควต้าของ ${recoveryPlan.targetModelId} รีเซ็ต (อีก ${waitMins} นาที ${waitSecs} วินาที) แล้วปลุกทีมกลับมาทำงานต่อให้อัตโนมัติทันทีครับ"
                            updateSnapshot(taskId, SupervisorOperationalStatus.RECOVERING, waitMsg, activePhase = "WAITING_QUOTA_RESET")
                            onStepLifecycleUpdate(
                                StepLifecycleUpdate(
                                    projectId = task.projectId,
                                    taskId = taskId,
                                    stepId = runningStep.stepId,
                                    stepTitle = runningStep.title,
                                    agentId = agentProfile.agentId,
                                    agentDisplayName = agentProfile.displayName,
                                    phase = "RECOVERING",
                                    detail = waitMsg,
                                ),
                            )
                            var wokenByPeriodicProbe = false
                            val wokenByModelSwitch = interruptibleWait(
                                waitMs = waitMs,
                                watchedAgentId = agentProfile.agentId,
                                sliceMs = 5_000L,
                                onSliceElapsed = {
                                    val latest = taskStore.getTask(taskId)
                                    if (latest == null || latest.ownerStopRequested || latest.pauseRequested ||
                                        latest.status == PersistentTaskStatus.CANCELLED || latest.status == PersistentTaskStatus.PAUSED
                                    ) {
                                        false
                                    } else {
                                        taskStore.upsertTask(latest.copy(lastHeartbeatAt = nowProvider(), updatedAt = nowProvider()))
                                        if (modelRecoveryProbeEngine.shouldRunPeriodicWaitProbe(
                                                providerId = recoveryPlan.targetProviderId,
                                                modelId = recoveryPlan.targetModelId,
                                                nowMs = nowProvider(),
                                            )
                                        ) {
                                            val probeOutcome = modelRecoveryProbeEngine.probeModel(
                                                agentId = agentProfile.agentId,
                                                providerId = recoveryPlan.targetProviderId,
                                                modelId = recoveryPlan.targetModelId,
                                                trigger = ModelVerificationTrigger.PERIODIC_RECOVERY_PROBE,
                                                stepId = runningStep.stepId,
                                            )
                                            if (probeOutcome.verificationState.isUsable) {
                                                wokenByPeriodicProbe = true
                                                notifyAgentModelRetestPassed(
                                                    agentId = agentProfile.agentId,
                                                    providerId = recoveryPlan.targetProviderId,
                                                    modelId = recoveryPlan.targetModelId,
                                                    latencyMs = probeOutcome.verificationState.latencyMs,
                                                    diagnosis = probeOutcome.diagnosis,
                                                    stepId = runningStep.stepId,
                                                    trigger = ModelVerificationTrigger.PERIODIC_RECOVERY_PROBE,
                                                )
                                                recoveryEngine.recordDecision(
                                                    SupervisorDecisionRecord(
                                                        taskId = taskId,
                                                        stepId = runningStep.stepId,
                                                        agentId = agentProfile.agentId,
                                                        decisionType = SupervisorDecisionType.MODEL_RETEST_PASSED,
                                                        reason = probeOutcome.verificationState.message,
                                                        evidence = "Periodic wait probe passed (latencyMs=${probeOutcome.verificationState.latencyMs})",
                                                        actionTaken = "Cancelled remaining quota wait and resumed immediately",
                                                        result = "RESUMED_IMMEDIATELY",
                                                    ),
                                                )
                                                false
                                            } else {
                                                true
                                            }
                                        } else {
                                            true
                                        }
                                    }
                                },
                            )
                            recoveryEngine.clearFailedModelsForStep(runningStep.stepId)
                            val latestProfile = registry.get(agentProfile.agentId)
                            val userSwitchedModel = wokenByModelSwitch || wokenByPeriodicProbe || (
                                latestProfile != null && (
                                    latestProfile.providerId != agentProfile.providerId ||
                                        latestProfile.modelId != agentProfile.modelId
                                    )
                                )
                            if (userSwitchedModel && latestProfile != null) {
                                val resumedMsg = if (wokenByPeriodicProbe) {
                                    "ทดสอบโมเดล ${latestProfile.modelId} ผ่านแล้ว — เชื่อมต่อสำเร็จและเริ่มทำงานต่อทันที"
                                } else {
                                    "ตรวจพบการเปลี่ยนโมเดลเป็น ${latestProfile.modelId} ที่พร้อมใช้งาน — ข้ามเวลารอโควต้าและเริ่มทำงานต่อทันที"
                                }
                                updateSnapshot(taskId, SupervisorOperationalStatus.SUPERVISING, resumedMsg, activePhase = "CONNECTED")
                                onStepLifecycleUpdate(
                                    StepLifecycleUpdate(
                                        projectId = task.projectId,
                                        taskId = taskId,
                                        stepId = runningStep.stepId,
                                        stepTitle = runningStep.title,
                                        agentId = latestProfile.agentId,
                                        agentDisplayName = latestProfile.displayName,
                                        phase = if (wokenByPeriodicProbe) "MODEL_RECONNECTED" else "PROGRESS",
                                        detail = resumedMsg,
                                    ),
                                )
                                if (!wokenByPeriodicProbe) {
                                    recoveryEngine.recordDecision(
                                        SupervisorDecisionRecord(
                                            taskId = taskId,
                                            stepId = runningStep.stepId,
                                            agentId = latestProfile.agentId,
                                            decisionType = SupervisorDecisionType.TASK_RESUMED,
                                            reason = "User switched agent to verified model ${latestProfile.providerId}/${latestProfile.modelId} during quota wait",
                                            evidence = "wokenByModelSwitch=$wokenByModelSwitch",
                                            actionTaken = "Cancelled remaining quota wait and resumed immediately on ${latestProfile.modelId}",
                                            result = "RESUMED_IMMEDIATELY",
                                        ),
                                    )
                                }
                            } else {
                                registry.register(
                                    agentProfile.copy(
                                        providerId = recoveryPlan.targetProviderId,
                                        modelId = recoveryPlan.targetModelId,
                                        updatedAt = nowProvider(),
                                    ),
                                )
                            }
                            taskStore.upsertStep(runningStep.copy(status = StepStatus.READY, retryCount = 0))
                        }

                        RecoveryStrategyKind.BLOCK_NEEDS_ATTENTION -> {
                            if (limits.autoRecoverFromBlocks && consecutiveAutoUnblocks < limits.maxConsecutiveAutoUnblocks) {
                                val currentSig = computeTaskProgressSignature(taskId, allSteps)
                                if (lastUnblockProgressSignature != null && lastUnblockProgressSignature != currentSig) {
                                    consecutiveAutoUnblocks = 0
                                }
                                lastUnblockProgressSignature = currentSig
                                consecutiveAutoUnblocks++
                                val unblocked = performAutonomousUnblock(
                                    task = task,
                                    project = project,
                                    workspaceDir = workspaceDir,
                                    reason = recoveryPlan.reason,
                                    attempt = consecutiveAutoUnblocks,
                                    verificationCycle = verificationCycle,
                                    retryGate = retryGate,
                                    retryScopeKey = retryScopeKey,
                                )
                                if (unblocked) {
                                    recoveryEngine.resetProviderFailures(agentProfile.providerId)
                                    recoveryEngine.clearFailedModelsForStep(runningStep.stepId)
                                    val unblockHint = "[SUPERVISOR AUTO-UNBLOCK #$consecutiveAutoUnblocks] Previous execution hit a blocker: ${recoveryPlan.reason}. Diagnose the root cause, adjust your approach, and complete the step cleanly."
                                    val updatedCtx = if (runningStep.inputContext.contains("[SUPERVISOR AUTO-UNBLOCK")) {
                                        runningStep.inputContext.substringBefore("[SUPERVISOR AUTO-UNBLOCK").trim() + "\n\n$unblockHint"
                                    } else {
                                        (runningStep.inputContext.trim() + "\n\n$unblockHint").trim()
                                    }
                                    taskStore.upsertStep(
                                        runningStep.copy(
                                            status = StepStatus.READY,
                                            retryCount = 0,
                                            inputContext = updatedCtx,
                                        ),
                                    )
                                    continue
                                }
                            }
                            if (isSpvStep) spvConnectionStates[taskId] = ModelConnectionState.DISCONNECTED
                            else devConnectionStates[taskId] = ModelConnectionState.DISCONNECTED
                            taskStore.upsertStep(runningStep.copy(status = StepStatus.BLOCKED, outputSummary = recoveryPlan.reason))
                            return blockTask(task, recoveryPlan.reason)
                        }
                    }
                }
            }
            return taskStore.getTask(taskId)
        } finally {
            activeSupervisedTasks.remove(taskId)
            val finalStatus = taskStore.getTask(taskId)?.status
            if (finalStatus == PersistentTaskStatus.COMPLETED ||
                finalStatus == PersistentTaskStatus.FAILED ||
                finalStatus == PersistentTaskStatus.CANCELLED ||
                finalStatus == PersistentTaskStatus.BLOCKED
            ) {
                mcpManager?.let { mgr ->
                    mgr.authEngine.revokeGrantsForTask(
                        taskId = taskId,
                        reason = "Task ended ($finalStatus)",
                    )
                    mgr.refreshStateFlows()
                }
            }
        }
    }

    /**
     * Runs the AI Supervisor Advisor with automatic failover across [supervisorModelPoolProvider].
     * If a Supervisor model times out or fails, the deterministic layer preserves all task state
     * and falls back to the next eligible Supervisor model. If ALL Supervisor models fail,
     * deterministic control continues safely without destroying task state.
     */
    suspend fun runAdvisorWithFailover(
        task: TaskEntity,
        completedSteps: List<TaskStepEntity>,
        workspaceDir: File,
    ): List<PlannedStep> {
        val pool = supervisorModelPoolProvider().filter { it.isEnabled && it.providerId !in unavailableProviders() }
        if (pool.isEmpty()) return emptyList()
        spvConnectionStates[task.taskId] = ModelConnectionState.CONNECTING
        var lastErr: String? = null
        for ((idx, model) in pool.withIndex()) {
            try {
                if (idx > 0) spvConnectionStates[task.taskId] = ModelConnectionState.FAILOVER
                val result = advisor.evaluateMissingRequirements(model, task, completedSteps, workspaceDir)
                spvConnectionStates[task.taskId] = ModelConnectionState.CONNECTED
                return result
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                spvConnectionStates[task.taskId] = ModelConnectionState.RETRYING
                lastErr = "${model.providerId}/${model.modelId}: ${err.message}"
                recoveryEngine.recordDecision(
                    SupervisorDecisionRecord(
                        taskId = task.taskId,
                        decisionType = SupervisorDecisionType.SUPERVISOR_FALLBACK,
                        reason = "Supervisor model ${model.providerId}/${model.modelId} failed; trying next eligible Supervisor model.",
                        evidence = err.message ?: err.javaClass.simpleName,
                        actionTaken = "Fallback Supervisor AI model while preserving deterministic task state",
                        result = "FALLBACK",
                    ),
                )
            }
        }
        spvConnectionStates[task.taskId] = ModelConnectionState.DISCONNECTED
        taskStore.insertTaskEvent(
            TaskEventEntity(
                taskId = task.taskId,
                eventType = "SUPERVISOR_MODELS_UNAVAILABLE",
                eventPayload = "All Supervisor AI models unavailable ($lastErr); deterministic control preserved task state.",
            ),
        )
        return emptyList()
    }

    /**
     * Bounded periodic / post-restart reconciliation pass for missed events and expired leases.
     * Evaluates active executions via [TaskWatchdog], identifies expired persistent leases via
     * [ExecutionLivenessMonitor.restoreAndIdentifyExpiredLeases], and resumes eligible tasks
     * without requiring a new user message.
     */
    suspend fun reconcileActiveTasksOnce(
        team: AgentTeamEntity,
        requiredDeliverableFilesByTask: Map<String, List<String>> = emptyMap(),
        projectIdFilter: String? = null,
        taskFilter: ((TaskEntity) -> Boolean)? = null,
        onTaskResuming: ((TaskEntity) -> Unit)? = null,
    ): List<String> {
        val now = nowProvider()
        val expiredLeaseTasks = livenessMonitor.restoreAndIdentifyExpiredLeases(
            leaseTtlMs = timeoutPolicy.agentExecutionTimeoutMs,
            nowMs = now,
        )
        // Run watchdog check on all tracked active agents and route confirmed stalls into Recovery Engine!
        healthMonitor.snapshotAll().keys.forEach { aid ->
            val eval = watchdog.evaluateExecution(aid, nowMs = now) { execId ->
                runtime.cancel(execId)
            }
            if (eval != null && eval.shouldCancelAndRecover) {
                handleWatchdogEvaluation(eval, team, now)
            }
        }
        val resumed = mutableListOf<String>()
        val cleanProjectFilter = projectIdFilter?.trim()?.takeIf { it.isNotBlank() }
        for (task in taskStore.listAllTasks()) {
            if (cleanProjectFilter != null && task.projectId != cleanProjectFilter) continue
            if (taskFilter != null && !taskFilter(task)) continue
            if (task.ownerStopRequested || task.pauseRequested) continue
            val isRecoverableBlock = task.status == PersistentTaskStatus.BLOCKED &&
                limits.autoRecoverFromBlocks &&
                !isHardOwnerBlock(task)
            if (task.status == PersistentTaskStatus.COMPLETED ||
                task.status == PersistentTaskStatus.CANCELLED ||
                task.status == PersistentTaskStatus.PAUSED ||
                task.status == PersistentTaskStatus.FAILED ||
                (task.status == PersistentTaskStatus.BLOCKED && !isRecoverableBlock)
            ) continue
            if (task.taskId in activeSupervisedTasks) continue
            // Skip legacy unplanned tasks with 0 steps (e.g. sample tasks from TaskManager)
            if (taskStore.listStepsForTask(task.taskId).isEmpty() && task.status != PersistentTaskStatus.RECOVERING) continue

            if (isRecoverableBlock || task.taskId in expiredLeaseTasks || task.status == PersistentTaskStatus.QUEUED || task.status == PersistentTaskStatus.RECOVERING || task.status == PersistentTaskStatus.READY) {
                // Reset any abandoned RUNNING (or recoverable BLOCKED/FAILED) steps back to READY (never resetting COMPLETED steps)
                taskStore.listStepsForTask(task.taskId).forEach { st ->
                    val shouldReset = st.status == StepStatus.RUNNING ||
                        (isRecoverableBlock && (st.status == StepStatus.BLOCKED || st.status == StepStatus.FAILED))
                    if (shouldReset && taskStore.findIdempotency(st.idempotencyKey) == null) {
                        taskStore.upsertStep(st.copy(status = StepStatus.READY, retryCount = 0))
                    }
                }
                if (isRecoverableBlock) {
                    taskStore.upsertTask(
                        task.copy(
                            status = PersistentTaskStatus.RECOVERING,
                            lastError = null,
                            executionLeaseOwner = null,
                            updatedAt = now,
                        ),
                    )
                }
                recoveryEngine.recordDecision(
                    SupervisorDecisionRecord(
                        taskId = task.taskId,
                        decisionType = SupervisorDecisionType.TASK_RESUMED,
                        reason = if (isRecoverableBlock) {
                            "Bounded reconciliation auto-unblocked stalled/blocked task (${task.lastError ?: "unknown"}) and resumed autonomously."
                        } else {
                            "Bounded reconciliation detected eligible active/expired-lease task; resuming autonomously."
                        },
                        evidence = "status=${task.status}, expiredLease=${task.taskId in expiredLeaseTasks}, autoUnblock=$isRecoverableBlock",
                        actionTaken = "Resume superviseTask(${task.taskId})",
                        result = "RESUMED",
                    ),
                )
                onTaskResuming?.invoke(task)
                superviseTask(
                    taskId = task.taskId,
                    team = team,
                    requiredDeliverableFiles = requiredDeliverableFilesByTask[task.taskId].orEmpty(),
                )
                resumed.add(task.taskId)
            }
        }
        return resumed
    }

    /**
     * Explicit Watchdog -> Recovery Engine handoff.
     * Consumes a typed [WatchdogEvaluation], verifies the task was NOT user-cancelled/paused,
     * records [SupervisorDecisionType.TIMEOUT_DETECTED], invokes [AutonomousRecoveryEngine.planRecovery],
     * and applies the selected strategy (retry / model switch / provider failover / agent reassignment / block).
     */
    fun handleWatchdogEvaluation(
        eval: WatchdogEvaluation,
        team: AgentTeamEntity,
        nowMs: Long = nowProvider(),
    ): RecoveryPlan? {
        if (!eval.shouldCancelAndRecover || eval.deduplicated) return null
        val task = taskStore.getTask(eval.taskId) ?: return null
        // Never treat user cancellation or pause as a retryable failure!
        if (task.ownerStopRequested || task.status == PersistentTaskStatus.CANCELLED ||
            task.pauseRequested || task.status == PersistentTaskStatus.PAUSED
        ) {
            return null
        }
        val step = taskStore.getStep(eval.subtaskId) ?: return null
        val teamProfiles = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
        val failedAgent = teamProfiles.firstOrNull { it.agentId == eval.agentId } ?: return null

        runtime.cancel(eval.executionId)
        recoveryEngine.recordDecision(
            SupervisorDecisionRecord(
                taskId = task.taskId,
                stepId = step.stepId,
                agentId = failedAgent.agentId,
                executionId = eval.executionId,
                decisionType = SupervisorDecisionType.TIMEOUT_DETECTED,
                reason = eval.reason,
                evidence = "diagnosis=${eval.diagnosis.name}, recoveryActionId=${eval.recoveryActionId}",
                actionTaken = "Cancel stalled execution and invoke AutonomousRecoveryEngine",
                result = "ROUTED_TO_RECOVERY",
                timestampMs = nowMs,
            ),
        )

        val err = StructuredErrorClassifier.classify(
            message = eval.reason,
            isTimeout = eval.diagnosis != WatchdogDiagnosis.CONFIRMED_IDLE_STREAM_STALL,
            isIdleStream = eval.diagnosis == WatchdogDiagnosis.CONFIRMED_IDLE_STREAM_STALL,
        )
        val preserved = taskStore.getLatestCheckpoint(task.taskId)?.modifiedFiles.orEmpty()
        val plan = recoveryEngine.planRecovery(
            task = task,
            step = step,
            failedAgent = failedAgent,
            executionId = eval.executionId,
            error = err,
            requiredCapabilities = inferRequiredCapabilities(step),
            teamCandidates = teamProfiles,
            preservedFiles = preserved,
            recoveryKey = "wd:${eval.executionId}:${eval.diagnosis.name}",
            nowMs = nowMs,
        )

        when (plan.strategy) {
            RecoveryStrategyKind.RETRY_SAME_MODEL,
            RecoveryStrategyKind.WAIT_FOR_QUOTA_RESET -> {
                taskStore.upsertStep(step.copy(status = StepStatus.READY, retryCount = step.retryCount + 1))
            }
            RecoveryStrategyKind.SWITCH_MODEL_SAME_PROVIDER,
            RecoveryStrategyKind.SWITCH_PROVIDER_AND_MODEL -> {
                registry.register(
                    failedAgent.copy(
                        providerId = plan.targetProviderId,
                        modelId = plan.targetModelId,
                        updatedAt = nowMs,
                    ),
                )
                taskStore.upsertStep(
                    step.copy(
                        status = StepStatus.READY,
                        retryCount = 0,
                        inputContext = buildRecoveryHandoffContext(step.inputContext, plan),
                    ),
                )
            }
            RecoveryStrategyKind.REASSIGN_AGENT -> {
                val existingDel = collabStore.listDelegationsForTask(task.taskId)
                    .lastOrNull { it.parentStepId == step.stepId && it.status != DelegationStatus.COMPLETED }
                    ?: delegationManager.delegate(
                        team = team,
                        candidates = listOf(failedAgent),
                        taskId = task.taskId,
                        parentStepId = step.stepId,
                        delegatingAgentId = "supervisor",
                        objective = step.description,
                        requiredCapabilities = inferRequiredCapabilities(step),
                        currentDepth = 1,
                    )
                failureManager.recordFailureAndReassign(
                    delegationId = existingDel.delegationId,
                    failedAgentId = failedAgent.agentId,
                    reason = eval.reason,
                    candidates = teamProfiles,
                )
                taskStore.upsertStep(
                    step.copy(
                        assignedAgentId = plan.targetAgentId,
                        status = StepStatus.READY,
                        retryCount = 0,
                        inputContext = buildRecoveryHandoffContext(step.inputContext, plan),
                    ),
                )
            }
            RecoveryStrategyKind.BLOCK_NEEDS_ATTENTION -> {
                taskStore.upsertStep(step.copy(status = StepStatus.BLOCKED, outputSummary = plan.reason))
                blockTask(task, plan.reason)
            }
        }
        updateSnapshot(task.taskId, SupervisorOperationalStatus.RECOVERING, plan.reason)
        return plan
    }

    private fun evaluateCompletionGaps(
        task: TaskEntity,
        steps: List<TaskStepEntity>,
        workspaceDir: File,
        requiredDeliverableFiles: List<String>,
    ): List<String> {
        val gaps = mutableListOf<String>()
        if (steps.isEmpty()) gaps.add("No steps planned")
        // SKIPPED must NEVER automatically count as successful completion for mandatory steps!
        val unfinished = steps.filter { it.status != StepStatus.COMPLETED }
        if (unfinished.isNotEmpty()) gaps.add("Mandatory steps not completed: ${unfinished.joinToString { "${it.title}(${it.status})" }}")

        if (requiredDeliverableFiles.isNotEmpty()) {
            val fileVerify = ResultVerifier.verify(
                workspaceDir = workspaceDir,
                outputSummary = "Deliverable check",
                spec = VerificationSpec(
                    mode = VerificationMode.FILE_VERIFICATION,
                    expectedFiles = requiredDeliverableFiles,
                ),
            )
            if (!fileVerify.passed) gaps.add(fileVerify.details)
        }

        if (task.completionCriteria.requireReviewerApproval) {
            val latestReview = collabStore.listReviewsForTask(task.taskId).maxByOrNull { it.createdAt }
            val approved = latestReview != null &&
                (latestReview.outcome == ReviewOutcome.APPROVED || latestReview.outcome == ReviewOutcome.APPROVED_WITH_WARNINGS)
            if (!approved) gaps.add("Independent reviewer approval missing")
        }

        val ci = currentCiEvidence(task.taskId, steps, workspaceDir)
        if (task.completionCriteria.requireTestsPass) {
            val requiredScopes = steps.mapNotNull { verificationCommand(it, workspaceDir).takeIf(String::isNotBlank) }
                .map(CompactEvidenceParser::commandScope).toSet()
            val local = if (BuildModePolicy.githubOnlyFor(workspaceDir)) emptyList()
                else matchingTestResults(task.taskId, steps, workspaceDir, includeCi = false)
            val passedScopes = (ci + local).filter { it.exitCode == 0 }
                .map { CompactEvidenceParser.commandScope(it.command) }.toSet()
            if (passedScopes.isEmpty() || !passedScopes.containsAll(requiredScopes)) {
                gaps.add("Required real test execution evidence (exitCode=0) is missing")
            }
        }

        if (task.completionCriteria.requireBuildPass && ci.none { it.evidenceType == "CI_BUILD_TEST" }) {
            val buildVerify = ResultVerifier.verify(
                workspaceDir = workspaceDir,
                outputSummary = "Android APK build verification",
                spec = VerificationSpec(
                    mode = VerificationMode.BUILD_VERIFICATION,
                    expectedApkVariant = "debug",
                ),
            )
            if (!buildVerify.passed) gaps.add(buildVerify.details)
        }
        return gaps
    }

    private fun verificationCommand(step: TaskStepEntity, workspace: File): String =
        step.testCommand.ifBlank {
            step.partId?.let { partId ->
                MultiPartPlanManager.loadPlan(workspace)?.parts?.firstOrNull { it.partId == partId }?.testCommand
            }.orEmpty()
        }

    private fun currentRevision(workspace: File): String =
        GitRevision.worktreeRevision(workspace, GitRevision.readHeadCommit(workspace))

    private fun matchingTestResults(
        taskId: String,
        steps: List<TaskStepEntity>,
        workspace: File,
        includeCi: Boolean,
    ): List<VerificationEvidenceEntity> {
        if (steps.isEmpty()) return emptyList()
        val revision = currentRevision(workspace)
        val head = GitRevision.readHeadCommit(workspace)
        if (includeCi && (head == null || revision == "no-commit")) return emptyList()
        val byStep = steps.associateBy { it.stepId }
        val repository = if (includeCi) ApkDeliveryManager.detectGitHubRepoFromWorkspace(workspace)?.slug else null
        val commands = steps.associate { it.stepId to verificationCommand(it, workspace) }
        return taskStore.listVerificationEvidenceForTask(taskId)
            .filter { evidence ->
                val step = byStep[evidence.stepId] ?: return@filter false
                val matchesKind = if (includeCi) {
                    evidence.evidenceType in setOf("CI_TEST", "CI_BUILD_TEST") &&
                        evidence.sourceRevision?.substringBefore('+') == head &&
                        evidence.githubRepository.equals(repository, ignoreCase = true)
                } else evidence.evidenceType == "TEST"
                matchesKind && evidence.partId == step.partId && evidence.sourceRevision == revision
            }
            .filter { evidence ->
                val command = commands.getValue(evidence.stepId)
                evidence.command.isNotBlank() && (command.isBlank() ||
                    CompactEvidenceParser.commandScope(evidence.command) == CompactEvidenceParser.commandScope(command))
            }
            .groupBy { CompactEvidenceParser.commandScope(it.command) }
            .values.mapNotNull { entries -> entries.maxByOrNull { it.timestampMs } }
    }

    private fun currentCiEvidence(taskId: String, steps: List<TaskStepEntity>, workspace: File) =
        matchingTestResults(taskId, steps, workspace, includeCi = true).filter { it.exitCode == 0 }

    private fun priorPassingTestEvidence(
        taskId: String,
        dependencyStepIds: List<String>,
        workspace: File,
    ): List<com.jarves.mh.runtime.TestExecutionEvidence> =
        dependencyStepIds.mapNotNull(taskStore::getStep).let { dependencies ->
            if (BuildModePolicy.fullOffloadFor(workspace)) currentCiEvidence(taskId, dependencies, workspace)
            else matchingTestResults(taskId, dependencies, workspace, includeCi = false)
        }.mapNotNull { evidence ->
                val code = evidence.exitCode?.takeIf { it == 0 } ?: return@mapNotNull null
                com.jarves.mh.runtime.TestExecutionEvidence(
                    command = evidence.command,
                    startedAtMs = evidence.timestampMs,
                    completedAtMs = evidence.timestampMs,
                    exitCode = code,
                    stdout = "",
                    stderr = "",
                    outcome = com.jarves.mh.runtime.TestExecutionOutcome.TESTS_PASSED,
                    summary = "Persisted test evidence from step ${evidence.stepId}",
                    taskId = evidence.taskId,
                    stepId = evidence.stepId,
                    workingDir = evidence.workingDir,
                    sourceRevision = evidence.sourceRevision,
                )
            }

    internal suspend fun executeVerificationAware(
        input: StepExecutionInput,
        execute: suspend (StepExecutionInput) -> StepExecutionOutput,
    ): StepExecutionOutput {
        val step = input.step
        val workspace = input.workspaceDir
        if (BuildModePolicy.fullOffloadFor(workspace) && remoteVerification != null) {
            return executeFullOffload(input, execute, remoteVerification)
        }
        if (!step.requiresReview || !BuildModePolicy.githubOnlyFor(workspace)) {
            return execute(input)
        }
        val part = step.partId ?: return execute(input)
        val command = verificationCommand(step, workspace)
        val head = GitRevision.readHeadCommit(workspace)
        if (head == null || command.isBlank()) return execute(input)
        val checkedRuns = mutableMapOf<String, CiVerificationMetadata?>()

        suspend fun verify(candidates: Sequence<CompactEvidenceRecord>, head: String): VerificationEvidenceEntity? {
            for (candidate in candidates) {
                val key = "$head:${candidate.runId}"
                val source = currentRevision(workspace)
                val metadata = if (checkedRuns.containsKey(key)) checkedRuns[key]
                    else try {
                        ciMetadataLookup(workspace, candidate.runId, head).also { checkedRuns[key] = it }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null.also { checkedRuns[key] = it }
                    }
                if (metadata == null || GitRevision.readHeadCommit(workspace) != head || currentRevision(workspace) != source ||
                    !CompactEvidenceParser.verify(candidate, step.stepId, head, command, metadata)) continue
                val digest = requireNotNull(CompactEvidenceRecord.normalizeDigest(candidate.artifactSha))
                val scope = CompactEvidenceParser.commandScope(command)
                val evidence = VerificationEvidenceEntity(
                    evidenceId = "ci:${step.stepId}:$head:${VerificationCache.sha256(scope.toByteArray())}",
                    taskId = input.task.taskId,
                    partId = part,
                    stepId = step.stepId,
                    evidenceType = if (metadata.builtDebugApk) "CI_BUILD_TEST" else "CI_TEST",
                    command = metadata.testCommand,
                    exitCode = candidate.exitCode,
                    reviewVerdict = candidate.verdict,
                    artifactPath = digest,
                    timestampMs = nowProvider(),
                    sourceRevision = source,
                    runId = metadata.runId,
                    githubRepository = metadata.repositorySlug,
                )
                writeEvidenceRow(workspace, part, scope, candidate.copy(artifactSha = digest))
                taskStore.insertVerificationEvidence(evidence)
                return evidence
            }
            return null
        }

        val prior = currentCiEvidence(input.task.taskId, listOf(step), workspace).singleOrNull()
            ?: verify(CompactEvidenceParser.reportCandidates(workspace, part, step.stepId, head), head)
        if (prior != null) {
            return StepExecutionOutput(success = true, summary = prior.compactCiRow().formatOneLine(), reviewApproved = true)
        }
        val output = execute(input)
        if (!output.success || output.testEvidence.any { !it.passedVerification() } ||
            output.buildEvidence.any { !it.success || it.timedOut }) return output
        val actualHead = GitRevision.readHeadCommit(workspace) ?: return output
        // The reviewer may have pushed the fix during this execution. Validate at its new HEAD.
        val candidate = verify(CompactEvidenceParser.candidates(output.summary, step.stepId, actualHead), actualHead)
        return if (candidate == null) output
        else output.copy(reviewApproved = true, reviewFeedback = null, reviewUnrepairable = false)
    }

    private suspend fun executeFullOffload(
        input: StepExecutionInput,
        execute: suspend (StepExecutionInput) -> StepExecutionOutput,
        remote: suspend (File, String?, String, Set<String>) -> OffloadResult,
    ): StepExecutionOutput {
        val (task, step, _, workspace) = input
        val command = verificationCommand(step, workspace)
        val stepIds = step.dependencies + step.stepId
        val checkpoints = taskStore.listCheckpointsForTask(task.taskId).filter { it.stepId in stepIds }
        val files = checkpoints.flatMap { it.modifiedFiles }.toMutableSet()
        val evidenceSteps = if (step.requiresReview) stepIds.mapNotNull(taskStore::getStep) else listOf(step)
        val prior = currentCiEvidence(task.taskId, evidenceSteps, workspace)
            .firstOrNull { CompactEvidenceParser.commandScope(it.command) == CompactEvidenceParser.commandScope(command) }
        if (prior != null) {
            if (!step.requiresReview) return StepExecutionOutput(true, prior.compactCiRow().formatOneLine(), modifiedFiles = files.toList())
            if (prior.stepId == step.stepId && prior.reviewVerdict == "REVIEW_APPROVED") {
                return StepExecutionOutput(true, prior.compactCiRow().formatOneLine(), reviewApproved = true)
            }
        }

        var output: StepExecutionOutput? = null
        val pending = checkpoints.any { it.stepId == step.stepId && it.contextSummary == "GitHub Actions" }
        if (!step.requiresReview && !pending) {
            val initial = execute(input)
            if (!initial.success) return initial
            output = initial
            files.addAll(initial.modifiedFiles)
        }
        if (command.isBlank()) {
            if (task.completionCriteria.requireTestsPass || task.completionCriteria.requireBuildPass || step.requiresReview) {
                return StepExecutionOutput(false, "GitHub Actions requires a project verification command.", remoteBlocked = true)
            }
            return output ?: execute(input)
        }

        if (!step.requiresReview) {
            // Keep the task's file scope before suspending so reopening resumes the same commit/run.
            checkpointManager.createCheckpoint(task.taskId, step.stepId, workspace, files.toList(), "GitHub Actions")
            taskStore.upsertStep(step.copy(outputSummary = "GitHub Actions verification pending"))
        }
        var result = if (prior == null) remote(workspace, task.taskId, command, files) else null
        val missingWorkflow = result?.detail?.takeIf { it.startsWith("No checked-in GitHub Actions step") }
        if (!step.requiresReview && missingWorkflow != null &&
            checkpoints.none { it.contextSummary == "GitHub Actions workflow configuration" }
        ) {
            checkpointManager.createCheckpoint(task.taskId, step.stepId, workspace, files.toList(), "GitHub Actions workflow configuration")
            val configured = execute(input.copy(compactContext = input.compactContext +
                "\n$missingWorkflow Use this project's configuration and only the CI steps required by the task."))
            if (configured.success && configured.modifiedFiles.isNotEmpty()) {
                output = configured
                files.addAll(configured.modifiedFiles)
                checkpointManager.createCheckpoint(task.taskId, step.stepId, workspace, files.toList(), "GitHub Actions")
                result = remote(workspace, task.taskId, command, files)
            }
        }
        val failures = taskStore.listCheckpointsForTask(task.taskId).filter { it.stepId == step.stepId }
            .mapNotNull { it.contextSummary.takeIf { value -> value.startsWith("GitHub Actions repair:") } }
        val fingerprints = failures.map { it.substringAfter(':') }.toMutableSet()
        repeat((2 - failures.size).coerceAtLeast(0)) {
            val failed = result?.takeIf { it.phase == OffloadPhase.FAILED } ?: return@repeat
            if (step.requiresReview) return StepExecutionOutput(false, failed.detail, remoteBlocked = true)
            val failureLog = failed.detail.lineSequence().drop(1).joinToString("\n").trim()
            val fingerprint = VerificationCache.sha256(failureLog.replace(Regex("[0-9]+"), "#").toByteArray())
            if (failureLog.isBlank() || !fingerprints.add(fingerprint)) {
                return StepExecutionOutput(false, failed.detail, remoteBlocked = true)
            }
            checkpointManager.createCheckpoint(task.taskId, step.stepId, workspace, files.toList(), "GitHub Actions repair:$fingerprint")
            val repair = execute(input.copy(compactContext = input.compactContext +
                "\nGitHub Actions failed at ${failed.head}. Fix the source cause without weakening tests.\n${failed.detail}"))
            if (!repair.success || repair.modifiedFiles.isEmpty()) {
                return StepExecutionOutput(false, failed.detail, remoteBlocked = true)
            }
            output = repair
            files.addAll(repair.modifiedFiles)
            checkpointManager.createCheckpoint(task.taskId, step.stepId, workspace, files.toList(), "GitHub Actions repair")
            result = remote(workspace, task.taskId, command, files)
            if (result?.head == failed.head && result?.phase == OffloadPhase.FAILED) {
                return StepExecutionOutput(false, failed.detail, remoteBlocked = true)
            }
        }

        val completed = result
        if (prior == null && completed?.passed != true) {
            return StepExecutionOutput(false, completed?.detail ?: "GitHub Actions verification is unavailable.", remoteBlocked = true)
        }
        val head = prior?.sourceRevision?.substringBefore('+') ?: completed?.head
        val runId = prior?.runId ?: completed?.runId?.toString()
        val digest = prior?.artifactPath ?: completed?.artifactDigest
        val revision = currentRevision(workspace)
        if (head == null || runId == null || GitRevision.readHeadCommit(workspace) != head) {
            return StepExecutionOutput(false, "GitHub Actions evidence no longer matches this revision.", remoteBlocked = true)
        }
        val verifiedCommand = prior?.command ?: completed?.testCommand ?: command
        val evidence = VerificationEvidenceEntity(
            evidenceId = "offload:${step.stepId}:$head:${VerificationCache.sha256(command.toByteArray())}",
            taskId = task.taskId, partId = step.partId, stepId = step.stepId,
            evidenceType = if (completed?.buildPassed == true || prior?.evidenceType == "CI_BUILD_TEST") "CI_BUILD_TEST" else "CI_TEST",
            command = verifiedCommand, exitCode = 0, reviewVerdict = "TEST_PASSED", sourceRevision = revision,
            runId = runId, artifactPath = digest ?: "none", githubRepository = prior?.githubRepository ?: completed?.repository,
            timestampMs = nowProvider(),
        )
        taskStore.insertVerificationEvidence(evidence)
        val approved = if (step.requiresReview) {
            val reviewed = execute(input.copy(compactContext = input.compactContext +
                "\nGitHub Actions run #$runId passed `$verifiedCommand` on $head. Review the source diff only."))
            if (!reviewed.success || !reviewed.reviewApproved) return reviewed
            if (currentRevision(workspace) != revision) {
                return StepExecutionOutput(false, "Source changed after CI verification.", remoteBlocked = true)
            }
            output = reviewed
            evidence.copy(reviewVerdict = "REVIEW_APPROVED")
        } else evidence
        taskStore.insertVerificationEvidence(approved)
        writeEvidenceRow(workspace, step.partId.orEmpty(), CompactEvidenceParser.commandScope(command), approved.compactCiRow())
        return (output ?: StepExecutionOutput(true, approved.compactCiRow().formatOneLine()))
            .copy(summary = approved.compactCiRow().formatOneLine(), modifiedFiles = files.toList())
    }

    private fun VerificationEvidenceEntity.compactCiRow() = CompactEvidenceRecord(
        stepId, reviewVerdict.orEmpty(), sourceRevision.orEmpty().substringBefore('+'), runId.orEmpty(),
        requireNotNull(exitCode), artifactPath.orEmpty(),
    )

    private fun com.jarves.mh.runtime.TestExecutionEvidence.passedVerification(): Boolean =
        !timedOut && exitCode == 0 && outcome == com.jarves.mh.runtime.TestExecutionOutcome.TESTS_PASSED

    private fun verifyStepOutput(step: TaskStepEntity, output: StepExecutionOutput, workspace: File): VerificationOutcome? {
        if (step.requiresReview && currentCiEvidence(step.taskId, listOf(step), workspace).isNotEmpty() &&
            output.testEvidence.none { !it.passedVerification() }) return null
        if (step.requiresReview && output.reviewApproved && BuildModePolicy.githubOnlyFor(workspace) &&
            verificationCommand(step, workspace).isNotBlank()
        ) return VerificationOutcome(false, VerificationMode.TEST_VERIFICATION, "Matching GitHub Actions test evidence is missing")
        val spec = output.verificationSpec ?: return null
        if (spec.mode != VerificationMode.TEST_VERIFICATION) return ResultVerifier.verify(workspace, output.summary, spec)
        val expected = verificationCommand(step, workspace)
        val revision = currentRevision(workspace)
        val tests = spec.testEvidence.ifEmpty { priorPassingTestEvidence(step.taskId, step.dependencies, workspace) }
            .filter {
                it.sourceRevision == revision && (expected.isBlank() ||
                    CompactEvidenceParser.commandScope(it.command) == CompactEvidenceParser.commandScope(expected))
            }
        return ResultVerifier.verify(workspace, output.summary, spec.copy(testEvidence = tests))
    }

    private fun updatePartVerification(step: TaskStepEntity, output: StepExecutionOutput, changed: List<String>, workspace: File) {
        val partId = step.partId?.takeIf { step.requiresReview } ?: return
        val plan = MultiPartPlanManager.loadPlan(workspace) ?: return
        if (plan.parts.none { it.partId == partId }) return
        val command = verificationCommand(step, workspace)
        val ci = currentCiEvidence(step.taskId, listOf(step), workspace).singleOrNull()
        val test = output.testEvidence.ifEmpty { priorPassingTestEvidence(step.taskId, step.dependencies, workspace) }
            .lastOrNull { command.isBlank() || CompactEvidenceParser.commandScope(it.command) == CompactEvidenceParser.commandScope(command) }
        MultiPartPlanManager.recordPartVerificationAndReport(
            workspace, plan, partId,
            PartVerificationInput(
                modifiedFiles = changed,
                reviewerApproved = output.reviewApproved,
                reviewerNotes = output.reviewFeedback.orEmpty(),
                testExitCode = if (test != null) test.exitCode.takeUnless { test.timedOut } else ci?.exitCode,
                testSummary = test?.summary ?: ci?.compactCiRow()?.formatOneLine().orEmpty(),
                buildPassed = output.buildEvidence.lastOrNull()?.success ?: ci?.let { it.evidenceType == "CI_BUILD_TEST" },
                testCommand = test?.command ?: ci?.command ?: command.takeIf(String::isNotBlank),
                ciRunId = ci?.runId,
                headCommitSha = GitRevision.readHeadCommit(workspace),
                artifactSha = ci?.artifactPath,
                preVerifiedCiEvidence = ci != null && (test == null || test.passedVerification()),
            ),
            writeReport = !BuildModePolicy.githubOnlyFor(workspace),
        )
    }

    private fun writeEvidenceRow(workspace: File, part: String, scope: String, row: CompactEvidenceRecord) {
        val storage = verificationStorage ?: return
        runCatching { com.jarves.mh.runtime.VerificationEvidenceLedger(storage, workspace).record(part, scope, row) }
            .onFailure { android.util.Log.w("OrqenVerification", "Verification ledger write failed", it) }
    }

    private fun persistStepVerificationEvidence(
        taskId: String,
        step: TaskStepEntity,
        output: StepExecutionOutput,
        changedFiles: List<String>,
        workspaceDir: File? = null,
    ) {
        output.testEvidence.forEach { ev ->
            val command = ev.command.trim()
            if (command.isBlank()) return@forEach
            val scope = CompactEvidenceParser.commandScope(command)
            val code = ev.exitCode.takeUnless { ev.timedOut || (it == 0 && !ev.passedVerification()) }
            val revision = ev.sourceRevision
            val dedupe = VerificationCache.sha256(listOf(step.stepId, revision.orEmpty(), scope).joinToString("\u0000").toByteArray())
            val evidence = VerificationEvidenceEntity(
                evidenceId = "test:$dedupe",
                taskId = taskId,
                partId = step.partId,
                stepId = step.stepId,
                evidenceType = "TEST",
                command = command,
                workingDir = ev.workingDir,
                exitCode = code,
                passedCount = ev.passedCount,
                failedCount = ev.failedCount,
                skippedCount = ev.skippedCount,
                changedFiles = changedFiles,
                artifactPath = ev.artifactPath,
                artifactSizeBytes = ev.artifactSizeBytes,
                timestampMs = ev.completedAtMs,
                sourceRevision = revision,
            )
            taskStore.insertVerificationEvidence(evidence)
            val head = revision?.substringBefore('+')
            if (workspaceDir != null && head != null && code != null) {
                writeEvidenceRow(
                    workspaceDir, step.partId.orEmpty(), scope,
                    CompactEvidenceRecord(step.stepId, if (code == 0) "TEST_PASSED" else "TEST_FAILED", head, "local", code, "none"),
                )
            }
        }
        output.buildEvidence.forEach { bev ->
            taskStore.insertVerificationEvidence(
                VerificationEvidenceEntity(
                    taskId = taskId,
                    partId = step.partId,
                    stepId = step.stepId,
                    evidenceType = "BUILD",
                    command = bev.command,
                    exitCode = bev.exitCode,
                    stderr = bev.errorSummary.orEmpty(),
                    changedFiles = changedFiles,
                    artifactPath = bev.apkPath,
                    artifactSizeBytes = bev.apkSizeBytes,
                    timestampMs = nowProvider(),
                ),
            )
        }
        if (step.requiresReview && output.success) {
            taskStore.insertVerificationEvidence(
                VerificationEvidenceEntity(
                    taskId = taskId,
                    partId = step.partId,
                    stepId = step.stepId,
                    evidenceType = "REVIEW",
                    reviewVerdict = if (output.reviewApproved) "REVIEW_APPROVED" else "REVIEW_REJECTED",

                    changedFiles = changedFiles,
                    timestampMs = nowProvider(),
                ),
            )

        }
    }

    private fun buildRemediationSteps(
        task: TaskEntity,
        team: AgentTeamEntity,
        existingSteps: List<TaskStepEntity>,
        missing: List<String>,
        requiredDeliverableFiles: List<String>,
    ): List<PlannedStep> {
        val profiles = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
        val leaderId = profiles.firstOrNull { "lead" in it.capabilities || "architect" in it.capabilities }?.agentId
        val dev = capabilityResolver.selectBestAgent(profiles, setOf("code"), excludeAgentIds = setOfNotNull(leaderId))
            ?: capabilityResolver.selectBestAgent(profiles, setOf("code"))
            ?: profiles.firstOrNull()
            ?: return emptyList()
        val reviewer = capabilityResolver.selectBestAgent(profiles, setOf("review", "qa"), excludeAgentIds = setOf(dev.agentId)) ?: dev
        val nextSeq = (existingSteps.maxOfOrNull { it.sequenceNumber } ?: 0) + 1
        val lastStepIds = existingSteps.lastOrNull()?.let { listOf(it.stepId) }.orEmpty()
        val roundNum = (existingSteps.size / 2) + 1

        // If ALL missing criteria are strictly review/test sign-offs (no missing deliverables or code),
        // go straight to the Reviewer/Test verification step instead of repeating Dev work!
        val onlyReviewOrTestMissing = existingSteps.isNotEmpty() && missing.all { m ->
            val lower = m.lowercase()
            lower.contains("review") || lower.contains("test")
        }
        if (onlyReviewOrTestMissing) {
            return listOf(
                PlannedStep(
                    sequenceNumber = nextSeq,
                    title = "Independent Review & Verification (round $roundNum)",
                    description = "Inspect actual workspace changes and run real verification tests for: ${task.title}. Remaining checks: ${missing.joinToString("; ")}.",
                    expectedOutput = "Independent REVIEW_APPROVED + real passing test execution evidence",
                    dependencies = lastStepIds,
                    requiredCapabilities = setOf("review", "qa"),
                    assignedAgentId = reviewer.agentId,
                    requiresReview = true,
                ),
            )
        }

        val implTitle = if (existingSteps.isEmpty()) {
            "Execute dynamic plan: ${task.title.take(48)}"
        } else {
            "Remediation for missing deliverables (round $roundNum)"
        }
        val implStep = PlannedStep(
            sequenceNumber = nextSeq,
            title = implTitle,
            description = "Address missing requirements: ${missing.joinToString("; ")}",
            expectedOutput = "All required deliverables and fixes in place",
            dependencies = lastStepIds,
            requiredCapabilities = setOf("code"),
            assignedAgentId = dev.agentId,
            targetFiles = requiredDeliverableFiles,
            requiresReview = false,
        )
        val verifyStep = PlannedStep(
            sequenceNumber = nextSeq + 1,
            title = "Independent Review & Verification (round $roundNum)",
            description = "Inspect deliverables and run real verification tests for: ${task.title}.",
            expectedOutput = "Independent REVIEW_APPROVED + real passing test execution evidence",
            dependencies = listOf(implStep.stepId),
            requiredCapabilities = setOf("review", "qa"),
            assignedAgentId = reviewer.agentId,
            requiresReview = true,
        )
        return listOf(implStep, verifyStep)
    }

    private fun appendFollowUpSteps(
        task: TaskEntity,
        team: AgentTeamEntity,
        existingSteps: List<TaskStepEntity>,
        newSteps: List<PlannedStep>,
        reason: String,
    ) {
        val profiles = teamManager.getTeamProfiles(team.teamId, onlyEnabled = true)
        var seq = (existingSteps.maxOfOrNull { it.sequenceNumber } ?: 0) + 1
        val createdSummary = mutableListOf<String>()
        val activeSteps = existingSteps.filter { it.status in setOf(StepStatus.PENDING, StepStatus.READY, StepStatus.RUNNING) }
        taskStore.runInTransaction {
            newSteps.forEach { p ->
                // Duplicate Step Prevention: never append a duplicate remediation step when an
                // active/pending step with the same review/implementation purpose already exists.
                val duplicateExists = activeSteps.any { existing ->
                    existing.requiresReview == p.requiresReview &&
                        (existing.title.equals(p.title, ignoreCase = true) ||
                            (p.partId != null && existing.partId == p.partId))
                }
                if (duplicateExists) {
                    updateMetrics(task.taskId) { it.copy(duplicateStepsPrevented = it.duplicateStepsPrevented + 1) }
                    return@forEach
                }
                val assignee = profiles.firstOrNull { it.agentId == p.assignedAgentId }
                    ?: capabilityResolver.selectBestAgent(profiles, p.requiredCapabilities)
                    ?: profiles.first()
                val assignedSeq = seq++
                createdSummary += "#$assignedSeq ${p.title} (${assignee.displayName})"
                taskStore.upsertStep(
                    TaskStepEntity(
                        stepId = p.stepId,
                        taskId = task.taskId,
                        sequenceNumber = assignedSeq,
                        title = p.title,
                        description = p.description,
                        assignedAgentId = assignee.agentId,
                        status = if (p.dependencies.isEmpty()) StepStatus.READY else StepStatus.PENDING,
                        dependencies = p.dependencies,
                        inputContext = p.expectedOutput,
                        targetFiles = p.targetFiles,
                        requiresReview = p.requiresReview,
                        partId = p.partId,
                        testCommand = p.testCommand,
                    ),
                )
            }
        }
        if (createdSummary.isNotEmpty()) {
            // P0 Fix: Emit "REMEDIATION" (not "PLANNED") so the UI never jumps back to PLANNING
            // or spams "Updated active plan" during active execution/verification.
            onStepLifecycleUpdate(
                StepLifecycleUpdate(
                    projectId = task.projectId,
                    taskId = task.taskId,
                    stepId = newSteps.first().stepId,
                    stepTitle = newSteps.first().title,
                    agentId = AgentSlot.AGENT_1.id,
                    agentDisplayName = "Supervisor",
                    phase = "REMEDIATION",
                    detail = "วางแผนเพิ่มเติม / ปรับแผนใหม่ (สาเหตุ: ${reason.take(160)})\nขั้นตอนที่วางแผนใหม่และกำลังส่งต่อให้ทีม:\n" +
                        createdSummary.joinToString("\n") { "• $it" },
                    stepNumber = (existingSteps.maxOfOrNull { it.sequenceNumber } ?: 0) + 1,
                    totalSteps = seq - 1,
                ),
            )
        }
        recoveryEngine.recordDecision(
            SupervisorDecisionRecord(
                taskId = task.taskId,
                decisionType = SupervisorDecisionType.TASK_REPLANNED,
                reason = reason,
                evidence = "Appended ${newSteps.size} follow-up step(s)",
                actionTaken = "Persist follow-up subtasks preserving completed work",
                result = "REPLANNED",
            ),
        )
    }

    private fun inferRequiredCapabilities(step: TaskStepEntity): Set<String> = when {
        step.requiresReview || step.title.contains("verify", ignoreCase = true) || step.title.contains("review", ignoreCase = true) || step.title.contains("ทดสอบ") -> setOf("review", "qa")
        step.title.startsWith("Implement", ignoreCase = true) || step.title.contains("พัฒนาโค้ด") -> setOf("code")
        step.title.contains("inspect", ignoreCase = true) || step.title.contains("วางแผน") || step.title.contains("plan", ignoreCase = true) -> setOf("lead")
        else -> setOf("code")
    }

    private fun buildRecoveryHandoffContext(previousInput: String, plan: RecoveryPlan): String = buildString {
        if (previousInput.isNotBlank()) appendLine(previousInput)
        appendLine("RECOVERY HANDOFF: ${plan.reason}")
        if (plan.preservedModifiedFiles.isNotEmpty()) {
            appendLine("PRESERVED MODIFIED FILES (inspect diff before overlapping edits): ${plan.preservedModifiedFiles.joinToString(", ")}")
        }
    }

    /**
     * Returns a human-readable reason when a review step failed *only* because the reviewer claimed
     * approval while supplying no real test evidence — or null when the failure is something a
     * developer repair could actually address.
     *
     * Two conditions must both hold, so a legitimate rejection is never mislabelled:
     *  - the reviewer's own verdict was an approval (re-parsed from the raw output), and
     *  - the verification failure is the missing-evidence verdict from [ResultVerifier].
     *
     * In that case there is no code defect to fix: the defect is that verification was never
     * performed. Sending the developer on a repair round would find nothing to change, exhaust the
     * repair budget, and report a misleading "repair round limit reached" instead of the truth.
     */
    private fun missingTestEvidenceReason(outcome: VerificationOutcome?, reviewerOutput: String): String? {
        if (outcome == null || outcome.mode != VerificationMode.TEST_VERIFICATION) return null
        val details = outcome.details.orEmpty()
        val isMissingEvidence = details.contains("no real TestExecutionEvidence", ignoreCase = true) &&
            !details.contains("Test execution failed", ignoreCase = true)
        if (!isMissingEvidence) return null
        if (!ReviewProtocol.parse(reviewerOutput).approved) return null
        return "Verification evidence missing: ${details.trim()}"
    }

    /**
     * Returns true if a task is blocked on a hard owner/security boundary that MUST NOT be
     * auto-unblocked without explicit user action (owner approval, stop/pause, or budget cap).
     */
    fun isHardOwnerBlock(task: TaskEntity): Boolean {
        if (task.ownerStopRequested || task.pauseRequested) return true
        if (hasPendingOwnerApproval(task.taskId)) return true
        val err = task.lastError.orEmpty()
        if (err.contains("owner approval", ignoreCase = true)) return true
        if (err.contains("budget limit", ignoreCase = true)) return true
        if (err.contains("invalid api key", ignoreCase = true)) return true
        if (err.contains("invalid_api_key", ignoreCase = true)) return true
        if (err.contains("missing api key", ignoreCase = true)) return true
        if (err.contains("http 401", ignoreCase = true)) return true
        if (err.contains("unauthorized", ignoreCase = true)) return true
        if (err.contains("authentication", ignoreCase = true)) return true
        if (err.contains("No enabled agents", ignoreCase = true)) return true
        if (err.contains("Circular dependency", ignoreCase = true)) return true
        return false
    }

    private fun computeTaskProgressSignature(taskId: String, steps: List<TaskStepEntity>): String =
        "${steps.count { it.status == StepStatus.COMPLETED }}:" +
            "${taskStore.listVerificationEvidenceForTask(taskId).size}:" +
            "${collabStore.listReviewsForTask(taskId).size}"

    /**
     * Supervisor-managed autonomous unblock routine.
     *
     * Instead of abandoning an unfinished goal when a verification cycle ceiling, repair limit,
     * replan limit, or transient provider exhaustion is hit, the Supervisor checkpoints progress,
     * resets the verification cycle budget & retry gate, waits a bounded cooldown (respecting
     * owner stop/pause/approval at every slice), and lets execution continue cleanly.
     */
    private suspend fun performAutonomousUnblock(
        task: TaskEntity,
        project: ProjectEntity,
        workspaceDir: File,
        reason: String,
        attempt: Int,
        verificationCycle: VerificationCycleBudget,
        retryGate: RetryGate,
        retryScopeKey: String,
    ): Boolean {
        val freshBefore = taskStore.getTask(task.taskId) ?: return false
        if (freshBefore.ownerStopRequested || freshBefore.pauseRequested ||
            freshBefore.status == PersistentTaskStatus.CANCELLED ||
            freshBefore.status == PersistentTaskStatus.PAUSED ||
            hasPendingOwnerApproval(task.taskId)
        ) {
            return false
        }

        val sanitizedReason = SecretSanitizer.sanitize(reason)
        val cp = checkpointManager.buildCheckpoint(
            taskId = task.taskId,
            stepId = task.currentStepId ?: "auto-unblock-$attempt",
            workspaceDir = workspaceDir,
            modifiedFiles = emptyList(),
            contextSummary = "Supervisor auto-unblock #$attempt after blocker: $sanitizedReason",
        )
        taskStore.insertCheckpoint(cp)
        taskStore.insertTaskEvent(
            TaskEventEntity(
                taskId = task.taskId,
                stepId = task.currentStepId,
                eventType = "SUPERVISOR_AUTO_UNBLOCK",
                eventPayload = "Auto-unblock #$attempt/${limits.maxConsecutiveAutoUnblocks}: $sanitizedReason",
            ),
        )
        recoveryEngine.recordDecision(
            SupervisorDecisionRecord(
                taskId = task.taskId,
                stepId = task.currentStepId,
                decisionType = SupervisorDecisionType.TASK_RESUMED,
                reason = "Autonomous Supervisor unblock #$attempt: $sanitizedReason",
                evidence = "attempt=$attempt/${limits.maxConsecutiveAutoUnblocks}",
                actionTaken = "Reset verification cycle budget, preserve checkpoints, apply cooldown, and resume work toward goal",
                result = "UNBLOCKED",
            ),
        )
        updateMetrics(task.taskId) { it.copy(recoveryCount = it.recoveryCount + 1) }
        updateSnapshot(
            taskId = task.taskId,
            status = SupervisorOperationalStatus.RECOVERING,
            detail = "Auto-unblocking (#$attempt): ${sanitizedReason.take(160)}",
            activePhase = "RECOVERING",
        )
        onStepLifecycleUpdate(
            StepLifecycleUpdate(
                projectId = project.projectId,
                taskId = task.taskId,
                stepId = task.currentStepId ?: "auto-unblock-$attempt",
                stepTitle = task.title,
                agentId = "agent-01",
                agentDisplayName = "Supervisor",
                phase = "AUTO_UNBLOCK",
                detail = "ตรวจพบจุดติดขัด (${sanitizedReason.take(180)}) — Supervisor กำลังรีเซ็ตรอบตรวจสอบและปลดบล็อกอัตโนมัติ (รอบที่ $attempt/${limits.maxConsecutiveAutoUnblocks}) เพื่อทำงานต่อจนกว่าจะบรรลุเป้าหมายครับ",
            ),
        )

        // Bounded cooldown so we never spin in a tight loop, while remaining responsive to owner stop/pause
        // and waking immediately when the user switches an agent to a verified working model.
        val backoffMs = (limits.autoUnblockBaseBackoffMs * attempt).coerceIn(0L, 60_000L)
        var stoppedByOwner = false
        interruptibleWait(
            waitMs = backoffMs,
            watchedAgentId = null,
            sliceMs = 5_000L,
            onSliceElapsed = {
                val latest = taskStore.getTask(task.taskId)
                if (latest == null || latest.ownerStopRequested || latest.pauseRequested ||
                    latest.status == PersistentTaskStatus.CANCELLED || latest.status == PersistentTaskStatus.PAUSED ||
                    hasPendingOwnerApproval(task.taskId)
                ) {
                    stoppedByOwner = true
                    false
                } else {
                    taskStore.upsertTask(latest.copy(lastHeartbeatAt = nowProvider(), updatedAt = nowProvider()))
                    true
                }
            },
        )
        if (stoppedByOwner) return false

        verificationCycle.resetForNewCycle(nowProvider())
        retryGate.release(retryScopeKey)
        taskStore.getTask(task.taskId)?.let { latest ->
            taskStore.upsertTask(
                latest.copy(
                    status = PersistentTaskStatus.RUNNING,
                    lastError = null,
                    lastHeartbeatAt = nowProvider(),
                    updatedAt = nowProvider(),
                ),
            )
        }
        return true
    }

    private fun stripReviewTitlePrefixes(title: String): String {
        var clean = title.trim()
        val prefixes = listOf(
            "Fix review feedback:",
            "Re-verify:",
            "Run real verification tests:",
        )
        var changed = true
        while (changed) {
            changed = false
            for (prefix in prefixes) {
                if (clean.startsWith(prefix, ignoreCase = true)) {
                    clean = clean.substring(prefix.length).trim()
                    changed = true
                }
            }
        }
        return clean.ifBlank { title.trim() }
    }

    private fun blockTask(task: TaskEntity, reason: String): TaskEntity {
        val blocked = task.copy(
            status = PersistentTaskStatus.BLOCKED,
            lastError = SecretSanitizer.sanitize(reason),
            executionLeaseOwner = null,
            updatedAt = nowProvider(),
        )
        taskStore.upsertTask(blocked)
        updateSnapshot(task.taskId, SupervisorOperationalStatus.BLOCKED, reason)
        return blocked
    }

    private fun updateSnapshot(
        taskId: String,
        status: SupervisorOperationalStatus,
        detail: String,
        activeAgentId: String? = null,
        activeAgentName: String? = null,
        activeStepTitle: String? = null,
        activePhase: String = status.name,
    ) {
        val steps = taskStore.listStepsForTask(taskId)
        val allHealth = healthMonitor.snapshotAll()
        val spvConn = spvConnectionStates[taskId] ?: ModelConnectionState.CONNECTED
        val devConn = devConnectionStates[taskId] ?: ModelConnectionState.CONNECTED
        val verStates = modelRecoveryProbeEngine.verificationStates.value
        val bannerTone = computeBannerTone(status, spvConn, devConn, allHealth, verStates)
        val snap = SupervisorUiSnapshot(
            taskId = taskId,
            status = status,
            statusDetail = detail,
            agentHealth = allHealth,
            recoveryHistory = recoveryEngine.auditTrail(taskId),
            completedSteps = steps.count { it.status == StepStatus.COMPLETED },
            totalSteps = steps.size,
            activeAgentId = activeAgentId,
            activeAgentName = activeAgentName,
            activeStepTitle = activeStepTitle,
            activePhase = activePhase,
            efficiencyMetrics = efficiencyMetricsFor(taskId),
            spvConnectionState = spvConn,
            devConnectionState = devConn,
            modelVerificationStates = verStates,
            healthBannerTone = bannerTone,
        )
        val evictedIds = mutableListOf<String>()
        synchronized(snapshotLock) {
            val next = LinkedHashMap(_snapshots.value)
            next[taskId] = snap
            if (next.size > MAX_RETAINED_SNAPSHOTS) {
                val it = next.entries.iterator()
                while (it.hasNext() && next.size > MAX_RETAINED_SNAPSHOTS) {
                    val (existingId, existingSnap) = it.next()
                    if (existingId != taskId &&
                        existingId !in activeSupervisedTasks &&
                        existingSnap.status in TERMINAL_SNAPSHOT_STATUSES
                    ) {
                        it.remove()
                        evictedIds.add(existingId)
                    }
                }
            }
            _snapshots.value = next
        }
        evictedIds.forEach { evictTaskAuxiliaryState(it) }
    }
}

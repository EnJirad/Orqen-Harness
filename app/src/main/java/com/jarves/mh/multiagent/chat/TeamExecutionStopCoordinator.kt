package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentSlot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic summary of a non-blocking Stop/Cancel invocation, used both for runtime
 * observability and automated regression testing.
 */
data class StopDispatchResult(
    val generation: Long,
    val cancelledChatTargets: List<ProjectChatTurnTarget> = emptyList(),
    val cancelledRequestIds: List<String> = emptyList(),
    val cancelledStartInspection: Boolean = false,
    val asyncCleanupJob: Job? = null,
)

/**
 * Pure-Kotlin coordinator ensuring EVERY Stop AI, Cancel Chat Turn, and Pause button press is
 * 100% non-blocking, idempotent on rapid repeated taps, and free of main-thread ANRs.
 *
 * Root causes prevented:
 * 1. Calling `ProcessLifecycleManager.terminateAndConfirm` (`proc.waitFor` up to 5.5s per process)
 *    directly from UI click callbacks -> moved strictly to [ioDispatcher].
 * 2. Calling SQLite `orqenTaskStore` / MCP SQLite writes (up to 10s WAL `busy_timeout`) directly
 *    inside `stopTeamWork` / `pauseTeamWork` -> moved strictly to [ioDispatcher].
 * 3. Stuck typing indicators when tapping Stop during SPV workspace inspection or briefing turns
 *    that were not registered in `activeChatJobs` -> explicitly cancels start inspections and
 *    clears matching typing/streaming indicators synchronously.
 */
class TeamExecutionStopCoordinator(
    private val typingTracker: ProjectChatTypingTracker,
    private val chatRouter: ProjectTeamChatRouter,
) {
    private val activeChatJobs = ConcurrentHashMap<ProjectChatTurnTarget, Job>()
    private val activeRequestIds = ConcurrentHashMap<ProjectChatTurnTarget, String>()
    private val activeContinuationJobs = ConcurrentHashMap<ProjectChatTurnTarget, Job>()
    private val stopGeneration = AtomicLong(0L)

    fun registerChatJob(target: ProjectChatTurnTarget, job: Job) {
        activeChatJobs[target] = job
    }

    fun registerRequestId(target: ProjectChatTurnTarget, requestId: String) {
        activeRequestIds[target] = requestId
    }

    fun registerContinuationJob(target: ProjectChatTurnTarget, job: Job) {
        activeContinuationJobs[target] = job
    }

    fun isActiveRequest(target: ProjectChatTurnTarget, requestId: String): Boolean =
        activeRequestIds[target] == requestId

    fun clearChatTurnRegistration(target: ProjectChatTurnTarget, expectedJob: Job? = null, expectedRequestId: String? = null) {
        if (expectedJob != null) {
            activeChatJobs.remove(target, expectedJob)
        } else {
            activeChatJobs.remove(target)
        }
        if (expectedRequestId != null) {
            activeRequestIds.remove(target, expectedRequestId)
        } else {
            activeRequestIds.remove(target)
        }
    }

    fun hasAnyActiveChatJobs(): Boolean = activeChatJobs.isNotEmpty()

    fun activeChatTargetsSnapshot(): List<ProjectChatTurnTarget> =
        (activeChatJobs.keys + activeRequestIds.keys + activeContinuationJobs.keys).distinct()

    fun currentStopGeneration(): Long = stopGeneration.get()

    /**
     * Immediately cancels one chat turn on the caller thread (pure in-memory, `< 1ms`) and
     * dispatches any blocking process/request teardown onto [ioDispatcher].
     */
    fun cancelChatTurn(
        scope: CoroutineScope,
        target: ProjectChatTurnTarget,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onCancelRequestIo: (String) -> Unit = {},
        onImmediateUiSync: () -> Unit = {},
    ): StopDispatchResult {
        val gen = stopGeneration.incrementAndGet()
        activeContinuationJobs.remove(target)?.cancel()
        activeChatJobs.remove(target)?.cancel()
        val reqId = activeRequestIds.remove(target)
        var cancelledInspection = false
        if (target.agentSlot == AgentSlot.AGENT_1 &&
            chatRouter.hasActiveStartInspection(target.projectId, target.chatId)
        ) {
            chatRouter.cancelStartInspection(target.projectId, target.chatId)
            cancelledInspection = true
        }
        typingTracker.clearTyping(target)
        onImmediateUiSync()

        val cleanupJob = if (!reqId.isNullOrBlank()) {
            scope.launch(ioDispatcher) {
                runCatching { onCancelRequestIo(reqId) }
            }
        } else {
            null
        }
        return StopDispatchResult(
            generation = gen,
            cancelledChatTargets = listOf(target),
            cancelledRequestIds = listOfNotNull(reqId),
            cancelledStartInspection = cancelledInspection,
            asyncCleanupJob = cleanupJob,
        )
    }

    /**
     * Cancels an active chat agent by [slot] in the currently viewed `(activeProjectId, activeChatId)`,
     * or any matching active turn for that slot in the active project, without ever blocking the
     * UI thread. Also cancels stuck SPV start inspections and clears stale typing state so repeated
     * taps always leave the chat cleanly idle.
     */
    fun cancelChatAgent(
        scope: CoroutineScope,
        slot: AgentSlot,
        activeProjectId: String?,
        activeChatId: String?,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onCancelRequestIo: (String) -> Unit = {},
        onImmediateUiSync: () -> Unit = {},
    ): StopDispatchResult {
        val gen = stopGeneration.incrementAndGet()
        val targetsToCancel = LinkedHashSet<ProjectChatTurnTarget>()
        if (!activeProjectId.isNullOrBlank() && !activeChatId.isNullOrBlank()) {
            val activeTarget = ProjectChatTurnTarget(activeProjectId, activeChatId, slot)
            val hasActiveRegistration = activeChatJobs.containsKey(activeTarget) ||
                activeRequestIds.containsKey(activeTarget) ||
                activeContinuationJobs.containsKey(activeTarget)
            if (hasActiveRegistration) {
                targetsToCancel.add(activeTarget)
            }
        }
        if (targetsToCancel.isEmpty()) {
            val matching = activeChatTargetsSnapshot().filter {
                it.agentSlot == slot && (activeProjectId == null || it.projectId == activeProjectId)
            }
            targetsToCancel.addAll(matching)
        }

        var cancelledInspection = false
        if (slot == AgentSlot.AGENT_1 && !activeProjectId.isNullOrBlank()) {
            if (!activeChatId.isNullOrBlank() && chatRouter.hasActiveStartInspection(activeProjectId, activeChatId)) {
                chatRouter.cancelStartInspection(activeProjectId, activeChatId)
                cancelledInspection = true
            } else if (targetsToCancel.isEmpty()) {
                chatRouter.cancelStartInspectionsForProject(activeProjectId)
                cancelledInspection = true
            }
        }

        val reqIds = mutableListOf<String>()
        targetsToCancel.forEach { target ->
            activeContinuationJobs.remove(target)?.cancel()
            activeChatJobs.remove(target)?.cancel()
            activeRequestIds.remove(target)?.let { reqIds.add(it) }
            typingTracker.clearTyping(target)
        }
        // Defensive clear: even if a typing indicator came from an SPV briefing or inspection not
        // in activeChatJobs, always clear the visible slot immediately so the UI Stop button works!
        if (!activeProjectId.isNullOrBlank() && !activeChatId.isNullOrBlank()) {
            typingTracker.clearTyping(ProjectChatTurnTarget(activeProjectId, activeChatId, slot))
        }
        onImmediateUiSync()

        val cleanupJob = if (reqIds.isNotEmpty()) {
            scope.launch(ioDispatcher) {
                reqIds.forEach { reqId ->
                    runCatching { onCancelRequestIo(reqId) }
                }
            }
        } else {
            null
        }
        return StopDispatchResult(
            generation = gen,
            cancelledChatTargets = targetsToCancel.toList(),
            cancelledRequestIds = reqIds,
            cancelledStartInspection = cancelledInspection,
            asyncCleanupJob = cleanupJob,
        )
    }

    /**
     * Cancels EVERY active chat turn across all chats/projects without blocking the caller thread.
     */
    fun cancelAllChatTurns(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onCancelRequestIo: (String) -> Unit = {},
        onImmediateUiSync: () -> Unit = {},
    ): StopDispatchResult {
        val gen = stopGeneration.incrementAndGet()
        val allTargets = activeChatTargetsSnapshot()
        val reqIds = mutableListOf<String>()
        allTargets.forEach { target ->
            activeContinuationJobs.remove(target)?.cancel()
            activeChatJobs.remove(target)?.cancel()
            activeRequestIds.remove(target)?.let { reqIds.add(it) }
            typingTracker.clearTyping(target)
        }
        onImmediateUiSync()

        val cleanupJob = if (reqIds.isNotEmpty()) {
            scope.launch(ioDispatcher) {
                reqIds.forEach { reqId ->
                    runCatching { onCancelRequestIo(reqId) }
                }
            }
        } else {
            null
        }
        return StopDispatchResult(
            generation = gen,
            cancelledChatTargets = allTargets,
            cancelledRequestIds = reqIds,
            asyncCleanupJob = cleanupJob,
        )
    }

    /**
     * Non-blocking orchestration for Stop Team / Pause Team buttons:
     * 1. Executes [onImmediateStateReset] synchronously (pure in-memory job cancellation + UI state).
     * 2. Clears project start inspections/confirmations synchronously (pure in-memory).
     * 3. Dispatches ALL blocking I/O ([onAsyncIoCleanup]: SQLite writes, MCP revocation, process
     *    termination, JobScheduler cancellation) onto [ioDispatcher] so the Main Thread stays 100%
     *    responsive even under heavy SQLite WAL contention or stubborn subprocesses.
     */
    fun dispatchNonBlockingTeamStopOrPause(
        scope: CoroutineScope,
        activeProjectId: String?,
        clearDirectives: Boolean,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onImmediateStateReset: () -> Unit,
        onAsyncIoCleanup: suspend () -> Unit,
    ): StopDispatchResult {
        val gen = stopGeneration.incrementAndGet()
        if (!activeProjectId.isNullOrBlank()) {
            chatRouter.cancelStartInspectionsForProject(activeProjectId)
            chatRouter.clearPendingStartConfirmation(activeProjectId)
        }
        if (clearDirectives) {
            chatRouter.clearDirectives(activeProjectId)
        }
        onImmediateStateReset()
        val cleanupJob = scope.launch(ioDispatcher) {
            runCatching { onAsyncIoCleanup() }
        }
        return StopDispatchResult(
            generation = gen,
            cancelledStartInspection = !activeProjectId.isNullOrBlank(),
            asyncCleanupJob = cleanupJob,
        )
    }
}

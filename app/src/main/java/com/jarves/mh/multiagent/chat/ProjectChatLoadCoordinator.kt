package com.jarves.mh.multiagent.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic identity for a project/chat history load request.
 * Prevents slow or out-of-order disk reads from ever overwriting a newer project entry,
 * chat switch, newly created chat, or freshly appended message.
 */
data class ProjectChatLoadToken(
    val generation: Long,
    val projectId: String,
    val chatId: String? = null,
)

/**
 * Resolution returned synchronously when entering a project or switching chat sessions.
 */
sealed interface ProjectChatLoadPlan {
    val token: ProjectChatLoadToken

    /**
     * Warm in-memory hit: all session metadata and active messages are already in RAM.
     * Callers can render full history on frame 0 with zero disk I/O and zero empty-state flicker.
     */
    data class InstantSnapshot(
        override val token: ProjectChatLoadToken,
        val snapshot: ProjectChatSnapshot,
    ) : ProjectChatLoadPlan

    /**
     * Cold cache miss: disk loading is required on [Dispatchers.IO].
     * When [preserveExistingVisibleMessages] is true (re-entering the same project whose messages
     * are already visible), callers keep existing UI messages instead of wiping to an empty screen.
     */
    data class DeferredDiskLoad(
        override val token: ProjectChatLoadToken,
        val preserveExistingVisibleMessages: Boolean,
    ) : ProjectChatLoadPlan
}

/**
 * Pure-Kotlin coordinator that decouples fast chat-history presentation (Phase 1) from slower
 * project maintenance work such as Git remote inspection or SQLite stalled-task sweeps (Phase 2).
 *
 * Guarantees:
 * - Exiting and re-entering a project whose chat is cached renders old messages immediately
 *   without clearing the chat list or waiting on background I/O.
 * - On cold cache miss, Phase 1 loads ONLY `ProjectChatSessionStore` on IO and publishes messages
 *   immediately as soon as disk parsing completes — never blocked behind Git/SQLite maintenance.
 * - Rapidly exiting, re-entering, switching chats, or sending a message invalidates any older
 *   in-flight load via a monotonic generation counter so stale snapshots never overwrite newer state.
 */
class ProjectChatLoadCoordinator(
    private val store: ProjectChatSessionStore,
) {
    private val lock = Any()
    private val generationCounter = AtomicLong(0L)
    @Volatile
    private var activeGeneration: Long = 0L
    @Volatile
    private var activeProjectId: String? = null
    private var activeHistoryLoadJob: Job? = null
    private var activeMaintenanceJob: Job? = null

    fun beginProjectLoad(
        projectId: String,
        currentActiveProjectId: String?,
    ): ProjectChatLoadPlan {
        val cleanProjectId = projectId.trim()
        val token: ProjectChatLoadToken
        val previousHistoryJob: Job?
        val previousMaintenanceJob: Job?
        synchronized(lock) {
            val nextGen = generationCounter.incrementAndGet()
            activeGeneration = nextGen
            activeProjectId = cleanProjectId
            token = ProjectChatLoadToken(generation = nextGen, projectId = cleanProjectId)
            previousHistoryJob = activeHistoryLoadJob
            activeHistoryLoadJob = null
            previousMaintenanceJob = activeMaintenanceJob
            activeMaintenanceJob = null
        }
        previousHistoryJob?.cancel()
        previousMaintenanceJob?.cancel()

        val cached = store.peekCachedSnapshot(cleanProjectId)
        return if (cached != null) {
            ProjectChatLoadPlan.InstantSnapshot(token = token, snapshot = cached)
        } else {
            ProjectChatLoadPlan.DeferredDiskLoad(
                token = token,
                preserveExistingVisibleMessages = (currentActiveProjectId == cleanProjectId),
            )
        }
    }

    fun beginChatSwitch(
        projectId: String,
        chatId: String,
    ): ProjectChatLoadPlan {
        val cleanProjectId = projectId.trim()
        val cleanChatId = chatId.trim()
        val token: ProjectChatLoadToken
        val previousHistoryJob: Job?
        synchronized(lock) {
            val nextGen = generationCounter.incrementAndGet()
            activeGeneration = nextGen
            activeProjectId = cleanProjectId
            token = ProjectChatLoadToken(
                generation = nextGen,
                projectId = cleanProjectId,
                chatId = cleanChatId,
            )
            previousHistoryJob = activeHistoryLoadJob
            activeHistoryLoadJob = null
        }
        previousHistoryJob?.cancel()

        val cached = store.peekCachedChatSnapshot(cleanProjectId, cleanChatId)
        return if (cached != null) {
            ProjectChatLoadPlan.InstantSnapshot(token = token, snapshot = cached)
        } else {
            ProjectChatLoadPlan.DeferredDiskLoad(
                token = token,
                preserveExistingVisibleMessages = false,
            )
        }
    }

    /**
     * Advances the generation for [projectId] and cancels any pending cold history load so an older
     * disk read cannot overwrite a newly created chat, cleared chat, or freshly sent message.
     */
    fun invalidatePendingLoad(projectId: String?): Long {
        val previousHistoryJob: Job?
        val nextGen: Long
        synchronized(lock) {
            nextGen = generationCounter.incrementAndGet()
            activeGeneration = nextGen
            if (!projectId.isNullOrBlank()) {
                activeProjectId = projectId.trim()
            }
            previousHistoryJob = activeHistoryLoadJob
            activeHistoryLoadJob = null
        }
        previousHistoryJob?.cancel()
        return nextGen
    }

    fun isCurrent(token: ProjectChatLoadToken): Boolean = synchronized(lock) {
        activeGeneration == token.generation && activeProjectId == token.projectId
    }

    fun isCurrentProject(projectId: String): Boolean = synchronized(lock) {
        activeProjectId == projectId.trim()
    }

    fun trackHistoryLoadJob(token: ProjectChatLoadToken, job: Job) {
        val shouldCancelImmediately = synchronized(lock) {
            if (activeGeneration == token.generation && activeProjectId == token.projectId) {
                activeHistoryLoadJob = job
                false
            } else {
                true
            }
        }
        if (shouldCancelImmediately) {
            job.cancel()
        }
    }

    fun trackMaintenanceJob(projectId: String, job: Job) {
        val shouldCancelImmediately = synchronized(lock) {
            if (activeProjectId == projectId.trim()) {
                activeMaintenanceJob?.cancel()
                activeMaintenanceJob = job
                false
            } else {
                true
            }
        }
        if (shouldCancelImmediately) {
            job.cancel()
        }
    }

    @Volatile
    private var lastLoadDurationMs: Long = 0L

    fun lastCompletedLoadDurationMs(): Long = lastLoadDurationMs

    /**
     * End-to-end two-phase project entry orchestration:
     * - Warm hit: calls [onSnapshotReady] immediately on the caller thread, then runs
     *   [onBackgroundMaintenance] asynchronously on [ioDispatcher].
     * - Cold miss: calls [onDeferredLoadingStarted] immediately on the caller thread, launches
     *   Phase 1 ([loadSnapshotFromDisk] on [ioDispatcher] -> [onSnapshotReady] on [mainDispatcher]
     *   if the load token is still current), and launches Phase 2 ([onBackgroundMaintenance] on
     *   [ioDispatcher]) independently so slow Git/SQLite tasks never delay message presentation.
     * - Fault isolation: unexpected disk/parse errors invoke [onLoadFailed] on [mainDispatcher]
     *   instead of leaving the loading spinner stuck forever.
     */
    fun openProject(
        scope: CoroutineScope,
        projectId: String,
        currentActiveProjectId: String?,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        loadSnapshotFromDisk: suspend () -> ProjectChatSnapshot,
        onSnapshotReady: (ProjectChatSnapshot) -> Unit,
        onDeferredLoadingStarted: (preserveExistingVisibleMessages: Boolean) -> Unit,
        onBackgroundMaintenance: (suspend () -> Unit)? = null,
        onLoadFailed: ((Throwable) -> Unit)? = null,
    ): ProjectChatLoadPlan {
        val startNanos = System.nanoTime()
        val plan = beginProjectLoad(projectId = projectId, currentActiveProjectId = currentActiveProjectId)
        when (plan) {
            is ProjectChatLoadPlan.InstantSnapshot -> {
                lastLoadDurationMs = (System.nanoTime() - startNanos) / 1_000_000L
                onSnapshotReady(plan.snapshot)
            }
            is ProjectChatLoadPlan.DeferredDiskLoad -> {
                onDeferredLoadingStarted(plan.preserveExistingVisibleMessages)
                val historyJob = scope.launch(ioDispatcher) {
                    val snapshot = try {
                        loadSnapshotFromDisk()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (isCurrent(plan.token)) {
                            withContext(mainDispatcher) {
                                if (isCurrent(plan.token)) {
                                    onLoadFailed?.invoke(t)
                                }
                            }
                        }
                        return@launch
                    }
                    lastLoadDurationMs = (System.nanoTime() - startNanos) / 1_000_000L
                    if (!isCurrent(plan.token)) return@launch
                    withContext(mainDispatcher) {
                        if (isCurrent(plan.token)) {
                            onSnapshotReady(snapshot)
                        }
                    }
                }
                trackHistoryLoadJob(plan.token, historyJob)
            }
        }

        if (onBackgroundMaintenance != null) {
            val maintJob = scope.launch(ioDispatcher) {
                if (!isCurrentProject(projectId)) return@launch
                try {
                    onBackgroundMaintenance()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Maintenance failure must never disrupt already-rendered chat history.
                }
            }
            trackMaintenanceJob(projectId, maintJob)
        }
        return plan
    }

    /**
     * Switches to [chatId] inside [projectId], using the instant in-memory fast path whenever
     * cached and falling back to a generation-guarded IO read when cold.
     */
    fun switchChat(
        scope: CoroutineScope,
        projectId: String,
        chatId: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        loadSwitchFromDisk: suspend () -> ProjectChatSnapshot?,
        onSnapshotReady: (ProjectChatSnapshot) -> Unit,
        onDeferredLoadingStarted: () -> Unit,
        onMissingSession: () -> Unit = {},
        onLoadFailed: ((Throwable) -> Unit)? = null,
    ): ProjectChatLoadPlan {
        val startNanos = System.nanoTime()
        val plan = beginChatSwitch(projectId = projectId, chatId = chatId)
        when (plan) {
            is ProjectChatLoadPlan.InstantSnapshot -> {
                lastLoadDurationMs = (System.nanoTime() - startNanos) / 1_000_000L
                onSnapshotReady(plan.snapshot)
            }
            is ProjectChatLoadPlan.DeferredDiskLoad -> {
                onDeferredLoadingStarted()
                val switchJob = scope.launch(ioDispatcher) {
                    val snapshot = try {
                        loadSwitchFromDisk()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (isCurrent(plan.token)) {
                            withContext(mainDispatcher) {
                                if (isCurrent(plan.token)) {
                                    if (onLoadFailed != null) {
                                        onLoadFailed.invoke(t)
                                    } else {
                                        onMissingSession()
                                    }
                                }
                            }
                        }
                        return@launch
                    }
                    lastLoadDurationMs = (System.nanoTime() - startNanos) / 1_000_000L
                    if (!isCurrent(plan.token)) return@launch
                    withContext(mainDispatcher) {
                        if (!isCurrent(plan.token)) return@withContext
                        if (snapshot != null) {
                            onSnapshotReady(snapshot)
                        } else {
                            onMissingSession()
                        }
                    }
                }
                trackHistoryLoadJob(plan.token, switchJob)
            }
        }
        return plan
    }
}

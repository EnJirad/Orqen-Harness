package com.jarves.mh.multiagent.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pending "Start AI Team" confirmation prompt scoped strictly to `(projectId, chatId)`.
 * Ensures delayed Start AI Team inspection responses never leak confirmation prompts
 * or confirmed execution output into a different chat or project.
 */
data class PendingStartConfirmation(
    val projectId: String,
    val chatId: String,
    val proactiveObjective: String,
    val hasRecoverableTasks: Boolean,
)

/**
 * Queued owner directive bound to its originating `(projectId, chatId)` so polling it
 * later via "Start AI Team" or standby cycles routes all responses back to the exact
 * originating chat.
 */
data class PendingTeamDirective(
    val projectId: String,
    val chatId: String,
    val objective: String,
)

/**
 * Result of atomically claiming a pending Start AI Team confirmation and launching its
 * exclusive execution job.
 */
data class ClaimedStartConfirmation(
    val confirmation: PendingStartConfirmation,
    val job: Job,
)

/**
 * Identifies the `(projectId, chatId)` that currently owns the active AI Team execution.
 */
data class ActiveTeamExecutionOwner(
    val projectId: String,
    val chatId: String?,
)

/**
 * Thread-safe pure-Kotlin router that pins autonomous AI Team lifecycle events,
 * Start AI Team inspections, pending start confirmations, queued directives,
 * resumes, and auto-resumes to their originating `(projectId, chatId)`.
 */
class ProjectTeamChatRouter {
    private val lock = Any()
    private val projectTaskChatIds = LinkedHashMap<String, String>()
    private val taskOriginChatIds = LinkedHashMap<String, String>()
    private val taskProjectIds = LinkedHashMap<String, String>()
    private val pendingConfirmations = LinkedHashMap<ProjectChatSessionKey, PendingStartConfirmation>()
    private val startInspectionJobs = LinkedHashMap<ProjectChatSessionKey, Job>()
    private val directives = ArrayDeque<PendingTeamDirective>()
    private var activeConfirmedStartProjectId: String? = null
    private var activeConfirmedStartChatId: String? = null
    private var activeConfirmedStartJob: Job? = null
    private var activeAutoRecoveryProjectId: String? = null
    private var activeAutoRecoveryChatId: String? = null
    private var activeAutoRecoveryJob: Job? = null
    private var activeTeamExecutionProjectId: String? = null
    private var activeTeamExecutionChatId: String? = null
    private var activeTeamExecutionJob: Job? = null

    fun bindProjectTaskChat(projectId: String, chatId: String, taskId: String? = null) {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return
        synchronized(lock) {
            projectTaskChatIds[cleanProject] = cleanChat
            val cleanTask = taskId?.trim().orEmpty()
            if (cleanTask.isNotBlank()) {
                taskOriginChatIds[cleanTask] = cleanChat
                taskProjectIds[cleanTask] = cleanProject
            }
        }
    }

    fun bindTaskChat(projectId: String, taskId: String, chatId: String) {
        bindProjectTaskChat(projectId = projectId, chatId = chatId, taskId = taskId)
    }

    fun getTaskOwnerChatId(taskId: String?): String? {
        val cleanTask = taskId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return synchronized(lock) { taskOriginChatIds[cleanTask] }
    }

    /**
     * Resolves the authoritative target chat ID for an autonomous team / Start AI Team event:
     * 1. [explicitChatId] if provided (synchronously captured at trigger time),
     * 2. the originating chat bound to [taskId] (survives chat switches during execution/resume),
     * 3. the latest task-origin chat bound to [projectId],
     * 4. [fallbackChatId] if none of the above are bound.
     */
    fun resolveTaskChatId(
        projectId: String,
        taskId: String? = null,
        explicitChatId: String? = null,
        fallbackChatId: String? = null,
    ): String? {
        val explicit = explicitChatId?.trim()?.takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        synchronized(lock) {
            val cleanTask = taskId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanTask != null) {
                taskOriginChatIds[cleanTask]?.let { return it }
            }
            projectTaskChatIds[projectId.trim()]?.let { return it }
        }
        return fallbackChatId?.trim()?.takeIf { it.isNotBlank() }
    }

    fun setPendingStartConfirmation(confirmation: PendingStartConfirmation) {
        val cleanProject = confirmation.projectId.trim()
        val cleanChat = confirmation.chatId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return
        val key = ProjectChatSessionKey(cleanProject, cleanChat)
        synchronized(lock) {
            pendingConfirmations.remove(key)
            pendingConfirmations[key] = confirmation.copy(
                projectId = cleanProject,
                chatId = cleanChat,
            )
        }
    }

    fun getPendingStartConfirmation(projectId: String, chatId: String? = null): PendingStartConfirmation? =
        synchronized(lock) {
            val cleanProject = projectId.trim()
            if (cleanProject.isBlank()) return null
            val requestedChat = chatId?.trim()?.takeIf { it.isNotBlank() }
            if (requestedChat != null) {
                pendingConfirmations[ProjectChatSessionKey(cleanProject, requestedChat)]
            } else {
                pendingConfirmations.entries
                    .lastOrNull { it.key.projectId == cleanProject }
                    ?.value
            }
        }

    /**
     * Resolves a pending Start AI Team confirmation strictly for the originating `(projectId, chatId)`
     * when the owner replies with a short confirmation phrase (either via the suggested confirmation
     * button or by replying "โอเค" / "ทำต่อ" / "ok" / "continue" in that exact chat).
     *
     * Returns `null` when:
     * - [projectId] or [chatId] is blank or does not match the originating chat,
     * - another project is already running, the team is already running, an external team cycle job
     *   is active, or another confirmed Start AI Team job is already starting/running, or
     * - [replyText] is not a concise confirmation reply (e.g. a question, negation, or new task spec).
     */
    fun matchStartConfirmation(
        projectId: String?,
        chatId: String?,
        replyText: String,
        teamIsRunning: Boolean,
        runningProjectId: String?,
        activeTeamCycleJob: Job? = null,
    ): PendingStartConfirmation? {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return null
        if (teamIsRunning) return null
        if (activeTeamCycleJob != null && !activeTeamCycleJob.isCompleted && !activeTeamCycleJob.isCancelled) {
            return null
        }
        val cleanRunning = runningProjectId?.trim()?.takeIf { it.isNotBlank() }
        if (cleanRunning != null && cleanRunning != cleanProject) return null
        if (!isStartConfirmationReply(replyText)) return null
        return synchronized(lock) {
            val activeConfirmed = activeConfirmedStartJob
            if (activeConfirmed != null && !activeConfirmed.isCompleted && !activeConfirmed.isCancelled) {
                return@synchronized null
            }
            val activeRecovery = activeAutoRecoveryJob
            if (activeRecovery != null && !activeRecovery.isCompleted && !activeRecovery.isCancelled) {
                return@synchronized null
            }
            val activeTeamExec = activeTeamExecutionJob
            if (activeTeamExec != null && !activeTeamExec.isCompleted && !activeTeamExec.isCancelled) {
                return@synchronized null
            }
            pendingConfirmations[ProjectChatSessionKey(cleanProject, cleanChat)]
        }
    }

    fun hasActiveConfirmedStart(projectId: String? = null): Boolean = synchronized(lock) {
        val active = activeConfirmedStartJob
        if (active == null || active.isCompleted || active.isCancelled) return@synchronized false
        val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
        cleanProject == null || activeConfirmedStartProjectId == cleanProject
    }

    fun hasActiveAutoRecovery(projectId: String? = null): Boolean = synchronized(lock) {
        val active = activeAutoRecoveryJob
        if (active == null || active.isCompleted || active.isCancelled) return@synchronized false
        val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
        cleanProject == null || activeAutoRecoveryProjectId == cleanProject
    }

    /**
     * Returns true when any router-managed AI Team execution (a confirmed Start AI Team run,
     * an automatic recovery run, or a direct autonomous/resumed execution run) is currently
     * claimed/active (optionally filtered to [projectId]).
     */
    fun hasActiveTeamExecution(projectId: String? = null): Boolean = synchronized(lock) {
        val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
        val activeConfirmed = activeConfirmedStartJob
        val confirmedActive = activeConfirmed != null &&
            !activeConfirmed.isCompleted &&
            !activeConfirmed.isCancelled &&
            (cleanProject == null || activeConfirmedStartProjectId == cleanProject)
        if (confirmedActive) return@synchronized true
        val activeRecovery = activeAutoRecoveryJob
        val recoveryActive = activeRecovery != null &&
            !activeRecovery.isCompleted &&
            !activeRecovery.isCancelled &&
            (cleanProject == null || activeAutoRecoveryProjectId == cleanProject)
        if (recoveryActive) return@synchronized true
        val activeTeamExec = activeTeamExecutionJob
        activeTeamExec != null &&
            !activeTeamExec.isCompleted &&
            !activeTeamExec.isCancelled &&
            (cleanProject == null || activeTeamExecutionProjectId == cleanProject)
    }

    private fun activeExecutionOwnerLocked(): ActiveTeamExecutionOwner? {
        val activeConfirmed = activeConfirmedStartJob
        if (activeConfirmed != null && !activeConfirmed.isCompleted && !activeConfirmed.isCancelled) {
            val proj = activeConfirmedStartProjectId
            if (!proj.isNullOrBlank()) {
                return ActiveTeamExecutionOwner(projectId = proj, chatId = activeConfirmedStartChatId)
            }
        }
        val activeRecovery = activeAutoRecoveryJob
        if (activeRecovery != null && !activeRecovery.isCompleted && !activeRecovery.isCancelled) {
            val proj = activeAutoRecoveryProjectId
            if (!proj.isNullOrBlank()) {
                return ActiveTeamExecutionOwner(projectId = proj, chatId = activeAutoRecoveryChatId)
            }
        }
        val activeTeamExec = activeTeamExecutionJob
        if (activeTeamExec != null && !activeTeamExec.isCompleted && !activeTeamExec.isCancelled) {
            val proj = activeTeamExecutionProjectId
            if (!proj.isNullOrBlank()) {
                return ActiveTeamExecutionOwner(projectId = proj, chatId = activeTeamExecutionChatId)
            }
        }
        return null
    }

    /**
     * Returns the `(projectId, chatId)` that currently owns the active router-managed AI Team
     * execution, or `null` when no router-managed execution is active.
     */
    fun activeExecutionOwner(): ActiveTeamExecutionOwner? = synchronized(lock) {
        activeExecutionOwnerLocked()
    }

    private fun canApplyLiveRoleHandoverLocked(
        cleanProject: String,
        cleanChat: String,
        teamIsRunning: Boolean,
        runningProjectId: String?,
        externalActiveJob: Job?,
    ): Boolean {
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        val activeOwner = activeExecutionOwnerLocked()
        if (activeOwner != null) {
            return activeOwner.projectId == cleanProject && activeOwner.chatId == cleanChat
        }
        val cleanRunning = runningProjectId?.trim()?.takeIf { it.isNotBlank() }
        if (cleanRunning != null && cleanRunning != cleanProject) return false
        val externalActive = externalActiveJob != null && !externalActiveJob.isCompleted && !externalActiveJob.isCancelled
        if (teamIsRunning || cleanRunning != null || externalActive) {
            return projectTaskChatIds[cleanProject] == cleanChat
        }
        return true
    }

    /**
     * Returns `true` only when `(projectId, chatId)` is authorized to perform a live role handover:
     * - If an AI Team execution is currently active, it MUST belong to the exact same `(projectId, chatId)`.
     * - If another project or another chat owns the active execution, returns `false` so live role handover
     *   cannot mutate running steps, task events, or team agent UI state owned by another chat.
     */
    fun canApplyLiveRoleHandover(
        projectId: String,
        chatId: String,
        teamIsRunning: Boolean = false,
        runningProjectId: String? = null,
        externalActiveJob: Job? = null,
    ): Boolean {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        return synchronized(lock) {
            canApplyLiveRoleHandoverLocked(
                cleanProject = cleanProject,
                cleanChat = cleanChat,
                teamIsRunning = teamIsRunning,
                runningProjectId = runningProjectId,
                externalActiveJob = externalActiveJob,
            )
        }
    }

    /**
     * Returns `true` only when `(projectId, chatId)` is authorized to mutate [taskId] (e.g., via live
     * role handover step reassignment or handover resume):
     * 1. Any currently active AI Team execution must be owned by `(projectId, chatId)`.
     * 2. If [taskId] is explicitly bound to an originating chat in [taskOriginChatIds] (or linked in
     *    durable [linkedConversationIds]), that owner MUST match [chatId].
     * 3. If [taskId] has no explicit per-task binding yet, a project-level active task binding for a
     *    different chat blocks mutation so another chat's reconciled/pending task cannot be hijacked.
     */
    fun canChatMutateTask(
        projectId: String,
        chatId: String,
        taskId: String,
        teamIsRunning: Boolean = false,
        runningProjectId: String? = null,
        externalActiveJob: Job? = null,
        linkedConversationIds: Collection<String> = emptyList(),
    ): Boolean {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        val cleanTask = taskId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        val cleanLinks = linkedConversationIds.mapNotNull { it.trim().takeIf { s -> s.isNotBlank() } }
        return synchronized(lock) {
            if (!canApplyLiveRoleHandoverLocked(
                    cleanProject = cleanProject,
                    cleanChat = cleanChat,
                    teamIsRunning = teamIsRunning,
                    runningProjectId = runningProjectId,
                    externalActiveJob = externalActiveJob,
                )
            ) {
                return@synchronized false
            }
            if (cleanTask.isNotBlank()) {
                val taskOwner = taskOriginChatIds[cleanTask]
                if (taskOwner != null) {
                    return@synchronized taskOwner == cleanChat
                }
            }
            if (cleanLinks.isNotEmpty()) {
                return@synchronized cleanChat in cleanLinks
            }
            val projectOwner = projectTaskChatIds[cleanProject]
            if (projectOwner != null && projectOwner != cleanChat) {
                return@synchronized false
            }
            true
        }
    }

    /**
     * Atomically verifies that no AI Team execution is already running or starting, consumes the
     * pending Start AI Team confirmation strictly for `(projectId, chatId)`, cancels any in-flight
     * inspection for that exact chat, binds `(projectId, chatId)` as the project's active task chat,
     * invokes [onClaimed] synchronously BEFORE starting the coroutine (so callers can mark
     * `teamIsRunning = true`, `runningTeamProjectId = projectId`, and `teamCycleJob = job` before
     * any delay or IO), and launches the execution coroutine under the same exclusive guard.
     *
     * Never cancels an already-active execution job and never clears any pending confirmation when
     * rejected.
     */
    fun tryLaunchConfirmedStart(
        scope: CoroutineScope,
        projectId: String,
        chatId: String?,
        teamIsRunning: Boolean,
        runningProjectId: String?,
        externalActiveJob: Job? = null,
        onClaimed: (PendingStartConfirmation, Job) -> Unit = { _, _ -> },
        block: suspend CoroutineScope.(PendingStartConfirmation) -> Unit,
    ): ClaimedStartConfirmation? {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return null
        val requestedChat = chatId?.trim()?.takeIf { it.isNotBlank() }

        var claimedConfirmation: PendingStartConfirmation? = null
        var inspectionToCancel: Job? = null
        lateinit var job: Job

        val accepted = synchronized(lock) {
            if (teamIsRunning) return@synchronized false
            val cleanRunning = runningProjectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanRunning != null && cleanRunning != cleanProject) return@synchronized false
            if (externalActiveJob != null && !externalActiveJob.isCompleted && !externalActiveJob.isCancelled) {
                return@synchronized false
            }
            val existingConfirmed = activeConfirmedStartJob
            if (existingConfirmed != null && !existingConfirmed.isCompleted && !existingConfirmed.isCancelled) {
                return@synchronized false
            }
            val existingRecovery = activeAutoRecoveryJob
            if (existingRecovery != null && !existingRecovery.isCompleted && !existingRecovery.isCancelled) {
                return@synchronized false
            }
            val existingTeamExec = activeTeamExecutionJob
            if (existingTeamExec != null && !existingTeamExec.isCompleted && !existingTeamExec.isCancelled) {
                return@synchronized false
            }
            val key = if (requestedChat != null) {
                ProjectChatSessionKey(cleanProject, requestedChat)
            } else {
                pendingConfirmations.keys.lastOrNull { it.projectId == cleanProject }
            } ?: return@synchronized false

            val pending = pendingConfirmations[key] ?: return@synchronized false
            job = scope.launch(start = CoroutineStart.LAZY) {
                block(pending)
            }
            pendingConfirmations.remove(key)
            projectTaskChatIds[cleanProject] = pending.chatId
            inspectionToCancel = startInspectionJobs.remove(key)
            activeConfirmedStartProjectId = cleanProject
            activeConfirmedStartChatId = pending.chatId
            activeConfirmedStartJob = job
            claimedConfirmation = pending
            true
        }

        if (!accepted) return null
        val pending = claimedConfirmation ?: return null

        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeConfirmedStartJob === job) {
                    activeConfirmedStartJob = null
                    activeConfirmedStartProjectId = null
                    activeConfirmedStartChatId = null
                }
            }
        }
        inspectionToCancel?.cancel()
        onClaimed(pending, job)
        job.start()
        return ClaimedStartConfirmation(confirmation = pending, job = job)
    }

    /**
     * Atomically verifies that no AI Team execution is already running or starting (including any
     * accepted confirmed Start AI Team run, an active external `teamCycleJob`, or another automatic
     * recovery job), binds `(projectId, chatId, taskId)` when provided, invokes [onClaimed]
     * synchronously BEFORE starting the coroutine, and launches the exclusive automatic recovery
     * coroutine.
     *
     * Never cancels an active job and never mutates task/chat bindings or invokes [onClaimed]
     * when rejected.
     */
    fun tryLaunchAutomaticRecovery(
        scope: CoroutineScope,
        projectId: String,
        chatId: String?,
        taskId: String? = null,
        preserveExistingTaskChat: Boolean = false,
        teamIsRunning: Boolean,
        teamIsPaused: Boolean = false,
        allowWhenPaused: Boolean = false,
        otherOperationRunning: Boolean = false,
        runningProjectId: String? = null,
        externalActiveJob: Job? = null,
        onClaimed: (Job) -> Unit = {},
        block: suspend CoroutineScope.() -> Unit,
    ): Job? {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return null
        val cleanChat = chatId?.trim()?.takeIf { it.isNotBlank() }
        val cleanTask = taskId?.trim()?.takeIf { it.isNotBlank() }

        lateinit var job: Job
        val accepted = synchronized(lock) {
            if (teamIsRunning || otherOperationRunning) return@synchronized false
            if (teamIsPaused && !allowWhenPaused) return@synchronized false
            val cleanRunning = runningProjectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanRunning != null) return@synchronized false
            if (externalActiveJob != null && !externalActiveJob.isCompleted && !externalActiveJob.isCancelled) {
                return@synchronized false
            }
            val existingConfirmed = activeConfirmedStartJob
            if (existingConfirmed != null && !existingConfirmed.isCompleted && !existingConfirmed.isCancelled) {
                return@synchronized false
            }
            val existingRecovery = activeAutoRecoveryJob
            if (existingRecovery != null && !existingRecovery.isCompleted && !existingRecovery.isCancelled) {
                return@synchronized false
            }
            val existingTeamExec = activeTeamExecutionJob
            if (existingTeamExec != null && !existingTeamExec.isCompleted && !existingTeamExec.isCancelled) {
                return@synchronized false
            }

            job = scope.launch(start = CoroutineStart.LAZY) {
                block()
            }
            val resolvedChat = if (preserveExistingTaskChat) {
                (cleanTask?.let { taskOriginChatIds[it] } ?: projectTaskChatIds[cleanProject])
                    ?.takeIf { it.isNotBlank() }
                    ?: cleanChat
            } else {
                cleanChat
            }
            if (resolvedChat != null) {
                projectTaskChatIds[cleanProject] = resolvedChat
                if (cleanTask != null) {
                    taskOriginChatIds[cleanTask] = resolvedChat
                    taskProjectIds[cleanTask] = cleanProject
                }
            }
            activeAutoRecoveryProjectId = cleanProject
            activeAutoRecoveryChatId = resolvedChat
            activeAutoRecoveryJob = job
            true
        }

        if (!accepted) return null

        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeAutoRecoveryJob === job) {
                    activeAutoRecoveryJob = null
                    activeAutoRecoveryProjectId = null
                    activeAutoRecoveryChatId = null
                }
            }
        }
        onClaimed(job)
        job.start()
        return job
    }

    /**
     * Atomically verifies that no AI Team execution is already running or starting (including any
     * accepted confirmed Start AI Team run, automatic recovery run, active team execution job, or
     * active external `teamCycleJob`), resolves/binds `(projectId, chatId, taskId)` while
     * optionally preserving an already-bound originating task chat when [preserveExistingTaskChat]
     * is true, invokes [onClaimed] synchronously BEFORE starting the coroutine, and launches the
     * exclusive execution coroutine.
     *
     * Never cancels an active job and never mutates task/chat bindings or invokes [onClaimed]
     * when rejected.
     */
    fun tryLaunchTeamExecution(
        scope: CoroutineScope,
        projectId: String,
        chatId: String?,
        taskId: String? = null,
        preserveExistingTaskChat: Boolean = false,
        teamIsRunning: Boolean,
        runningProjectId: String? = null,
        externalActiveJob: Job? = null,
        onClaimed: (resolvedChatId: String?, job: Job) -> Unit = { _, _ -> },
        block: suspend CoroutineScope.(resolvedChatId: String?) -> Unit,
    ): Job? {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return null
        val cleanChat = chatId?.trim()?.takeIf { it.isNotBlank() }
        val cleanTask = taskId?.trim()?.takeIf { it.isNotBlank() }

        var resolvedChat: String? = null
        lateinit var job: Job
        val accepted = synchronized(lock) {
            if (teamIsRunning) return@synchronized false
            val cleanRunning = runningProjectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanRunning != null) return@synchronized false
            if (externalActiveJob != null && !externalActiveJob.isCompleted && !externalActiveJob.isCancelled) {
                return@synchronized false
            }
            val existingConfirmed = activeConfirmedStartJob
            if (existingConfirmed != null && !existingConfirmed.isCompleted && !existingConfirmed.isCancelled) {
                return@synchronized false
            }
            val existingRecovery = activeAutoRecoveryJob
            if (existingRecovery != null && !existingRecovery.isCompleted && !existingRecovery.isCancelled) {
                return@synchronized false
            }
            val existingTeamExec = activeTeamExecutionJob
            if (existingTeamExec != null && !existingTeamExec.isCompleted && !existingTeamExec.isCancelled) {
                return@synchronized false
            }

            val effectiveChat = if (preserveExistingTaskChat) {
                (cleanTask?.let { taskOriginChatIds[it] } ?: projectTaskChatIds[cleanProject])
                    ?.takeIf { it.isNotBlank() }
                    ?: cleanChat
            } else {
                cleanChat ?: cleanTask?.let { taskOriginChatIds[it] } ?: projectTaskChatIds[cleanProject]
            }
            resolvedChat = effectiveChat
            job = scope.launch(start = CoroutineStart.LAZY) {
                block(effectiveChat)
            }
            if (effectiveChat != null) {
                projectTaskChatIds[cleanProject] = effectiveChat
                if (cleanTask != null) {
                    taskOriginChatIds[cleanTask] = effectiveChat
                    taskProjectIds[cleanTask] = cleanProject
                }
            }
            activeTeamExecutionProjectId = cleanProject
            activeTeamExecutionChatId = effectiveChat
            activeTeamExecutionJob = job
            true
        }

        if (!accepted) return null

        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeTeamExecutionJob === job) {
                    activeTeamExecutionJob = null
                    activeTeamExecutionProjectId = null
                    activeTeamExecutionChatId = null
                }
            }
        }
        onClaimed(resolvedChat, job)
        job.start()
        return job
    }

    /**
     * Releases the active team execution claim if [job] is the currently tracked job.
     * Used when a resumed execution coroutine finishes early and hands off to another flow
     * before coroutine completion callbacks fire.
     */
    fun releaseTeamExecution(job: Job?) {
        if (job == null) return
        synchronized(lock) {
            if (activeTeamExecutionJob === job) {
                activeTeamExecutionJob = null
                activeTeamExecutionProjectId = null
                activeTeamExecutionChatId = null
            }
        }
    }

    fun isAwaitingStartConfirmation(projectId: String?, chatId: String?): Boolean {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        return synchronized(lock) {
            pendingConfirmations.containsKey(ProjectChatSessionKey(cleanProject, cleanChat))
        }
    }

    fun clearPendingStartConfirmation(projectId: String? = null, chatId: String? = null) {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        synchronized(lock) {
            if (cleanProject.isBlank() && cleanChat.isBlank()) {
                pendingConfirmations.clear()
                return
            }
            if (cleanProject.isNotBlank() && cleanChat.isNotBlank()) {
                pendingConfirmations.remove(ProjectChatSessionKey(cleanProject, cleanChat))
            } else if (cleanProject.isNotBlank()) {
                val toRemove = pendingConfirmations.keys.filter { it.projectId == cleanProject }
                toRemove.forEach { pendingConfirmations.remove(it) }
            } else {
                val toRemove = pendingConfirmations.keys.filter { it.chatId == cleanChat }
                toRemove.forEach { pendingConfirmations.remove(it) }
            }
        }
    }

    /**
     * Launches a "Start AI Team" workspace inspection coroutine strictly scoped to `(projectId, chatId)`.
     * Cancels ONLY a prior in-flight inspection for the exact same `(projectId, chatId)` so starting
     * AI Team in chat B never cancels chat A's inspection before chat A saves its confirmation and report.
     */
    fun launchStartInspection(
        scope: CoroutineScope,
        projectId: String,
        chatId: String,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) {
            return Job().apply { cancel() }
        }
        val key = ProjectChatSessionKey(cleanProject, cleanChat)
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            block()
        }
        val previous = synchronized(lock) {
            startInspectionJobs.put(key, job)
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (startInspectionJobs[key] === job) {
                    startInspectionJobs.remove(key)
                }
            }
        }
        previous?.cancel()
        job.start()
        return job
    }

    fun hasActiveStartInspection(projectId: String?, chatId: String?): Boolean {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        return synchronized(lock) {
            val active = startInspectionJobs[ProjectChatSessionKey(cleanProject, cleanChat)]
            active != null && !active.isCompleted && !active.isCancelled
        }
    }

    fun hasOtherActiveStartInspection(
        projectId: String?,
        chatId: String?,
        currentJob: Job?,
    ): Boolean {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        return synchronized(lock) {
            val active = startInspectionJobs[ProjectChatSessionKey(cleanProject, cleanChat)]
            active != null && active !== currentJob && !active.isCompleted && !active.isCancelled
        }
    }

    fun cancelStartInspection(projectId: String?, chatId: String?) {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return
        val job = synchronized(lock) {
            startInspectionJobs.remove(ProjectChatSessionKey(cleanProject, cleanChat))
        }
        job?.cancel()
    }

    fun cancelStartInspectionsForProject(projectId: String?) {
        val cleanProject = projectId?.trim().orEmpty()
        if (cleanProject.isBlank()) return
        val jobsToCancel = synchronized(lock) {
            val keys = startInspectionJobs.keys.filter { it.projectId == cleanProject }
            keys.mapNotNull { startInspectionJobs.remove(it) }
        }
        jobsToCancel.forEach { it.cancel() }
    }

    fun enqueueDirective(projectId: String, chatId: String, objective: String) {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        val cleanObj = objective.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank() || cleanObj.isBlank()) return
        synchronized(lock) {
            directives.addLast(
                PendingTeamDirective(
                    projectId = cleanProject,
                    chatId = cleanChat,
                    objective = cleanObj,
                ),
            )
        }
    }

    /**
     * Polls the next queued directive for [projectId], preferring a directive from [preferredChatId]
     * if one exists. Never returns a directive from a different project, and always preserves
     * the directive's originating `chatId` so replies land strictly in that chat.
     */
    fun pollNextDirective(projectId: String, preferredChatId: String? = null): PendingTeamDirective? =
        synchronized(lock) {
            val cleanProject = projectId.trim()
            val cleanPreferred = preferredChatId?.trim()?.takeIf { it.isNotBlank() }
            val index = if (cleanPreferred != null) {
                directives.indexOfFirst { it.projectId == cleanProject && it.chatId == cleanPreferred }
                    .takeIf { it >= 0 }
                    ?: directives.indexOfFirst { it.projectId == cleanProject }
            } else {
                directives.indexOfFirst { it.projectId == cleanProject }
            }
            if (index < 0) null else directives.removeAt(index)
        }

    fun drainDirectives(projectId: String): List<PendingTeamDirective> =
        synchronized(lock) {
            val cleanProject = projectId.trim()
            val drained = mutableListOf<PendingTeamDirective>()
            val remaining = ArrayDeque<PendingTeamDirective>()
            for (d in directives) {
                if (d.projectId == cleanProject) {
                    drained += d
                } else {
                    remaining.addLast(d)
                }
            }
            directives.clear()
            directives.addAll(remaining)
            drained
        }

    fun pendingDirectiveCount(projectId: String? = null): Int =
        synchronized(lock) {
            val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanProject == null) directives.size else directives.count { it.projectId == cleanProject }
        }

    fun hasPendingDirectives(projectId: String? = null): Boolean = pendingDirectiveCount(projectId) > 0

    fun clearDirectives(projectId: String? = null) {
        synchronized(lock) {
            val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanProject == null) {
                directives.clear()
            } else {
                val kept = directives.filterNot { it.projectId == cleanProject }
                directives.clear()
                directives.addAll(kept)
            }
        }
    }

    fun clearProject(projectId: String) {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return
        val inspectionJobsToCancel = synchronized(lock) {
            projectTaskChatIds.remove(cleanProject)
            val taskIdsToRemove = taskProjectIds.entries
                .filter { it.value == cleanProject }
                .map { it.key }
            taskIdsToRemove.forEach { tid ->
                taskProjectIds.remove(tid)
                taskOriginChatIds.remove(tid)
            }
            val pendingKeysToRemove = pendingConfirmations.keys.filter { it.projectId == cleanProject }
            pendingKeysToRemove.forEach { pendingConfirmations.remove(it) }
            val inspectionKeysToRemove = startInspectionJobs.keys.filter { it.projectId == cleanProject }
            val removedJobs = inspectionKeysToRemove.mapNotNull { startInspectionJobs.remove(it) }.toMutableList()
            if (activeConfirmedStartProjectId == cleanProject) {
                activeConfirmedStartJob?.let { removedJobs += it }
                activeConfirmedStartJob = null
                activeConfirmedStartProjectId = null
                activeConfirmedStartChatId = null
            }
            if (activeAutoRecoveryProjectId == cleanProject) {
                activeAutoRecoveryJob?.let { removedJobs += it }
                activeAutoRecoveryJob = null
                activeAutoRecoveryProjectId = null
                activeAutoRecoveryChatId = null
            }
            if (activeTeamExecutionProjectId == cleanProject) {
                activeTeamExecutionJob?.let { removedJobs += it }
                activeTeamExecutionJob = null
                activeTeamExecutionProjectId = null
                activeTeamExecutionChatId = null
            }
            val kept = directives.filterNot { it.projectId == cleanProject }
            directives.clear()
            directives.addAll(kept)
            removedJobs
        }
        inspectionJobsToCancel.forEach { it.cancel() }
    }

    companion object {
        /**
         * Returns true only when the user is currently viewing the exact `(targetProjectId, targetChatId)`.
         * Prevents delayed background Start AI Team inspections from overwriting a different chat's banner.
         */
        fun isViewingChat(
            activeProjectId: String?,
            activeChatId: String?,
            targetProjectId: String,
            targetChatId: String,
        ): Boolean = activeProjectId == targetProjectId && activeChatId == targetChatId

        /**
         * Returns true when a concise reply confirms a pending Start AI Team prompt
         * (e.g., tapping the "โอเค ทำต่อเลย" button or replying "โอเค" / "ทำต่อ" / "ok" / "continue").
         * Rejects questions, negations, and new task instructions (such as "Start building this
         * based on our finalized discussion.") so they never hijack a fresh objective.
         */
        fun isStartConfirmationReply(text: String): Boolean {
            val normalized = text.trim().lowercase().replace(Regex("\\s+"), " ")
            if (normalized.isBlank() || normalized.length > 48) return false

            val questionIndicators = listOf("?", "ไหม", "มั้ย", "หรือเปล่า", "หรือยัง", "why ", "how ", "what ")
            if (questionIndicators.any { normalized.contains(it) }) return false

            val negationIndicators = listOf(
                "ไม่", "อย่า", "ยกเลิก", "หยุด", "เดี๋ยว", "รอ",
                "don't", "dont", "can't", "cant", "never", "cancel", "stop", "wait", "hold",
            )
            if (negationIndicators.any { normalized.contains(it) }) return false

            val cleaned = normalized
                .replace(Regex("[.,!~\"'`():;\\-]+"), " ")
                .trim()
                .replace(Regex("\\s+"), " ")
            if (cleaned.isBlank()) return false

            val tokens = cleaned.split(" ").filter { it.isNotBlank() }
            if (tokens.isEmpty() || tokens.size > 5) return false
            if (tokens.any { it == "no" || it == "not" }) return false

            val thaiPoliteSuffixes = listOf("ครับผม", "นะครับ", "นะคะ", "ครับ", "ค่ะ", "จ้า", "นะ", "เลย")
            fun stripThaiPoliteSuffix(token: String): String {
                var cur = token
                var changed = true
                while (changed && cur.length > 2) {
                    changed = false
                    for (suffix in thaiPoliteSuffixes) {
                        if (cur.length > suffix.length && cur.endsWith(suffix)) {
                            cur = cur.removeSuffix(suffix)
                            changed = true
                            break
                        }
                    }
                }
                return cur
            }

            val coreTokens = setOf(
                "โอเค", "เค", "ทำต่อ", "ทำต่อได้", "ทำ", "ทำได้", "ต่อ", "ต่อได้",
                "ตกลง", "ยืนยัน", "เริ่ม", "เริ่มได้", "ลุย", "ดำเนินการต่อ", "ดำเนินการ",
                "จัดไป", "จัด",
                "ok", "okay", "yes", "yep", "yeah", "sure",
                "continue", "proceed", "confirm", "confirmed", "start", "resume",
            )
            val modifierTokens = setOf(
                "ครับ", "ค่ะ", "ครับผม", "นะ", "นะครับ", "นะคะ", "เลย", "ได้", "ได้เลย", "ดี",
                "please", "pls", "now", "team", "it", "go", "ahead",
            )

            var hasCore = cleaned == "go ahead" || cleaned.contains("go ahead")
            for (tok in tokens) {
                val stem = stripThaiPoliteSuffix(tok)
                val isCore = tok in coreTokens || stem in coreTokens
                val isModifier = tok in modifierTokens || stem in modifierTokens
                if (!isCore && !isModifier) return false
                if (isCore) hasCore = true
            }
            return hasCore
        }
    }
}

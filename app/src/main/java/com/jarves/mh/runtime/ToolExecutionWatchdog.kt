package com.jarves.mh.runtime

import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Separates HTTP request timeout, tool inactivity timeout, stream idle timeout, and the
 * configurable hard safety ceiling so long-running Bash/Gradle/Test commands that are actively
 * producing output or workspace progress are NEVER killed by a fixed 600-second wall timer.
 */
data class ToolTimeoutPolicy(
    /** Per-request HTTP/model turn deadline (when waiting on a model response). */
    val requestTimeoutMs: Long = 600_000L,
    /** Allowed inactivity window (no stdout/stderr, no workspace changes, no heartbeat) while a tool runs. */
    val toolInactivityTimeoutMs: Long = 600_000L,
    /** Allowed inactivity window when waiting on model stream with no active tool. */
    val idleStreamTimeoutMs: Long = 300_000L,
    /** Configurable hard safety ceiling preventing infinite runaway processes even if spamming output. */
    val hardSafetyLimitMs: Long = 7_200_000L,
)

enum class WatchdogVerdict {
    CONTINUE,
    STALLED_INACTIVITY,
    HARD_LIMIT_EXCEEDED,
    PROCESS_EXITED,
}

data class WatchdogDecision(
    val verdict: WatchdogVerdict,
    val reason: String,
    val elapsedMs: Long,
    val idleMs: Long,
    val activeToolName: String?,
    val outputBytesObserved: Long,
    val workspaceMutationsObserved: Int,
) {
    val shouldTerminate: Boolean
        get() = verdict == WatchdogVerdict.STALLED_INACTIVITY || verdict == WatchdogVerdict.HARD_LIMIT_EXCEEDED
}

/**
 * Progress-aware Tool Execution Watchdog with an injectable clock for deterministic testing.
 *
 * Unlike a fixed 600s wall-clock timeout, this watchdog tracks real progress signals:
 * - stdout / stderr output bytes
 * - workspace file mutations
 * - explicit heartbeats
 *
 * A process running past 600s that continues emitting output or updating files is allowed to keep
 * running until it finishes or hits [ToolTimeoutPolicy.hardSafetyLimitMs].
 */
class ToolExecutionWatchdog(
    private val policy: ToolTimeoutPolicy = ToolTimeoutPolicy(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    val startedAtMs: Long = clock()
    @Volatile var lastOutputAtMs: Long = startedAtMs
        private set
    @Volatile var lastWorkspaceChangeAtMs: Long = startedAtMs
        private set
    @Volatile var lastHeartbeatAtMs: Long = startedAtMs
        private set
    @Volatile var activeToolName: String? = null
        private set
    @Volatile var activeToolStartedAtMs: Long = 0L
        private set
    @Volatile var outputBytesObserved: Long = 0L
        private set
    private val workspaceMutations = AtomicInteger(0)

    val lastProgressAtMs: Long
        get() = maxOf(lastOutputAtMs, lastWorkspaceChangeAtMs, lastHeartbeatAtMs, activeToolStartedAtMs)

    fun onToolStarted(toolName: String) {
        val now = clock()
        activeToolName = toolName
        activeToolStartedAtMs = now
        lastHeartbeatAtMs = now
    }

    fun onToolCompleted() {
        activeToolName = null
        activeToolStartedAtMs = 0L
        lastHeartbeatAtMs = clock()
    }

    fun onOutputBytes(byteCount: Long) {
        if (byteCount > 0L) {
            outputBytesObserved += byteCount
            lastOutputAtMs = clock()
        }
    }

    fun onWorkspaceChanged() {
        workspaceMutations.incrementAndGet()
        lastWorkspaceChangeAtMs = clock()
    }

    fun onHeartbeat() {
        lastHeartbeatAtMs = clock()
    }

    fun evaluate(processAlive: Boolean): WatchdogDecision {
        val now = clock()
        val elapsed = (now - startedAtMs).coerceAtLeast(0L)
        val idle = (now - lastProgressAtMs).coerceAtLeast(0L)
        val tool = activeToolName
        val mutations = workspaceMutations.get()

        if (!processAlive) {
            return WatchdogDecision(
                verdict = WatchdogVerdict.PROCESS_EXITED,
                reason = "Process exited normally.",
                elapsedMs = elapsed,
                idleMs = idle,
                activeToolName = tool,
                outputBytesObserved = outputBytesObserved,
                workspaceMutationsObserved = mutations,
            )
        }

        if (policy.hardSafetyLimitMs > 0L && elapsed >= policy.hardSafetyLimitMs) {
            val label = tool ?: "process"
            return WatchdogDecision(
                verdict = WatchdogVerdict.HARD_LIMIT_EXCEEDED,
                reason = "Hard safety limit exceeded (${policy.hardSafetyLimitMs / 1000}s running $label; elapsed=${elapsed / 1000}s).",
                elapsedMs = elapsed,
                idleMs = idle,
                activeToolName = tool,
                outputBytesObserved = outputBytesObserved,
                workspaceMutationsObserved = mutations,
            )
        }

        val inactivityLimit = if (tool != null) policy.toolInactivityTimeoutMs else policy.idleStreamTimeoutMs
        if (inactivityLimit > 0L && idle >= inactivityLimit) {
            val label = tool ?: "stream"
            return WatchdogDecision(
                verdict = WatchdogVerdict.STALLED_INACTIVITY,
                reason = "No progress for ${idle / 1000}s while running $label (inactivity limit=${inactivityLimit / 1000}s, elapsed=${elapsed / 1000}s).",
                elapsedMs = elapsed,
                idleMs = idle,
                activeToolName = tool,
                outputBytesObserved = outputBytesObserved,
                workspaceMutationsObserved = mutations,
            )
        }

        return WatchdogDecision(
            verdict = WatchdogVerdict.CONTINUE,
            reason = "Active and progressing (elapsed=${elapsed / 1000}s, idle=${idle / 1000}s).",
            elapsedMs = elapsed,
            idleMs = idle,
            activeToolName = tool,
            outputBytesObserved = outputBytesObserved,
            workspaceMutationsObserved = mutations,
        )
    }
}

enum class ManagedProcessStatus {
    RUNNING,
    TERMINATING,
    EXITED,
    TIMED_OUT,
    CANCELLED,
    KILLED,
}

/**
 * Authoritative execution identity for every managed tool/CLI process.
 */
data class ProcessExecutionRecord(
    val executionId: String = "proc-${UUID.randomUUID().toString().take(8)}",
    val pid: Long,
    val taskId: String?,
    val stepId: String?,
    val agentId: String?,
    val workspaceKey: String,
    val command: String,
    val startedAtMs: Long,
    val lastActivityAtMs: Long,
    val status: ManagedProcessStatus = ManagedProcessStatus.RUNNING,
    val terminationReason: String? = null,
)

/**
 * Process Lifecycle Safety Manager:
 * - Assigns a unique [ProcessExecutionRecord] (PID, Task ID, Step ID, Agent ID, Execution ID) to every tool process.
 * - Serializes / guards workspace mutations so a retry CANNOT start in the same workspace until any prior
 *   execution's process is confirmed terminated.
 * - Performs safe process-tree termination (graceful -> forcible -> confirmed exit) preventing zombie/orphan processes.
 * - Retains bounded finished history ([maxRetainedCompletedRecords]) to prevent unbounded RAM growth.
 */
class ProcessLifecycleManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxRetainedCompletedRecords: Int = 256,
) {
    private val records = ConcurrentHashMap<String, ProcessExecutionRecord>()
    private val activeProcesses = ConcurrentHashMap<String, Process>()
    private val workspaceOwners = ConcurrentHashMap<String, String>()

    fun canonicalWorkspaceKey(workspaceDir: File): String =
        runCatching { workspaceDir.canonicalFile.absolutePath }.getOrElse { workspaceDir.absolutePath }

    /**
     * Checks if another live process currently owns [workspaceDir] for execution.
     * Returns the active [ProcessExecutionRecord] if busy, or null if the workspace is clear.
     */
    fun activeWorkspaceOwner(workspaceDir: File): ProcessExecutionRecord? {
        val key = canonicalWorkspaceKey(workspaceDir)
        val ownerExecId = workspaceOwners[key] ?: return null
        val rec = records[ownerExecId] ?: run {
            workspaceOwners.remove(key, ownerExecId)
            return null
        }
        val proc = activeProcesses[ownerExecId]
        if (proc != null && !proc.isAlive) {
            markFinished(ownerExecId, ManagedProcessStatus.EXITED)
            return null
        }
        return if (rec.status == ManagedProcessStatus.RUNNING || rec.status == ManagedProcessStatus.TERMINATING) {
            rec
        } else {
            workspaceOwners.remove(key, ownerExecId)
            null
        }
    }

    /**
     * Attempts to register a new process execution and claim exclusive workspace execution ownership.
     * Returns null if another live execution is still active/terminating in the same workspace.
     */
    @Synchronized
    fun registerExecution(
        process: Process,
        workspaceDir: File,
        command: String,
        taskId: String? = null,
        stepId: String? = null,
        agentId: String? = null,
        executionId: String = "proc-${UUID.randomUUID().toString().take(8)}",
        allowSharedWorkspace: Boolean = false,
    ): ProcessExecutionRecord? {
        val wsKey = canonicalWorkspaceKey(workspaceDir)
        if (!allowSharedWorkspace) {
            val existing = activeWorkspaceOwner(workspaceDir)
            if (existing != null && existing.executionId != executionId) {
                return null
            }
        }
        val now = clock()
        val record = ProcessExecutionRecord(
            executionId = executionId,
            pid = extractPid(process),
            taskId = taskId,
            stepId = stepId,
            agentId = agentId,
            workspaceKey = wsKey,
            command = command.take(200),
            startedAtMs = now,
            lastActivityAtMs = now,
            status = ManagedProcessStatus.RUNNING,
        )
        records[executionId] = record
        activeProcesses[executionId] = process
        if (!allowSharedWorkspace) {
            workspaceOwners[wsKey] = executionId
        }
        return record
    }

    fun recordActivity(executionId: String) {
        records.computeIfPresent(executionId) { _, old ->
            old.copy(lastActivityAtMs = clock())
        }
    }

    fun getRecord(executionId: String): ProcessExecutionRecord? = records[executionId]

    fun listActiveExecutions(): List<ProcessExecutionRecord> =
        records.values.filter { it.status == ManagedProcessStatus.RUNNING || it.status == ManagedProcessStatus.TERMINATING }

    @Synchronized
    fun markFinished(
        executionId: String,
        finalStatus: ManagedProcessStatus = ManagedProcessStatus.EXITED,
        terminationReason: String? = null,
    ) {
        val old = records[executionId]
        if (old != null) {
            records[executionId] = old.copy(
                status = finalStatus,
                lastActivityAtMs = clock(),
                terminationReason = terminationReason ?: old.terminationReason,
            )
            workspaceOwners.remove(old.workspaceKey, executionId)
        }
        activeProcesses.remove(executionId)
        pruneCompletedRecordsIfNeeded()
    }

    private fun pruneCompletedRecordsIfNeeded() {
        val limit = maxRetainedCompletedRecords.coerceAtLeast(16)
        val completed = records.values.filter {
            it.status != ManagedProcessStatus.RUNNING && it.status != ManagedProcessStatus.TERMINATING
        }
        val excess = completed.size - limit
        if (excess > 0) {
            completed.sortedBy { it.lastActivityAtMs }
                .take(excess)
                .forEach { records.remove(it.executionId) }
        }
    }

    /**
     * Safely terminates a process (and its process group if a positive PID is available on Linux),
     * waits to confirm termination, and only releases workspace ownership once exit is confirmed.
     * Returns true if the process is confirmed dead.
     */
    fun terminateAndConfirm(
        executionId: String,
        process: Process? = activeProcesses[executionId],
        reasonStatus: ManagedProcessStatus = ManagedProcessStatus.KILLED,
        terminationReason: String? = null,
        graceMs: Long = 1_000L,
        confirmMs: Long = 4_000L,
    ): Boolean {
        records.computeIfPresent(executionId) { _, old ->
            old.copy(status = ManagedProcessStatus.TERMINATING, lastActivityAtMs = clock())
        }
        val proc = process ?: activeProcesses[executionId]
        if (proc == null) {
            markFinished(executionId, reasonStatus, terminationReason)
            return true
        }
        if (!proc.isAlive) {
            markFinished(executionId, ManagedProcessStatus.EXITED, terminationReason)
            return true
        }
        val pid = records[executionId]?.pid ?: extractPid(proc)
        runCatching { proc.destroy() }
        val exitedGracefully = runCatching { proc.waitFor(graceMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!exitedGracefully && proc.isAlive) {
            if (pid > 0L) {
                // Best-effort process-group SIGKILL to prevent orphaned child subshells on Linux/PRoot
                runCatching {
                    ProcessBuilder("kill", "-KILL", "-$pid").start().waitFor(500L, TimeUnit.MILLISECONDS)
                }
            }
            runCatching { proc.destroyForcibly() }
            runCatching { proc.waitFor(confirmMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS) }
        }
        val confirmedDead = !proc.isAlive
        if (confirmedDead) {
            markFinished(executionId, reasonStatus, terminationReason ?: reasonStatus.name)
        }
        return confirmedDead
    }

    /**
     * Non-blocking counterpart to [terminateAndConfirm] safe to invoke from the Android Main Thread
     * (e.g. Stop AI buttons and foreground notification Stop actions).
     *
     * Immediately transitions the record to [ManagedProcessStatus.TERMINATING] and dispatches the
     * blocking `destroy` -> `waitFor` -> `SIGKILL` -> confirm sequence onto a dedicated daemon
     * background executor so UI input dispatch NEVER stalls or hits Android's 5-second ANR timeout.
     */
    fun terminateAsync(
        executionId: String,
        process: Process? = activeProcesses[executionId],
        reasonStatus: ManagedProcessStatus = ManagedProcessStatus.CANCELLED,
        terminationReason: String? = null,
        graceMs: Long = 1_000L,
        confirmMs: Long = 4_000L,
        executor: ExecutorService = defaultTerminationExecutor,
    ): Future<Boolean> {
        records.computeIfPresent(executionId) { _, old ->
            if (old.status == ManagedProcessStatus.RUNNING) {
                old.copy(status = ManagedProcessStatus.TERMINATING, lastActivityAtMs = clock())
            } else {
                old
            }
        }
        val proc = process ?: activeProcesses[executionId]
        if (proc == null) {
            markFinished(executionId, reasonStatus, terminationReason)
            return CompletableFuture.completedFuture(true)
        }
        if (!proc.isAlive) {
            markFinished(executionId, ManagedProcessStatus.EXITED, terminationReason)
            return CompletableFuture.completedFuture(true)
        }
        return runCatching {
            executor.submit<Boolean> {
                terminateAndConfirm(
                    executionId = executionId,
                    process = proc,
                    reasonStatus = reasonStatus,
                    terminationReason = terminationReason,
                    graceMs = graceMs,
                    confirmMs = confirmMs,
                )
            }
        }.getOrElse {
            CompletableFuture.completedFuture(false)
        }
    }

    /**
     * Asynchronously terminates every active execution associated with [taskId] without blocking
     * the caller thread. Returns the number of matching active executions scheduled for termination.
     */
    fun terminateAllForTaskAsync(
        taskId: String,
        reasonStatus: ManagedProcessStatus = ManagedProcessStatus.CANCELLED,
        terminationReason: String? = "Task stopped by owner",
        graceMs: Long = 1_000L,
        confirmMs: Long = 4_000L,
        executor: ExecutorService = defaultTerminationExecutor,
    ): Int {
        val cleanTaskId = taskId.trim()
        if (cleanTaskId.isBlank()) return 0
        val matching = listActiveExecutions().filter { it.taskId == cleanTaskId }
        matching.forEach { record ->
            terminateAsync(
                executionId = record.executionId,
                process = activeProcesses[record.executionId],
                reasonStatus = reasonStatus,
                terminationReason = terminationReason,
                graceMs = graceMs,
                confirmMs = confirmMs,
                executor = executor,
            )
        }
        return matching.size
    }

    companion object {
        val shared = ProcessLifecycleManager()

        private val terminatorThreadCounter = AtomicInteger(0)

        internal val defaultTerminationExecutor: ExecutorService = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "orqen-proc-terminator-${terminatorThreadCounter.incrementAndGet()}").apply {
                isDaemon = true
            }
        }

        fun extractPid(process: Process): Long {
            // Java 9+ Process.pid() via reflection, falling back to private `pid` field (e.g. NativeSpawnProcess / UNIXProcess)
            return runCatching {
                val method = process.javaClass.getMethod("pid")
                (method.invoke(process) as? Number)?.toLong() ?: -1L
            }.getOrElse {
                runCatching {
                    val field = process.javaClass.getDeclaredField("pid")
                    field.isAccessible = true
                    (field.get(process) as? Number)?.toLong() ?: -1L
                }.getOrDefault(-1L)
            }
        }
    }
}

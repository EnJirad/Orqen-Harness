package com.jarves.mh.multiagent.engine

import java.io.File

/**
 * Thin runtime glue that connects the SIVE engines to the live SPV pipeline.
 *
 * Kept separate from [SiveVerification] so the pure logic stays testable, and kept additive here:
 * everything in this file either prevents duplicate work or records what actually happened. It
 * never changes an approval decision (that stays in ReviewProtocol / ResultVerifier).
 */
object VerificationDeduplicator {
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Stable identity for "the same verification work": same workspace, task and source revision. */
    fun key(workspaceDir: File, action: String, commitSha: String?): String {
        val slug = workspaceDir.absolutePath
        return "$slug|$action|${commitSha ?: "no-commit"}"
    }

    /**
     * Claims an operation. Returns false when an identical operation is already running, so the
     * caller must NOT start a second Gradle build for unchanged sources.
     */
    fun tryBegin(key: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val previous = inFlight.putIfAbsent(key, nowMillis)
        if (previous == null) return true
        // Defensive: an entry older than 45 minutes is treated as leaked, not as active work.
        if (nowMillis - previous > 45 * 60 * 1000L) {
            inFlight[key] = nowMillis
            return true
        }
        return false
    }

    fun finish(key: String) {
        inFlight.remove(key)
    }

    fun activeKeys(): Set<String> = inFlight.keys.toSet()

    fun clear() = inFlight.clear()
}

object SiveFacade {
    /**
     * Builds a verification plan for a workspace from the real `git diff --name-status`.
     * Returns null when the workspace is not a git repo or git is unavailable; callers must then
     * fall back to their existing strategy rather than assuming "nothing changed".
     */
    fun planForWorkspace(
        workspaceDir: File,
        baseRef: String = "HEAD",
        timeoutSeconds: Long = 20L,
    ): VerificationPlan? {
        if (!File(workspaceDir, ".git").isDirectory) return null
        val diff = runCatching {
            val process = ProcessBuilder("git", "-C", workspaceDir.absolutePath, "diff", "--name-status", baseRef)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@runCatching null
            }
            process.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull() ?: return null

        val files = ChangeImpactAnalyzer.parseNameStatus(diff)
        val impact = ChangeImpactAnalyzer.analyze(files)
        return VerificationPlanner.plan(impact)
    }

    /** One-line plan summary for the activity feed. Never fabricates a percentage. */
    fun describe(plan: VerificationPlan?): String {
        if (plan == null) return "SIVE: change impact unknown (no git diff); keeping the existing verification strategy."
        return buildString {
            append("SIVE plan ${plan.level.name}: ")
            append(plan.steps.joinToString { it.name })
            if (plan.skipped.isNotEmpty()) {
                append(" | skipped: ")
                append(plan.skipped.joinToString { it.name })
            }
            append(" | modules: ")
            append(plan.affectedModules.joinToString().ifBlank { "n/a" })
        }
    }
}

/**
 * SIVE Phase 3.3 — bounded coordination of independent verification operations.
 *
 * Two rules make parallelism safe here:
 *
 * 1. **Mutually exclusive operations never run together.** Everything that touches the Gradle
 *    build directory of the same workspace shares one exclusive slot, because two concurrent
 *    `assembleDebug` runs corrupt each other's outputs. Independent work (a static check, a
 *    documentation lint, a different module) runs alongside them under the global budget.
 * 2. **The expensive path is single-flight.** [VerificationDeduplicator] already prevents a second
 *    identical operation; this class prevents a second *different* build of the same workspace.
 *
 * Capacity is a real limit, not a hint: when the budget is exhausted, callers wait. Correctness is
 * never traded for throughput — refusing to start is always preferable to running two builds over
 * the same outputs.
 */
class VerificationParallelCoordinator(
    /** How many independent operations may run at the same time. */
    private val maxConcurrent: Int = 3,
) {
    init {
        require(maxConcurrent >= 1) { "capacity must allow at least one operation" }
    }

    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val freed = lock.newCondition()
    private var running = 0
    private val exclusiveHolders = mutableSetOf<String>()

    /** Snapshot for observability; never used to make a decision. */
    fun activeCount(): Int {
        lock.lock()
        try {
            return running
        } finally {
            lock.unlock()
        }
    }

    fun isRunning(exclusiveKey: String): Boolean {
        lock.lock()
        try {
            return exclusiveKey in exclusiveHolders
        } finally {
            lock.unlock()
        }
    }

    /**
     * Runs [block] under the coordinator.
     *
     * @param exclusiveKey when non-null the operation needs the shared resource identified by this
     *   key (e.g. the workspace's build directory). Only one holder of a key may run at a time, and
     *   it counts against the global budget like everything else.
     * @param onWaited invoked once if the operation had to wait for capacity, so the caller can
     *   report contention instead of hiding it.
     */
    fun <T> run(
        exclusiveKey: String? = null,
        onWaited: () -> Unit = {},
        block: () -> T,
    ): T {
        var waited = false
        lock.lock()
        try {
            while (!canStart(exclusiveKey)) {
                waited = true
                freed.await()
            }
            running += 1
            if (exclusiveKey != null) exclusiveHolders += exclusiveKey
        } finally {
            lock.unlock()
        }
        if (waited) onWaited()
        return discharge(exclusiveKey, block)
    }

    /**
     * Claim-and-run variant for callers that cannot block: returns null (without running [block])
     * when capacity or the exclusive resource is busy.
     */
    fun <T> tryRun(
        exclusiveKey: String? = null,
        block: () -> T,
    ): T? {
        lock.lock()
        try {
            if (!canStart(exclusiveKey)) return null
            running += 1
            if (exclusiveKey != null) exclusiveHolders += exclusiveKey
        } finally {
            lock.unlock()
        }
        return discharge(exclusiveKey, block)
    }

    /**
     * Claim API for callers whose work outlives a single lambda (a build runs in its own
     * coroutine). Returns a claim token, or null when the claim cannot be granted right now.
     * Every successful claim MUST be paired with [release] in a `finally`.
     */
    fun tryClaim(exclusiveKey: String? = null): Claim? {
        lock.lock()
        try {
            if (!canStart(exclusiveKey)) return null
            running += 1
            if (exclusiveKey != null) exclusiveHolders += exclusiveKey
        } finally {
            lock.unlock()
        }
        return Claim(exclusiveKey)
    }

    /** Releases a claim obtained from [tryClaim]. Safe to call twice. */
    fun release(claim: Claim) {
        lock.lock()
        try {
            if (!claim.released.compareAndSet(false, true)) return
            running -= 1
            claim.exclusiveKey?.let { exclusiveHolders -= it }
            freed.signalAll()
        } finally {
            lock.unlock()
        }
    }

    /** Handle returned by [tryClaim]; [release] it in a `finally`. */
    class Claim internal constructor(val exclusiveKey: String?) {
        internal val released = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    /** Runs the body and *always* returns the slot, even when the body throws. */
    private fun <T> discharge(exclusiveKey: String?, block: () -> T): T {
        try {
            return block()
        } finally {
            lock.lock()
            try {
                running -= 1
                if (exclusiveKey != null) exclusiveHolders -= exclusiveKey
                freed.signalAll()
            } finally {
                lock.unlock()
            }
        }
    }

    private fun canStart(exclusiveKey: String?): Boolean {
        if (running >= maxConcurrent) return false
        if (exclusiveKey != null && exclusiveKey in exclusiveHolders) return false
        return true
    }

    companion object {
        /** Exclusive resource key for a workspace's Gradle build directory. */
        fun buildSlot(workspaceDir: File): String = "build:${workspaceDir.absolutePath}"

        /** Process-wide coordinator used by the live pipeline. */
        val shared = VerificationParallelCoordinator()
    }
}

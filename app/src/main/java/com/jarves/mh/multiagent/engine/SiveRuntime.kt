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

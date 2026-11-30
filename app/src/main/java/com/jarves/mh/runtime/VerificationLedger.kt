package com.jarves.mh.runtime

import java.io.File

/**
 * Completion-driven execution ledger (Phases 3–4).
 *
 * Text format on purpose: one record per line, no JSON dependency, so the logic can be compiled
 * and executed on a plain JVM and proven. Records are written atomically (temp + rename) and are
 * keyed by `commit | command` — a stored PASSED result is only reusable for exactly the same
 * source revision and exactly the same command.
 */
data class LedgerEntry(
    val key: String,
    val status: LedgerStatus,
    val exitCode: Int,
    val startedAtMillis: Long,
    val completedAtMillis: Long,
    val logPath: String = "",
    val summary: String = "",
    val executionId: String = "",
) {
    val durationMillis: Long get() = (completedAtMillis - startedAtMillis).coerceAtLeast(0L)
}

enum class LedgerStatus {
    PENDING,
    RUNNING,
    PASSED,
    FAILED,
    BLOCKED,
    UNKNOWN,
    STALLED,

    /** Explicitly cancelled by the user or the execution policy; never retried automatically. */
    CANCELLED,
}

/** Commands whose result must never be cached: they depend on the network or on time. */
private val NON_DETERMINISTIC = Regex(
    "(?i)\\b(curl|wget|http|https|ping|ssh|scp|nc|telnet|nslookup|dig|apt|pkg|npm\\s+(install|i)|" +
        "pnpm\\s+install|yarn\\s+(add|install)|pip\\s+install|go\\s+get|git\\s+(pull|fetch|clone))\\b",
)

class VerificationLedger(private val file: File) {

    fun entryKey(commitSha: String?, command: String): String =
        "${commitSha?.trim().orEmpty().ifBlank { "no-commit" }}|${command.trim()}"

    fun isCacheable(command: String): Boolean = !NON_DETERMINISTIC.containsMatchIn(command)

    @Synchronized
    fun read(): Map<String, LedgerEntry> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            file.readLines()
                .mapNotNull(::decode)
                .associateBy { it.key }
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun record(entry: LedgerEntry) {
        val entries = read().toMutableMap()
        entries[entry.key] = entry
        writeAtomically(entries.values)
    }

    @Synchronized
    fun forget(key: String) {
        val entries = read().toMutableMap()
        if (entries.remove(key) != null) writeAtomically(entries.values)
    }

    /** Drops records for source revisions other than [currentCommitSha]. */
    @Synchronized
    fun invalidateOtherCommits(currentCommitSha: String?) {
        val prefix = "${currentCommitSha?.trim().orEmpty().ifBlank { "no-commit" }}|"
        val kept = read().values.filter { it.key.startsWith(prefix) }
        writeAtomically(kept)
    }

    fun findReusable(
        command: String,
        commitSha: String?,
        nowMillis: Long,
        ttlMillis: Long = 24 * 60 * 60 * 1000L,
    ): LedgerEntry? {
        if (!isCacheable(command)) return null
        val entry = read()[entryKey(commitSha, command)] ?: return null
        if (entry.status != LedgerStatus.PASSED) return null
        if (nowMillis - entry.completedAtMillis > ttlMillis) return null
        return entry
    }

    private fun writeAtomically(entries: Collection<LedgerEntry>) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(entries.joinToString("\n") { encode(it) })
            if (file.exists()) file.delete()
            temp.renameTo(file)
        }
    }

    private fun encode(entry: LedgerEntry): String = listOf(
        entry.key.replace("\n", " "),
        entry.status.name,
        entry.exitCode.toString(),
        entry.startedAtMillis.toString(),
        entry.completedAtMillis.toString(),
        entry.logPath.replace("\n", " "),
        entry.summary.replace("\n", " ").take(300),
        entry.executionId.replace("\n", " "),
    ).joinToString("\t")

    private fun decode(line: String): LedgerEntry? {
        val parts = line.split('\t')
        if (parts.size < 5) return null
        val status = runCatching { LedgerStatus.valueOf(parts[1]) }.getOrNull() ?: return null
        return LedgerEntry(
            key = parts[0],
            status = status,
            exitCode = parts[2].toIntOrNull() ?: -1,
            startedAtMillis = parts[3].toLongOrNull() ?: 0L,
            completedAtMillis = parts[4].toLongOrNull() ?: 0L,
            logPath = parts.getOrNull(5).orEmpty(),
            summary = parts.getOrNull(6).orEmpty(),
            executionId = parts.getOrNull(7).orEmpty(),
        )
    }

    companion object {
        fun forWorkspace(workspaceDir: File): VerificationLedger =
            VerificationLedger(File(workspaceDir, ".orqen/verification-ledger.tsv"))
    }
}

/**
 * Stall detection that separates "slow but progressing" from "actually stuck".
 * A running process with growing output is never considered stalled, no matter how long it runs.
 */
object ExecutionStallDetector {
    data class Verdict(val state: LedgerStatus, val reason: String)

    fun evaluate(
        processAlive: Boolean,
        lastOutputBytes: Long,
        previousOutputBytes: Long,
        silentForMillis: Long,
        stallAfterMillis: Long = 10 * 60 * 1000L,
        lostAfterMillis: Long = 60 * 60 * 1000L,
    ): Verdict {
        if (!processAlive) return Verdict(LedgerStatus.UNKNOWN, "Process is no longer alive; completion was not observed.")
        val growing = lastOutputBytes > previousOutputBytes
        if (growing) return Verdict(LedgerStatus.RUNNING, "Output is still growing; the build is progressing.")
        return when {
            silentForMillis > lostAfterMillis ->
                Verdict(LedgerStatus.UNKNOWN, "No output for ${silentForMillis / 1000}s; state cannot be established.")
            silentForMillis > stallAfterMillis ->
                Verdict(LedgerStatus.STALLED, "No output for ${silentForMillis / 1000}s; possible stall. Process kept alive.")
            else -> Verdict(LedgerStatus.RUNNING, "Within the expected quiet window for this command.")
        }
    }
}

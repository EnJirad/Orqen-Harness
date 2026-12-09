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

data class LedgerRollUpResult(
    val keptEntries: Int,
    val archivedEntries: Int,
    val archiveFile: File?,
)

class VerificationLedger(
    private val file: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val archiveDir: File? = null,
) {

    fun entryKey(commitSha: String?, command: String): String =
        "${commitSha?.trim().orEmpty().ifBlank { "no-commit" }}|${command.trim()}"

    fun isCacheable(command: String): Boolean = !NON_DETERMINISTIC.containsMatchIn(command)

    @Synchronized
    fun read(): Map<String, LedgerEntry> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            readStrict()
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun record(entry: LedgerEntry) {
        val entries = readStrict().toMutableMap()
        entries[entry.key] = entry
        val limit = maxEntries.coerceAtLeast(1)
        if (entries.size > limit) {
            val sorted = entries.values.sortedByDescending { it.completedAtMillis }
            val kept = sorted.take(limit)
            val evicted = sorted.drop(limit)
            if (appendToExternalArchive(evicted, archiveDir ?: defaultExternalArchiveDir()) != null) {
                writeAtomically(kept)
            } else {
                writeAtomically(entries.values)
            }
        } else {
            writeAtomically(entries.values)
        }
    }

    /**
     * Rolls up unbounded ledger entries by part/execution scope, keeps at most [maxActiveEntries]
     * newest rolled-up rows in the active repo ledger, and archives evicted historical rows outside
     * the repository so git working trees never bloat.
     */
    @Synchronized
    fun rollUpByPartAndArchive(
        maxActiveEntries: Int = maxEntries,
        externalArchiveDir: File? = archiveDir ?: defaultExternalArchiveDir(),
    ): LedgerRollUpResult {
        if (!file.isFile) return LedgerRollUpResult(keptEntries = 0, archivedEntries = 0, archiveFile = null)
        val rawEntries = file.readLines().filter(String::isNotBlank).map { requireNotNull(decode(it)) }
        if (rawEntries.isEmpty()) return LedgerRollUpResult(keptEntries = 0, archivedEntries = 0, archiveFile = null)

        val limit = maxActiveEntries.coerceAtLeast(1)
        // Roll up by (part/step scope, command) keeping only the latest entry per group.
        val rolledByScope = LinkedHashMap<String, LedgerEntry>()
        val superseded = mutableListOf<LedgerEntry>()
        for (entry in rawEntries.sortedByDescending { it.completedAtMillis }) {
            val scope = rollUpScopeKey(entry)
            if (rolledByScope.putIfAbsent(scope, entry) != null) {
                superseded += entry
            }
        }
        val sortedRolled = rolledByScope.values.sortedByDescending { it.completedAtMillis }
        val kept = sortedRolled.take(limit)
        val evicted = superseded + sortedRolled.drop(limit)
        val archivedFile = if (evicted.isNotEmpty() && externalArchiveDir != null) {
            appendToExternalArchive(evicted, externalArchiveDir)
        } else {
            null
        }
        if (evicted.isNotEmpty() && archivedFile == null) {
            return LedgerRollUpResult(rawEntries.size, 0, null)
        }
        writeAtomically(kept)
        return LedgerRollUpResult(
            keptEntries = kept.size,
            archivedEntries = evicted.size,
            archiveFile = archivedFile,
        )
    }

    private fun rollUpScopeKey(entry: LedgerEntry): String {
        val partOrExec = entry.executionId.substringBefore(':').ifBlank { "general" }
        val cmd = entry.key.substringAfter('|', entry.key).trim()
        return "$partOrExec|$cmd"
    }

    private fun appendToExternalArchive(entries: List<LedgerEntry>, targetDir: File): File? {
        if (entries.isEmpty()) return null
        return runCatching {
            targetDir.mkdirs()
            val archiveFile = File(targetDir, "${ledgerHash(file.canonicalPath)}-execution-cache.tsv")
            val archived = if (archiveFile.exists()) archiveFile.readLines() else emptyList()
            val lines = (archived + entries.map(::encode)).distinct()
            atomicLedgerWrite(archiveFile, lines.joinToString("\n", postfix = "\n"))
            archiveFile
        }.getOrNull()
    }

    @Synchronized
    fun forget(key: String) {
        val entries = readStrict().toMutableMap()
        if (entries.remove(key) != null) writeAtomically(entries.values)
    }

    /** Drops records for source revisions other than [currentCommitSha]. */
    @Synchronized
    fun invalidateOtherCommits(currentCommitSha: String?) {
        val prefix = "${currentCommitSha?.trim().orEmpty().ifBlank { "no-commit" }}|"
        val kept = readStrict().values.filter { it.key.startsWith(prefix) }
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
        if (entry.status != LedgerStatus.PASSED || entry.exitCode != 0) return null
        if (nowMillis - entry.completedAtMillis > ttlMillis) return null
        return entry
    }

    private fun readStrict(): Map<String, LedgerEntry> =
        if (!file.exists()) emptyMap()
        else file.readLines().filter(String::isNotBlank).map { requireNotNull(decode(it)) }.associateBy { it.key }

    private fun writeAtomically(entries: Collection<LedgerEntry>) {
        atomicLedgerWrite(file, entries.joinToString("\n", transform = ::encode))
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
        const val DEFAULT_MAX_ENTRIES: Int = 200

        fun forWorkspace(workspaceDir: File, storage: File): VerificationLedger {
            val directory = File(storage, ledgerHash(workspaceDir.canonicalPath))
            val legacy = File(workspaceDir, ".orqen/verification-ledger.tsv")
            val archive = File(directory, "archive")
            if (legacy.isFile) runCatching {
                val original = legacy.readText()
                val destination = File(archive, "legacy-${ledgerHash(original)}.tsv")
                if (!destination.isFile) atomicLedgerWrite(destination, original)
            }
            return VerificationLedger(File(directory, "execution-cache.tsv"), archiveDir = archive)
        }

        fun defaultExternalArchiveDir(): File =
            File(System.getProperty("java.io.tmpdir"), "orqen-ledger-archive")
    }
}

private fun ledgerHash(value: String): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

private fun atomicLedgerWrite(file: File, text: String) {
    val directory = requireNotNull(file.absoluteFile.parentFile)
    java.nio.file.Files.createDirectories(directory.toPath())
    val temp = java.nio.file.Files.createTempFile(directory.toPath(), file.name, ".tmp")
    try {
        java.io.FileOutputStream(temp.toFile()).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        java.nio.file.Files.move(
            temp, file.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        java.nio.file.Files.deleteIfExists(temp)
    }
}

/** The filename encodes Part, Step and verification scope. The record itself has six cells. */
internal class VerificationEvidenceLedger(
    storage: File,
    workspace: File,
    private val maxActive: Int = VerificationLedger.DEFAULT_MAX_ENTRIES,
) {
    private val root = File(storage, ledgerHash(workspace.canonicalPath))
    private val active = File(root, "evidence")
    private val archive = File(root, "evidence-archive")

    fun record(part: String, scope: String, row: com.jarves.mh.multiagent.engine.CompactEvidenceRecord) =
        synchronized(lock) {
            val file = File(active, "${ledgerHash(listOf(part, row.step, scope).joinToString("\u0000"))}.txt")
            val content = row.formatOneLine() + "\n"
            val previous = file.takeIf(File::isFile)?.readText()
            if (previous != content) {
                if (previous != null) archive(file, previous)
                atomicLedgerWrite(file, content)
            }
            val overflow = active.listFiles { candidate -> candidate.extension == "txt" && candidate.isFile }
                .orEmpty().sortedWith(compareByDescending<File> { it == file }.thenByDescending(File::lastModified))
                .drop(maxActive.coerceAtLeast(1))
            for (old in overflow) {
                archive(old, old.readText())
                java.nio.file.Files.deleteIfExists(old.toPath())
            }
        }

    private fun archive(file: File, text: String) {
        atomicLedgerWrite(File(archive, "${file.nameWithoutExtension}-${ledgerHash(text)}.txt"), text)
    }

    private companion object {
        val lock = Any()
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

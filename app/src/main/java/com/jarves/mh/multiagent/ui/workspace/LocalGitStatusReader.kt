package com.jarves.mh.multiagent.ui.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File
import java.util.concurrent.TimeUnit

enum class LocalGitChangeType {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED,
    UNTRACKED,
    CONFLICTED,
}

data class LocalGitFileChange(
    val relPath: String,
    val previousPath: String? = null,
    val changeType: LocalGitChangeType,
    val isStaged: Boolean,
    val isUnstaged: Boolean,
)

data class LocalGitStatusSnapshot(
    val isGitRepository: Boolean,
    val branch: String,
    val upstreamBranch: String?,
    val hasRemote: Boolean,
    val commitsAhead: Int,
    val commitsBehind: Int,
    val changes: List<LocalGitFileChange>,
    val hasMergeConflicts: Boolean,
    val gitBinaryAvailable: Boolean,
    val statusNote: String? = null,
    val refreshedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Strictly read-only local-first Git status and diff inspector for the Team Files UI.
 *
 * Inspects `.git` metadata and runs read-only `git status --porcelain=v1 -b` / `git diff`
 * commands against the canonical local project workspace without ever mutating, committing,
 * pulling, or pushing automatically.
 */
object LocalGitStatusReader {
    private const val GIT_TIMEOUT_SECONDS = 4L

    fun inspect(workspaceDir: File): LocalGitStatusSnapshot {
        val root = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        val gitDir = File(root, ".git")
        if (!gitDir.exists()) {
            return LocalGitStatusSnapshot(
                isGitRepository = false,
                branch = "uninitialized",
                upstreamBranch = null,
                hasRemote = false,
                commitsAhead = 0,
                commitsBehind = 0,
                changes = emptyList(),
                hasMergeConflicts = false,
                gitBinaryAvailable = true,
                statusNote = "Local workspace (Git not initialized yet)",
            )
        }

        val hasRemoteFromConfig = runCatching {
            val cfg = File(gitDir, "config")
            cfg.isFile && cfg.readText().contains("[remote \"origin\"]")
        }.getOrDefault(false)

        val headBranchFallback = readBranchFromHeadFile(gitDir)
        val gitRes = runReadOnlyGit(root, "status", "--porcelain=v1", "-b")
        if (gitRes.isFailure) {
            return LocalGitStatusSnapshot(
                isGitRepository = true,
                branch = headBranchFallback,
                upstreamBranch = null,
                hasRemote = hasRemoteFromConfig,
                commitsAhead = 0,
                commitsBehind = 0,
                changes = emptyList(),
                hasMergeConflicts = false,
                gitBinaryAvailable = false,
                statusNote = "Git metadata present; run Terminal or Push when ready.",
            )
        }

        return parsePorcelainV1(
            output = gitRes.getOrDefault(""),
            hasRemote = hasRemoteFromConfig,
        )
    }

    fun readDiff(
        workspaceDir: File,
        relPath: String? = null,
        maxChars: Int = 60_000,
    ): String {
        val root = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        if (!File(root, ".git").exists()) return ""
        val cleanRel = relPath?.trim()?.removePrefix("/")?.takeIf { it.isNotBlank() }
        if (cleanRel != null && !WorkspacePathValidator.isPathInsideRoot(root, cleanRel)) {
            return "Blocked path outside workspace: $cleanRel"
        }

        val pathArgs = if (cleanRel != null) arrayOf("--", cleanRel) else emptyArray()
        val headDiff = runReadOnlyGit(root, "diff", "HEAD", *pathArgs).getOrNull()
        val raw = if (!headDiff.isNullOrBlank()) {
            headDiff
        } else {
            val staged = runReadOnlyGit(root, "diff", "--cached", *pathArgs).getOrDefault("")
            val unstaged = runReadOnlyGit(root, "diff", *pathArgs).getOrDefault("")
            listOf(staged, unstaged).filter { it.isNotBlank() }.joinToString("\n")
        }
        return if (raw.length > maxChars) {
            raw.take(maxChars) + "\n... [diff truncated at $maxChars chars]"
        } else {
            raw
        }
    }

    fun parsePorcelainV1(
        output: String,
        hasRemote: Boolean,
    ): LocalGitStatusSnapshot {
        var branch = "HEAD"
        var upstreamBranch: String? = null
        var commitsAhead = 0
        var commitsBehind = 0
        val changes = mutableListOf<LocalGitFileChange>()

        for (rawLine in output.lineSequence()) {
            if (rawLine.isBlank()) continue
            if (rawLine.startsWith("## ")) {
                val header = rawLine.removePrefix("## ").trim()
                val branchPart = header.substringBefore("[").trim()
                if (branchPart.contains("...")) {
                    branch = branchPart.substringBefore("...").trim().ifBlank { "HEAD" }
                    upstreamBranch = branchPart.substringAfter("...").trim().ifBlank { null }
                } else if (branchPart.startsWith("No commits yet on ")) {
                    branch = branchPart.removePrefix("No commits yet on ").trim().ifBlank { "main" }
                } else if (branchPart.startsWith("Initial commit on ")) {
                    branch = branchPart.removePrefix("Initial commit on ").trim().ifBlank { "main" }
                } else {
                    branch = branchPart.substringBefore(" ").trim().ifBlank { "HEAD" }
                }
                val bracketStart = header.indexOf('[')
                val bracketEnd = header.lastIndexOf(']')
                if (bracketStart in 0 until bracketEnd) {
                    val bracket = header.substring(bracketStart + 1, bracketEnd)
                    Regex("""ahead\s+(\d+)""").find(bracket)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                        commitsAhead = it
                    }
                    Regex("""behind\s+(\d+)""").find(bracket)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                        commitsBehind = it
                    }
                }
                continue
            }

            if (rawLine.length < 4) continue
            val x = rawLine[0]
            val y = rawLine[1]
            val pathPart = rawLine.substring(3).trim()

            if (x == '?' && y == '?') {
                changes += LocalGitFileChange(
                    relPath = unquoteGitPath(pathPart),
                    changeType = LocalGitChangeType.UNTRACKED,
                    isStaged = false,
                    isUnstaged = true,
                )
                continue
            }

            val isConflict = x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D')
            val isStaged = x != ' ' && x != '?'
            val isUnstaged = y != ' ' && y != '?'

            if ((x == 'R' || y == 'R') && pathPart.contains(" -> ")) {
                val prev = unquoteGitPath(pathPart.substringBefore(" -> "))
                val next = unquoteGitPath(pathPart.substringAfter(" -> "))
                changes += LocalGitFileChange(
                    relPath = next,
                    previousPath = prev,
                    changeType = LocalGitChangeType.RENAMED,
                    isStaged = isStaged,
                    isUnstaged = isUnstaged,
                )
                continue
            }

            val changeType = when {
                isConflict -> LocalGitChangeType.CONFLICTED
                x == 'A' || y == 'A' -> LocalGitChangeType.ADDED
                x == 'D' || y == 'D' -> LocalGitChangeType.DELETED
                x == 'R' || y == 'R' -> LocalGitChangeType.RENAMED
                else -> LocalGitChangeType.MODIFIED
            }

            changes += LocalGitFileChange(
                relPath = unquoteGitPath(pathPart),
                changeType = changeType,
                isStaged = isStaged,
                isUnstaged = isUnstaged,
            )
        }

        val hasConflicts = changes.any { it.changeType == LocalGitChangeType.CONFLICTED }
        return LocalGitStatusSnapshot(
            isGitRepository = true,
            branch = branch,
            upstreamBranch = upstreamBranch,
            hasRemote = hasRemote || upstreamBranch != null,
            commitsAhead = commitsAhead,
            commitsBehind = commitsBehind,
            changes = changes,
            hasMergeConflicts = hasConflicts,
            gitBinaryAvailable = true,
        )
    }

    private fun readBranchFromHeadFile(gitDir: File): String {
        val head = File(gitDir, "HEAD")
        if (!head.isFile) return "main"
        val line = runCatching { head.readText().trim() }.getOrDefault("")
        return if (line.startsWith("ref: refs/heads/")) {
            line.removePrefix("ref: refs/heads/").ifBlank { "main" }
        } else {
            line.take(7).ifBlank { "HEAD" }
        }
    }

    private fun unquoteGitPath(path: String): String {
        val trimmed = path.trim()
        return if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
            trimmed.substring(1, trimmed.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
        } else {
            trimmed
        }
    }

    private fun runReadOnlyGit(workspaceDir: File, vararg args: String): Result<String> = runCatching {
        val pb = ProcessBuilder(listOf("git") + args)
            .directory(workspaceDir)
            .redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val finished = proc.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            error("git ${args.firstOrNull().orEmpty()} timed out")
        }
        val code = proc.exitValue()
        if (code != 0) error("git exited with $code: $out")
        out
    }
}

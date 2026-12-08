package com.jarves.mh.multiagent.git

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class GitFileChangeStatus {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED,
    UNTRACKED,
    CONFLICTED,
}

data class GitFileChange(
    val path: String,
    val oldPath: String? = null,
    val status: GitFileChangeStatus,
    val staged: Boolean = false,
)

data class LocalGitWorkspaceState(
    val isGitRepo: Boolean,
    val activeBranch: String = "none",
    val remoteUrl: String = "",
    val changes: List<GitFileChange> = emptyList(),
    val aheadCount: Int = 0,
    val behindCount: Int = 0,
    val hasMergeConflicts: Boolean = false,
    val lastCheckedAtMs: Long = System.currentTimeMillis(),
) {
    val uncommittedCount: Int get() = changes.size
    val hasUncommittedChanges: Boolean get() = changes.isNotEmpty()
    val remoteDiverged: Boolean get() = aheadCount > 0 && behindCount > 0
}

data class GitPushAuthorizationPolicy(
    val autoPushEnabled: Boolean = false,
    val explicitUserApproval: Boolean = false,
    val testsPassed: Boolean = false,
    val reviewApproved: Boolean = false,
) {
    fun isPushAuthorized(): Boolean =
        explicitUserApproval || (autoPushEnabled && testsPassed && reviewApproved)

    fun denialReason(): String = when {
        explicitUserApproval -> ""
        !autoPushEnabled -> "Push requires explicit user approval (Auto Push is disabled)."
        !reviewApproved -> "Auto Push blocked: Reviewer has not approved local changes."
        !testsPassed -> "Auto Push blocked: Tests have not passed for local changes."
        else -> "Push not authorized."
    }
}

enum class GitPullOutcome {
    UP_TO_DATE,
    FAST_FORWARDED,
    BLOCKED_LOCAL_CHANGES,
    CONFLICT_OR_DIVERGED,
    NOT_A_REPO,
    NO_REMOTE,
    ERROR,
}

data class GitPullResult(
    val outcome: GitPullOutcome,
    val message: String,
    val aheadCount: Int = 0,
    val behindCount: Int = 0,
    val recoverable: Boolean = true,
)

data class GitOperationResult(
    val success: Boolean,
    val commitSha: String = "",
    val message: String = "",
    val errorDetails: String = "",
    val recoverable: Boolean = true,
)

/**
 * Local-First Git workflow engine operating strictly against the canonical local workspace directory.
 * Guarantees:
 * - Local edits, status, diff, and checkpoint commits are completely decoupled from remote push.
 * - Remote pull NEVER silently discards or overwrites uncommitted local modifications.
 * - Remote push requires explicit user approval or verified Auto Push policy.
 * - All Git errors are structured, visible, and recoverable.
 */
class LocalFirstGitEngine(
    private val workspaceDir: File,
) {
    private val canonicalWorkspace: File = workspaceDir.canonicalFile

    fun isGitRepository(): Boolean = File(canonicalWorkspace, ".git").exists()

    suspend fun inspectLocalState(): LocalGitWorkspaceState = withContext(Dispatchers.IO) {
        if (!isGitRepository()) {
            return@withContext LocalGitWorkspaceState(isGitRepo = false)
        }
        val branch = runGit("rev-parse", "--abbrev-ref", "HEAD")
            .getOrDefault("main")
            .trim()
            .ifBlank { "main" }
        val remoteUrl = runGit("remote", "get-url", "origin").getOrDefault("").trim()
        val porcelain = runGit("status", "--porcelain=v1", "-uall").getOrDefault("")
        val changes = parsePorcelainStatus(porcelain)
        val hasConflicts = changes.any { it.status == GitFileChangeStatus.CONFLICTED }

        var ahead = 0
        var behind = 0
        val upstreamCounts = runGit("rev-list", "--left-right", "--count", "@{upstream}...HEAD")
        if (upstreamCounts.isSuccess) {
            val parts = upstreamCounts.getOrDefault("").trim().split(Regex("\\s+"))
            if (parts.size == 2) {
                behind = parts[0].toIntOrNull() ?: 0
                ahead = parts[1].toIntOrNull() ?: 0
            }
        } else if (remoteUrl.isNotBlank()) {
            val fallbackCounts = runGit("rev-list", "--left-right", "--count", "origin/$branch...HEAD")
            if (fallbackCounts.isSuccess) {
                val parts = fallbackCounts.getOrDefault("").trim().split(Regex("\\s+"))
                if (parts.size == 2) {
                    behind = parts[0].toIntOrNull() ?: 0
                    ahead = parts[1].toIntOrNull() ?: 0
                }
            }
        }

        LocalGitWorkspaceState(
            isGitRepo = true,
            activeBranch = branch,
            remoteUrl = remoteUrl,
            changes = changes,
            aheadCount = ahead,
            behindCount = behind,
            hasMergeConflicts = hasConflicts,
            lastCheckedAtMs = System.currentTimeMillis(),
        )
    }

    /**
     * Returns unified diff of local uncommitted modifications (working tree + staged).
     */
    suspend fun getLocalDiff(relativePath: String? = null): String = withContext(Dispatchers.IO) {
        if (!isGitRepository()) return@withContext ""
        val pathArgs = if (!relativePath.isNullOrBlank()) {
            val clean = relativePath.trim().removePrefix("/")
            if (!WorkspacePathValidator.isPathInsideRoot(canonicalWorkspace, clean)) return@withContext ""
            listOf("--", clean)
        } else {
            emptyList()
        }
        val unstaged = runGit(*((listOf("diff") + pathArgs).toTypedArray())).getOrDefault("")
        val staged = runGit(*((listOf("diff", "--cached") + pathArgs).toTypedArray())).getOrDefault("")
        listOf(staged, unstaged).filter { it.isNotBlank() }.joinToString("\n")
    }

    /**
     * Creates an atomic local checkpoint commit WITHOUT pushing to remote.
     * Supports logical checkpoints at task/part boundaries instead of per-write commits.
     */
    suspend fun createLocalCheckpointCommit(
        commitMessage: String,
        changedFiles: List<String> = emptyList(),
    ): GitOperationResult = withContext(Dispatchers.IO) {
        if (!isGitRepository()) {
            return@withContext GitOperationResult(
                success = false,
                message = "Not a Git repository",
                errorDetails = "Workspace ${canonicalWorkspace.absolutePath} has no .git directory.",
                recoverable = true,
            )
        }
        val state = inspectLocalState()
        if (state.hasMergeConflicts) {
            return@withContext GitOperationResult(
                success = false,
                message = "Cannot commit while unresolved merge conflicts exist.",
                errorDetails = "Resolve conflicted files before creating a checkpoint commit.",
                recoverable = true,
            )
        }
        if (!state.hasUncommittedChanges) {
            val headSha = runGit("rev-parse", "--short", "HEAD").getOrDefault("").trim()
            return@withContext GitOperationResult(
                success = true,
                commitSha = headSha,
                message = "Working tree clean; no new changes to commit.",
            )
        }

        val stageResult = if (changedFiles.isEmpty()) {
            runGit("add", "-A")
        } else {
            val validFiles = changedFiles
                .map { it.trim().replace('\\', '/').removePrefix("/") }
                .filter { it.isNotBlank() && WorkspacePathValidator.isPathInsideRoot(canonicalWorkspace, it) }
            if (validFiles.isEmpty()) {
                return@withContext GitOperationResult(
                    success = false,
                    message = "No valid workspace files to stage.",
                    errorDetails = "All provided paths were empty or outside workspace.",
                    recoverable = true,
                )
            }
            runGit(*((listOf("add", "--") + validFiles).toTypedArray()))
        }
        if (stageResult.isFailure) {
            return@withContext GitOperationResult(
                success = false,
                message = "Failed to stage local files.",
                errorDetails = stageResult.exceptionOrNull()?.message.orEmpty(),
                recoverable = true,
            )
        }

        val commitRes = runGit("commit", "-m", commitMessage.trim().ifBlank { "chore: local checkpoint" })
        if (commitRes.isFailure) {
            return@withContext GitOperationResult(
                success = false,
                message = "Git commit failed.",
                errorDetails = commitRes.exceptionOrNull()?.message.orEmpty(),
                recoverable = true,
            )
        }

        val sha = runGit("rev-parse", "--short", "HEAD").getOrDefault("").trim()
        GitOperationResult(
            success = true,
            commitSha = sha,
            message = "Created local commit $sha",
        )
    }

    /**
     * Pushes already-committed local commits to the configured remote ONLY if [policy] authorizes it.
     * Never silently ignores push failures.
     *
     * When the remote moved ahead (non-fast-forward), the branch is first integrated with the
     * remote ref through a fast-forward merge or a rebase, then the push is retried once. Force
     * pushing is never used, so no remote history can be discarded.
     */
    suspend fun pushLocalCommits(
        policy: GitPushAuthorizationPolicy,
        remoteName: String = "origin",
        branchName: String? = null,
        autoRecoverNonFastForward: Boolean = true,
    ): GitOperationResult = withContext(Dispatchers.IO) {
        if (!isGitRepository()) {
            return@withContext GitOperationResult(
                success = false,
                message = "Not a Git repository",
                errorDetails = "No .git directory in ${canonicalWorkspace.absolutePath}",
                recoverable = true,
            )
        }
        if (!policy.isPushAuthorized()) {
            return@withContext GitOperationResult(
                success = false,
                message = "Git push blocked by policy.",
                errorDetails = policy.denialReason(),
                recoverable = true,
            )
        }
        val state = inspectLocalState()
        if (state.hasMergeConflicts) {
            return@withContext GitOperationResult(
                success = false,
                message = "Git push blocked: unresolved merge conflicts.",
                errorDetails = "Resolve merge conflicts before pushing.",
                recoverable = true,
            )
        }
        val targetBranch = branchName?.takeIf { it.isNotBlank() } ?: state.activeBranch
        val pushRes = runGit("push", "-u", remoteName, targetBranch)
        if (pushRes.isSuccess) {
            val sha = runGit("rev-parse", "--short", "HEAD").getOrDefault("").trim()
            return@withContext GitOperationResult(
                success = true,
                commitSha = sha,
                message = "Pushed $targetBranch ($sha) to $remoteName.",
            )
        }
        val pushOutput = pushRes.exceptionOrNull()?.message.orEmpty()
        val diagnosis = GitPushDiagnostics.diagnose(pushOutput)
        if (autoRecoverNonFastForward && diagnosis.autoRecoverable) {
            val recovered = recoverFromNonFastForward(remoteName, targetBranch)
            if (recovered != null) return@withContext recovered
        }
        GitOperationResult(
            success = false,
            message = "Git push failed: ${diagnosis.summary}",
            errorDetails = GitPushDiagnostics.describeFailure(pushOutput),
            recoverable = diagnosis.autoRecoverable,
        )
    }

    /**
     * Integrates the remote branch before retrying a non-fast-forward push.
     * Returns null when recovery was not possible so the caller reports the original failure.
     */
    private fun recoverFromNonFastForward(remoteName: String, branchName: String): GitOperationResult? {
        if (runGit("fetch", remoteName, branchName).isFailure) return null
        val remoteRef = "$remoteName/$branchName"
        val counts = runGit("rev-list", "--left-right", "--count", "$remoteRef...HEAD").getOrNull() ?: return null
        val parts = counts.trim().split(Regex("\\s+"))
        if (parts.size != 2) return null
        val behind = parts[0].toIntOrNull() ?: return null
        val ahead = parts[1].toIntOrNull() ?: return null
        if (behind == 0) return null
        if (!GitPushDiagnostics.isAutoIntegratable(ahead, behind)) {
            // Rewriting a long local history onto a remote lineage is a decision, not a repair.
            return GitOperationResult(
                success = false,
                message = "Git push blocked: histories diverged too far to integrate automatically " +
                    "(ahead $ahead, behind $behind).",
                errorDetails = "Local and remote have $ahead and $behind unique commits. Confirm the remote " +
                    "URL points at the intended repository, then reconcile manually (git pull --rebase) " +
                    "before pushing again.",
                recoverable = true,
            )
        }

        val dirty = runGit("status", "--porcelain=v1", "-uall").getOrDefault("").isNotBlank()
        if (dirty) {
            return GitOperationResult(
                success = false,
                message = "Git push blocked: remote is ahead ($behind commit(s)) and local changes are uncommitted.",
                errorDetails = "Commit or stash local changes first, then push again.",
                recoverable = true,
            )
        }

        val integrate = if (ahead == 0) {
            runGit("merge", "--ff-only", remoteRef)
        } else {
            val rebase = runGit("rebase", remoteRef)
            if (rebase.isFailure) {
                runGit("rebase", "--abort")
                return GitOperationResult(
                    success = false,
                    message = "Git push blocked: local commits conflict with the remote (ahead $ahead, behind $behind).",
                    errorDetails = "Resolve the conflicts manually (git pull --rebase) and push again.",
                    recoverable = true,
                )
            }
            Result.success("")
        }
        if (integrate.isFailure) {
            return GitOperationResult(
                success = false,
                message = "Git push blocked: could not fast-forward onto $remoteRef.",
                errorDetails = integrate.exceptionOrNull()?.message.orEmpty(),
                recoverable = true,
            )
        }

        val retry = runGit("push", "-u", remoteName, branchName)
        val sha = runGit("rev-parse", "--short", "HEAD").getOrDefault("").trim()
        return if (retry.isSuccess) {
            GitOperationResult(
                success = true,
                commitSha = sha,
                message = "Integrated $behind remote commit(s) into $branchName and pushed ($sha).",
            )
        } else {
            val retryOutput = retry.exceptionOrNull()?.message.orEmpty()
            GitOperationResult(
                success = false,
                message = "Git push failed after integrating remote commits: " +
                    GitPushDiagnostics.diagnose(retryOutput).summary,
                errorDetails = GitPushDiagnostics.describeFailure(retryOutput),
                recoverable = true,
            )
        }
    }

    /**
     * Fetches remote metadata safely without touching local working tree files.
     */
    suspend fun fetchRemote(remoteName: String = "origin"): GitOperationResult = withContext(Dispatchers.IO) {
        if (!isGitRepository()) {
            return@withContext GitOperationResult(false, message = "Not a Git repository", recoverable = true)
        }
        val res = runGit("fetch", remoteName)
        if (res.isFailure) {
            GitOperationResult(
                success = false,
                message = "Git fetch failed.",
                errorDetails = res.exceptionOrNull()?.message.orEmpty(),
                recoverable = true,
            )
        } else {
            GitOperationResult(success = true, message = "Fetched latest refs from $remoteName.")
        }
    }

    /**
     * Safe remote pull that NEVER silently discards or overwrites uncommitted local modifications.
     * - If local uncommitted changes exist: returns [GitPullOutcome.BLOCKED_LOCAL_CHANGES].
     * - If clean: fetches and attempts `--ff-only`; if branches diverged, returns [GitPullOutcome.CONFLICT_OR_DIVERGED]
     *   without auto-overwriting local commits.
     */
    suspend fun safePullFromRemote(
        remoteName: String = "origin",
        branchName: String? = null,
    ): GitPullResult = withContext(Dispatchers.IO) {
        if (!isGitRepository()) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.NOT_A_REPO,
                message = "Workspace is not a Git repository.",
            )
        }
        val preState = inspectLocalState()
        if (preState.remoteUrl.isBlank()) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.NO_REMOTE,
                message = "No remote repository configured.",
            )
        }
        if (preState.hasUncommittedChanges) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.BLOCKED_LOCAL_CHANGES,
                message = "Pull blocked: ${preState.uncommittedCount} uncommitted local change(s) would be at risk. Commit or review local changes first.",
                aheadCount = preState.aheadCount,
                behindCount = preState.behindCount,
            )
        }
        val fetchRes = runGit("fetch", remoteName)
        if (fetchRes.isFailure) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.ERROR,
                message = "Fetch failed: ${fetchRes.exceptionOrNull()?.message.orEmpty()}",
            )
        }
        val postFetch = inspectLocalState()
        if (postFetch.behindCount == 0) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.UP_TO_DATE,
                message = "Local branch '${postFetch.activeBranch}' is up to date with $remoteName.",
                aheadCount = postFetch.aheadCount,
                behindCount = 0,
            )
        }
        if (postFetch.remoteDiverged) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.CONFLICT_OR_DIVERGED,
                message = "Local branch diverged (ahead ${postFetch.aheadCount}, behind ${postFetch.behindCount}). Manual merge/rebase review required.",
                aheadCount = postFetch.aheadCount,
                behindCount = postFetch.behindCount,
            )
        }
        val targetBranch = branchName?.takeIf { it.isNotBlank() } ?: postFetch.activeBranch
        val pullRes = runGit("pull", "--ff-only", remoteName, targetBranch)
        if (pullRes.isFailure) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.CONFLICT_OR_DIVERGED,
                message = "Fast-forward pull declined to protect local state: ${pullRes.exceptionOrNull()?.message.orEmpty()}",
                aheadCount = postFetch.aheadCount,
                behindCount = postFetch.behindCount,
            )
        }
        GitPullResult(
            outcome = GitPullOutcome.FAST_FORWARDED,
            message = "Fast-forwarded '${postFetch.activeBranch}' by ${postFetch.behindCount} commit(s).",
            aheadCount = 0,
            behindCount = 0,
        )
    }

    private fun runGit(vararg args: String): Result<String> = runCatching {
        val pb = ProcessBuilder(listOf("git") + args)
            .directory(canonicalWorkspace)
            .redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) error("git ${args.joinToString(" ")} exited with $code: $out")
        out
    }

    companion object {
        fun parsePorcelainStatus(porcelainOutput: String): List<GitFileChange> {
            if (porcelainOutput.isBlank()) return emptyList()
            val results = mutableListOf<GitFileChange>()
            for (rawLine in porcelainOutput.lines()) {
                if (rawLine.length < 4) continue
                val x = rawLine[0]
                val y = rawLine[1]
                val pathPart = rawLine.substring(3).trim()
                if (pathPart.isBlank()) continue

                val isConflict = x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D')
                when {
                    isConflict -> results += GitFileChange(
                        path = unquoteGitPath(pathPart),
                        status = GitFileChangeStatus.CONFLICTED,
                        staged = false,
                    )
                    x == '?' && y == '?' -> results += GitFileChange(
                        path = unquoteGitPath(pathPart),
                        status = GitFileChangeStatus.UNTRACKED,
                        staged = false,
                    )
                    x == 'R' || y == 'R' -> {
                        val arrowIdx = pathPart.indexOf(" -> ")
                        if (arrowIdx > 0) {
                            val oldP = unquoteGitPath(pathPart.substring(0, arrowIdx))
                            val newP = unquoteGitPath(pathPart.substring(arrowIdx + 4))
                            results += GitFileChange(
                                path = newP,
                                oldPath = oldP,
                                status = GitFileChangeStatus.RENAMED,
                                staged = x == 'R',
                            )
                        } else {
                            results += GitFileChange(
                                path = unquoteGitPath(pathPart),
                                status = GitFileChangeStatus.RENAMED,
                                staged = x == 'R',
                            )
                        }
                    }
                    x == 'A' -> results += GitFileChange(
                        path = unquoteGitPath(pathPart),
                        status = GitFileChangeStatus.ADDED,
                        staged = true,
                    )
                    x == 'D' || y == 'D' -> results += GitFileChange(
                        path = unquoteGitPath(pathPart),
                        status = GitFileChangeStatus.DELETED,
                        staged = x == 'D',
                    )
                    x == 'M' || y == 'M' || x == 'C' -> results += GitFileChange(
                        path = unquoteGitPath(pathPart),
                        status = GitFileChangeStatus.MODIFIED,
                        staged = x == 'M' || x == 'C',
                    )
                }
            }
            return results
        }

        private fun unquoteGitPath(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                trimmed.substring(1, trimmed.length - 1)
            } else {
                trimmed
            }
        }
    }
}

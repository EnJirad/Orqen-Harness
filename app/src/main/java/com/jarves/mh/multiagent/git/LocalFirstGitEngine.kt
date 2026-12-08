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
    val failureKind: GitPushFailureKind? = null,
    val requiresGitHubConnect: Boolean = false,
    val shouldPromptGitHubConnect: Boolean = false,
    val localCommitPreserved: Boolean = false,
    val authOutcome: GitPushAuthOutcome = GitPushAuthOutcome.NONE,
)

/**
 * Local-First Git workflow engine operating strictly against the canonical local workspace directory.
 * Guarantees:
 * - Local edits, status, diff, and checkpoint commits are completely decoupled from remote push.
 * - Remote pull NEVER silently discards or overwrites uncommitted local modifications.
 * - Remote push requires explicit user approval or verified Auto Push policy.
 * - Supported GitHub HTTPS remotes authenticate via GitHub CLI (`gh auth git-credential`) in the
 *   same profile as the app's GitHub login, never embedding secrets in URLs or logs and never
 *   attaching GitHub CLI credentials to non-GitHub remotes.
 * - All Git errors are structured, visible, and recoverable.
 */
class LocalFirstGitEngine(
    private val workspaceDir: File,
    private val githubAuthProfile: GitHubCliAuthProfile = GitHubCliAuthProfile.defaultHost(),
    private val authVerifier: GitHubCliAuthVerifier = ProcessGitHubCliAuthVerifier(),
    private val gitCommandRunner: ((args: List<String>, env: Map<String, String>) -> Result<String>)? = null,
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
        val remoteUrl = GitHubCliGitAuth.stripCredentials(
            runGit("remote", "get-url", "origin").getOrDefault("").trim(),
        )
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
        val headSha = runGit("rev-parse", "--short", "HEAD").getOrDefault("").trim()
        val isAutoPush = !policy.explicitUserApproval

        stripLegacyGitHubCredentials(remoteName)
        val rawEffectivePushUrls = resolveEffectivePushUrls(remoteName)
        val pushTarget = GitHubCliGitAuth.classifyEffectivePushUrls(rawEffectivePushUrls)

        if (pushTarget.hasSupportedGitHubHttps) {
            val primaryGitHubTarget = pushTarget.supportedGitHubHttpsTargets.first()
            val verification = authVerifier.verify(githubAuthProfile)
            val authFailureMarker = when (verification) {
                is GitHubCliAuthVerification.Authenticated -> null
                is GitHubCliAuthVerification.CliNotInstalled -> GitPushDiagnostics.MARKER_GITHUB_CLI_MISSING
                is GitHubCliAuthVerification.NotAuthenticated -> GitPushDiagnostics.MARKER_GITHUB_AUTH_REQUIRED
                is GitHubCliAuthVerification.SessionInvalid -> GitPushDiagnostics.MARKER_GITHUB_SESSION_INVALID
                is GitHubCliAuthVerification.ProfileMismatch -> GitPushDiagnostics.MARKER_GITHUB_PROFILE_MISMATCH
            }
            if (authFailureMarker != null) {
                val detailLine = when (verification) {
                    is GitHubCliAuthVerification.ProfileMismatch ->
                        "GitHub CLI profile mismatch: expected ${verification.expectedLogin}, active ${verification.actualLogin}"
                    is GitHubCliAuthVerification.CliNotInstalled ->
                        "GitHub CLI not executable at ${verification.executablePath}"
                    is GitHubCliAuthVerification.NotAuthenticated -> verification.details
                    is GitHubCliAuthVerification.SessionInvalid -> verification.details
                    is GitHubCliAuthVerification.Authenticated -> ""
                }
                val markerLog = listOf(detailLine, authFailureMarker).filter { it.isNotBlank() }.joinToString("\n")
                val diagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(markerLog, primaryGitHubTarget.sanitizedUrl)
                val promptState = GitHubCliGitAuth.resolvePushPromptState(
                    isAutoPush = isAutoPush,
                    remoteClassification = primaryGitHubTarget,
                    diagnosis = diagnosis,
                    localCommitSha = headSha,
                    localCommitPreserved = headSha.isNotBlank(),
                )
                return@withContext GitOperationResult(
                    success = false,
                    commitSha = headSha,
                    message = "Git push failed: ${diagnosis.summary}",
                    errorDetails = "${diagnosis.summary} -- ${promptState.remedy}",
                    recoverable = true,
                    failureKind = diagnosis.kind,
                    requiresGitHubConnect = diagnosis.requiresGitHubConnect,
                    shouldPromptGitHubConnect = promptState.showConnectGitHubAction,
                    localCommitPreserved = promptState.localCommitPreserved,
                    authOutcome = promptState.outcome,
                )
            }
        }

        val pushRes = runRemoteGitForPush(pushTarget, "push", "-u", remoteName, targetBranch)
        if (pushRes.isSuccess) {
            val sha = runGit("rev-parse", "--short", "HEAD").getOrDefault(headSha).trim()
            return@withContext GitOperationResult(
                success = true,
                commitSha = sha,
                message = "Pushed $targetBranch ($sha) to $remoteName.",
                localCommitPreserved = sha.isNotBlank(),
                authOutcome = if (pushTarget.hasSupportedGitHubHttps) {
                    GitPushAuthOutcome.AUTHENTICATED
                } else {
                    GitPushAuthOutcome.NONE
                },
            )
        }
        val pushOutput = GitHubCliGitAuth.sanitizeSecrets(pushRes.exceptionOrNull()?.message.orEmpty())
        val (failureClassification, diagnosticRemoteUrl) = GitHubCliGitAuth.resolveFailureClassification(
            pushTarget = pushTarget,
            rawOutput = pushOutput,
        )
        val diagnosis = GitPushDiagnostics.diagnose(pushOutput, diagnosticRemoteUrl)
        if (autoRecoverNonFastForward && diagnosis.autoRecoverable) {
            val recovered = recoverFromNonFastForward(
                remoteName = remoteName,
                branchName = targetBranch,
                rawEffectivePushUrls = rawEffectivePushUrls,
                pushTarget = pushTarget,
                pushOutput = pushOutput,
                isAutoPush = isAutoPush,
                headSha = headSha,
            )
            if (recovered != null) return@withContext recovered
        }
        val promptState = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = isAutoPush,
            remoteClassification = failureClassification,
            diagnosis = diagnosis,
            localCommitSha = headSha,
            localCommitPreserved = headSha.isNotBlank(),
        )
        GitOperationResult(
            success = false,
            commitSha = headSha,
            message = "Git push failed: ${diagnosis.summary}",
            errorDetails = GitPushDiagnostics.describeFailure(pushOutput, diagnosticRemoteUrl),
            recoverable = diagnosis.autoRecoverable || diagnosis.requiresGitHubConnect,
            failureKind = diagnosis.kind,
            requiresGitHubConnect = diagnosis.requiresGitHubConnect,
            shouldPromptGitHubConnect = promptState.showConnectGitHubAction,
            localCommitPreserved = promptState.localCommitPreserved,
            authOutcome = promptState.outcome,
        )
    }

    /**
     * Integrates the branch from the actual rejecting push endpoint before retrying a
     * non-fast-forward push (never fetching from the named remote's fetch URL).
     * Returns null when recovery was not possible so the caller reports the original failure.
     */
    private fun recoverFromNonFastForward(
        remoteName: String,
        branchName: String,
        rawEffectivePushUrls: String,
        pushTarget: GitEffectivePushTarget,
        pushOutput: String,
        isAutoPush: Boolean,
        headSha: String,
    ): GitOperationResult? {
        val rejectingEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(
            rawEffectivePushUrls = rawEffectivePushUrls,
            rawOutput = pushOutput,
        ) ?: return null
        val branchRef = "refs/heads/$branchName"
        val exactFetchToken = GitHubCliGitAuth.createExactFetchAliasToken()
        val exactFetchConfigContent = GitHubCliGitAuth.formatExactFetchUrlConfig(
            exactUrl = rejectingEndpoint.fetchUrl,
            aliasToken = exactFetchToken,
        ) ?: return null
        val gitDir = runGit("rev-parse", "--absolute-git-dir")
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isDirectory }
            ?: File(canonicalWorkspace, ".git").takeIf { it.isDirectory }
            ?: return null
        val exactFetchConfig = runCatching {
            File.createTempFile("orqen-exact-fetch-", ".gitconfig", gitDir)
        }.getOrNull() ?: return null
        val fetchResult = try {
            if (runCatching { exactFetchConfig.writeText(exactFetchConfigContent) }.isFailure) {
                return null
            }
            runRemoteGit(
                rejectingEndpoint.classification,
                "-c",
                "include.path=${exactFetchConfig.absolutePath}",
                "fetch",
                "--no-tags",
                "--",
                exactFetchToken,
                branchRef,
            )
        } finally {
            exactFetchConfig.delete()
        }
        if (fetchResult.isFailure) {
            return null
        }
        val remoteRef = "FETCH_HEAD"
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
                commitSha = headSha,
                message = "Git push blocked: histories diverged too far to integrate automatically " +
                    "(ahead $ahead, behind $behind).",
                errorDetails = "Local and remote have $ahead and $behind unique commits. Confirm the remote " +
                    "URL points at the intended repository, then reconcile manually (git pull --rebase) " +
                    "before pushing again.",
                recoverable = true,
                localCommitPreserved = headSha.isNotBlank(),
            )
        }

        val dirty = runGit("status", "--porcelain=v1", "-uall").getOrDefault("").isNotBlank()
        if (dirty) {
            return GitOperationResult(
                success = false,
                commitSha = headSha,
                message = "Git push blocked: remote is ahead ($behind commit(s)) and local changes are uncommitted.",
                errorDetails = "Commit or stash local changes first, then push again.",
                recoverable = true,
                localCommitPreserved = headSha.isNotBlank(),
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
                    commitSha = headSha,
                    message = "Git push blocked: local commits conflict with the remote (ahead $ahead, behind $behind).",
                    errorDetails = "Resolve the conflicts manually (git pull --rebase) and push again.",
                    recoverable = true,
                    localCommitPreserved = headSha.isNotBlank(),
                )
            }
            Result.success("")
        }
        if (integrate.isFailure) {
            return GitOperationResult(
                success = false,
                commitSha = headSha,
                message = "Git push blocked: could not fast-forward onto ${rejectingEndpoint.sanitizedUrl} ($branchName).",
                errorDetails = GitHubCliGitAuth.sanitizeSecrets(integrate.exceptionOrNull()?.message.orEmpty()),
                recoverable = true,
                localCommitPreserved = headSha.isNotBlank(),
            )
        }

        val retry = runRemoteGitForPush(pushTarget, "push", "-u", remoteName, branchName)
        val sha = runGit("rev-parse", "--short", "HEAD").getOrDefault(headSha).trim()
        return if (retry.isSuccess) {
            GitOperationResult(
                success = true,
                commitSha = sha,
                message = "Integrated $behind remote commit(s) into $branchName and pushed ($sha).",
                localCommitPreserved = sha.isNotBlank(),
                authOutcome = if (pushTarget.hasSupportedGitHubHttps) {
                    GitPushAuthOutcome.AUTHENTICATED
                } else {
                    GitPushAuthOutcome.NONE
                },
            )
        } else {
            val retryOutput = GitHubCliGitAuth.sanitizeSecrets(retry.exceptionOrNull()?.message.orEmpty())
            val (retryClassification, retryRemoteUrl) = GitHubCliGitAuth.resolveFailureClassification(
                pushTarget = pushTarget,
                rawOutput = retryOutput,
            )
            val retryDiagnosis = GitPushDiagnostics.diagnose(retryOutput, retryRemoteUrl)
            val promptState = GitHubCliGitAuth.resolvePushPromptState(
                isAutoPush = isAutoPush,
                remoteClassification = retryClassification,
                diagnosis = retryDiagnosis,
                localCommitSha = sha,
                localCommitPreserved = sha.isNotBlank(),
            )
            GitOperationResult(
                success = false,
                commitSha = sha,
                message = "Git push failed after integrating remote commits: ${retryDiagnosis.summary}",
                errorDetails = GitPushDiagnostics.describeFailure(retryOutput, retryRemoteUrl),
                recoverable = true,
                failureKind = retryDiagnosis.kind,
                requiresGitHubConnect = retryDiagnosis.requiresGitHubConnect,
                shouldPromptGitHubConnect = promptState.showConnectGitHubAction,
                localCommitPreserved = promptState.localCommitPreserved,
                authOutcome = promptState.outcome,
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
        val remoteUrl = runGit("remote", "get-url", remoteName).getOrDefault("").trim()
        val classification = GitHubCliGitAuth.classifyRemote(remoteUrl)
        val res = runRemoteGit(classification, "fetch", remoteName)
        if (res.isFailure) {
            GitOperationResult(
                success = false,
                message = "Git fetch failed.",
                errorDetails = GitHubCliGitAuth.sanitizeSecrets(res.exceptionOrNull()?.message.orEmpty()),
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
        val fetchRemoteUrl = runGit("remote", "get-url", remoteName).getOrDefault(preState.remoteUrl).trim()
        val classification = GitHubCliGitAuth.classifyRemote(fetchRemoteUrl)
        val fetchRes = runRemoteGit(classification, "fetch", remoteName)
        if (fetchRes.isFailure) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.ERROR,
                message = "Fetch failed: ${GitHubCliGitAuth.sanitizeSecrets(fetchRes.exceptionOrNull()?.message.orEmpty())}",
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
        val pullRes = runRemoteGit(classification, "pull", "--ff-only", remoteName, targetBranch)
        if (pullRes.isFailure) {
            return@withContext GitPullResult(
                outcome = GitPullOutcome.CONFLICT_OR_DIVERGED,
                message = "Fast-forward pull declined to protect local state: ${GitHubCliGitAuth.sanitizeSecrets(pullRes.exceptionOrNull()?.message.orEmpty())}",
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

    private fun resolveEffectivePushUrls(remoteName: String): String {
        val allPush = runGit("remote", "get-url", "--push", "--all", remoteName)
        if (allPush.isSuccess) {
            val value = allPush.getOrDefault("").trim()
            if (value.isNotBlank()) return value
        }
        val singlePush = runGit("remote", "get-url", "--push", remoteName)
        if (singlePush.isSuccess) {
            val value = singlePush.getOrDefault("").trim()
            if (value.isNotBlank()) return value
        }
        return runGit("remote", "get-url", remoteName).getOrDefault("").trim()
    }

    private fun stripLegacyGitHubCredentials(remoteName: String) {
        val rawPushUrls = runGit("config", "--get-all", "remote.$remoteName.pushurl")
            .getOrDefault("")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (rawPushUrls.isNotEmpty()) {
            var needsRewrite = false
            val cleanedPushUrls = rawPushUrls.map { raw ->
                val classified = GitHubCliGitAuth.classifyRemote(raw)
                if (classified is GitRemoteClassification.SupportedGitHubHttps && classified.hadEmbeddedCredentials) {
                    needsRewrite = true
                    classified.sanitizedUrl
                } else {
                    raw
                }
            }
            if (needsRewrite) {
                runGit("config", "--unset-all", "remote.$remoteName.pushurl")
                for (cleanUrl in cleanedPushUrls) {
                    runGit("config", "--add", "remote.$remoteName.pushurl", cleanUrl)
                }
            }
        }

        val rawFetchUrl = runGit("config", "--get", "remote.$remoteName.url").getOrDefault("").trim()
        if (rawFetchUrl.isNotBlank()) {
            val classifiedFetch = GitHubCliGitAuth.classifyRemote(rawFetchUrl)
            if (classifiedFetch is GitRemoteClassification.SupportedGitHubHttps && classifiedFetch.hadEmbeddedCredentials) {
                runGit("remote", "set-url", remoteName, classifiedFetch.sanitizedUrl)
            }
        }
    }

    private fun runRemoteGitForPush(
        pushTarget: GitEffectivePushTarget,
        vararg args: String,
    ): Result<String> {
        val (fullArgs, env) = if (pushTarget.hasSupportedGitHubHttps) {
            val helperArgs = GitHubCliGitAuth.gitCredentialHelperArgs(
                pushTarget = pushTarget,
                profile = githubAuthProfile,
            )
            (helperArgs + args.toList()) to GitHubCliGitAuth.buildProcessEnvironment(githubAuthProfile)
        } else {
            args.toList() to mapOf(
                "GIT_TERMINAL_PROMPT" to "0",
                "GCM_INTERACTIVE" to "never",
            )
        }
        return runGitWithEnv(fullArgs, env)
    }

    private fun runRemoteGit(
        remoteClassification: GitRemoteClassification,
        vararg args: String,
    ): Result<String> {
        val (fullArgs, env) = if (remoteClassification is GitRemoteClassification.SupportedGitHubHttps) {
            val helperArgs = GitHubCliGitAuth.gitCredentialHelperArgs(
                remoteUrl = remoteClassification.sanitizedUrl,
                profile = githubAuthProfile,
            )
            (helperArgs + args.toList()) to GitHubCliGitAuth.buildProcessEnvironment(githubAuthProfile)
        } else {
            args.toList() to mapOf(
                "GIT_TERMINAL_PROMPT" to "0",
                "GCM_INTERACTIVE" to "never",
            )
        }
        return runGitWithEnv(fullArgs, env)
    }

    private fun runGit(vararg args: String): Result<String> =
        runGitWithEnv(args.toList(), mapOf("GIT_TERMINAL_PROMPT" to "0"))

    private fun runGitWithEnv(args: List<String>, extraEnv: Map<String, String>): Result<String> {
        gitCommandRunner?.let { runner ->
            return runner(args, extraEnv)
        }
        return runCatching {
            val pb = ProcessBuilder(listOf("git") + args)
                .directory(canonicalWorkspace)
                .redirectErrorStream(true)
            pb.environment().putAll(extraEnv)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            if (code != 0) {
                val safeOut = GitHubCliGitAuth.sanitizeSecrets(out)
                val safeArgs = GitHubCliGitAuth.sanitizeSecrets(args.joinToString(" "))
                error("git $safeArgs exited with $code: $safeOut")
            }
            out
        }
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

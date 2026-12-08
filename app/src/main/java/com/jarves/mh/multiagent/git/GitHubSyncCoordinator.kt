package com.jarves.mh.multiagent.git

import com.jarves.mh.multiagent.model.GitSyncStatus
import com.jarves.mh.multiagent.model.IGitHubSyncCoordinator
import com.jarves.mh.multiagent.tasks.TeamTask
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production implementation of IGitHubSyncCoordinator backed by [LocalFirstGitEngine]:
 * Operates strictly against the canonical local project workspace.
 * Local inspection, diffing, and checkpoint commits are separated from remote push so
 * no unintended GitHub write occurs during normal local file editing.
 */
class GitHubSyncCoordinator(
    private val workspaceDir: File,
    githubAuthProfile: GitHubCliAuthProfile = GitHubCliAuthProfile.defaultHost(),
    authVerifier: GitHubCliAuthVerifier = ProcessGitHubCliAuthVerifier(),
    gitCommandRunner: ((args: List<String>, env: Map<String, String>) -> Result<String>)? = null,
) : IGitHubSyncCoordinator {

    val localGitEngine: LocalFirstGitEngine = LocalFirstGitEngine(
        workspaceDir = workspaceDir,
        githubAuthProfile = githubAuthProfile,
        authVerifier = authVerifier,
        gitCommandRunner = gitCommandRunner,
    )

    override suspend fun getSyncStatus(): GitSyncStatus = withContext(Dispatchers.IO) {
        val state = localGitEngine.inspectLocalState()
        if (!state.isGitRepo) {
            return@withContext GitSyncStatus(
                isConnected = false,
                remoteUrl = "",
                activeBranch = "none",
                pendingCommitsCount = 0,
            )
        }
        GitSyncStatus(
            isConnected = state.remoteUrl.isNotBlank(),
            remoteUrl = state.remoteUrl,
            activeBranch = state.activeBranch,
            lastSyncTimestamp = state.lastCheckedAtMs,
            pendingCommitsCount = state.aheadCount,
        )
    }

    suspend fun getDetailedLocalState(): LocalGitWorkspaceState =
        localGitEngine.inspectLocalState()

    suspend fun getLocalDiff(relativePath: String? = null): String =
        localGitEngine.getLocalDiff(relativePath)

    override suspend fun pullLatestTasks(): List<TeamTask> = withContext(Dispatchers.IO) {
        // Fetch-only by default: never silently overwrites local uncommitted workspace files.
        if (localGitEngine.isGitRepository()) {
            localGitEngine.fetchRemote("origin")
        }
        emptyList()
    }

    suspend fun safePull(): GitPullResult =
        localGitEngine.safePullFromRemote("origin")

    /**
     * Commits a logical checkpoint locally without pushing to GitHub.
     */
    suspend fun commitCheckpointLocally(
        partNumber: Int,
        taskTitle: String,
        changedFiles: List<String> = emptyList(),
    ): GitOperationResult {
        val partLabel = "part-%02d".format(partNumber)
        return localGitEngine.createLocalCheckpointCommit(
            commitMessage = "feat($partLabel): $taskTitle",
            changedFiles = changedFiles,
        )
    }

    /**
     * Pushes already-committed local commits only when explicitly authorized by [policy].
     */
    suspend fun pushWithPolicy(policy: GitPushAuthorizationPolicy): GitOperationResult =
        localGitEngine.pushLocalCommits(policy)

    /**
     * Legacy interface entry point: commits locally and pushes when explicitly invoked as a checkpoint push.
     */
    override suspend fun pushCheckpoint(
        partNumber: Int,
        taskTitle: String,
        changedFiles: List<String>,
    ): String = withContext(Dispatchers.IO) {
        val commitRes = commitCheckpointLocally(partNumber, taskTitle, changedFiles)
        if (!commitRes.success) return@withContext ""
        val pushRes = localGitEngine.pushLocalCommits(
            GitPushAuthorizationPolicy(explicitUserApproval = true),
        )
        if (pushRes.success) commitRes.commitSha else ""
    }
}

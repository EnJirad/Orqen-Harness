package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.engine.ApkDeliveryConfig
import com.jarves.mh.multiagent.engine.ApkDeliveryManager
import com.jarves.mh.multiagent.engine.ApkDeliveryState
import com.jarves.mh.multiagent.engine.ApkDeliveryStatus
import com.jarves.mh.multiagent.engine.GitHubRepoCoordinates
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Bridges the pure GitHub Actions CI & Artifact metadata lifecycle to the chat UI presentation model.
 *
 * The engine deliberately knows nothing about Compose, and the UI deliberately knows nothing about
 * GitHub polling. This extension is the single seam between them: it forwards every real state
 * transition the manager publishes and returns the terminal presentation state (with a token-free
 * browser URL when ready, never downloading ZIP archives or extracting APKs locally).
 */
suspend fun ApkDeliveryManager.waitForBuildAndResolveArtifact(
    repoSlug: GitHubRepoCoordinates,
    commitSha: String?,
    githubToken: String?,
    preferredArtifactName: String = ApkDeliveryConfig.DEFAULT_ARTIFACT_NAME,
    workflowFileOrName: String = "android-build.yml",
    onStateChanged: (ApkDeliveryUiState) -> Unit = {},
): ApkDeliveryUiState = coroutineScope {
    val forwarder = launch(start = CoroutineStart.UNDISPATCHED) {
        state.collect { onStateChanged(it.toUiState()) }
    }
    try {
        val result = awaitBuildAndResolveArtifact(
            ApkDeliveryConfig(
                repo = repoSlug,
                commitSha = commitSha.orEmpty().trim(),
                workflowFileOrName = workflowFileOrName,
                preferredArtifactName = preferredArtifactName,
                githubToken = githubToken,
            ),
        )
        // Report the manager's own terminal state verbatim: no optimistic "ready" is invented here.
        val finalState = result.state.toUiState()
        onStateChanged(finalState)
        finalState
    } finally {
        forwarder.cancel()
    }
}

/** Maps the engine lifecycle onto the UI phase model without inventing intermediate states. */
fun ApkDeliveryState.toUiState(): ApkDeliveryUiState = ApkDeliveryUiState(
    phase = when (status) {
        ApkDeliveryStatus.IDLE -> ApkDeliveryPhase.IDLE
        ApkDeliveryStatus.WAITING_FOR_BUILD -> ApkDeliveryPhase.WAITING_FOR_BUILD
        ApkDeliveryStatus.BUILDING -> ApkDeliveryPhase.BUILDING
        ApkDeliveryStatus.RESOLVING_ARTIFACT -> ApkDeliveryPhase.RESOLVING_ARTIFACT
        ApkDeliveryStatus.ARTIFACT_READY -> ApkDeliveryPhase.ARTIFACT_READY
        ApkDeliveryStatus.FAILED -> ApkDeliveryPhase.FAILED
    },
    repoSlug = repoSlug,
    workflowName = workflowName,
    artifactName = artifactName,
    artifactId = artifactId,
    runId = runId,
    commitSha = commitSha,
    artifactDownloadUrl = artifactDownloadUrl,
    workflowRunUrl = workflowRunUrl,
    fileSizeBytes = fileSizeBytes,
    requiresBrowserLoginNote = requiresBrowserLoginNote,
    statusDetail = statusDetail,
    errorMessage = errorMessage,
    updatedAtMs = updatedAtMs,
)

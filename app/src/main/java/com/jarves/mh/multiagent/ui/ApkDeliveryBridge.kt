package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.engine.ApkDeliveryConfig
import com.jarves.mh.multiagent.engine.ApkDeliveryManager
import com.jarves.mh.multiagent.engine.ApkDeliveryState
import com.jarves.mh.multiagent.engine.ApkDeliveryStatus
import com.jarves.mh.multiagent.engine.GitHubRepoCoordinates
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * Bridges the pure delivery lifecycle to the chat UI presentation model.
 *
 * The engine deliberately knows nothing about Compose, and the UI deliberately knows nothing about
 * GitHub polling. This extension is the single seam between them: it forwards every real state
 * transition the manager publishes and returns the terminal presentation state.
 */
suspend fun ApkDeliveryManager.waitForBuildAndDownloadApk(
    repoSlug: GitHubRepoCoordinates,
    downloadsDir: File,
    projectSlug: String,
    commitSha: String?,
    githubToken: String?,
    onStateChanged: (ApkDeliveryUiState) -> Unit = {},
): ApkDeliveryUiState = coroutineScope {
    val forwarder = launch(start = CoroutineStart.UNDISPATCHED) {
        state.collect { onStateChanged(it.toUiState()) }
    }
    try {
        val result = awaitBuildAndDownloadApk(
            ApkDeliveryConfig(
                repo = repoSlug,
                commitSha = commitSha.orEmpty().ifBlank { "unknown" },
                githubToken = githubToken,
                downloadsDir = downloadsDir,
                preferredArtifactName = ApkDeliveryUiState().artifactName,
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
        ApkDeliveryStatus.DOWNLOADING -> ApkDeliveryPhase.DOWNLOADING
        ApkDeliveryStatus.READY_TO_INSTALL -> ApkDeliveryPhase.READY_TO_INSTALL
        ApkDeliveryStatus.FAILED -> ApkDeliveryPhase.FAILED
    },
    workflowName = workflowName,
    artifactName = artifactName,
    runId = runId,
    commitSha = commitSha,
    localApkPath = localApkPath,
    fileSizeBytes = fileSizeBytes,
    downloadProgress = downloadProgress,
    statusDetail = statusDetail,
    errorMessage = errorMessage,
    updatedAtMs = updatedAtMs,
)

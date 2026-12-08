package com.jarves.mh.multiagent.ui.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.multiagent.ui.OrqenSemanticColors
import com.jarves.mh.multiagent.ui.OrqenShapes
import com.jarves.mh.ui.GitHubAuthStatus
import com.jarves.mh.ui.theme.OrqenObsidian
import com.jarves.mh.ui.theme.PocketOrange
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun formatWatcherModeLabel(mode: WatcherTransportMode): String = when (mode) {
    WatcherTransportMode.WATCH_SERVICE_ACTIVE -> "Live Sync"
    WatcherTransportMode.POLLING_FALLBACK -> "Polling Fallback"
    WatcherTransportMode.STOPPED -> "Sync Paused"
}

internal fun formatGitChangeLabel(type: LocalGitChangeType): String = when (type) {
    LocalGitChangeType.ADDED -> "ADDED"
    LocalGitChangeType.MODIFIED -> "MODIFIED"
    LocalGitChangeType.DELETED -> "DELETED"
    LocalGitChangeType.RENAMED -> "RENAMED"
    LocalGitChangeType.UNTRACKED -> "UNTRACKED"
    LocalGitChangeType.CONFLICTED -> "CONFLICT"
}

/**
 * Compact status strip showing real-time local filesystem watcher status, local-first Git state,
 * and manual Refresh fallback.
 */
@Composable
fun WorkspaceSyncStatusBar(
    watcherMode: WatcherTransportMode,
    lastSyncTimestampMs: Long,
    gitStatus: LocalGitStatusSnapshot,
    gitPushRunning: Boolean,
    onManualRefresh: () -> Unit,
    onOpenGitStatus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val modeColor = when (watcherMode) {
        WatcherTransportMode.WATCH_SERVICE_ACTIVE -> OrqenSemanticColors.Success
        WatcherTransportMode.POLLING_FALLBACK -> OrqenSemanticColors.Warning
        WatcherTransportMode.STOPPED -> OrqenSemanticColors.Neutral
    }
    val timeLabel = remember(lastSyncTimestampMs) {
        if (lastSyncTimestampMs <= 0L) "" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(lastSyncTimestampMs))
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(OrqenShapes.StatusIndicator)
                    .background(modeColor),
            )
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = formatWatcherModeLabel(watcherMode),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = modeColor,
                    )
                    if (timeLabel.isNotBlank()) {
                        Text(
                            text = "Local Primary · $timeLabel",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Local-First Git Status Chip
            val gitColor = when {
                gitStatus.hasMergeConflicts -> OrqenSemanticColors.Error
                gitStatus.changes.isNotEmpty() || gitStatus.commitsAhead > 0 -> PocketOrange
                gitStatus.isGitRepository -> OrqenSemanticColors.Success
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val gitLabel = when {
                !gitStatus.isGitRepository -> "Local Only"
                gitStatus.hasMergeConflicts -> "Git Conflicts"
                gitStatus.changes.isNotEmpty() -> "${gitStatus.branch} · ${gitStatus.changes.size} local"
                gitStatus.commitsAhead > 0 -> "${gitStatus.branch} · ↑${gitStatus.commitsAhead}"
                else -> "${gitStatus.branch} · Clean"
            }
            Surface(
                shape = OrqenShapes.Badge,
                color = gitColor.copy(alpha = 0.14f),
                border = BorderStroke(0.8.dp, gitColor.copy(alpha = 0.45f)),
                modifier = Modifier.clickable(onClick = onOpenGitStatus),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (gitPushRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(11.dp),
                            strokeWidth = 1.6.dp,
                            color = gitColor,
                        )
                    } else {
                        Icon(
                            imageVector = if (gitStatus.hasMergeConflicts) Icons.Default.Warning else Icons.Default.Source,
                            contentDescription = "Local Git Status",
                            tint = gitColor,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(
                        text = gitLabel,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = gitColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            IconButton(
                onClick = onManualRefresh,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = "Sync Now",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Live editor synchronization banner communicating external edits, conflicts, unsaved changes,
 * external deletions, and save failures without discarding user edits.
 */
@Composable
fun EditorSyncBanner(
    state: LiveEditorState,
    onReloadLatest: () -> Unit,
    onSaveLocal: (forceOverwrite: Boolean) -> Unit,
    onCloseDeletedFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.status == EditorSyncStatus.SYNCED && !state.isTruncated) return

    var showDiskPreview by remember(state.relPath, state.latestDiskVersion.contentSha256) {
        mutableStateOf(false)
    }

    val bannerColor: Color
    val icon: ImageVector
    val title: String
    val subtitle: String

    when (state.status) {
        EditorSyncStatus.AUTO_RELOADED -> {
            bannerColor = OrqenSemanticColors.Success
            icon = Icons.Default.Autorenew
            title = "Updated from disk"
            subtitle = "External changes were reloaded automatically."
        }
        EditorSyncStatus.MODIFIED_LOCALLY -> {
            bannerColor = OrqenSemanticColors.Warning
            icon = Icons.Default.EditNote
            title = "Unsaved local edits"
            subtitle = "Your changes are protected from automatic overwrite."
        }
        EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE -> {
            bannerColor = OrqenSemanticColors.Warning
            icon = Icons.Default.SyncProblem
            title = "Newer version on disk"
            subtitle = "Disk contents changed externally while open."
        }
        EditorSyncStatus.CONFLICT -> {
            bannerColor = OrqenSemanticColors.Error
            icon = Icons.Default.Warning
            title = "Edit conflict detected"
            subtitle = "Both you and an agent/process modified this file. Unsaved edits preserved."
        }
        EditorSyncStatus.DELETED_EXTERNALLY -> {
            bannerColor = OrqenSemanticColors.Error
            icon = Icons.Default.DeleteSweep
            title = "File deleted on disk"
            subtitle = "External process removed this file. You can recreate it or close."
        }
        EditorSyncStatus.SAVING -> {
            bannerColor = OrqenSemanticColors.Info
            icon = Icons.Default.Save
            title = "Saving atomically..."
            subtitle = "Writing to local workspace disk."
        }
        EditorSyncStatus.SAVE_ERROR -> {
            bannerColor = OrqenSemanticColors.Error
            icon = Icons.Default.ErrorOutline
            title = "Save failed"
            subtitle = state.errorMessage ?: "Unable to write changes to local disk."
        }
        EditorSyncStatus.SYNCED -> {
            bannerColor = OrqenSemanticColors.Warning
            icon = Icons.Default.Info
            title = "Large file preview"
            subtitle = "File exceeds ${LiveFileEditorSyncEngine.MAX_TEXT_PREVIEW_BYTES / 1024} KB; read-only preview to prevent truncation."
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bannerColor.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, contentDescription = null, tint = bannerColor, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = bannerColor)
                    Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (state.status == EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE ||
                state.status == EditorSyncStatus.CONFLICT ||
                state.status == EditorSyncStatus.DELETED_EXTERNALLY ||
                state.status == EditorSyncStatus.SAVE_ERROR
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.status != EditorSyncStatus.DELETED_EXTERNALLY) {
                        OutlinedButton(
                            onClick = onReloadLatest,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reload Latest Version", fontSize = 11.sp)
                        }
                    }
                    if (state.status == EditorSyncStatus.CONFLICT) {
                        Button(
                            onClick = { onSaveLocal(true) },
                            colors = ButtonDefaults.buttonColors(containerColor = OrqenSemanticColors.Error),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Save My Version", fontSize = 11.sp)
                        }
                        if (!state.externalDiskContent.isNullOrEmpty()) {
                            TextButton(
                                onClick = { showDiskPreview = !showDiskPreview },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Text(if (showDiskPreview) "Hide Disk Copy" else "Compare Disk", fontSize = 11.sp)
                            }
                        }
                    } else if (state.status == EditorSyncStatus.DELETED_EXTERNALLY) {
                        Button(
                            onClick = { onSaveLocal(true) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Icon(Icons.Default.RestorePage, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Recreate File", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = onCloseDeletedFile,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text("Close", fontSize = 11.sp)
                        }
                    } else if (state.status == EditorSyncStatus.SAVE_ERROR && !state.isTruncated) {
                        Button(
                            onClick = { onSaveLocal(false) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text("Retry Save", fontSize = 11.sp)
                        }
                    }
                }
            }

            if (showDiskPreview && !state.externalDiskContent.isNullOrEmpty()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = OrqenObsidian,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp),
                ) {
                    Text(
                        text = state.externalDiskContent.take(4_000),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color(0xFFE5E7EB),
                        modifier = Modifier
                            .padding(8.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
        }
    }
}

@Composable
fun UnsavedChangesDialog(
    fileName: String,
    hasConflict: Boolean,
    onSaveAndClose: () -> Unit,
    onDiscardAndClose: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onKeepEditing,
        icon = {
            Icon(
                imageVector = if (hasConflict) Icons.Default.Warning else Icons.Default.EditNote,
                contentDescription = null,
                tint = if (hasConflict) OrqenSemanticColors.Error else OrqenSemanticColors.Warning,
            )
        },
        title = {
            Text(
                text = if (hasConflict) "Unsaved edits & conflict in $fileName" else "Unsaved changes in $fileName",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = if (hasConflict) {
                    "Disk contents changed externally while you were editing. Choose whether to save your edits, discard them, or stay to review."
                } else {
                    "You have unsaved edits in this file. Save before closing?"
                },
                fontSize = 13.sp,
            )
        },
        confirmButton = {
            Button(onClick = onSaveAndClose) {
                Text(if (hasConflict) "Overwrite & Close" else "Save & Close")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onDiscardAndClose) {
                    Text("Discard", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onKeepEditing) {
                    Text("Keep Editing")
                }
            }
        },
    )
}

/**
 * Local-First Git Status & Diff inspector dialog.
 * Separates local workspace changes from remote synchronization and requires explicit user action
 * before Commit & Push (unless Auto Push was explicitly enabled in Settings).
 */
@Composable
fun LocalGitStatusDialog(
    status: LocalGitStatusSnapshot,
    autoPushGitEnabled: Boolean,
    hasGitRemote: Boolean,
    gitPushRunning: Boolean,
    githubAuthStatus: GitHubAuthStatus = GitHubAuthStatus.DISCONNECTED,
    githubLogin: String? = null,
    onConnectGitHub: (() -> Unit)? = null,
    diffLoading: Boolean,
    selectedDiffRelPath: String?,
    selectedDiffText: String,
    gitActionMessage: String? = null,
    gitActionRunning: Boolean = false,
    onRefreshGitStatus: () -> Unit,
    onInspectDiff: (relPath: String?) -> Unit,
    onCommitLocalOnly: ((commitMessage: String) -> Unit)? = null,
    onSafePull: (() -> Unit)? = null,
    onRequestCommitAndPush: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Local Git Status", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (status.isGitRepository) {
                            "Branch: ${status.branch}" + (status.upstreamBranch?.let { " -> $it" } ?: " (local only)")
                        } else {
                            "Local workspace (Git not initialized)"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRefreshGitStatus, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Git Status", modifier = Modifier.size(18.dp))
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Remote Sync summary (strictly separated from local changes)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Remote Synchronization", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = buildString {
                                append(if (hasGitRemote || status.hasRemote) "Remote: Connected" else "Remote: Not configured")
                                append(" · Ahead: ${status.commitsAhead} · Behind: ${status.commitsBehind}")
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (autoPushGitEnabled) {
                                "Auto Push: Enabled on task completion"
                            } else {
                                "Auto Push: Disabled (manual approval required)"
                            },
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val connectedGitHubLogin = githubLogin?.trim()?.takeIf {
                            githubAuthStatus == GitHubAuthStatus.CONNECTED && it.isNotBlank()
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = if (connectedGitHubLogin != null) Icons.Default.VerifiedUser else Icons.Default.Link,
                                    contentDescription = null,
                                    tint = if (connectedGitHubLogin != null) OrqenSemanticColors.ConnectedGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = if (connectedGitHubLogin != null) {
                                        "GitHub: @$connectedGitHubLogin (Push & Auto-Push without PAT)"
                                    } else {
                                        "GitHub: ยังไม่ได้เชื่อมต่อ (ไม่ต้องใช้ PAT)"
                                    },
                                    fontSize = 10.5.sp,
                                    color = if (connectedGitHubLogin != null) OrqenSemanticColors.ConnectedGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (connectedGitHubLogin == null && onConnectGitHub != null) {
                                TextButton(
                                    onClick = onConnectGitHub,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(28.dp),
                                ) {
                                    Text("เชื่อมต่อ GitHub", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (status.hasMergeConflicts) {
                            Text(
                                text = "Merge conflicts detected. Resolve conflicts locally before pushing.",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = OrqenSemanticColors.Error,
                            )
                        }
                        status.statusNote?.let { note ->
                            Text(note, fontSize = 10.5.sp, color = OrqenSemanticColors.Warning)
                        }
                    }
                }

                // Local Changes list
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Uncommitted Local Changes (${status.changes.size})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (status.changes.isNotEmpty()) {
                        TextButton(
                            onClick = { onInspectDiff(null) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Text("View All Diff", fontSize = 11.sp)
                        }
                    }
                }

                if (status.changes.isEmpty()) {
                    Text(
                        text = if (status.isGitRepository) "Working tree is clean." else "Files are stored locally in the workspace directory.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 170.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(status.changes, key = { "${it.changeType}:${it.relPath}" }) { change ->
                            val badgeColor = when (change.changeType) {
                                LocalGitChangeType.ADDED, LocalGitChangeType.UNTRACKED -> OrqenSemanticColors.Success
                                LocalGitChangeType.MODIFIED, LocalGitChangeType.RENAMED -> PocketOrange
                                LocalGitChangeType.DELETED -> OrqenSemanticColors.Warning
                                LocalGitChangeType.CONFLICTED -> OrqenSemanticColors.Error
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selectedDiffRelPath == change.relPath) {
                                    badgeColor.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onInspectDiff(change.relPath) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = badgeColor.copy(alpha = 0.18f),
                                    ) {
                                        Text(
                                            text = formatGitChangeLabel(change.changeType),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = badgeColor,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                        )
                                    }
                                    Text(
                                        text = if (change.previousPath != null) "${change.previousPath} -> ${change.relPath}" else change.relPath,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                if (diffLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else if (selectedDiffText.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = OrqenObsidian,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp),
                    ) {
                        Text(
                            text = selectedDiffText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = Color(0xFFE5E7EB),
                            modifier = Modifier
                                .padding(8.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                }

                if (!gitActionMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = gitActionMessage,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }

                if (onCommitLocalOnly != null || onSafePull != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onCommitLocalOnly != null) {
                            OutlinedButton(
                                enabled = !gitActionRunning &&
                                    !gitPushRunning &&
                                    !status.hasMergeConflicts &&
                                    status.changes.isNotEmpty(),
                                onClick = { onCommitLocalOnly("") },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Commit Local", fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (onSafePull != null) {
                            OutlinedButton(
                                enabled = !gitActionRunning && !gitPushRunning && (hasGitRemote || status.hasRemote),
                                onClick = onSafePull,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Safe Pull", fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !gitActionRunning &&
                    !gitPushRunning &&
                    !status.hasMergeConflicts &&
                    (status.changes.isNotEmpty() || status.commitsAhead > 0),
                onClick = onRequestCommitAndPush,
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (gitPushRunning) "Pushing..." else "Approve Commit & Push")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

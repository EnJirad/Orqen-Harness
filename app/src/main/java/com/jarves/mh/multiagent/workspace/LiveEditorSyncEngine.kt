package com.jarves.mh.multiagent.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File

enum class EditorSyncStatus {
    IN_SYNC,
    AUTO_RELOADED,
    OUTDATED_CLEAN,
    CONFLICT_DIRTY,
    DELETED_EXTERNALLY,
}

data class EditorDocumentState(
    val relativePath: String,
    val loadedContent: String,
    val currentContent: String,
    val diskVersion: FileVersionStamp?,
    val latestDiskVersion: FileVersionStamp? = diskVersion,
    val latestDiskContent: String? = null,
    val syncStatus: EditorSyncStatus = EditorSyncStatus.IN_SYNC,
    val lastSavedAtMs: Long? = null,
) {
    val isDirty: Boolean get() = currentContent != loadedContent
    val isOutdated: Boolean
        get() = syncStatus == EditorSyncStatus.OUTDATED_CLEAN ||
            syncStatus == EditorSyncStatus.CONFLICT_DIRTY ||
            syncStatus == EditorSyncStatus.DELETED_EXTERNALLY
}

sealed interface EditorSaveResult {
    data class Saved(val state: EditorDocumentState) : EditorSaveResult
    data class Conflict(val state: EditorDocumentState, val reason: String) : EditorSaveResult
    data class Error(val message: String) : EditorSaveResult
}

/**
 * Pure, unit-testable live editor synchronization engine.
 * Guarantees:
 * - Never silently discards unsaved user edits when an AI agent or terminal modifies the open file.
 * - Automatically synchronizes clean editors with external disk updates.
 * - Detects concurrent user + external conflicts via FileVersionStamp (mtime, size, SHA-256).
 * - Uses atomic writes via [WorkspaceAtomicIo] for safe saves.
 */
class LiveEditorSyncEngine(
    private val workspaceDir: File,
    private val maxEditableBytes: Int = 512_000,
) {
    private val canonicalRoot: File = workspaceDir.canonicalFile

    fun openDocument(relativePath: String): Result<EditorDocumentState> = runCatching {
        val cleanRel = normalizeAndValidate(relativePath)
        val file = File(canonicalRoot, cleanRel).canonicalFile
        require(file.isFile) { "File not found: $cleanRel" }
        val content = readBoundedUtf8(file)
        val version = FileVersionStamp.capture(file)
        EditorDocumentState(
            relativePath = cleanRel,
            loadedContent = content,
            currentContent = content,
            diskVersion = version,
            latestDiskVersion = version,
            latestDiskContent = null,
            syncStatus = EditorSyncStatus.IN_SYNC,
        )
    }

    fun applyUserEdit(state: EditorDocumentState, newContent: String): EditorDocumentState {
        val nextStatus = when {
            state.syncStatus == EditorSyncStatus.DELETED_EXTERNALLY -> EditorSyncStatus.DELETED_EXTERNALLY
            state.syncStatus == EditorSyncStatus.OUTDATED_CLEAN && newContent != state.loadedContent ->
                EditorSyncStatus.CONFLICT_DIRTY
            state.syncStatus == EditorSyncStatus.AUTO_RELOADED -> EditorSyncStatus.IN_SYNC
            else -> state.syncStatus
        }
        return state.copy(
            currentContent = newContent,
            syncStatus = nextStatus,
        )
    }

    /**
     * Checks disk state for the currently open document.
     * - If unchanged on disk: keeps state as-is (or clears AUTO_RELOADED back to IN_SYNC).
     * - If deleted on disk: marks DELETED_EXTERNALLY while preserving user's in-memory buffer.
     * - If modified on disk and editor is CLEAN (!isDirty):
     *   - When [autoReloadIfClean] is true, immediately reloads disk content and marks AUTO_RELOADED.
     *   - When false, marks OUTDATED_CLEAN and populates [latestDiskContent].
     * - If modified on disk and editor is DIRTY (unsaved user edits):
     *   - NEVER overwrites [currentContent]; marks CONFLICT_DIRTY and populates [latestDiskContent].
     */
    fun checkExternalChange(
        state: EditorDocumentState,
        autoReloadIfClean: Boolean = true,
    ): EditorDocumentState {
        val cleanRel = runCatching { normalizeAndValidate(state.relativePath) }.getOrNull() ?: return state
        val file = File(canonicalRoot, cleanRel).canonicalFile
        if (!file.isFile) {
            return state.copy(
                latestDiskVersion = null,
                latestDiskContent = null,
                syncStatus = EditorSyncStatus.DELETED_EXTERNALLY,
            )
        }
        val currentDiskVersion = FileVersionStamp.capture(file)
        val diskChanged = currentDiskVersion != null && currentDiskVersion != state.diskVersion
        if (!diskChanged) {
            return if (state.syncStatus == EditorSyncStatus.DELETED_EXTERNALLY) {
                state.copy(
                    latestDiskVersion = currentDiskVersion,
                    syncStatus = EditorSyncStatus.IN_SYNC,
                )
            } else {
                state
            }
        }

        val diskContent = runCatching { readBoundedUtf8(file) }.getOrDefault("")
        // If content hash actually matches loadedContent (e.g. touch only), just refresh stamp
        if (currentDiskVersion.contentSha256 == state.diskVersion?.contentSha256) {
            return state.copy(
                diskVersion = currentDiskVersion,
                latestDiskVersion = currentDiskVersion,
                latestDiskContent = null,
                syncStatus = if (state.isDirty) state.syncStatus else EditorSyncStatus.IN_SYNC,
            )
        }

        return if (!state.isDirty) {
            if (autoReloadIfClean) {
                state.copy(
                    loadedContent = diskContent,
                    currentContent = diskContent,
                    diskVersion = currentDiskVersion,
                    latestDiskVersion = currentDiskVersion,
                    latestDiskContent = null,
                    syncStatus = EditorSyncStatus.AUTO_RELOADED,
                )
            } else {
                state.copy(
                    latestDiskVersion = currentDiskVersion,
                    latestDiskContent = diskContent,
                    syncStatus = EditorSyncStatus.OUTDATED_CLEAN,
                )
            }
        } else {
            // Unsaved user edits MUST be preserved; surface conflict to UI
            state.copy(
                latestDiskVersion = currentDiskVersion,
                latestDiskContent = diskContent,
                syncStatus = EditorSyncStatus.CONFLICT_DIRTY,
            )
        }
    }

    /**
     * Explicit user action ("Reload Latest Version"): replaces editor content with latest disk content.
     */
    fun reloadLatestFromDisk(state: EditorDocumentState): Result<EditorDocumentState> =
        openDocument(state.relativePath)

    /**
     * Saves user edits atomically to disk.
     * If external changes occurred since [state.diskVersion] and [forceOverwrite] is false,
     * aborts save and returns [EditorSaveResult.Conflict] so external AI edits are not clobbered.
     */
    fun save(
        state: EditorDocumentState,
        forceOverwrite: Boolean = false,
    ): EditorSaveResult {
        val cleanRel = runCatching { normalizeAndValidate(state.relativePath) }
            .getOrElse { return EditorSaveResult.Error(it.message ?: "Invalid path") }
        val file = File(canonicalRoot, cleanRel).canonicalFile

        if (!forceOverwrite && file.isFile) {
            val currentDiskVersion = FileVersionStamp.capture(file)
            if (state.diskVersion != null &&
                currentDiskVersion != null &&
                currentDiskVersion.contentSha256 != state.diskVersion.contentSha256
            ) {
                val latestContent = runCatching { readBoundedUtf8(file) }.getOrDefault("")
                val conflictState = state.copy(
                    latestDiskVersion = currentDiskVersion,
                    latestDiskContent = latestContent,
                    syncStatus = EditorSyncStatus.CONFLICT_DIRTY,
                )
                return EditorSaveResult.Conflict(
                    state = conflictState,
                    reason = "File was modified externally on disk since it was opened.",
                )
            }
        }

        return runCatching {
            val written = WorkspaceAtomicIo.writeTextAtomic(canonicalRoot, cleanRel, state.currentContent)
            val newVersion = FileVersionStamp.capture(written)
            val savedState = state.copy(
                loadedContent = state.currentContent,
                currentContent = state.currentContent,
                diskVersion = newVersion,
                latestDiskVersion = newVersion,
                latestDiskContent = null,
                syncStatus = EditorSyncStatus.IN_SYNC,
                lastSavedAtMs = System.currentTimeMillis(),
            )
            EditorSaveResult.Saved(savedState)
        }.getOrElse { err ->
            EditorSaveResult.Error(err.message ?: "Atomic save failed")
        }
    }

    private fun normalizeAndValidate(relativePath: String): String {
        val clean = relativePath.trim().replace('\\', '/').removePrefix("/")
        require(WorkspacePathValidator.isPathInsideRoot(canonicalRoot, clean)) {
            "Path outside workspace root blocked: $relativePath"
        }
        return clean
    }

    private fun readBoundedUtf8(file: File): String {
        val size = file.length().coerceAtMost(maxEditableBytes.toLong()).toInt().coerceAtLeast(0)
        val buf = ByteArray(size)
        val read = file.inputStream().use { it.read(buf) }.coerceAtLeast(0)
        return String(buf, 0, read, Charsets.UTF_8)
    }
}

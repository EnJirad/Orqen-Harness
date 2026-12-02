package com.jarves.mh.multiagent.ui.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class FileDiskVersion(
    val exists: Boolean,
    val lastModifiedMs: Long,
    val sizeBytes: Long,
    val contentSha256: String,
)

enum class EditorSyncStatus {
    SYNCED,
    AUTO_RELOADED,
    MODIFIED_LOCALLY,
    OUTDATED_EXTERNAL_UPDATE,
    CONFLICT,
    DELETED_EXTERNALLY,
    SAVING,
    SAVE_ERROR,
}

data class LiveEditorState(
    val file: File,
    val relPath: String,
    val isBinary: Boolean,
    val isImage: Boolean,
    val isApk: Boolean,
    val editorContent: String,
    val loadedDiskContent: String,
    val loadedVersion: FileDiskVersion,
    val latestDiskVersion: FileDiskVersion,
    val externalDiskContent: String? = null,
    val status: EditorSyncStatus = EditorSyncStatus.SYNCED,
    val isTruncated: Boolean = false,
    val lastSavedAtMs: Long? = null,
    val lastExternalUpdateAtMs: Long? = null,
    val errorMessage: String? = null,
) {
    val isDirty: Boolean
        get() = !isBinary && !isImage && !isApk && editorContent != loadedDiskContent

    val hasExternalChange: Boolean
        get() = status == EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE ||
            status == EditorSyncStatus.CONFLICT ||
            status == EditorSyncStatus.DELETED_EXTERNALLY
}

/**
 * Pure disk-backed synchronization engine for the Team Files viewer/editor.
 *
 * Tracks file version using `(exists, lastModifiedMs, sizeBytes, sha256)`, protects unsaved
 * edits from silent overwrite, detects external modifications and concurrent user+AI conflicts,
 * and writes saves atomically via same-directory temp file + fsync + replace move.
 */
object LiveFileEditorSyncEngine {
    const val MAX_TEXT_PREVIEW_BYTES: Int = 512_000

    private val IMAGE_EXTENSIONS: Set<String> = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
    private val BINARY_EXTENSIONS: Set<String> = setOf(
        "so", "dex", "jar", "aar", "zip", "zst", "gz", "tar", "pdf", "mp4", "mp3", "o", "a", "bin", "class",
    )

    fun computeDiskVersion(file: File): FileDiskVersion {
        if (!file.exists() || !file.isFile) {
            return FileDiskVersion(
                exists = false,
                lastModifiedMs = 0L,
                sizeBytes = 0L,
                contentSha256 = "",
            )
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        runCatching {
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        return FileDiskVersion(
            exists = true,
            lastModifiedMs = file.lastModified(),
            sizeBytes = file.length(),
            contentSha256 = sha,
        )
    }

    fun loadFile(workspaceDir: File, file: File): LiveEditorState {
        val rootCanonical = workspaceDir.canonicalFile
        val targetCanonical = file.canonicalFile
        require(WorkspacePathValidator.isPathInsideRoot(rootCanonical, targetCanonical.absolutePath)) {
            "Refused to open file outside workspace: ${file.path}"
        }
        val rel = WorkspaceFileTreeLoader.resolveRelativePath(rootCanonical, targetCanonical)
        val ext = targetCanonical.extension.lowercase()
        val isImage = ext in IMAGE_EXTENSIONS
        val isApk = ext == "apk"
        val isBinary = !isImage && !isApk && ext in BINARY_EXTENSIONS
        val version = computeDiskVersion(targetCanonical)

        if (!version.exists) {
            return LiveEditorState(
                file = targetCanonical,
                relPath = rel,
                isBinary = isBinary,
                isImage = isImage,
                isApk = isApk,
                editorContent = "",
                loadedDiskContent = "",
                loadedVersion = version,
                latestDiskVersion = version,
                status = EditorSyncStatus.DELETED_EXTERNALLY,
            )
        }

        val (text, truncated) = if (isImage || isApk || isBinary) {
            "" to false
        } else {
            readBoundedUtf8(targetCanonical)
        }

        return LiveEditorState(
            file = targetCanonical,
            relPath = rel,
            isBinary = isBinary,
            isImage = isImage,
            isApk = isApk,
            editorContent = text,
            loadedDiskContent = text,
            loadedVersion = version,
            latestDiskVersion = version,
            status = EditorSyncStatus.SYNCED,
            isTruncated = truncated,
        )
    }

    fun onUserEdit(state: LiveEditorState, newContent: String): LiveEditorState {
        if (state.isBinary || state.isImage || state.isApk) return state
        val isDirtyNow = newContent != state.loadedDiskContent
        val externalPending = state.latestDiskVersion.exists &&
            state.latestDiskVersion.contentSha256 != state.loadedVersion.contentSha256
        val nextStatus = when {
            state.status == EditorSyncStatus.DELETED_EXTERNALLY -> EditorSyncStatus.DELETED_EXTERNALLY
            externalPending && isDirtyNow -> EditorSyncStatus.CONFLICT
            externalPending && !isDirtyNow -> EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE
            isDirtyNow -> EditorSyncStatus.MODIFIED_LOCALLY
            else -> EditorSyncStatus.SYNCED
        }
        return state.copy(
            editorContent = newContent,
            status = nextStatus,
            errorMessage = null,
        )
    }

    /**
     * Reconciles [state] with the latest contents on disk.
     * Never overwrites unsaved edits (`state.isDirty == true`).
     */
    fun reconcileWithDisk(
        state: LiveEditorState,
        autoReloadWhenClean: Boolean = true,
    ): LiveEditorState {
        val currentVersion = computeDiskVersion(state.file)
        if (!currentVersion.exists) {
            return state.copy(
                latestDiskVersion = currentVersion,
                externalDiskContent = null,
                status = EditorSyncStatus.DELETED_EXTERNALLY,
                lastExternalUpdateAtMs = System.currentTimeMillis(),
            )
        }

        if (currentVersion.contentSha256 == state.loadedVersion.contentSha256 &&
            currentVersion.sizeBytes == state.loadedVersion.sizeBytes
        ) {
            return state.copy(latestDiskVersion = currentVersion)
        }

        if (state.isBinary || state.isImage || state.isApk) {
            return state.copy(
                loadedVersion = currentVersion,
                latestDiskVersion = currentVersion,
                status = EditorSyncStatus.AUTO_RELOADED,
                lastExternalUpdateAtMs = System.currentTimeMillis(),
            )
        }

        val (diskText, truncated) = readBoundedUtf8(state.file)
        val now = System.currentTimeMillis()
        return if (!state.isDirty && autoReloadWhenClean) {
            state.copy(
                editorContent = diskText,
                loadedDiskContent = diskText,
                loadedVersion = currentVersion,
                latestDiskVersion = currentVersion,
                externalDiskContent = null,
                status = EditorSyncStatus.AUTO_RELOADED,
                isTruncated = truncated,
                lastExternalUpdateAtMs = now,
                errorMessage = null,
            )
        } else if (!state.isDirty) {
            state.copy(
                latestDiskVersion = currentVersion,
                externalDiskContent = diskText,
                status = EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE,
                lastExternalUpdateAtMs = now,
            )
        } else {
            state.copy(
                latestDiskVersion = currentVersion,
                externalDiskContent = diskText,
                status = EditorSyncStatus.CONFLICT,
                lastExternalUpdateAtMs = now,
            )
        }
    }

    /**
     * Safely merges the result of an asynchronous [reconcileWithDisk] call (computed on IO from
     * [snapshotBeforeIo]) back onto the current UI-thread [latestState].
     *
     * Guarantees that user keystrokes, saves, file switches, or file closures occurring while IO
     * was in flight are never overwritten by a stale reconcile result.
     */
    fun mergeAsyncReconcileResult(
        latestState: LiveEditorState?,
        snapshotBeforeIo: LiveEditorState,
        reconciled: LiveEditorState,
    ): LiveEditorState? {
        if (latestState == null) return null
        if (latestState.file.canonicalPath != snapshotBeforeIo.file.canonicalPath) return latestState
        if (latestState.status == EditorSyncStatus.SAVING) return latestState
        if (latestState == snapshotBeforeIo) return reconciled

        // If an explicit save or reload updated the loaded baseline while reconcile was in flight,
        // this reconcile result was computed against an obsolete baseline and must be discarded.
        if (latestState.loadedVersion != snapshotBeforeIo.loadedVersion) return latestState

        if (reconciled.status == EditorSyncStatus.DELETED_EXTERNALLY) {
            return latestState.copy(
                latestDiskVersion = reconciled.latestDiskVersion,
                externalDiskContent = null,
                status = EditorSyncStatus.DELETED_EXTERNALLY,
                lastExternalUpdateAtMs = reconciled.lastExternalUpdateAtMs,
            )
        }

        val diskChanged = reconciled.latestDiskVersion.exists && (
            reconciled.latestDiskVersion.contentSha256 != latestState.loadedVersion.contentSha256 ||
                reconciled.latestDiskVersion.sizeBytes != latestState.loadedVersion.sizeBytes
            )
        if (!diskChanged) {
            return latestState.copy(latestDiskVersion = reconciled.latestDiskVersion)
        }

        if (latestState.isBinary || latestState.isImage || latestState.isApk) {
            return reconciled
        }

        val diskText = reconciled.externalDiskContent
            ?: if (reconciled.status == EditorSyncStatus.AUTO_RELOADED) reconciled.loadedDiskContent else null

        return if (latestState.isDirty) {
            latestState.copy(
                latestDiskVersion = reconciled.latestDiskVersion,
                externalDiskContent = diskText,
                status = EditorSyncStatus.CONFLICT,
                lastExternalUpdateAtMs = reconciled.lastExternalUpdateAtMs,
            )
        } else if (reconciled.status == EditorSyncStatus.AUTO_RELOADED) {
            reconciled
        } else {
            latestState.copy(
                latestDiskVersion = reconciled.latestDiskVersion,
                externalDiskContent = diskText,
                status = EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE,
                lastExternalUpdateAtMs = reconciled.lastExternalUpdateAtMs,
            )
        }
    }

    fun reloadLatestFromDisk(workspaceDir: File, state: LiveEditorState): LiveEditorState {
        val reloaded = loadFile(workspaceDir, state.file)
        return if (reloaded.loadedVersion.exists) {
            reloaded.copy(
                status = EditorSyncStatus.SYNCED,
                lastExternalUpdateAtMs = null,
                lastSavedAtMs = state.lastSavedAtMs,
            )
        } else {
            state.copy(
                latestDiskVersion = reloaded.latestDiskVersion,
                status = EditorSyncStatus.DELETED_EXTERNALLY,
            )
        }
    }

    fun saveAtomic(
        workspaceDir: File,
        state: LiveEditorState,
        forceOverwriteOnConflict: Boolean = false,
    ): LiveEditorState {
        if (state.isBinary || state.isImage || state.isApk) return state
        val rootCanonical = workspaceDir.canonicalFile
        val targetCanonical = state.file.canonicalFile
        if (!WorkspacePathValidator.isPathInsideRoot(rootCanonical, targetCanonical.absolutePath)) {
            return state.copy(
                status = EditorSyncStatus.SAVE_ERROR,
                errorMessage = "Blocked save outside workspace boundary.",
            )
        }
        if (state.isTruncated) {
            return state.copy(
                status = EditorSyncStatus.SAVE_ERROR,
                errorMessage = "File exceeds ${MAX_TEXT_PREVIEW_BYTES / 1024} KB preview limit; saving is disabled to prevent truncation.",
            )
        }

        val currentDisk = computeDiskVersion(targetCanonical)
        if (!forceOverwriteOnConflict &&
            currentDisk.exists &&
            state.loadedVersion.exists &&
            currentDisk.contentSha256 != state.loadedVersion.contentSha256
        ) {
            val (diskText, _) = readBoundedUtf8(targetCanonical)
            return state.copy(
                latestDiskVersion = currentDisk,
                externalDiskContent = diskText,
                status = EditorSyncStatus.CONFLICT,
                errorMessage = "External modification detected before save.",
            )
        }

        return runCatching {
            val parent = targetCanonical.parentFile
                ?: error("Missing parent directory for ${targetCanonical.path}")
            parent.mkdirs()
            val tempFile = File(
                parent,
                ".${targetCanonical.name}${LocalWorkspaceFileWatcher.TEMP_FILE_MARKER}${System.nanoTime()}",
            )
            try {
                FileOutputStream(tempFile).use { fos ->
                    fos.write(state.editorContent.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                try {
                    Files.move(
                        tempFile.toPath(),
                        targetCanonical.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tempFile.toPath(),
                        targetCanonical.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } finally {
                if (tempFile.exists()) {
                    runCatching { tempFile.delete() }
                }
            }
            val updatedVersion = computeDiskVersion(targetCanonical)
            state.copy(
                loadedDiskContent = state.editorContent,
                loadedVersion = updatedVersion,
                latestDiskVersion = updatedVersion,
                externalDiskContent = null,
                status = EditorSyncStatus.SYNCED,
                lastSavedAtMs = System.currentTimeMillis(),
                errorMessage = null,
            )
        }.getOrElse { err ->
            state.copy(
                status = EditorSyncStatus.SAVE_ERROR,
                errorMessage = err.message ?: "Failed to save file atomically.",
            )
        }
    }

    private fun readBoundedUtf8(file: File): Pair<String, Boolean> {
        return runCatching {
            val totalLen = file.length()
            val buf = ByteArray(MAX_TEXT_PREVIEW_BYTES)
            val read = file.inputStream().use { it.read(buf) }.coerceAtLeast(0)
            val truncated = totalLen > MAX_TEXT_PREVIEW_BYTES.toLong()
            String(buf, 0, read, Charsets.UTF_8) to truncated
        }.getOrDefault("" to false)
    }
}

# 05 — Live File Editor Synchronization

## Implementation
- `app/src/main/java/com/jarves/mh/multiagent/workspace/LiveEditorSyncEngine.kt`

## Guarantees
- Tracks disk version via `FileVersionStamp(lastModifiedMs, sizeBytes, contentSha256)`.
- Clean editor (`!isDirty`): `checkExternalChange(autoReloadIfClean = true)` automatically reloads external AI/terminal disk updates and reports `EditorSyncStatus.AUTO_RELOADED`.
- Dirty editor (`isDirty`): NEVER overwrites unsaved user content; transitions to `EditorSyncStatus.CONFLICT_DIRTY` and exposes `latestDiskContent` + `latestDiskVersion` for UI conflict banners.
- Safe save (`save(forceOverwrite = false)`): verifies disk SHA-256 before writing; refuses to clobber external AI edits and returns `EditorSaveResult.Conflict`.
- Atomic writes via `WorkspaceAtomicIo.writeTextAtomic`.
- Explicit `reloadLatestFromDisk()` action restores latest disk version cleanly.
- Handles external deletion (`EditorSyncStatus.DELETED_EXTERNALLY`) without losing unsaved in-memory content.

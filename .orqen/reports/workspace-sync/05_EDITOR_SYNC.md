# 05 — Live File Editor Synchronization

## Part 1 Core Engine
- `app/src/main/java/com/jarves/mh/multiagent/workspace/LiveEditorSyncEngine.kt`
  - `FileVersionStamp(lastModifiedMs, sizeBytes, contentSha256)`, clean auto-reload (`AUTO_RELOADED`), dirty conflict protection (`CONFLICT_DIRTY`), `reloadLatestFromDisk()`, atomic writes, and external deletion handling.

## Part 2 UI Editor Synchronization
- `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/LiveFileEditorSyncController.kt`
- `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceSyncUiComponents.kt` (`EditorSyncBanner`, `UnsavedChangesDialog`)
- `app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt`
- Reconciles the open file with disk on `Dispatchers.IO` on every watcher event or manual refresh:
  - Clean open text/image viewers auto-reload (`AUTO_RELOADED`, image `produceState` keyed on `latestDiskVersion.contentSha256`).
  - Dirty editors preserve unsaved user edits, surface `EditorSyncBanner` with **Reload Latest Version**, **Save My Version**, and inline **Compare Disk**, and guard back navigation (`TopAppBar` back + `BackHandler`) with `UnsavedChangesDialog`.
  - Saves run atomically off the Main thread (`Dispatchers.IO`) via same-directory temp file + `fd.sync()` + `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`, verifying `WorkspacePathValidator.isPathInsideRoot` and refusing truncated >512 KB previews.

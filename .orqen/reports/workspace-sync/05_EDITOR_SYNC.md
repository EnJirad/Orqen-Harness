# 05 — Live File Editor Synchronization

- **Implementation:**
  - `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/LiveFileEditorSyncController.kt`
  - `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceSyncUiComponents.kt` (`EditorSyncBanner`, `UnsavedChangesDialog`)
  - `app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt`

## Capabilities Implemented
- **Version Tracking:** `FileDiskVersion(exists, lastModifiedMs, sizeBytes, contentSha256)` computed off the Main thread.
- **Continuous External Modification Detection:**
  - Watcher events and manual refresh run `LiveFileEditorSyncEngine.reconcileWithDisk(current, autoReloadWhenClean = true)` on `Dispatchers.IO` even while a file is open.
  - Image viewer keys `produceState` on `latestDiskVersion.contentSha256` so updated images reload automatically.
- **Unsaved Edit Protection & Conflict Resolution:**
  - Clean open files auto-reload (`EditorSyncStatus.AUTO_RELOADED`).
  - Dirty editors (`isDirty == true`) NEVER overwrite user text; external edits transition state to `EditorSyncStatus.CONFLICT` with `externalDiskContent` preserved for **Compare Disk**, **Reload Latest Version**, or **Save My Version**.
  - Back navigation (`TopAppBar` back + `BackHandler`) displays `UnsavedChangesDialog` when `isDirty == true`.
  - External deletions transition to `EditorSyncStatus.DELETED_EXTERNALLY` while preserving user text in memory (**Recreate File** or **Close**).
- **Atomic Safe Saves:**
  - `saveAtomic` runs on `Dispatchers.IO`, validates `WorkspacePathValidator.isPathInsideRoot`, rejects truncated >512 KB previews, checks disk SHA-256 before overwriting, writes to `.<name>.orqen-tmp-<nanos>` with `fd.sync()`, and performs `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` (with `REPLACE_EXISTING` fallback).

# 03 — Local Workspace Fixes

## Part 1 Core Logic Modules
- `app/src/main/java/com/jarves/mh/multiagent/workspace/CanonicalWorkspaceResolver.kt`
  - Single canonical workspace resolver anchoring every project to `<filesDir>/team_workspaces/<projectId>` with validated PRoot guest mount `/workspace/<safeSlug>`.
  - Bidirectional host <-> PRoot guest path translation (`hostFileToGuestPath`, `guestPathToHostFile`) guarded by `WorkspacePathValidator`.
  - Safe, atomic remote artifact ingestion (`applyRemoteArtifacts`) blocking path traversal and `.git/` overwrites.
- `app/src/main/java/com/jarves/mh/multiagent/workspace/WorkspaceAtomicIo.kt`
  - Atomic sibling-temp write + `fsync` + `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` with fallback and cleanup.
  - `FileVersionStamp` (mtime + size + SHA-256).
- `app/src/main/java/com/jarves/mh/multiagent/workspace/WorkspaceFileTreeEngine.kt`
  - Unbounded snapshot and full fingerprint (`computeFullFingerprint`) removing the 400-file and depth-7 limits.
  - Lazy directory listing (`listDirectoryChildren`) and safe pagination (`listVisibleTreeNodes`).
  - Exact change delta detection (`diffSnapshots`) for created, modified, deleted, renamed, and changed directories.
- `app/src/main/java/com/jarves/mh/runtime/TeamAgentRunner.kt` & `WorkspaceToolExecutor.kt`
  - Delegated safe workspace resolution to `CanonicalWorkspaceResolver`, switched writes to `WorkspaceAtomicIo`, and added `rename_file` / `move_file`.

## Part 2 UI Components & Screens (`TeamWorkspaceScreen.kt`, `ui/workspace/*`)
- Canonicalized `workspaceDir` in `TeamWorkspaceScreen.kt` (`File(context.filesDir, "team_workspaces/${project.id}").apply { mkdirs() }.canonicalFile`) and aligned `TeamDashboardScreen` `workspacePath` display (`"/team_workspaces/${project.id} (PRoot: /workspace/${project.slug})"`).
- `WorkspaceFileTreeState.kt`: replaced the 400-file/depth-8 caps with `WorkspaceFileTreeLoader.computeFullWorkspaceSignature(...)`, lazy tree expansion + `visibleLimit` pagination (`DEFAULT_PAGE_SIZE = 200`, expandable on demand via "Load more"), stale expanded-dir pruning (`prunedExpandedDirs`), and deep recursive search (`searchWorkspaceFiles`, up to depth 32).
- `TeamDualPreviewTab`: replaced the 400-capped `computeWorkspaceFingerprint` polling loop with `LocalWorkspaceFileWatcher` + `WorkspaceFileTreeLoader.computeFullWorkspaceSignature`.

## Part 3 Integration & Contract Closure (`MainViewModel.kt`, `PocketDevApp.kt`, `HttpRemoteExecutionTransport.kt`, `AiUniverse3DScreen.kt`)
- Unified internal atomic temp file detection (`WorkspaceAtomicIo.isInternalTempFile`, `LocalWorkspaceFileWatcher.shouldIgnoreRelativePath`, `WorkspaceFileTreeState.shouldIgnoreEntry`) so both `.orqen.tmp.*` (Part 1) and `.orqen-tmp-*` (Part 2) are filtered consistently across watchers and file trees.
- Replaced non-team `workspaces` root in `MainViewModel.gitCoordinator` with `team_workspaces` and routed `teamWorkspaceRoot`, `taskManager`, `detectTeamProjectGitRemote`, `runTeamTerminalCommand`, `pushTeamProjectToGit`, `runTeamCycle`, `teamGitCoordinatorFor`, and `teamGitHubSyncCoordinatorFor` through `CanonicalWorkspaceResolver.resolveForProject`.
- Wired `TeamWorkspaceScreen` and `AiUniverse3DScreen` to `CanonicalWorkspaceResolver` (including sanitized PRoot `guestSlug` / `guestMountPath`) and forwarded `onSaveAbsoluteFileCopy` into `TeamFilesTab`.
- Added `HttpRemoteExecutionTransport.fetchArtifactContent` and `syncArtifactsToLocalWorkspace` with SHA-256 verification and `CanonicalWorkspaceResolver.applyRemoteArtifacts`.

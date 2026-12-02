# 01 — Execution Path Audit

## Canonical Local Workspace Architecture

```
User / UI / Agents / Terminal / Git
        │
        ▼
CanonicalWorkspaceResolver.resolveForProject(filesDir, project.id, project.slug)
        │
        ├── Host Canonical Dir: <appFilesDir>/team_workspaces/<project.id>
        │       ├── WorkspaceToolExecutor (read/write/edit/delete/rename via WorkspaceAtomicIo)
        │       ├── LocalWorkspaceWatcher / LocalWorkspaceFileWatcher (recursive WatchService + bounded poll fallback)
        │       ├── WorkspaceFileTreeEngine / WorkspaceFileTreeLoader (unbounded snapshot + paginated tree)
        │       ├── LiveEditorSyncEngine / LiveFileEditorSyncEngine (FileVersionStamp/FileDiskVersion + conflict protection)
        │       ├── LocalFirstGitEngine / GitHubSyncCoordinator / LocalGitStatusReader (local status/diff/commit, gated push)
        │       └── TeamWorkspaceScreen Files Tab & Preview (UI wired in Part 2)
        │
        └── PRoot Guest Mount: -b <hostDir>:/workspace/<safeSlug>
                ├── RuntimeInstaller.process()
                ├── ProotWorkspaceCommandRunner (Bash/CLI commands)
                └── Team Terminal
```

## Inspected Paths & Findings

| Component | File | Observed Path / Behavior | Status |
|---|---|---|---|
| Files Tab & Preview | `TeamWorkspaceScreen.kt` | Uses `CanonicalWorkspaceResolver.resolveForProject(context.filesDir, project.id, project.slug)` for `workspaceDir`, `TeamTerminalTab` guest slug, and `TeamDashboardScreen` `workspacePath` | **FIXED (Part 2 + Part 3)** |
| Agent Runner | `TeamAgentRunner.kt:110-139` | Self-heal fallback previously used `team_workspaces/$safeSlug` instead of `project.id` | **FIXED (Part 1)** via `CanonicalWorkspaceResolver.resolveSafeHostWorkspace` |
| Workspace Tools | `WorkspaceToolExecutor.kt` | Operated on passed `workspaceDir` using non-atomic `writeText`; lacked `rename_file` | **FIXED (Part 1)** to use `WorkspaceAtomicIo` + added `rename_file`/`move_file` |
| PRoot Mount | `RuntimeInstaller.kt:2023-2080` | Binds `effectiveHostWorkspace:/workspace/<slug>` | Canonical when caller passes `CanonicalWorkspace.hostDir` + `guestMountPath` |
| ViewModel & Terminal | `MainViewModel.kt`, `AiUniverse3DScreen.kt`, `PocketDevApp.kt` | Replaced `workspaces` root on `gitCoordinator`, unified `teamWorkspaceRoot`, `taskManager`, `runTeamTerminalCommand`, `pushTeamProjectToGit`, `runTeamCycle`, `commitTeamProjectLocally`, `safePullTeamProjectFromGit` on `CanonicalWorkspaceResolver`; aligned `AiUniverse3DScreen` display | **FIXED (Part 3)** |
| GitHub Sync | `GitHubSyncCoordinator.kt`, `WorkspaceSyncUiComponents.kt` | Separated local inspection/diff/commit from gated push + safe pull guard; wired `Commit Local` & `Safe Pull` in `LocalGitStatusDialog` | **FIXED (Part 1 + Part 2 + Part 3)** |
| Remote Execution | `ExecutionHost.kt`, `HttpRemoteExecutionTransport.kt` | Added `fetchArtifactContent` + `syncArtifactsToLocalWorkspace` with SHA-256 verification and `CanonicalWorkspaceResolver.applyRemoteArtifacts` | **FIXED (Part 1 + Part 3)** |

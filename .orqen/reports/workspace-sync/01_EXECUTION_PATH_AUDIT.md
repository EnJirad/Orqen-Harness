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
        │       ├── LocalWorkspaceWatcher (recursive WatchService + bounded poll fallback)
        │       ├── WorkspaceFileTreeEngine (unbounded snapshot + paginated tree)
        │       ├── LiveEditorSyncEngine (FileVersionStamp + conflict protection)
        │       ├── LocalFirstGitEngine / GitHubSyncCoordinator (local status/diff/commit, gated push)
        │       └── TeamWorkspaceScreen Files Tab & Preview (UI wiring in Part 2)
        │
        └── PRoot Guest Mount: -b <hostDir>:/workspace/<safeSlug>
                ├── RuntimeInstaller.process()
                ├── ProotWorkspaceCommandRunner (Bash/CLI commands)
                └── Team Terminal
```

## Inspected Paths & Findings

| Component | File | Observed Path / Behavior | Status |
|---|---|---|---|
| Files Tab & Preview | `TeamWorkspaceScreen.kt:222` | `File(context.filesDir, "team_workspaces/${project.id}")` | Canonical host path, but UI passes `workspacePath = "/team_workspaces/${project.slug}"` at line 560 |
| Agent Runner | `TeamAgentRunner.kt:110-139` | Self-heal fallback previously used `team_workspaces/$safeSlug` instead of `project.id` | **FIXED** via `CanonicalWorkspaceResolver.resolveSafeHostWorkspace` |
| Workspace Tools | `WorkspaceToolExecutor.kt` | Operated on passed `workspaceDir` using non-atomic `writeText`; lacked `rename_file` | **FIXED** to use `WorkspaceAtomicIo` + added `rename_file`/`move_file` |
| PRoot Mount | `RuntimeInstaller.kt:2023-2080` | Binds `effectiveHostWorkspace:/workspace/<slug>` | Canonical when caller passes `CanonicalWorkspace.hostDir` |
| Git Coordinator | `MainViewModel.kt:550` | Instantiates `GitCoordinator(File(filesDir, "workspaces"))` (non-team root) | Flagged for Part 2 UI/ViewModel wiring |
| GitHub Sync | `GitHubSyncCoordinator.kt` | Previously combined `add`, `commit`, and `push` in `pushCheckpoint` with no local-only staging/diff or pull guard | **FIXED** via `LocalFirstGitEngine` |
| Remote Execution | `ExecutionHost.kt` | Control-plane abstraction had no local artifact application helper | **FIXED** via `CanonicalWorkspaceResolver.applyRemoteArtifacts` |

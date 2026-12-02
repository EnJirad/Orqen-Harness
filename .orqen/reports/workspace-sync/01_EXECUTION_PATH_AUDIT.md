# 01 — Execution Path Audit (Part 2 UI & Local Workspace Sync)

- **Assignment:** `asgn-b9d38e62-d` (`part-2` / `step-part-2-impl-8b0928`)
- **Scope:** UI Components & Screens (`TeamWorkspaceScreen.kt`, `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/*`)

## Canonical Local-First Execution Path Diagram

```text
Host Canonical Workspace:
  <context.filesDir>/team_workspaces/<project.id>   (canonicalFile)
        │
        ├──► TeamWorkspaceScreen.kt (UI)
        │      ├── TeamFilesTab
        │      │     ├── LocalWorkspaceFileWatcher (java.nio.file.WatchService + Polling Fallback)
        │      │     ├── WorkspaceFileTreeLoader (lazy expansion + pagination, no 400 cap)
        │      │     ├── LiveFileEditorSyncEngine (SHA-256 + mtime + atomic save + conflict guard)
        │      │     └── LocalGitStatusReader (read-only `git status --porcelain=v1 -b` & `git diff`)
        │      └── TeamDualPreviewTab
        │            ├── LocalWorkspaceFileWatcher + WorkspaceFileTreeLoader.computeFullWorkspaceSignature
        │            └── LocalWorkspaceWebServer (serves index.html parent dir)
        │
        ├──► MainViewModel.kt / TeamAgentRunner.kt / WorkspaceToolExecutor.kt (Core Engine — disjoint)
        │      ├── read_file / write_file / edit_file / delete_file / list_dir / search_files
        │      ├── WorkspacePathValidator.isPathInsideRoot(...)
        │      └── ProotWorkspaceCommandRunner -> RuntimeInstaller.process(...)
        │            binds: -b <host>/team_workspaces/<project.id>:/workspace/<project.slug>
        │
        ├──► Team Terminal (MainViewModel.runTeamTerminalCommand)
        │      binds: -b <host>/team_workspaces/<project.id>:/workspace/<project.slug>
        │
        └──► Git / GitHub Sync (user-approved or Auto-Push policy only)
               └── MainViewModel.pushTeamProjectToGit / GitHubSyncCoordinator(workspaceDir)
```

## Path Consistency Findings (Audited from Source)
1. **UI vs Agents vs Terminal Host Directory:**
   - `TeamWorkspaceScreen.kt` uses `File(context.filesDir, "team_workspaces/${project.id}").apply { mkdirs() }.canonicalFile`.
   - `MainViewModel.kt` (`teamWorkspaceRoot`, `runTeamTerminalCommand`, `pushTeamProjectToGit`) uses `File(filesDir, "team_workspaces/${project.id}")`.
   - `RuntimeInstaller.process(...)` bind-mounts the host `team_workspaces/${project.id}` directory into PRoot guest path `/workspace/${project.slug}`.
2. **Project ID vs Slug Display Mismatch (Fixed in UI):**
   - `TeamWorkspaceScreen.kt` previously passed `workspacePath = "/team_workspaces/${project.slug}"` to `TeamDashboardScreen`, which did not match the actual host directory `team_workspaces/${project.id}`. Updated to display `"/team_workspaces/${project.id} (PRoot: /workspace/${project.slug})"`.
3. **No GitHub Primary Filesystem Bypass in UI:**
   - File browser, editor, and preview operate exclusively on the local canonical `workspaceDir`. `LocalGitStatusReader` is strictly read-only; remote push requires explicit user action (`Approve Commit & Push`) or previously enabled `autoPushGitEnabled` policy.

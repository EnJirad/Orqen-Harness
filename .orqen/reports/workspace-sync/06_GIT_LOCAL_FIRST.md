# 06 — Git Local-First UI Workflow

- **Implementation:**
  - `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/LocalGitStatusReader.kt`
  - `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceSyncUiComponents.kt` (`WorkspaceSyncStatusBar`, `LocalGitStatusDialog`)
  - `app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt`

## Local-First Guarantees in UI
- **Strictly Read-Only Inspection:** `LocalGitStatusReader.inspect` and `LocalGitStatusReader.readDiff` never run `commit`, `push`, `pull`, `checkout`, or `reset`.
- **Separation of Local vs Remote State:**
  - `LocalGitStatusDialog` displays **Remote Synchronization** (remote connection, commits ahead/behind, merge conflict warning, Auto Push policy status) separately from **Uncommitted Local Changes** (`ADDED`, `MODIFIED`, `DELETED`, `RENAMED`, `UNTRACKED`, `CONFLICTED`).
- **Diff Inspection & Explicit Approval:**
  - Tapping any changed file or "View All Diff" inspects the real local `git diff` via `LocalGitStatusReader.readDiff` on `Dispatchers.IO`.
  - **Approve Commit & Push** delegates to the existing `onPushToGit` workflow and is disabled when merge conflicts exist or a push is already running.
  - Note: Core `GitCoordinator`, `GitHubSyncCoordinator`, and `MainViewModel.pushTeamProjectToGit` belong to Part 1/Part 3 (disjoint from Part 2).

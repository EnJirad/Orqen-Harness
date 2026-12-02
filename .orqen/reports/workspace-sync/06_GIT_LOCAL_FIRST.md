# 06 — Git Local-First Workflow

## Part 1 Core Engine
- `app/src/main/java/com/jarves/mh/multiagent/git/LocalFirstGitEngine.kt`
- `app/src/main/java/com/jarves/mh/multiagent/git/GitHubSyncCoordinator.kt`
  - `inspectLocalState()`, `getLocalDiff()`, `createLocalCheckpointCommit()`, policy-gated `pushLocalCommits()`, and non-destructive `safePullFromRemote()` (`BLOCKED_LOCAL_CHANGES` when dirty).

## Part 2 UI Local-First Inspector
- `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/LocalGitStatusReader.kt`
- `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceSyncUiComponents.kt` (`WorkspaceSyncStatusBar`, `LocalGitStatusDialog`)
- `app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt`
  - Read-only `LocalGitStatusReader` (`git status --porcelain=v1 -b`, `git diff`) strictly separated from remote operations.
  - `LocalGitStatusDialog` shows **Remote Synchronization** (branch, upstream, ahead/behind, merge conflicts, Auto-Push policy state) separately from **Uncommitted Local Changes** (`ADDED`, `MODIFIED`, `DELETED`, `RENAMED`, `UNTRACKED`, `CONFLICTED`), supports per-file & full `git diff` inspection on `Dispatchers.IO`, and gates **Approve Commit & Push** on explicit user tap (disabled when merge conflicts exist or push is running).

## Part 3 ViewModel & UI Local-First Wiring (`MainViewModel.kt`, `PocketDevApp.kt`, `TeamWorkspaceScreen.kt`, `WorkspaceSyncUiComponents.kt`)
- Added `MainViewModel.commitTeamProjectLocally` (stages and commits locally without pushing, refusing if merge conflicts exist) and `MainViewModel.safePullTeamProjectFromGit` (blocks pull when uncommitted local changes exist and uses `--ff-only` so remote pulls never silently destroy local work).
- Enforced `GitPushAuthorizationPolicy` and unresolved merge-conflict blocking inside `MainViewModel.pushTeamProjectToGit` (auto-push passes `testsPassed = true, reviewApproved = true` only after `PersistentTaskStatus.COMPLETED`).
- Wired **Commit Local** and **Safe Pull** actions into `LocalGitStatusDialog` via `TeamWorkspaceScreen` and `PocketDevApp` with live watcher + Git status refresh on completion.

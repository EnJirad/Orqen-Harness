# 06 — Git Local-First Workflow

## Implementation
- `app/src/main/java/com/jarves/mh/multiagent/git/LocalFirstGitEngine.kt`
- `app/src/main/java/com/jarves/mh/multiagent/git/GitHubSyncCoordinator.kt`

## Guarantees
- Local workspace status (`inspectLocalState`) reports `ADDED`, `MODIFIED`, `DELETED`, `RENAMED`, `UNTRACKED`, `CONFLICTED`, `uncommittedCount`, `aheadCount`, `behindCount`, `remoteDiverged`, and `hasMergeConflicts`.
- `getLocalDiff(relativePath?)` exposes staged + unstaged unified diffs for Reviewer and User inspection.
- `createLocalCheckpointCommit()` stages and commits locally WITHOUT pushing to GitHub.
- `pushLocalCommits(policy: GitPushAuthorizationPolicy)` enforces explicit user approval OR verified Auto Push (`autoPushEnabled && testsPassed && reviewApproved`), returning structured visible/recoverable `GitOperationResult`.
- `safePullFromRemote()` blocks with `GitPullOutcome.BLOCKED_LOCAL_CHANGES` whenever local uncommitted modifications exist, and uses `--ff-only` when clean to prevent silent overwrites.
- Existing GitHub authentication and `IGitHubSyncCoordinator` interface remain intact.

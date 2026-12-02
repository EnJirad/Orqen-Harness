# 07 — Test Evidence

## Automated Test Suites Added (Real Filesystem & Real Git)
1. `app/src/test/java/com/jarves/mh/multiagent/workspace/LocalWorkspaceSyncTest.kt`
   - Scenarios 1–4: AI `write_file`, `edit_file`, `rename_file`, `delete_file` detected by `LocalWorkspaceWatcher` & `WorkspaceFileTreeEngine`.
   - Scenario 5: External shell/terminal file modification detected by `LocalWorkspaceWatcher`.
   - Scenarios 7–8: Clean open editor auto-reloads external changes; dirty editor preserves unsaved edits and flags `CONFLICT_DIRTY`; non-force save refuses clobber; `reloadLatestFromDisk` restores latest version.
   - Scenario 9: New nested directories dynamically registered and files inside detected.
   - Scenario 10: 520 files (>400) fully indexed in `computeFullFingerprint` and paginated via `listVisibleTreeNodes`.
   - Scenario 11: 12 directory levels (>7) detected by snapshot and tree engine.
   - Scenario 12: 20 rapid concurrent agent writes coalesced cleanly.
   - Scenarios 13–14: Project switching (`switchWorkspace`), watcher cleanup (`stop`), and recreation (`restart`).
   - Scenario 18: Canonical workspace path consistency (`team_workspaces/<projectId>` <-> `/workspace/<safeSlug>`), path traversal rejection, and safe remote artifact application.
2. `app/src/test/java/com/jarves/mh/multiagent/git/LocalFirstGitEngineTest.kt`
   - Scenario 6: `LiveEditorSyncEngine.save()` detected by `LocalFirstGitEngine.inspectLocalState()` and `getLocalDiff()`.
   - Scenario 15: Added / Modified / Deleted / Renamed detected before Push with 0 remote writes.
   - Scenario 16: Local checkpoint commit separated from Push; unauthorized push blocked; authorized push uploads exact commit to bare remote repo.
   - Scenario 17: `safePullFromRemote()` returns `BLOCKED_LOCAL_CHANGES` and preserves local file contents when remote advances; fast-forwards cleanly when local tree is clean.

## CI Execution Evidence
- Pending GitHub Actions run (updated after push).
- Local Gradle execution intentionally skipped per STRICT BUILD POLICY (GitHub-only CI).

# 07 — Test Evidence

## Part 1 Core Automated Test Suites (`78a549e`)
1. `app/src/test/java/com/jarves/mh/multiagent/workspace/LocalWorkspaceSyncTest.kt`
2. `app/src/test/java/com/jarves/mh/multiagent/git/LocalFirstGitEngineTest.kt`
   - Note: In GitHub Actions run `46934262299` (`26f120d`), `LocalFirstGitEngineTest > scenario17_remotePullNeverSilentlyDestroysLocalModifications` failed with `IllegalStateException at LocalFirstGitEngineTest.kt:183` (Part 1 scope; left untouched by Part 2).

## Part 2 UI & Workspace Sync Automated Test Suites
1. `app/src/test/java/com/jarves/mh/multiagent/ui/workspace/LocalWorkspaceFileWatcherTest.kt`
   - Real-time create/modify/rename/delete via `WatchService`
   - Dynamic recursive registration of newly created 10-level nested directories (>7 levels)
   - Concurrent 4-writer burst debouncing + `.git`/`build`/`node_modules`/`.gradle` exclusion
   - Project switching, watcher cleanup (`close()`), and recreation
   - Polling fallback across 450 files (>400 files)
2. `app/src/test/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceFileTreeAndEditorSyncTest.kt`
   - 550 files (>400) signature & pagination without 400-file limit
   - 10-level deep tree browsing, deep search, and stale expanded-dir pruning
   - Open clean editor auto-reload vs dirty editor unsaved-change protection (`CONFLICT`) + explicit reload
   - Atomic save, external deletion detection, `WorkspacePathValidator` boundary check, and zero-emoji UI labels
3. `app/src/test/java/com/jarves/mh/multiagent/ui/workspace/LocalGitStatusReaderTest.kt`
   - Porcelain v1 parsing (`ADDED`, `MODIFIED`, `DELETED`, `RENAMED`, `UNTRACKED`, `CONFLICTED`, ahead/behind)
   - Real temporary git repo + bare remote verification: atomic editor save -> `MODIFIED` detected -> `readDiff` unified diff -> local commit `commitsAhead == 1` without mutating remote

## CI Execution Evidence
- Run `46934262299` (`26f120d`): `WorkspaceFileTreeAndEditorSyncTest` and `LocalGitStatusReaderTest` passed; `LocalWorkspaceFileWatcherTest` failed `initializationError` (missing explicit `: Unit` return type on `runBlocking` expressions). Fixed and re-verifying on GitHub Actions.
- Local Gradle execution intentionally skipped per STRICT BUILD POLICY (GitHub-only CI).

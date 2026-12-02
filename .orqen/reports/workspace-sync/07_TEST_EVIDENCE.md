# 07 — Test Evidence

## Part 1 Core Automated Test Suites (`78a549e`, `fcdf53d`)
1. `app/src/test/java/com/jarves/mh/multiagent/workspace/LocalWorkspaceSyncTest.kt`
2. `app/src/test/java/com/jarves/mh/multiagent/git/LocalFirstGitEngineTest.kt`

## Part 2 UI & Workspace Sync Automated Test Suites (`26f120d`, `5f6f243`)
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

## Remote GitHub Actions CI Evidence
- **Run `46934262299`** (`26f120d`): Initial Part 2 compilation succeeded; `WorkspaceFileTreeAndEditorSyncTest` and `LocalGitStatusReaderTest` passed; `LocalWorkspaceFileWatcherTest` failed `initializationError` (missing explicit `: Unit` return types) and Part 1 `LocalFirstGitEngineTest.scenario17` failed (fixed in `fcdf53d`).
- **Run `46934782582`** (`5f6f243690da5d75548cdf23442857f22507a746`, `https://github.com/EnJirad/Orqen-Harness/actions/runs/46934782582`): **`completed / success`**
  - `Unit tests` (`./gradlew testOnlineDebugUnitTest --stacktrace --console=plain`): **`BUILD SUCCESSFUL in 2m 8s`** (`success`)
  - `Assemble debug APK` (`./gradlew assembleOnlineDebug --stacktrace --console=plain`): **`BUILD SUCCESSFUL in 44s`** (`success`)
  - `Upload APK` & `Upload test reports`: **`success`**
- Local Gradle execution intentionally skipped per STRICT BUILD POLICY (GitHub-only CI).

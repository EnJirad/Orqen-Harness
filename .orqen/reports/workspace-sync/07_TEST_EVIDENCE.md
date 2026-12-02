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

## Part 3 End-to-End Integration Test Suite (`ffb3425`, `d3078ba`)
1. `app/src/test/java/com/jarves/mh/multiagent/workspace/WorkspaceSyncEndToEndIntegrationTest.kt`
   - `atomicTempFilesFromBothAgentToolsAndLiveEditorAreIgnoredByWatcherAndTree`: verifies `.orqen.tmp.*` (`WorkspaceAtomicIo`) and `.orqen-tmp-*` (`LiveFileEditorSyncController`) are mutually ignored by Part 1 `WorkspaceFileTreeEngine`, Part 2 `WorkspaceFileTreeLoader`, and `LocalWorkspaceFileWatcher`.
   - `endToEndLocalFirstPipelineAgentToWatcherToEditorToGitCommitPushAndSafePull`: exercises `CanonicalWorkspaceResolver` -> `WorkspaceToolExecutor` -> `LocalWorkspaceFileWatcher` -> `LiveFileEditorSyncEngine` (clean auto-reload + dirty conflict guard + atomic save) -> `LocalGitStatusReader` & `LocalFirstGitEngine` -> `GitHubSyncCoordinator.commitCheckpointLocally` (remote untouched) -> unauthorized push block -> explicit-approval push -> `safePullFromRemote` protecting dirty local edits.
   - `remoteExecutionHttpArtifactsSyncAtomicallyIntoCanonicalWorkspaceAndTriggerWatcher`: real localhost `ServerSocket` HTTP test verifying `HttpRemoteExecutionTransport.syncArtifactsToLocalWorkspace` SHA-256 verification, rejection of corrupted/traversal/`.git` paths, atomic local application, and immediate `LocalWorkspaceFileWatcher` + `WorkspaceFileTreeLoader` detection.
   - `pollingFallbackDeterministicAcross450FilesWithoutStartupRace`: 3 consecutive iterations over 450 files confirming deterministic `POLL_SYNC` detection of file #451 immediately after `WatcherTransportMode.POLLING_FALLBACK` is published.

## Remote GitHub Actions CI Evidence
- **Run `46934262299`** (`26f120d`): Initial Part 2 compilation succeeded; `WorkspaceFileTreeAndEditorSyncTest` and `LocalGitStatusReaderTest` passed; `LocalWorkspaceFileWatcherTest` failed `initializationError` (missing explicit `: Unit` return types) and Part 1 `LocalFirstGitEngineTest.scenario17` failed (fixed in `fcdf53d`).
- **Run `46934782582`** (`5f6f243690da5d75548cdf23442857f22507a746`, `https://github.com/EnJirad/Orqen-Harness/actions/runs/46934782582`): **`completed / success`**
  - `Unit tests` (`./gradlew testOnlineDebugUnitTest --stacktrace --console=plain`): **`BUILD SUCCESSFUL in 2m 8s`** (`success`)
  - `Assemble debug APK` (`./gradlew assembleOnlineDebug --stacktrace --console=plain`): **`BUILD SUCCESSFUL in 44s`** (`success`)
  - `Upload APK` & `Upload test reports`: **`success`**
- **Run `46939457339`** (`35bc6ef07d239b2678a2176dde7165a4f4c2a565`, `https://github.com/EnJirad/Orqen-Harness/actions/runs/46939457339`): **`completed / success`** (watcher baseline-signature race & async editor reconcile race fix).
- **Run `46941003172`** (`ffb3425089de6ce479ab5145ec992f8ce4a0e7b0`, `https://github.com/EnJirad/Orqen-Harness/actions/runs/46941003172`): `completed / failure` — main Kotlin sources compiled cleanly; `:app:compileOnlineDebugUnitTestKotlin` failed on missing `expandedDirs` argument in `WorkspaceSyncEndToEndIntegrationTest.kt:96` (fixed in `d3078ba`).
- **Run `46943404117`** (`d3078ba189dfd3d22c5c60687c5d540cfaf1a101`, `https://github.com/EnJirad/Orqen-Harness/actions/runs/46943404117`): **`completed / success`**
  - `Unit tests` (`./gradlew testOnlineDebugUnitTest --stacktrace --console=plain`): **`BUILD SUCCESSFUL in 2m 13s`** (`success`)
  - `Assemble debug APK` (`./gradlew assembleOnlineDebug --stacktrace --console=plain`): **`BUILD SUCCESSFUL in 46s`** (`success`)
  - `Upload APK` (`orqen-online-debug-apk`, `22,091,000` bytes): **`success`**
  - `Upload test reports` (`unit-test-reports`, `260,883` bytes): **`success`**
- Local Gradle execution intentionally skipped per STRICT BUILD POLICY (GitHub-only CI).

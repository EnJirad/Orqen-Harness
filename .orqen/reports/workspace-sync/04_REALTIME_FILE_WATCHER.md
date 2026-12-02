# 04 — Real-Time File Watcher

## Part 1 Core Implementation
- `app/src/main/java/com/jarves/mh/multiagent/workspace/LocalWorkspaceWatcher.kt`
  - Native `java.nio.file.WatchService` with recursive directory registration, automatic `ENTRY_CREATE` registration for nested directories, `.git`/`node_modules`/`build`/`.gradle`/temp exclusion, burst debouncing (`120ms`), and bounded polling fallback (`3_000ms`).

## Part 2 UI Watcher Integration
- `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/LocalWorkspaceFileWatcher.kt`
- `app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt`
- Keeps monitoring active in `TeamFilesTab` even while `selectedFile != null` (removed the `if (selectedFile != null) return@LaunchedEffect` early exit).
- Handles watcher lifecycle cleanly across project switching (`remember(workspaceDir.canonicalPath)`), screen exit (`DisposableEffect.onDispose { watcher.close() }`), and Android process/foreground recovery (`Lifecycle.Event.ON_RESUME` triggers `watcher.requestImmediateResync()`).
- Displays live transport mode (`Live Sync` / `Polling Fallback`) and manual Refresh action in `WorkspaceSyncStatusBar`.
- **Note:** On-device Android OEM background/doze WatchService longevity is marked `DEVICE-VERIFICATION-REQUIRED`.

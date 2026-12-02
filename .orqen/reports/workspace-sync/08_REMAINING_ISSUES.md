# 08 — Remaining Issues & Scope Boundaries

## Disjoint Core-Engine & Integration Items (Outside Part 2 Scope)
- **Part 1 / Part 3 Scope:** Core engine files (`WorkspaceToolExecutor.kt`, `TeamAgentRunner.kt`, `GitCoordinator.kt`, `GitHubSyncCoordinator.kt`, `HttpRemoteExecutionTransport.kt`, `MainViewModel.kt`, `RuntimeInstaller.kt`) are intentionally unmodified by Part 2 (`asgn-b9d38e62-d`) to remain strictly disjoint.
  - Specifically, end-to-end PRoot command execution, agent `WorkspaceToolExecutor` turn tests, remote-artifact download into local `workspaceDir`, and non-destructive pull/push policy in `GitHubSyncCoordinator` / `MainViewModel` must be verified in Part 1 / Part 3.

## Android Runtime Behavior (`DEVICE-VERIFICATION-REQUIRED`)
- `DEVICE-VERIFICATION-REQUIRED`: `java.nio.file.WatchService` (`inotify`) behavior inside Android app sandbox (`filesDir/team_workspaces/<projectId>`) when PRoot processes modify files concurrently on physical hardware (Android kernel inotify limits and background/doze lifecycle transitions `ON_PAUSE` -> `ON_RESUME`).
- `DEVICE-VERIFICATION-REQUIRED`: Compose UI interactive verification on device (WebView preview hot-reload rendering, APK install chip flow, and `LocalGitStatusDialog` diff scrolling on screen).

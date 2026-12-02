# 08 — Remaining Issues & Next-Part Handoff

## Scope Boundary (Part 1 Core Logic Complete; Part 2 UI Wiring Next)
1. **UI Integration (`TeamWorkspaceScreen.kt` & `MainViewModel.kt`) — Deferred to Part 2 (UI Components & Screens)**
   - Wire `LocalWorkspaceWatcher`, `WorkspaceFileTreeEngine`, `LiveEditorSyncEngine`, and `LocalFirstGitEngine` into `TeamWorkspaceScreen.kt` so:
     - File monitoring continues when `selectedFile != null`.
     - Open editor displays conflict/outdated banners with "Reload Latest Version" and "Overwrite" actions.
     - Files tab uses paginated `WorkspaceFileTreeEngine` instead of the 400-entry loop and includes a Manual Refresh action.
     - Dashboard displays canonical workspace path and `MainViewModel.kt:550` uses per-project canonical workspace for `GitCoordinator`.
2. **Android Device Verification (`DEVICE-VERIFICATION-REQUIRED`)**
   - Verify `LocalWorkspaceWatcher` inotify behavior across Android OEM process recovery / Doze mode on physical device.
   - Verify PRoot host-to-guest bind mount live visibility with real `libproot.so` binary on ARM64 device.

# 08 — Remaining Issues & Next-Part Handoff

## External / Part 3 Scope (Disjoint from Part 2)
- **Part 3 ViewModel & Remote Host Integration (`MainViewModel.kt`, `HttpRemoteExecutionTransport.kt`):**
  - Wire `CanonicalWorkspaceResolver` / `LocalFirstGitEngine` into `MainViewModel.kt` (including replacing `MainViewModel.kt:550` non-team root for `GitCoordinator` and hooking `applyRemoteArtifacts` if remote execution is active).
  - Note: Part 1's earlier `LocalFirstGitEngineTest.scenario17` CI failure was fixed in `fcdf53d` and passed in GitHub Actions run `46934782582`.

## Android Device Verification (`DEVICE-VERIFICATION-REQUIRED`)
- `DEVICE-VERIFICATION-REQUIRED`: Verify `WatchService` (`inotify`) behavior inside Android app sandbox (`filesDir/team_workspaces/<projectId>`) across OEM Doze / process recovery (`ON_PAUSE` -> `ON_RESUME`) and concurrent PRoot `libproot.so` file writes on physical ARM64 hardware.
- `DEVICE-VERIFICATION-REQUIRED`: Interactive UI verification on device (Compose editor conflict banner, `LocalGitStatusDialog` diff viewer, WebView live reload, APK install chip).

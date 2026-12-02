# 08 — Remaining Issues & Next-Part Handoff

## External / Part 1 & Part 3 Items (Disjoint from Part 2)
1. **Part 1 Test Failure Observed on CI (`LocalFirstGitEngineTest.scenario17_remotePullNeverSilentlyDestroysLocalModifications`):**
   - Observed in GitHub Actions run `46934262299` (`LocalFirstGitEngineTest.kt:183`). Owned by Part 1 (`78a549e`); kept untouched by Part 2 (`asgn-b9d38e62-d`) to preserve strict disjoint ownership.
2. **Part 3 ViewModel & Remote Host Integration (`MainViewModel.kt`, `HttpRemoteExecutionTransport.kt`):**
   - Wire `CanonicalWorkspaceResolver` / `LocalFirstGitEngine` into `MainViewModel.kt` (including replacing `MainViewModel.kt:550` non-team root for `GitCoordinator` and hooking `applyRemoteArtifacts` if remote execution is active).

## Android Device Verification (`DEVICE-VERIFICATION-REQUIRED`)
- `DEVICE-VERIFICATION-REQUIRED`: Verify `WatchService` (`inotify`) behavior inside Android app sandbox (`filesDir/team_workspaces/<projectId>`) across OEM Doze / process recovery (`ON_PAUSE` -> `ON_RESUME`) and concurrent PRoot `libproot.so` file writes on physical ARM64 hardware.
- `DEVICE-VERIFICATION-REQUIRED`: Interactive UI verification on device (Compose editor conflict banner, `LocalGitStatusDialog` diff viewer, WebView live reload, APK install chip).

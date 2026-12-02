# 08 — Remaining Issues & Device Verification

## Part 3 Integration Status
- `MainViewModel.kt`, `PocketDevApp.kt`, `TeamWorkspaceScreen.kt`, `WorkspaceSyncUiComponents.kt`, `AiUniverse3DScreen.kt`, and `HttpRemoteExecutionTransport.kt` are now unified on `CanonicalWorkspaceResolver`, `GitPushAuthorizationPolicy`, `commitTeamProjectLocally`, `safePullTeamProjectFromGit`, and `syncArtifactsToLocalWorkspace`.

## Android Device Verification (`DEVICE-VERIFICATION-REQUIRED`)
- `DEVICE-VERIFICATION-REQUIRED`: Verify `WatchService` (`inotify`) behavior inside Android app sandbox (`filesDir/team_workspaces/<projectId>`) across OEM Doze / process recovery (`ON_PAUSE` -> `ON_RESUME`) and concurrent PRoot `libproot.so` file writes on physical ARM64 hardware.
- `DEVICE-VERIFICATION-REQUIRED`: Interactive UI verification on device (Compose editor conflict banner, `LocalGitStatusDialog` Commit Local / Safe Pull / Diff viewer, WebView live reload, APK install chip).

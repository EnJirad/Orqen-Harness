# Handoff — Owner requests status

All four Owner requests from the previous session are **implemented, compiled and unit-tested**
(2026-12-01). This file replaces the earlier "not done yet" handoff.

## 1. "Continue install" for an interrupted tool stack — DONE

- `runtime/RuntimeSetupService.kt` → `DevStackResumeState` persists interrupted stacks in
  `SharedPreferences("devstack-resume")`, restored in `MainViewModel.init`.
- `ui/MainViewModel.kt` — `AppUiState.interruptedDevStacks` is marked when an install starts and
  cleared only on success (`lastOutcomeSuccess`).
- `ui/SettingsScreenModern.kt` — the button renders `action_install`, or `action_continue_install`
  (ติดตั้งต่อ) when the stack is in `interruptedDevStacks`. The old "Add" label is gone.

## 2. Install several stacks at once (queue) — DONE

- `ui/MainViewModel.kt` — `devStackInstallQueue: ArrayDeque<DevStack>`; `installDevStack` enqueues
  when the single installer is busy, `drainDevStackQueue()` starts the next stack when a run
  finishes, `installAllDevStacks()` queues every missing stack.
- `ui/SettingsScreenModern.kt` — the install button is enabled for every not-yet-installed stack;
  queued rows show "Queued" (`tools_queued`).

## 3. Automatic resume when the network returns — DONE

- `ui/MainViewModel.kt` — `startNetworkRecoveryMonitor()` registers a
  `ConnectivityManager.NetworkCallback` in `init`; `resumeAfterNetworkReturned()` waits 2.5 s for
  DNS/Wi-Fi to settle, then resumes paused AI Team work (`resumeTeamWork`) and advertises
  "Continue install" for half-installed stacks.
- Idempotent by construction: it only acts when `teamIsPaused && !teamIsRunning`, and recovery
  itself still deduplicates by task id and honours `RecoveryPolicy.maxRecoveryAttempts`.

## 4. Chat turn continues by itself instead of stopping — DONE

- `ui/ChatContinuationPolicy.kt` — `promisesOnly()` (TH/EN) + `MAX_CONTINUATIONS = 2`.
  A reply that asks the Owner a question or already lists findings is never continued.
- `ui/MainViewModel.kt` — `launchConcurrentAgentChatTurn` re-invokes itself with a
  "deliver the ACTUAL answer" hint while the typing indicator stays up.

## The original install failure — DONE

`actual Oxffffc84c != expected 0x00001f8b` was the guest extracting a torn `.part` file.
`runtime/ArchiveHeaderValidator.kt` now verifies the magic bytes of every finished transfer;
`RuntimeInstaller.downloadToFile`/`downloadVerified` delete a damaged result and restart from zero
(4 attempts), and `cleanupCorruptPartialDownloads()` self-heals leftovers from older builds.

## Verification (this is the gate the previous session could not run)

```
:app:testOnlineDebugUnitTest   587 tests / 68 suites, 0 failures  (exit 0)
:app:assembleOnlineDebug       BUILD SUCCESSFUL, APK 77 MB        (exit 0)
```

See `.ai/orqen-upgrade/test-results.md` for commands, durations and the APK hash.

## Remaining gaps (not code defects)

- Real-device checks: live network drop/reconnect, multi-stack queue against real downloads,
  backup → restore. The queue and connectivity paths need an Android `Context`, so they have no
  JVM unit test.
- The native build requires the `third_party/proot` and `third_party/libandroid-shmem` submodules;
  a fresh clone must run `git submodule update --init --recursive` (CI already does).
- Previously shipped and still true: completion-driven builds, review-evidence gate, tolerant
  tool-call parsing (DSML markup stripped), `BuildModePolicy` forcing GitHub Actions builds for
  agents, stable CI signing key in `ci/debug.keystore`.

## Delivery — release v1.0.11 is published

The repository had **no releases at all**, so `APP_UPDATE_MANIFEST_URL`
(`releases/latest/download/orqen-update.json`) returned 404 and in-app updates could never work,
however green CI was. This is now fixed end to end:

| Item | Value |
|---|---|
| Release | https://github.com/EnJirad/Orqen-Harness/releases/tag/v1.0.11 |
| Commit | `09c5035` (CI run 46660022068, success) |
| APK asset | `orqen-online.apk`, 73,816,482 bytes |
| sha256 | `1b74df11f3f09888c0cb713b9afc79bf026e6785ed09b605faa005b6d7f4507b` |
| Manifest | `orqen-update.json` (versionCode 12) attached to the release and tracked in the repo |
| Signing | pinned CI debug key `ci/debug.keystore`, installs over the previous build |

`versionCode` was 11, and `AppUpdater` ignores anything `<= BuildConfig.VERSION_CODE`, so the bump
to 12 / 1.0.11 is what makes the published build offerable at all. Note the repo's `orqen-update.json`
is documentation; the app reads the release asset.

**Not done (blocked):** the workflow still only uploads run artifacts and does not publish a release
itself. Automating that needs a commit touching `.github/workflows/`, and the available `gh` token
has scopes `gist, read:org, repo` — **no `workflow` scope** — so such a push is rejected. Either add
the scope (`gh auth refresh -s workflow`) or publish manually from the run artifact.

## Verification rules for the next session

Run `gradle :app:testOnlineDebugUnitTest :app:assembleOnlineDebug` (or push and read the CI run)
before claiming anything complete. A parser or UI change without a test run has broken suites
before.

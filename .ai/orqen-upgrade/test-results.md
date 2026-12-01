# ORQEN Upgrade v3.0 — Test results

Only runs that actually executed are listed here.

## Full Gradle gate — executed 2026-12-01 (ARM64 device/workspace, JDK 17, SDK 36, NDK 28)

Command:

```bash
git submodule update --init --recursive   # proot + libandroid-shmem were missing, see note below
gradle :app:testOnlineDebugUnitTest :app:assembleOnlineDebug
```

| Gate | Result | Exit | Duration |
|---|---|---|---|
| `:app:testOnlineDebugUnitTest` | **587 tests / 68 suites, 0 failures, 0 errors, 0 skipped** | 0 | 4m 29s (cold), 8m 21s (with rebuild) |
| `:app:assembleOnlineDebug` | **BUILD SUCCESSFUL**, APK produced | 0 | 3m 04s |

APK: `app/build/outputs/apk/online/debug/app-online-debug.apk` (77 MB, 291 entries,
`lib/arm64-v8a/libproot.so`, `libprootloader.so`, `libtalloc.so`, `libandroid-shmem.so` present).
sha256 `15944859a1c83d89183084d13f8d56c3d2491d4535bbbc2dc2696407f1aafeb8`.

**Note on the first failed build:** CMake rejected the native build because `third_party/proot` and
`third_party/libandroid-shmem` were empty (submodules not checked out) — not a code defect. After
`git submodule update --init --recursive` the same command succeeded. CI already checks out with
`submodules: recursive`.

## GitHub Actions — executed 2026-12-01

| Run | Commit | Result |
|---|---|---|
| [46657978333](https://github.com/EnJirad/Orqen-Harness/actions/runs/46657978333) | `971f4f5` | success — tests + APK, artifact `orqen-online-debug-apk` (21 MB zipped) |
| [46660022068](https://github.com/EnJirad/Orqen-Harness/actions/runs/46660022068) | `09c5035` | success — tests + APK, published as release `v1.0.11` |

Release verification (2026-12-01): `releases/latest/download/orqen-update.json` returns HTTP 200 with
`versionCode: 12`; the published `orqen-online.apk` downloaded again from the release URL is
73,816,482 bytes and hashes to
`1b74df11f3f09888c0cb713b9afc79bf026e6785ed09b605faa005b6d7f4507b`, matching the manifest.

## New regression suites added with the 2026-12-01 fixes

| Suite | Tests | Covers |
|---|---|---|
| `ChatContinuationPolicyTest` | 7 | "let me check" replies continue; questions/findings never do; length cap; 2-turn budget |
| `ArchiveHeaderValidatorTest` | 7 | gzip/zstd/zip/xz magic, truncated file, empty file, unknown extension, case-insensitive suffix |

## Earlier runs (kept for history)

### Pure-Kotlin engines (compiled with kotlinc, run on the JVM)

| Suite | Result | Exit |
|---|---|---|
| `ReviewProtocol` + `ReviewEvidenceGate` (9 assertions) | 9/9 pass | 0 |
| `SiveVerification` + `SiveRuntime` (45 assertions) | 45/45 pass | 0 |
| `VerificationLedger` + `ExecutionStallDetector` (15 assertions) | 15/15 pass | 0 |

## Still not executed — needs a real device

- Instrumentation / real-device workflows: long conversation, multi-agent swarm, large file open,
  background→foreground transitions, Git push, permission enforcement, notification behaviour,
  full backup → uninstall → reinstall → restore.
- Live network drop → reconnect behaviour of the new `NetworkCallback` path (logic reviewed and
  compiled, but only a device can exercise a real hand-off).
- Multi-stack install queue against real release downloads (single-stack install path is covered by
  the installer changes, but the queue has no JVM-level test because it depends on Android `Context`).

## How to run the real gate

```bash
git submodule update --init --recursive
gradle :app:testOnlineDebugUnitTest :app:assembleOnlineDebug
```

Record the exit codes and durations in this file; do not claim a pass without them.

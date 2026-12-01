# ORQEN Upgrade v3.0 — Test results

Only runs that actually executed are listed here.

## Executed on this device

### Pure-Kotlin engines (compiled with kotlinc, run on the JVM)

| Suite | Result | Exit |
|---|---|---|
| `ReviewProtocol` + `ReviewEvidenceGate` (9 assertions) | 9/9 pass | 0 |
| `SiveVerification` + `SiveRuntime` (45 assertions) | 45/45 pass | 0 |
| `VerificationLedger` + `ExecutionStallDetector` (15 assertions) | 15/15 pass | 0 |

Coverage highlights: timeout cannot approve; error cannot approve; prose mention cannot approve;
fenced block ignored; wrong commit rejected; missing evidence rejected; cache hit requires identical
inputs; expired/external evidence never reused; artifact must match commit and checksum; long but
progressing execution is never "stalled"; duplicate build prevented; cache hit rate computed.

### Syntax verification (kotlinc parse, no classpath)

| File | Syntax errors |
|---|---|
| `CodeAndMarkdownViewer.kt` | 0 |
| `PocketDevApp.kt` | 0 |
| `MainViewModel.kt` | 0 |
| `AgentScreen.kt` | 0 |
| `SettingsScreenModern.kt` | 0 |
| `WorkspaceToolExecutor.kt` | 0 |
| `RuntimeInstaller.kt` | 0 |
| `AndroidBuildSupport.kt` | 0 |
| `AutonomousSupervisorEngine.kt` | 0 |
| `PersistentTaskOrchestrator.kt` | 0 |
| `ResultVerifier.kt` | 0 |
| `RuntimeStepExecutionAdapter.kt` | 0 |
| `WebIntelligence.kt` | 0 |
| `VerificationLedger.kt` | 0 |
| Test sources (4 files) | 0 |

## Not executed — requires a machine with the Android SDK

- `./gradlew assembleDebug` (no APK produced in this environment)
- `./gradlew testDebugUnitTest` (JUnit suites are written but never run)
- Instrumentation / real-device workflows: long conversation, multi-agent swarm, large file open,
  background→foreground transitions, Git push, permission enforcement, notification behaviour,
  full backup → uninstall → reinstall → restore.

## How to run the real gate

```bash
scripts/run-sive-unit-tests.sh          # SIVE unit suites
./gradlew testDebugUnitTest             # full JVM unit tests
./gradlew assembleDebug                 # build gate
```

Record the exit codes and durations in this file; do not claim a pass without them.

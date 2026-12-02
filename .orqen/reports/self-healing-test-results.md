# ORQEN Self-Healing Execution — Test Results

> **Executed on:** 2026-12-02  
> **Base commit:** `ea46ff8652c2890c75920218ec41a0eb97850471`  
> **Build policy:** JVM unit tests only (`:app:testOnlineDebugUnitTest`); no local Android APK build performed (GitHub Actions handles APK builds).

---

## 1. Command Executed

```bash
timeout 10m gradle -Dorg.gradle.jvmargs= --no-daemon --max-workers=2 --offline \
  --init-script /root/.gradle/init.d/pocketdev-android.gradle \
  -Pandroid.aapt2FromMavenOverride=/root/android-sdk/build-tools/35.0.0/aapt2 \
  :app:testOnlineDebugUnitTest \
  --tests "com.jarves.mh.multiagent.AutoUnblockAndCycleRecoveryTest" \
  --tests "com.jarves.mh.multiagent.PartA2AutonomousSupervisorTest" \
  --tests "com.jarves.mh.multiagent.Phase5AndroidRecoveryTest" \
  --tests "com.jarves.mh.multiagent.engine.SiveVerificationTest" \
  --console=plain
```

**Result:** `BUILD SUCCESSFUL in 3m 29s` (exit code `0`) — **40 tests executed, 40 passed, 0 failed**.

---

## 2. Suites Verified

| Test Suite | Tests | Status | What It Proves |
| --- | --- | --- | --- |
| `AutoUnblockAndCycleRecoveryTest` | 9 | **PASS** | Incident `T-619B2EE8` 6m23s vs 3,678,310ms time accounting & rolling reset; `resetForNewCycle` clearing repair/expansion ceilings; empty model response marked `isIncomplete = true`; blank final turn after tool call triggers follow-up summary & preserves files; `ProcessRecoveryCoordinator` auto-resuming blocked `T-619B2EE8` without repeating completed steps; hard user blocks (invalid API key) staying blocked; concurrent lease exclusion & expiry reclamation; idempotent step reconciliation; `BLOCKED -> RECOVERING` transition & jittered backoff. |
| `PartA2AutonomousSupervisorTest` | 5 | **PASS** | Watchdog stall detection & deduplication, 429/5xx provider failover, Supervisor model fallback preserving task state, owner approval/pause/cancel boundaries, end-to-end autonomous task completion with review, tests & restart persistence. |
| `Phase5AndroidRecoveryTest` | 6 | **PASS** | Android process death recovery, checkpoint validation, partial write blocking, lease reclamation, policy modes, and deduplicated recovery scheduling. |
| `SiveVerificationTest` | 20 | **PASS** | Change impact analysis, verification planning, cache invalidation, artifact integrity, heartbeat evaluation, timeout budgets, deduplication, and metrics. |

---

## 3. Remaining Environment Limitations

- Live Android device tests (real WorkManager/JobScheduler wakeups across Doze, real force-stop + reopen, live provider disconnects) require a physical Android device or CI instrumentation run.
- Task `T-619B2EE8`'s device-local SQLite DB (`orqen_tasks.db`) and workspace files are on the Owner's device, not in this git checkout; its recovery path is verified deterministically via `startupReconciliationResumesBlockedT619B2EE8WithoutRepeatingCompletedSteps`.

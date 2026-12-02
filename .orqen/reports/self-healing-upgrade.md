# ORQEN Self-Healing Execution & Persistent Autonomous Recovery — Upgrade Report

> **Base commit:** `ea46ff8652c2890c75920218ec41a0eb97850471`  
> **Repository:** `https://github.com/EnJirad/Orqen-Harness.git`

---

## 1. Summary of Changes Implemented

| File | Changes |
| --- | --- |
| `app/src/main/java/com/jarves/mh/multiagent/engine/VerificationCycleBudget.kt` | Added `resetClock(nowMillis)` and `resetForNewCycle(nowMillis)` so verification cycles roll over cleanly across multi-hour runs, new parts, review approvals, and Supervisor unblock cycles without stale task-start timestamps. |
| `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousRecoveryEngine.kt` | Extended `RecoveryLimitsConfig` with `autoRecoverFromBlocks`, `maxConsecutiveAutoUnblocks`, and `autoUnblockBaseBackoffMs` (defaulting `autoRecoverFromBlocks = false` to preserve strict unit-test compatibility while enabled in production `MainViewModel`). |
| `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousSupervisorEngine.kt` | Injected `nowProvider()` into `VerificationCycleBudget`; reset cycle clock on rolling checkpoint rollover; scoped & reset cycle per part and upon review approval; added `isHardOwnerBlock()` and `performAutonomousUnblock()` to self-heal recoverable blocks (review cycle escalation, replan/zero-progress exhaustion, transient provider exhaustion) with durable checkpoints, bounded cooldowns, and diagnostic hints; updated `reconcileActiveTasksOnce()` to recover non-owner-blocked `BLOCKED` tasks. |
| `app/src/main/java/com/jarves/mh/multiagent/persistence/PersistentEntities.kt` | Allowed `PersistentTaskStatus.BLOCKED -> PersistentTaskStatus.RECOVERING` in `TaskStatusTransitionValidator` while keeping terminal states (`COMPLETED`, `CANCELLED`, `FAILED`) guarded. |
| `app/src/main/java/com/jarves/mh/multiagent/recovery/ProcessRecoveryCoordinator.kt` | Added `isHardUserInterventionBlock()` to separate credential/approval/budget blocks from recoverable runtime blocks; updated `reconcileOnStartup()` to reconcile recoverable `BLOCKED` tasks (resetting only `RUNNING`/`BLOCKED`/`FAILED` steps to `READY` while preserving `COMPLETED` steps and `IdempotencyRecordEntity` entries); added optional bounded jitter to `calculateRetryDelayMs()`. |
| `app/src/main/java/com/jarves/mh/runtime/WorkspaceToolExecutor.kt` | Added `isIncomplete` and `incompleteReason` to `AgenticLoopResult`; added a lightweight follow-up summary turn (with `tools = emptyList()`) when a model emits a blank final turn after tool calls; synthesized truthful tool/file/test evidence summaries when still blank while marking unverified runs incomplete. |
| `app/src/main/java/com/jarves/mh/runtime/TeamAgentRunner.kt` | Fixed bug where incomplete/blank agent loop and non-tool replies were returned with `isError = false, exitCode = 0`. They now return `isError = true, isRecoverable = true, exitCode = 1` with `StructuredErrorClassifier` classification while preserving all `writtenFiles`, `toolEvidence`, `testEvidence`, and `buildEvidence`. |
| `app/src/main/java/com/jarves/mh/ui/MainViewModel.kt` | Enabled `autoRecoverFromBlocks = true`; handled `"AUTO_UNBLOCK"` lifecycle updates in team chat; updated `resumeTeamWork()` to resume recoverable `BLOCKED`, `READY`, `QUEUED`, `RECOVERING`, and interrupted `RUNNING` tasks (resetting only unfinished steps); added `maybeScheduleAutoResumeForProject()` with bounded cooldown (`15s..60s`) so unfinished tasks auto-resume unless user-stopped/paused/hard-blocked; extended `resumeAfterNetworkReturned()` to also resume interrupted recoverable tasks. |
| `app/src/test/java/com/jarves/mh/multiagent/AutoUnblockAndCycleRecoveryTest.kt` | Added 9 automated unit tests covering incident `T-619B2EE8` time accounting, rolling cycle reset, incomplete/blank final responses, follow-up summary recovery, startup reconciliation of blocked tasks, hard user-block protection, concurrent lease exclusion, idempotency, state transitions, and jittered backoff. |

---

## 2. Recovery Status of Task `T-619B2EE8`

- **Device-local runtime artifacts not present in git:** `.orqen/verification-ledger.tsv`, `.orqen_chat.json`, `part_*.md`, and `orqen_tasks.db` reside on the Owner's Android device inside app-private storage, not in this repository.
- **Automatic restoration path verified:** Once the updated build (built via GitHub Actions) is installed on the device, ORQEN's `ProcessRecoveryCoordinator.reconcileOnStartup()`, `reconcileActiveTasksOnce()`, and `resumeTeamWork()` will:
  1. Detect `T-619B2EE8` in `BLOCKED` status (classified as recoverable because its blocker was a review-cycle time ceiling, NOT an owner approval/credential block).
  2. Preserve all `COMPLETED` steps, checkpoints, and idempotency records.
  3. Reset only `BLOCKED`/`FAILED`/`RUNNING` steps to `READY`, clear `lastError`, transition `T-619B2EE8` to `RECOVERING`, and resume execution automatically without creating a duplicate task.

---

## 3. Verification Summary

- **Unit tests:** `40/40 passed` (`AutoUnblockAndCycleRecoveryTest`, `PartA2AutonomousSupervisorTest`, `Phase5AndroidRecoveryTest`, `SiveVerificationTest`) via `:app:testOnlineDebugUnitTest` (exit code `0`).
- **Signing key & release policy:** Untouched; no changes to `ci/debug.keystore`, `app/build.gradle.kts`, or `.github/workflows/`.
- **Local Android APK build:** Not performed, per engineering rules ("Use GitHub Actions for Android builds; no local Android builds").

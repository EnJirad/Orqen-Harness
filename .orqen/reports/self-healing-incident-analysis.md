# ORQEN Self-Healing Incident Analysis — Task `T-619B2EE8`

> **Base commit investigated:** `ea46ff8652c2890c75920218ec41a0eb97850471` (`origin/main`)  
> **Project:** `Orqen-Harness` (`https://github.com/EnJirad/Orqen-Harness.git`)  
> **Incident Task ID:** `T-619B2EE8`  
> **Note on `.ai/office/QUICK_START.md`:** Not present in this repository; reviewed `.ai/orqen-upgrade/handoff.md`, `.orqen/reports/core-agent-upgrade.md`, and the live runtime/supervisor/persistence sources instead.

---

## 1. Incident Summary

Observed sequence in project chat (all three messages emitted at `6:23`):

1. **Dev:**
   - Reported completion: `"ทำงานเสร็จแล้วครับ: Fix review feedback: Part 2 Review & QA: State Management & Persistence"`
   - Summary: `"No final answer was produced by the agent loop; the step is not verified."`
   - Modified files: `verification-ledger.tsv`, `.orqen_chat.json` (ORQEN internal metadata only).
2. **SPV:**
   - `"[SPV] Delegated Step 2/10 (Part 1 Review & QA: Core Engine & Data Models) to Tester."`
3. **SPV (Terminal Halt):**
   - `"สถานะงานโปรเจกต์ 'Orqen-Harness' [BLOCKED] (T-619B2EE8): Review cycle escalation: Verification cycle exceeded its 3600000ms ceiling (3678310ms elapsed). Escalating to the Supervisor instead of extending the cycle."`

After message #3, all AI agents stopped, `teamIsRunning` became `false`, the foreground service shut down, and the project remained permanently halted in `BLOCKED`.

---

## 2. Exact Root Causes (Source-Code Evidence)

### RC-1: Task-Wide Wall-Clock `VerificationCycleBudget` Never Reset Across Rolling Checkpoints or Parts

- **Files:**
  - `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousSupervisorEngine.kt` (original lines 590–595, 673–695, 1685–1704)
  - `app/src/main/java/com/jarves/mh/multiagent/engine/VerificationCycleBudget.kt` (original lines 45, 87–128)
- **Mechanism:**
  - `superviseTask()` created **one** `VerificationCycleBudget` instance at the very start of the entire task, defaulting to `startedAtMillis = System.currentTimeMillis()` (wall clock, not injectable `nowProvider()`, not monotonic) and `maxDurationMs = 60 * 60 * 1000L` (`3,600,000ms` = 1 hour).
  - Although `AutonomousSupervisorEngine` enabled Continuous Rolling Execution (`autoContinueAfterCheckpoint = true` in `MainViewModel.kt:873`) and rolled over `windowStartedAt` and `sessionActiveExecutionMs` past 1 hour (lines 674–695), it **never reset `verificationCycle`'s clock** on checkpoint rollover, **never scoped `verificationCycle` per part/review**, and **never reset `verificationCycle`** after a review was approved.
  - Furthermore, because `VerificationCycleBudget` subtracted raw `System.currentTimeMillis()`, any Android Doze/sleep suspension, background pause, or earlier part's execution time accumulated directly into `elapsed`. Thus even when the visible review burst happened within minutes (`6:23`), `now - startedAtMillis` had already reached `3,678,310ms` (`> 3,600,000ms`), causing the very next review rejection to immediately return `BudgetVerdict.ESCALATE`.

### RC-2: "Escalating to the Supervisor" Immediately Terminated the Project as `BLOCKED`

- **Files:**
  - `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousSupervisorEngine.kt` (original lines 1641, 1687, 1698, 1703, 2197, 2296–2304, 2795–2805)
  - `app/src/main/java/com/jarves/mh/ui/MainViewModel.kt` (original lines 7809–7815, 7872–7935, 8377–8383)
- **Mechanism:**
  - `VerificationCycleBudget` returned `BudgetVerdict.ESCALATE` with the message *"Escalating to the Supervisor instead of extending the cycle"*, expecting the Supervisor to diagnose and recover.
  - Instead, `AutonomousSupervisorEngine` handled every escalation with `return blockTask(task, ...)`, setting `PersistentTaskStatus.BLOCKED`, exiting `superviseTask()`, and returning control to `MainViewModel`.
  - `MainViewModel`'s `finally` block set `teamIsRunning = false`, cleared `runningTeamProjectId`, and called `stopTeamForegroundService()`.
  - `reconcileActiveTasksOnce()` explicitly skipped `PersistentTaskStatus.BLOCKED` (line 2302).
  - `resumeTeamWork()` only looked for `PersistentTaskStatus.PAUSED` (line 7876), so even manual or network-triggered resume ignored `BLOCKED` tasks.

### RC-3: Incomplete / Blank Agent Loop Output Was Reported as `isError = false` (`COMPLETED`)

- **Files:**
  - `app/src/main/java/com/jarves/mh/runtime/WorkspaceToolExecutor.kt` (original lines 1509–1528, 1622–1640)
  - `app/src/main/java/com/jarves/mh/runtime/TeamAgentRunner.kt` (original lines 714–723, 745–755)
- **Mechanism:**
  - When the model finished tool calls and emitted an empty final turn (or ended on a tool-call-only turn with blank `deltaText`), `AgenticToolLoop.run()` returned `finalText = "No final answer was produced by the agent loop; the step is not verified."` without any `isIncomplete` / `isError` flag.
  - `TeamAgentRunner.kt:714-723` unconditionally returned `TeamAgentExecutionResult(..., isError = false, isRecoverable = false, exitCode = 0)` — even for `finalText` stating the step is not verified or `[INCOMPLETE: ...]`, and even on line 752 directly below a comment saying *"an empty model reply is a failed turn, and reporting it as success hides the failure"*.
  - `AutonomousSupervisorEngine` saw `output.success == true`, marked Dev's fix step `StepStatus.COMPLETED`, and posted `"ทำงานเสร็จแล้วครับ"` to the Owner even though Dev had produced no verified final answer and had only touched internal `.orqen` metadata files.

### RC-4: Missing Distinction Between Hard User Blocks and Recoverable Runtime Blocks

- **Files:**
  - `app/src/main/java/com/jarves/mh/multiagent/persistence/PersistentEntities.kt`
  - `app/src/main/java/com/jarves/mh/multiagent/recovery/ProcessRecoveryCoordinator.kt`
  - `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousSupervisorEngine.kt`
- **Mechanism:**
  - Both genuine human blockers (pending owner approval, missing API key, budget cap, explicit stop/pause) and recoverable runtime issues (review-cycle time ceiling, replan exhaustion, transient provider failure) collapsed into the same `PersistentTaskStatus.BLOCKED` state.
  - Because `BLOCKED` was treated as terminal by reconciliation and resume, any single recoverable stall permanently abandoned the unfinished project.

---

## 3. Checklist of Investigated Failure Classes

| Failure Class | Finding in `ea46ff8` |
| --- | --- |
| Incorrect elapsed-time calculations | **Confirmed.** `VerificationCycleBudget` subtracted raw `System.currentTimeMillis()` from task start across all parts/sleep/rollovers. |
| Wall-clock vs monotonic-clock inconsistencies | **Confirmed.** `VerificationCycleBudget` used wall-clock `System.currentTimeMillis()` instead of injectable clock / rolling active windows. |
| Stale timestamps after process restoration | **Confirmed.** Resumed tasks inherited stale step/task timestamps; `VerificationCycleBudget` was never re-anchored per review cycle. |
| Review cycle start timestamps reused | **Confirmed.** One `VerificationCycleBudget` instance was reused for every review step across all parts of the task. |
| Incorrect timeout accumulation across steps | **Confirmed.** Non-review dev steps and earlier parts' duration accumulated into the single `3,600,000ms` review cycle timer. |
| Missing final assistant message | **Confirmed.** `AgenticToolLoop` returned `"No final answer was produced..."` and `TeamAgentRunner` marked it `isError = false` (`COMPLETED`). |
| Supervisor treating recoverable failures as terminal `BLOCKED` | **Confirmed.** `blockTask()` exited the supervisor loop, stopped the foreground service, and `reconcileActiveTasksOnce()` / `resumeTeamWork()` skipped `BLOCKED`. |
| Duplicate or conflicting task recovery | **Audited.** `ExecutionLivenessMonitor` + `activeSupervisedTasks` + `RetryGate` exist; `RetryGate` needed safe release on unblock and `ProcessRecoveryCoordinator` needed recoverable-block awareness. |

---

## 4. Status of Runtime Artifacts for `T-619B2EE8`

Task `T-619B2EE8` executed on the Owner's Android device inside ORQEN's app-private directory (`/data/data/com.jarves.mh/files/team_workspaces/<projectId>/` and `orqen_tasks.db`). Those device-local runtime files (`.orqen/verification-ledger.tsv`, `.orqen_chat.json`, `part_*.md`, SQLite DB) are not committed in this git repository.  
Accordingly, the recovery implementation ensures that when the upgraded APK launches on the device, `ProcessRecoveryCoordinator`, `reconcileActiveTasksOnce()`, and `resumeTeamWork()` automatically detect `T-619B2EE8` in `BLOCKED` state, validate its existing checkpoints and completed steps, preserve all completed work, reset only its blocked/unfinished steps to `READY`, and resume `T-619B2EE8` without creating a duplicate task.

---

## 5. Reproduction Tests Added

See `app/src/test/java/com/jarves/mh/multiagent/SelfHealingRecoveryTest.kt` and `app/src/test/java/com/jarves/mh/multiagent/AutoUnblockAndCycleRecoveryTest.kt`, which deterministically reproduce:
- The `3,678,310ms` ceiling breach after rolling multi-hour / 6m23s execution using an injectable clock.
- Incomplete / blank final response never being marked `isError = false` (`COMPLETED`).
- Recoverable `BLOCKED` tasks (such as `T-619B2EE8`) being reconciled and resumed while hard user-approval/credential blocks remain paused for human intervention.

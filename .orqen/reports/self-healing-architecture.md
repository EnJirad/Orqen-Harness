# ORQEN Self-Healing Execution & Autonomous Recovery Architecture

> **Base commit:** `ea46ff8652c2890c75920218ec41a0eb97850471`  
> **Design Principle:** Extend ORQEN's existing SQLite persistence (`OrqenTaskStore`), `ProcessRecoveryCoordinator`, `AutonomousSupervisorEngine`, `VerificationCycleBudget`, `AgenticToolLoop`, and `MainViewModel` without creating duplicate storage or unnecessary orchestration layers.

---

## 1. Architecture Overview

```mermaid
flowchart TD
    A["App Launch / Network Return / JobScheduler"] --> B["ProcessRecoveryCoordinator.reconcileOnStartup()"]
    B -->|"Hard User Block (Approval / Invalid Key / Budget / Owner Stop)"| C["BLOCKED (Await User Action)"]
    B -->|"Recoverable Block / Expired Lease / Interrupted"| D["Reset Only Unfinished Steps -> RECOVERING"]
    D --> E["AutonomousSupervisorEngine.superviseTask()"]
    E --> F["Step Execution (TeamAgentRunner + AgenticToolLoop)"]
    F -->|"Blank / Incomplete Final Turn"| G["Follow-up Summary Turn + Preserve Modified Files & Evidence"]
    G -->|"Still Unverified"| H["isError=true, isRecoverable=true -> Recovery Engine"]
    F -->|"Verified Output"| I["Checkpoint + Idempotency Record + Review/Verify"]
    I -->|"Review Approved"| J["verificationCycle.resetForNewCycle()"]
    I -->|"Review Rejected / Escalation"| K{"Soft Budget / Escalation?"}
    K -->|"autoRecoverFromBlocks / autoContinueAfterCheckpoint"| L["performAutonomousUnblock(): Checkpoint + Reset Cycle + Cooldown"]
    L --> E
    E -->|"Unexpected Exit / Recoverable Block"| M["MainViewModel.maybeScheduleAutoResumeForProject()"]
    M -->|"Bounded Cooldown (15s..60s)"| E
```

---

## 2. Core Components & Guarantees

### 2.1 Rolling & Part-Scoped Verification Cycle (`VerificationCycleBudget.kt`)
- Added `resetClock(nowMillis)` for continuous rolling execution across multi-hour projects (called during `TASK_CHECKPOINT_ROLLOVER`).
- Added `resetForNewCycle(nowMillis)` called whenever:
  1. A review step is **approved** (moving to the next part).
  2. The supervisor transitions to a **different `partId`** review scope.
  3. The supervisor executes **`performAutonomousUnblock()`** after an escalation.
- `AutonomousSupervisorEngine` injects `nowProvider()` into `VerificationCycleBudget` (`startedAtMillis` and every budget check), eliminating raw wall-clock drift in tests and production rollovers.

### 2.2 Explicit Separation of Hard User Blocks vs Recoverable Runtime Blocks
- Both `AutonomousSupervisorEngine.isHardOwnerBlock(task)` and `ProcessRecoveryCoordinator.isHardUserInterventionBlock(task)` enforce a strict boundary:
  - **Hard User Blocks (NEVER auto-unblocked):** `ownerStopRequested`, `pauseRequested`, pending owner approval, budget cap, invalid/missing API key (`401`/`unauthorized`/`authentication`), no enabled agents, circular dependency.
  - **Recoverable Runtime Blocks (Auto-healed):** review-cycle time ceiling / repair exhaustion, replan exhaustion, zero-progress stall, transient provider/model exhaustion, interrupted execution.
- `TaskStatusTransitionValidator` permits `BLOCKED -> RECOVERING` while preserving terminal guards on `COMPLETED`, `CANCELLED`, and `FAILED`.

### 2.3 Supervisor-Managed Autonomous Unblock (`AutonomousSupervisorEngine.performAutonomousUnblock`)
- Triggered when `limits.autoRecoverFromBlocks` (or `limits.autoContinueAfterCheckpoint` for verification-cycle escalation) is enabled.
- Guarantees:
  1. Re-checks owner stop/pause/approval **before and during** every 5-second cooldown slice.
  2. Persists a durable checkpoint + `SUPERVISOR_AUTO_UNBLOCK` task event + `SupervisorDecisionRecord`.
  3. Resets `verificationCycle`, releases `retryGate`, clears failed model/provider cooldowns for the step, and injects a diagnostic root-cause hint into `step.inputContext`.
  4. Tracks `consecutiveAutoUnblocks` against `computeTaskProgressSignature()` so forward progress resets the counter while zero-progress loops are bounded by `maxConsecutiveAutoUnblocks` and linear cooldown backoff (`8s..60s`).

### 2.4 Incomplete Agent Response Handling (`WorkspaceToolExecutor.kt` + `TeamAgentRunner.kt`)
- Added `isIncomplete: Boolean` and `incompleteReason: String?` to `AgenticLoopResult`.
- When a model ends after tool calls with a blank final turn:
  1. `AgenticToolLoop` runs one lightweight follow-up summary turn with `tools = emptyList()`.
  2. If still blank, it synthesizes a truthful evidence summary from `modifiedFiles`, `toolEvidence`, `testEvidence`, and `buildEvidence`, and marks `isIncomplete = true` unless real test/build verification already passed.
- `TeamAgentRunner` maps `loopRes.isIncomplete` (and blank non-tool replies) to `isError = true, isRecoverable = true, exitCode = 1` **while preserving all `writtenFiles`, `toolEvidence`, `testEvidence`, and `buildEvidence`**.
- An unverified/blank response is therefore **never** reported as `COMPLETED` (`"ทำงานเสร็จแล้วครับ"`), and valid file edits are never discarded.

### 2.5 Android Process Lifecycle & Automatic Resumption (`ProcessRecoveryCoordinator.kt` + `MainViewModel.kt`)
- `ProcessRecoveryCoordinator.reconcileOnStartup()` now reconciles recoverable `BLOCKED` tasks (resetting only `RUNNING`/`BLOCKED`/`FAILED` steps to `READY`, preserving `COMPLETED` steps and `IdempotencyRecord`s) and supports exponential backoff with bounded jitter.
- `MainViewModel.resumeTeamWork()` resumes `PAUSED`, recoverable `BLOCKED`, `READY`, `QUEUED`, `RECOVERING`, and interrupted `RUNNING` tasks.
- `MainViewModel.maybeScheduleAutoResumeForProject()` automatically schedules a bounded cooldown resume (`15s..60s`, up to 8 consecutive cycles) whenever execution exits before `COMPLETED` without an owner stop/pause or hard user block.
- `MainViewModel.resumeAfterNetworkReturned()` resumes both paused tasks and interrupted/recoverable tasks when connectivity returns.

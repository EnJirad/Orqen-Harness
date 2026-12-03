# Part 1 Report: Core Logic & Domain Models — Model Error Auto-Retest, Instant Resume & Green Status Reconciliation

- **Assignment ID:** `asgn-bf923052-8`
- **Task ID:** `T-EDA88385`
- **Plan ID:** `plan-377b91ee` (v1)
- **Part ID:** `part-1`
- **Step ID:** `step-part-1-impl-831900`
- **Assigned Agent:** `agent-02`
- **Scope:** Core business logic, domain models, and pure unit-testable engine files (disjoint from UI/ViewModel files)

## Root Causes Addressed
1. When an agent step failed (e.g. idle stream, network glitch, timeout, quota/rate-limit), `AutonomousSupervisorEngine` jumped straight to backoff/failover/quota-wait without first probing whether the current model itself was actually broken or whether the app simply needed to reconnect.
2. `AgentHealthMonitor` cleared `consecutiveFailures` on `COMPLETED`, but did not clear `recentProviderErrors`, `rateLimitedUntilMs`, or reset `ModelConnectionState.CONNECTED` on `PROGRESS`, `TOOL_STARTED`, `COMPLETED`, or peer agents sharing the recovered `(providerId, modelId)`.
3. `SupervisorUiSnapshot` did not expose unified `modelVerificationStates` or `healthBannerTone`, and `markAgentConnected` did not flip `RECOVERING`/`BLOCKED` banner status back to green when no failing agents remained.
4. Fixed a pre-existing compile blocker on `main` (`OfficeWorldEngine.kt:66` referencing non-existent `AgentRoleType.MANAGER` instead of `AgentRoleType.TEAM_LEADER`).

## Modified / Created Source Files
1. `app/src/main/java/com/jarves/mh/multiagent/office/OfficeWorldEngine.kt`
   - Replaced `AgentRoleType.MANAGER` with `AgentRoleType.TEAM_LEADER` on the default Owner character.
2. `app/src/main/java/com/jarves/mh/multiagent/model/ModelVerification.kt`
   - Added `ModelVerificationTrigger`, `ModelProbeDiagnosis`, `HealthBannerTone`, `ModelProbeRawResult`, `ModelProbeOutcome`, `TeamModelHealthSummary`, and `ModelHealthStatusResolver` (`reconcileAgentAfterSuccessfulProbe`, `resolveTeamHealth`).
   - Extended `ModelVerificationState` with defaulted diagnostic/timestamp/trigger fields and `isGreenConnected`.
   - Added `ModelSwitchVerification.checkingRetest` and `ModelSwitchVerification.resolveRetest` while keeping all existing 3-arg APIs backward compatible.
3. `app/src/main/java/com/jarves/mh/multiagent/supervisor/ModelRecoveryProbeEngine.kt` *(New)*
   - Added `ModelProbeExecutor`, `ModelRecoveryProbeConfig`, and `ModelRecoveryProbeEngine` with bounded step auto-probe budgets (`maxAutoProbesPerStep`), interval throttling (`minAutoProbeIntervalMs`, `periodicWaitProbeIntervalMs`), timeout protection (`probeTimeoutMs`), concurrent probe deduplication (`inFlightProbes`), and `StateFlow<Map<String, ModelVerificationState>>`.
4. `app/src/main/java/com/jarves/mh/multiagent/supervisor/TaskWatchdogAndHealth.kt`
   - Cleared `consecutiveFailures`, `recentProviderErrors`, `rateLimitedUntilMs`, and restored `ModelConnectionState.CONNECTED` on `PROGRESS`, `TOOL_STARTED`, `TOOL_COMPLETED`, and `COMPLETED`.
   - Added `AgentHealthMonitor.markModelRecovered(...)` to recover both the target agent and peer agents sharing the verified `(providerId, modelId)`.
5. `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousRecoveryEngine.kt`
   - Added `SupervisorDecisionType.MODEL_RETEST_STARTED`, `MODEL_RETEST_PASSED`, `MODEL_RETEST_FAILED`.
   - Added `onModelRetestVerified(providerId, modelId, stepId)` and delegated `onModelSwitchedAndVerified` to it.
6. `app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousSupervisorEngine.kt`
   - Added `modelProbeExecutor`, `modelProbeConfig`, `modelRecoveryProbeEngine`, `modelVerificationStates`, and snapshot fields (`modelVerificationStates`, `healthBannerTone`).
   - Wired immediate error-triggered auto-retest in both sequential and parallel failure paths (skipping backoff/failover and resuming immediately when probe passes).
   - Wired periodic background retest inside `WAIT_FOR_QUOTA_RESET` slices (both sequential and parallel) to wake waiting loops early if the model recovers.
   - Added `retestAgentModelAndResumeNow(...)` and `notifyAgentModelRetestPassed(...)` for on-demand retesting, unblocking recoverable `BLOCKED` tasks/steps, waking sleeping waits, and flipping health/connection banners to `GREEN_HEALTHY` + `CONNECTED`.
7. `app/src/main/java/com/jarves/mh/runtime/TeamAgentRunner.kt`
   - Added `probeModelForRecovery(...)`, `retestAndResume(...)`, and `asModelProbeExecutor(...)` bridging real `ProviderManager.testConnection` and Antigravity CLI/OAuth checks into `ModelRecoveryProbeEngine`.

## Unit & Integration Tests Added
- `app/src/test/java/com/jarves/mh/multiagent/ModelRecoveryProbeTest.kt`
  - Diagnosis classification (`resolveRetest` distinguishing app-reconnect recovery vs quota/auth/invalid-model/unreachable).
  - Team health status reconciliation & green/red banner transitions (`ModelHealthStatusResolver`).
  - `AgentHealthMonitor` stale error cleanup & peer recovery (`markModelRecovered`, `PROGRESS`).
  - `ModelRecoveryProbeEngine` throttling, step budget, deduplication, and timeout handling.
  - Sequential error auto-retest pass (0ms immediate resume) & fail (clean failover).
  - Parallel batch worker auto-retest pass & immediate resume.
  - Periodic wait-loop probe waking 1-hour `WAIT_FOR_QUOTA_RESET` early.
  - Manual on-demand `retestAgentModelAndResumeNow` waking active wait and unblocking recoverable `BLOCKED` tasks.

## Contracts Exposed for Part 2 (UI) & Part 3 (Integration)
- **Part 2 (UI):** Observe `ModelVerificationState.isGreenConnected` / `diagnosis` / `trigger`, `HealthBannerTone` (`GREEN_HEALTHY`, `AMBER_CHECKING`, `RED_ISSUE`), `ModelHealthStatusResolver.resolveTeamHealth(...)`, and `SupervisorUiSnapshot.healthBannerTone` / `modelVerificationStates`.
- **Part 3 (ViewModel Integration):** Pass `modelProbeExecutor = teamAgentRunner.asModelProbeExecutor(...)` into `AutonomousSupervisorEngine`, call `autonomousSupervisorEngine.retestAgentModelAndResumeNow(...)` / `teamAgentRunner.retestAndResume(...)` on manual retest actions, and reconcile UI banners via `ModelHealthStatusResolver.resolveTeamHealth(...)`.

## CI Verification Status
- Local Gradle execution is skipped per STRICT BUILD POLICY (GitHub-only CI).
- Pending commit, push to `origin/main`, and remote GitHub Actions verification (`testOnlineDebugUnitTest` + `assembleOnlineDebug`).

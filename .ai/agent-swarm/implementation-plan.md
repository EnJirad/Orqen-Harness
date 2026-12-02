# ORQEN Agent Swarm Integration — Implementation Plan

## Phase 1: Repository & Reference Audit (Complete)
- Fetched `origin/main` (`f6a580c`), verified clean working tree.
- Inspected `desplega-ai/agent-swarm` (`48b21307`) source code directly across orchestration, runtime, memory, heartbeat, scheduler, and tools.
- Documented findings in `research.md` and `gap-analysis.md`.

## Phase 2: Architecture Design (Complete)
- Designed zero-duplication integration in `architecture.md` and `architecture-diagram.md`.

## Phase 3 & 4: Core Implementation & Integration
1. Upgrade `HierarchicalMemoryManager.kt` with 5-scope persistent memory (`PROJECT`, `AGENT`, `TASK`, `EXECUTION`, `DECISION`), SHA-256 deduplication, noise-floor guard, `SecretSanitizer` scrubbing, access control, usefulness-ranked retrieval, and automatic task-learning distillation.
2. Integrate `HierarchicalMemoryManager` and `sweepStalledAndOrphanedTasks(...)` into `AutonomousSupervisorEngine.kt` and `TaskContextBuilder.kt` (backward-compatible default parameters so zero existing callers break).

## Phase 5: 5-Scenario Real Benchmark & Verification
- Implement and execute `AgentSwarmBenchmarkTest.kt` running all 5 real benchmark scenarios (Simple, Multi-file, Parallel, Dependency + Review Rework Loop, Recovery from Mid-Execution Crash) on real workspaces and `OrqenTaskStore`.
- Record exact measured metrics into `.ai/agent-swarm/benchmark.md` and `.ai/agent-swarm/test-results.md`.

## Phase 6: Final Validation & Handoff
- Run unit tests + `assembleOnlineDebug` Android build.
- Write `progress.md`, `test-results.md`, `known-issues.md`, and `handoff.md`.

## Phase 7: Instant Model-Switch Resume (plan-35aa46f2 — COMPLETE)
- **Part 1 (core logic):** `ModelSwitchVerification` decision model, `TeamAgentRunner.verifyAndResume(...)`
  with per-slot probe-job cancellation, `ProviderManager.testConnection(..., modelIdOverride)`,
  null-safe SSE parsing in `OpenAiCompatibleAdapter`. — verified by CI run `46981784358` (success).
- **Part 2 (UI):** `ModelVerificationState` surfaced through `MainViewModel.modelVerificationStates`
  into `TeamDashboardScreen`, `TeamLiveLogsScreen`, `AgentDetailScreen`. — verified by CI run `46981784358`.
- **Part 3 (integration):** `notifyAgentModelVerifiedAndReady(...)` + `interruptibleWait(...)` wake handles
  in `AutonomousSupervisorEngine`, rate-limit/backoff clearing in `AgentHealthMonitor` and
  `AutonomousRecoveryEngine`, instant `resumeTeamWork()` on save, plus monotonic
  `AgentActivityState.resolveStartedAtElapsedMs(...)` wired into `MainViewModel.updateAgentActivity`
  and `updateAgentActivities` so elapsed timers never reset across progress updates or tab switches.
  — verified by CI run `46990741475` (head `e453323`, `testOnlineDebugUnitTest` + `assembleOnlineDebug` both `success`, APK artifact `22,161,258 bytes`).
- **Re-verification note (`step-97fbf5d8` / `asgn-15b39b35-e`):** the Part 3 review step's `[CHANGES_REQUESTED]`
  verdict was an upstream `OpenAI API HTTP 402` provider outage, not a code defect; in addition to
  superseding the 402-derived rejection, Part 3 audited end-to-end integration with Part 2 (`59b7563`)
  and resolved the backend `startedAtElapsedMs` reset gap in `MainViewModel.kt`. Evidence recorded in §0c of `test-results.md`.

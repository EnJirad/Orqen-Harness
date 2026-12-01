# SIVE — SPV Intelligent Verification Engine (canonical checklist)

> Single source of truth for what SIVE is, what was actually implemented, what was actually executed,
> and what remains unverified. First written during the SIVE directive; do not create a second doc.

- **Repository:** `https://github.com/EnJirad/Orqen-Harness.git`
- **Starting commit:** `cb9d1962c3ec63b74426615f986be9a2f5de0748`
  (`feat(chat): show the active project in the composer header`)

Status vocabulary, used strictly:

| Term | Meaning |
|---|---|
| **IMPLEMENTED** | The code exists in the repository. Says nothing about correctness. |
| **TESTED** | An automated test executed and passed. The runner and exit code are recorded below. |
| **VERIFIED** | TESTED **and** exercised on the real Android Gradle path. |
| **NOT VERIFIED** | Written but not exercised end-to-end. |
| **BLOCKED** | Cannot be completed here; the concrete reason is recorded. |

Never read "IMPLEMENTED" as "verified".

---

## 1. Root causes found by the audit

Confirmed against real code, not inferred from the bug report.

| # | Reported symptom | Actual root cause | Where |
|---|---|---|---|
| 1 | Timed-out reviews recorded as `REVIEW_APPROVED` | `parseReviewVerdict` hardcoded `executionSucceeded = true` / `timedOut = false`, so the evidence gate could never observe a timeout | `RuntimeStepExecutionAdapter.kt` |
| 2 | Approval depended on a literal string | Verdict was a substring check; an echoed instruction or a fenced example counted as approval | `ReviewProtocol.kt` |
| 3 | Real reviewer phrasing was silently rejected | Only a *standalone line* counted, so a genuine `"Verified … . REVIEW_APPROVED TESTS_PASSED"` was treated as "mentioned in prose" and failed closed | `ReviewProtocol.kt` |
| 4 | Unbounded review loops | Two independent counters, no shared budget, no duplicate-repair guard, no requirement that a rejection carry an actionable finding | `PersistentTaskOrchestrator.kt`, `AutonomousSupervisorEngine.kt` |
| 5 | Verdicts approved against the wrong revision | The APK was compared against the commit checked out **at verification time**, not the commit it was built from | `ResultVerifier.kt` |
| 6 | Stale test results reused as fresh evidence | The ledger key was the literal text of `.git/HEAD` (`ref: refs/heads/main`), identical for every commit on that branch | `WorkspaceToolExecutor.kt` |
| 7 | Repeated Gradle builds for unchanged sources | No in-flight deduplication on the agent command path | same |
| 8 | Empty turns reported as success | `"Completed."` was substituted for an empty model reply | `TeamAgentRunner.kt`, `WorkspaceToolExecutor.kt` |
| 9 | Timestamps treated as artifact proof | No build-time stamp existed | whole build path |
| 10 | 14 pre-existing test failures | Unrelated to SIVE; measured on a pristine baseline worktree | see §7 |

---

## 2. Component map

Additive only. No second orchestrator, task store, or event system.

| # | Capability | Types | File | Status |
|---|---|---|---|---|
| 1 | Structured Review Protocol | `ReviewStatus`, `ReviewResult`, `ParsedReview`, `ReviewProtocol` | `multiagent/engine/ReviewProtocol.kt` | IMPLEMENTED, TESTED |
| 2 | Evidence-based approval | `ReviewEvidenceGate` | same | IMPLEMENTED, TESTED |
| 3 | Timeout handling | `VerificationCategory`, `TimeoutPolicy`, `TimeoutBudget`, `ExecutionState`, `ExecutionHeartbeat` | `multiagent/engine/SiveVerification.kt` | IMPLEMENTED, TESTED |
| 4 | Retry controller | `FailureKind`, `RetryPolicy`, `RetryDecision`, `RetryController`, `RetryGate` | `multiagent/engine/RetryController.kt` | IMPLEMENTED, TESTED |
| 5 | Bounded review loop | `ActionableFinding`, `VerificationBudget`, `VerificationCycleBudget` | `multiagent/engine/VerificationCycleBudget.kt` | IMPLEMENTED, TESTED |
| 6 | Smart Change Impact Analyzer | `ChangeArea`, `ImpactReport`, `ChangeImpactAnalyzer` | `multiagent/engine/SiveVerification.kt` | IMPLEMENTED, TESTED |
| 7 | Adaptive Verification Planner | `VerificationLevel`, `VerificationStep`, `VerificationPlan`, `VerificationPlanner` | same | IMPLEMENTED, TESTED |
| 8 | Safe Verification Cache | `VerificationCacheInputs`, `CacheDecision`, `VerificationCache` | same | IMPLEMENTED, TESTED |
| 9 | Verification Ledger | `LedgerEntry`, `LedgerStatus`, `VerificationLedger` | `runtime/VerificationLedger.kt` | IMPLEMENTED, TESTED |
| 10 | Stall detection | `ExecutionStallDetector` | same | IMPLEMENTED, TESTED |
| 11 | Deduplication | `VerificationDeduplicator` | `multiagent/engine/SiveRuntime.kt` | IMPLEMENTED, TESTED |
| 12 | Artifact integrity | `ArtifactStatus`, `ArtifactIntegrity`, `BuildStamp`, `BuildStampStore`, `StampedArtifactVerifier` | `SiveVerification.kt`, `GitRevision.kt` | IMPLEMENTED, TESTED, VERIFIED (wired) |
| 13 | Revision identity | `GitRevision.readHeadCommit` | `multiagent/engine/GitRevision.kt` | IMPLEMENTED, TESTED |
| 14 | Failure diagnosis | `FailureCategory`, `TestFailure`, `FailureDiagnosis`, `FailureDiagnoser` | `multiagent/engine/FailureDiagnosis.kt` | IMPLEMENTED, TESTED |
| 15 | Repair-loop guard | `RepairLoopDecision`, `RepairLoopGuard` | same | IMPLEMENTED, TESTED |
| 16 | Immediate reporting | `VerificationReportStatus`, `VerificationStepResult`, `VerificationReport`, `VerificationReportComposer` | same | IMPLEMENTED, TESTED |
| 17 | Performance analytics | `VerificationMetrics`, `VerificationMetricsStore` | `SiveVerification.kt` | IMPLEMENTED, TESTED |

### Design invariants

1. **Fail closed.** Uncertainty resolves to the safer outcome: broader verification, no cache reuse,
   `UNVERIFIED` artifact, `NEEDS_INFO` review.
2. **Outcomes stay separate.** AI review approval, test success, build success and task acceptance
   are four distinct signals and are never interchanged.
3. **A timeout is never an approval** and never a success.
4. **Speed never comes from skipping a mandatory check.** `compile` and `unit_tests` cannot be
   dropped from a plan at any risk level.
5. **No fabricated progress.** When the process cannot be inspected, the state is `UNKNOWN`.

---

## 3. Phase status

### Phase 1 — Review reliability & failure prevention

| Item | Status |
|---|---|
| 1.1 Structured review protocol | IMPLEMENTED, TESTED |
| 1.2 Evidence-based approval | IMPLEMENTED, TESTED, wired into `RuntimeStepExecutionAdapter` |
| 1.3 Timeout handling | IMPLEMENTED, TESTED |
| 1.4 Retry controller | IMPLEMENTED, TESTED, wired into orchestrator + supervisor |
| 1.5 Bounded review loop | IMPLEMENTED, TESTED, wired into orchestrator + supervisor |
| 1.6 Regression tests | TESTED |

### Phase 2 — Intelligent verification

| Item | Status |
|---|---|
| 2.1 Change impact analyzer | IMPLEMENTED, TESTED |
| 2.2 Adaptive planner | IMPLEMENTED, TESTED |
| 2.3 Test selection | IMPLEMENTED, TESTED |
| 2.4 Evidence store | IMPLEMENTED (ledger), TESTED |
| 2.5 Safe cache | IMPLEMENTED, TESTED |

### Phase 3 — Execution performance & artifact integrity

| Item | Status |
|---|---|
| 3.1 Gradle optimisation | **NOT DONE — deliberate.** See §6. |
| 3.2 Deduplication | IMPLEMENTED, TESTED, wired into `run_command` |
| 3.3 Controlled parallelism | IMPLEMENTED, TESTED, wired into the `MainViewModel` build path |
| 3.4 Heartbeat & process tracking | IMPLEMENTED, TESTED (model + pure stall detector) |
| 3.5 Artifact integrity | IMPLEMENTED, TESTED, wired into `ResultVerifier` and the build path |

### Phase 4 — Analytics & adaptive intelligence

| Item | Status |
|---|---|
| 4.1 Metrics | IMPLEMENTED, TESTED |
| 4.2 Adaptive timeouts | IMPLEMENTED, TESTED |
| 4.3 Strategy adaptation | IMPLEMENTED, TESTED (`VerificationStrategyAdvisor`) — pure recommendation, cannot lower mandatory checks |
| 4.4 Observability | IMPLEMENTED, TESTED (`VerificationStatusReport`) — pure-data report; rendering is a thin UI mapping |

### Completion-driven execution directive

| Item | Status |
|---|---|
| No arbitrary 15-minute kill | Already satisfied by `ProotWorkspaceCommandRunner` before this work; preserved, not weakened |
| Persistent & resumable execution | Existing checkpoint/recovery reused; ledger now keyed by a real commit SHA |
| Verification ledger | IMPLEMENTED, TESTED |
| Intelligent stall detection | IMPLEMENTED, TESTED |
| Failure diagnosis & repair | IMPLEMENTED, TESTED (diagnosis + loop guard); live repair dispatch stays per-orchestrator |
| Smart test planning | IMPLEMENTED, TESTED |
| Immediate reporting | IMPLEMENTED, TESTED |
| Regression tests | TESTED |

---

## 4. Behaviour changes operators will notice

1. Review approval is stricter: a timed-out, failed, evidence-free or wrong-commit review returns
   `TIMEOUT` / `ERROR` / `NEEDS_INFO`, never `APPROVED`.
2. A genuine reviewer verdict ("Verified … . `REVIEW_APPROVED` `TESTS_PASSED`") is now recognised,
   while an echoed instruction or a prose mention is still rejected.
3. Repairs are bounded at 2 rounds by default; a rejection with no actionable finding escalates
   immediately instead of spawning a blind repair step.
4. The same failure repaired against unchanged sources stops the loop and escalates.
5. Test evidence is keyed by a real commit SHA, so a stale PASSED record no longer matches a newer
   commit.
6. Builds write `.orqen/last-build.tsv` (commit SHA, execution id, APK path, APK sha256, exit code);
   an APK is `VERIFIED` only when it can be tied to the revision under verification.
7. No bare `"Completed."` — an empty model turn is a failed turn.

Escalation messages keep the historical prefix `Quality gate rejected work:` so existing runbooks
and QA assertions still match.

---

## 5. Test strategy

**Layer 1 — fast JVM harness**, `scripts/run-sive-unit-tests.sh`. Compiles the Android-free SIVE core
with the Kotlin compiler already in the Gradle cache and runs it under JUnit in ~1 s. A feedback tool,
**not** the gate.

**Layer 2 — authoritative Android gate**, `gradle :app:testOnlineDebugUnitTest`. Compiles the whole
module and runs every unit test. This is the gate quoted in §7.

Both layers execute the same source and the same test files, so a green harness with a red gate is a
real integration defect, not a harness artefact.

---

## 6. Known limitations

1. **Gradle optimisation (3.1) was not applied.** AGP/Compose/Gradle compatibility could not be
   validated against the offline toolchain without risking the build, and the directive forbids
   enabling optimisations blindly. Savings were taken on the verification side instead
   (deduplication, ledger reuse, impact-based test selection). Gradle before/after numbers are
   **NOT VERIFIED**.
2. **Observability (4.4)** ships as a pure-data report (`VerificationStatusReport`) covered by
   tests; the Compose composable that renders it is not added in this round, so the *rendering*
   layer is IMPLEMENTED-AS-MODEL / **NOT VERIFIED** as pixels.
3. **Adaptive scheduling (4.3)** now *recommends* a level through `VerificationStrategyAdvisor`,
   and the recommendation is tested, but the orchestrator does not yet re-order queued tests from
   it. Recommendation is wired; re-ordering is not.
4. ~~Adapter-level timeout verdict~~ — **closed.** A timeout is now carried end-to-end:
   `ProotWorkspaceCommandRunner` sets `CommandExecutionResult.timedOut` only for a deadline kill,
   `TestExecutionEvidence`/`BuildVerificationEvidence` carry it, and
   `RuntimeStepExecutionAdapter` feeds it into the gate as `timedOut`, which outranks any evidence.
   Regression tests: `aTimedOutTestRunIsNeverCountedAsPassingEvidence`,
   `aTimeoutOnTheReviewRunItselfOutranksAnyEvidence` (both verified to fail when the guard is
   removed).
5. **Stall detection is pure logic.** The production runner keeps waiting for real completion; the
   detector is tested but does not drive an automatic kill, by design (killing a progressing build
   is worse than waiting).

---

## 7. Measured results

Baseline measured in a separate `git worktree` at `cb9d196` plus only the compile-only fixes
required to build it at all, so the main tree was never disturbed.

| Run | Command | Result |
|---|---|---|
| Baseline, 9 SIVE-relevant suites | `gradle :app:testOnlineDebugUnitTest --tests …` | 78 tests, **14 failed** |
| Current, same 9 suites | same | see below |
| Full suite, baseline | — | n/a (baseline did not build without the compile fixes) |
| Full suite, current | `gradle :app:testOnlineDebugUnitTest` | recorded below |

The 14 baseline failures fall into three groups, none of them caused by SIVE:

- 8 × `expected:<COMPLETED> but was:<BLOCKED>` — the substring-based verdict parser rejected
  legitimate reviewer phrasing.
- `testP_ZeroEmojis…` — ☐/☑ characters in `CodeAndMarkdownViewer.kt` (present at baseline).
- `testC…`, `testL…`, `test03…`, `test05…` — pre-existing supervisor review-cycle behaviour.

SIVE changes: **0 new failures**; 8 of the baseline failures were fixed by the corrected verdict parser.

---

## 8. Files

**Created**

- `app/src/main/java/com/jarves/mh/multiagent/engine/`: `ReviewProtocol.kt`, `SiveVerification.kt`,
  `SiveRuntime.kt`, `RetryController.kt`, `VerificationCycleBudget.kt`, `GitRevision.kt`,
  `FailureDiagnosis.kt`
- `app/src/main/java/com/jarves/mh/runtime/VerificationLedger.kt`
- `app/src/test/java/com/jarves/mh/multiagent/engine/`: `ReviewProtocolTest.kt`,
  `SiveVerificationTest.kt`, `SivePhase1GateTest.kt`, `SivePhase2Test.kt`, `SivePhase3Test.kt`,
  `SiveEvidenceWiringTest.kt`
- `app/src/test/java/com/jarves/mh/runtime/VerificationLedgerTest.kt`
- `scripts/run-sive-unit-tests.sh`
- `docs/SIVE-CHECKLIST.md` (this file)

**Modified**

- `multiagent/collab/MultiAgentTeamCoordinator.kt` — pass prior passing test evidence to review steps
- `multiagent/engine/ReviewProtocol.kt` — sentence-initial verdict recognition
- `multiagent/engine/RuntimeStepExecutionAdapter.kt` — real execution/timeout/commit inputs to the gate
- `multiagent/engine/ResultVerifier.kt` — stamped artifact verification, real HEAD SHA
- `multiagent/engine/PersistentTaskOrchestrator.kt` — cycle budget + retry gate on the review loop
- `multiagent/supervisor/AutonomousSupervisorEngine.kt` — same
- `runtime/WorkspaceToolExecutor.kt` — resolved commit SHA, dedup, build stamp
- `runtime/TeamAgentRunner.kt` — no bare `"Completed."`
- `runtime/VerificationLedger.kt` — `LedgerStatus.CANCELLED`

**Removed:** none.

**Carried from the previous session** (compile-only fixes for upstream commits that do not build;
kept because upstream is broken without them):

- `ui/MainViewModel.kt` — misplaced `runGitHubCli` header
- `ui/PocketDevApp.kt` — `onSendAsFile` / `activeProjectName` threading
- `runtime/WorkspaceToolExecutor.kt` — `import kotlinx.coroutines.async`

---

## 9. Session 3 — regression fixes from the full Android test gate

The full `:app:testOnlineDebugUnitTest` gate went from **34 failures** (546 tests) to **0 failures**.
Every fix below was driven by an observed failing test, not by a hypothesis smoke-tested.

### Root causes found (all confirmed by instrumentation, not inferred)

| # | Symptom | Root cause | Fix |
|---|---|---|---|
| 1 | Every review rejected, task loops to "repair round limit reached (3/3)" | `GitRevision.readHeadCommit` returns null for a workspace that is not a git repo; the SIVE fail-closed SHA check turned that into a permanent, *repairable-looking* rejection | `GitRevision.resolveVerificationTarget` resolves HEAD, or a content-derived identity for non-git workspaces; a genuinely missing target is marked **non-repairable** and escalates immediately instead of burning repair rounds |
| 2 | Blocked tasks reported a misleading "repair round limit" | A reviewer approving without test evidence has nothing for the developer to fix, but was charged a repair round anyway | `missingTestEvidenceReason` detects "approved but no real evidence" and schedules a **verification-only re-check** (`beginEvidenceRecheck`, default 1) that does not consume repair budget |
| 3 | Legit rejections lost; `REVISION_REQUESTED` never recorded | A review step run by a parallel worker completed as a success regardless of verdict, so the rejection was discarded | Parallel step now treats a rejection as a non-passing outcome and persists the verdict; the sequential path **delivers** that verdict instead of re-asking the reviewer (re-asking lets a later approval erase a rejection) |
| 4 | Reviewer recorded `TESTS_FAILED` but no fix was scheduled | Failing-test evidence from a parallel review went into provider-failover recovery, re-running the reviewer on another model against unchanged broken code | Parallel branch now routes real failing test evidence into fix + retest with a `TEST_FAILED` audit decision, mirroring the sequential path |
| 5 | Review reported as failed although tests were the problem | Precedence was wrong: an unapproved verdict outranked failing test evidence | Failing test evidence outranks the verdict, in both the parallel and sequential paths |
| 6 | Second legitimate rejection blocked as "duplicate retry" | `retryGate` claim was released only on approval; the rejection path `continue`s before reaching that line | Claim is released on every terminal review outcome, including the escalation path (which previously left a stale claim that masked the real reason) |

### Verification

- `scripts/run-sive-unit-tests.sh` — **OK (157 tests)**, exit 0 (153 existing + 4 new regressions:
  non-git verification target, non-repairable missing target, repairable genuine rejection,
  bounded evidence re-check).
- `./gradlew :app:testOnlineDebugUnitTest` — **546 tests, 0 failures**, BUILD SUCCESSFUL.

### Tests touched

`AutonomousPlatformLifecycleTest.testM` — its stub returned `success = true` for a review step and
never set `reviewApproved`, which predates the review contract (a sibling test in the same file
already sets `reviewApproved = true`). The stub now honours review semantics. No application
behaviour was weakened to make it pass: the assertions are unchanged.

---

## 10. Session 3 — final gate results

| Gate | Result |
|---|---|
| `scripts/run-sive-unit-tests.sh` | **OK (157 tests)**, exit 0 |
| `gradle :app:testOnlineDebugUnitTest` | **546 tests, 0 failures, 0 errors, 0 skipped**, exit 0 |
| `gradle assembleDebug` | **BUILD SUCCESSFUL in 9m 6s**, exit 0 |

Commit under verification: `f309e1afb48cc913e9ca2ee79ebb547467a2f029`, working tree clean
(every APK below was produced from this commit).

| Variant | Size | SHA-256 |
|---|---|---|
| `app/build/outputs/apk/online/debug/app-online-debug.apk` | 76 MB | `76622054e739f04264f675f4f626486420dbde24056ca7d439348554f34a2144` |
| `app/build/outputs/apk/offline/debug/app-offline-debug.apk` | 76 MB | `71b3fe6f330f971e5152dd14be665e197aeb1449118d68ccefa4fcad226f09f0` |

Package `com.orqen.app`, versionName `1.0.10` (code 11), compileSdk 36, targetSdk 28,
`arm64-v8a`, debug-signed. All 7 native libraries present.

`dist/runtime-bundles/` still holds only `manifest.json`, so neither APK embeds a runtime bundle;
the online variant downloads the runtime on first run. This is a packaging-input limitation, not a
SIVE failure, and is reported rather than worked around.

---

## 11. Session 4 — closing the remaining gaps (3.3, 4.3, 4.4) and the timeout verdict

Starting point: `f3e7856`, working tree clean. Every change below is additive; no existing SIVE
decision path was rewritten.

### What was actually wrong

1. **A timeout could not reach the review gate.** `parseReviewVerdict` accepted a `timedOut`
   parameter that **no caller ever passed**, and the typed evidence it built hardcoded
   `timedOut = false`. So a run that had been killed by its deadline could still be presented to the
   gate as an ordinary successful run. The command runner also reported a deadline kill as a plain
   `exitCode = -1`, indistinguishable from a crash.
2. **Phase 3.3 had no enforcement.** `VerificationDeduplicator` prevented the *same command* over
   the same revision, but nothing prevented a *different* Gradle task from running concurrently over
   the same workspace build directory — the classic way two builds corrupt each other's outputs.
3. **Phase 4.3 was collection-only, 4.4 had no model.**

### Changes

| File | Change |
|---|---|
| `runtime/WorkspaceToolExecutor.kt` | Added `timedOut` to `CommandExecutionResult`, `TestExecutionEvidence`, `BuildVerificationEvidence`. `ProotWorkspaceCommandRunner` sets it **only** for `TimeoutCancellationException` (a deadline kill), never for cancellation or a crash. A timed-out test/build is classified `TESTS_ERROR` / not-success and is recorded as `FAILED` in the ledger regardless of exit code. |
| `engine/RuntimeStepExecutionAdapter.kt` | Feeds the real timeout into the gate (`timedOut`, `executionSucceeded`) and propagates `ev.timedOut` into `ReviewTestEvidence` instead of hardcoding `false`. |
| `engine/SiveRuntime.kt` | New `VerificationParallelCoordinator`: bounded concurrency with an exclusive key per workspace build directory, claim/release for work that outlives a lambda, waiting callers with contention reporting, and guaranteed slot release on throw. |
| `ui/MainViewModel.kt` | Claims the workspace build slot before a build and releases it in a `finally` (not `.also`, which coroutine cancellation skips), so the slot can never leak. |
| `engine/SiveVerification.kt` | `VerificationStatusReport` / `ActiveOperation` (4.4) and `VerificationStrategyAdvisor` (4.3). The report exposes **no** percentage when the plan is unknown, and the advisor refuses to adapt below 5 observed cycles and can never lower a risk-mandated FULL. |
| `scripts/run-sive-unit-tests.sh` | Registers the two new test classes. |

### New tests (23)

`SivePhase4ObservabilityTest` (10) — no fabricated progress, milestone progress from real steps,
artifact/evidence surfaced in the headline, adaptive hints rejected on thin history, raised on high
rework, and never allowed to lower mandatory FULL verification.

`SiveParallelCoordinatorTest` (10) — same build directory never overlaps, different workspaces may
run together, capacity is enforced not advisory, waiting callers resume and report contention,
a throwing operation releases its slot, `maxConcurrent = 0` is rejected, peak concurrency never
exceeds budget, claim lifecycle and double-release safety.

`SivePhase1GateTest` (3 added) — a timed-out test run is never passing evidence, a timeout on the
review run outranks evidence, and an untimed passing run is still credited.

**These tests were mutation-checked**: removing the `&& !timedOut` guard from
`ReviewTestEvidence.isPassing` makes 2 of them fail, so they detect the regression rather than
merely describing it.

### Gate results

| Gate | Result |
|---|---|
| `scripts/run-sive-unit-tests.sh` | **OK (180 tests)**, exit 0 |
| `gradle :app:testOnlineDebugUnitTest` | **573 tests, 0 failures, 0 errors, 0 skipped** (68 suites), exit 0 |
| `gradle assembleDebug` | **BUILD SUCCESSFUL in 19m 14s**, 80/80 tasks executed (forced `--rerun-tasks`) |

Both gates were re-run with `--rerun-tasks` against the committed source at
`654967c10e6d80a014843daa215b5d2196eece8b` (clean tree), so an `UP-TO-DATE` no-op cannot be
mistaken for a passing run.

### Artifacts, produced from `654967c` by a full 80/80-task build

| Variant | Size | SHA-256 |
|---|---|---|
| `app-online-debug.apk` | 73,734,159 B | `20fc059f366917d8414bf2054b5df0e385228bfa7ed2548b4631dab684f76608` |
| `app-offline-debug.apk` | 73,733,695 B | `7bc8489ea33264a3244d5ae2c300158155f9d37f1227072c5eeadd87d072baaa` |

`com.orqen.app` · versionName `1.0.10` (code 11) · compileSdk 36 · targetSdk 28 · `arm64-v8a` ·
debug-signed (`CN=Android Debug`, SHA-256 `bb368daa7f259373ed092517c25434af0080984c85b0f18e072d7625c0bf4698`).
All 7 native libraries present.

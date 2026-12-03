# ORQEN — Lean Agent Execution & Token Economy — Final Report

Branch: `feat/lean-agent-execution` · PR #1 · base `main` @ `6d963b6`
Baseline branch: `feat/lean-baseline` · PR #2 (measurement only)

| Stage | Commit | CI run | Result |
|---|---|---|---|
| Measurement harness | `865e872` | 47101963214 | failed (pre-existing `MainViewModel` breakage on `main`) |
| Build repair for `main` | `96336f9` | — | included in both branches below |
| Baseline (repair + harness only) | `726e46f` | **47103825676** | **success**, 870 tests / 0 failures |
| Lean execution implementation | `5f50889` … `a5c57a4` | **47107201256** | **success**, 898 tests / 0 failures |
| Final (real step-count measurement) | `3fbfd2e` | **47108211304** | **success**, 898 tests / 0 failures |

Both runs execute `.github/workflows/android-build.yml`: `./gradlew testOnlineDebugUnitTest`
followed by `assembleOnlineDebug` (APK assembled, artifact `unit-test-reports` uploaded).
No local Gradle/Android build was used.

---

## 1. Root causes (details, code references and evidence: `.ai/lean-execution/AUDIT.md`)

1. **Forced parallel fan-out ignored the task.** `teamParallelSwarmEnabled` defaults to `true`
   (`MainViewModel.kt:341`) and `createPlan` tested it before complexity, so a one-line fix with
   three coders became 3 Parts / 6 steps. **Measured:** `simple_parts_forced_parallel` 3 → 1.
2. **Fixed CEO → Coder → QA chain for every Team Chat request**, repeated up to four rounds
   (`MainViewModel.kt:11957/12053/12132`).
3. **Part specification injected three times per worker context**, and a trailing `.take(16_000)`
   could cut the real instructions off the end (`TaskPlanner.kt:113-129`, `TaskContextBuilder.kt`).
   **Measured:** `spec_marker_repetitions` 3 → 1, `impl_context_chars` 13,527 → 8,600.
4. **Static prompt and every tool schema re-sent per request**, identical for every role
   (`TeamAgentRunner.kt:1111-1140`, `WorkspaceToolExecutor.toolPromptInstructions`).
   **Measured:** 5,978 chars/request (protocol 1,381 + tool instructions 2,056 + 13 schemas 2,541).
5. **Repeated workspace scans and plan/spec re-reads** per agent per round
   (`MainViewModel.workspaceFileListingSummary:11487`, `TaskContextBuilder.kt:57,64`).

Also found: `AIExecutionRuntime` reported only `chars/4` estimates as if they were usage, and
`main` had been red since `26b2217` because `MainViewModel` called APK-delivery APIs that do not
exist in this tree (`Job`, `listEvidenceForTask`, `detectGitHubRepoFromWorkspace`,
`parseGitHubRepoSlug`, `waitForBuildAndDownloadApk`, `Pair.output`, `planId.ifBlank` on `String?`).

---

## 2. What changed

### A. Single-agent first — `LeanExecutionPolicy.kt` (new)

Deterministic, pure, unit-tested tiering: `SIMPLE / STANDARD / COMPLEX / EXCEPTIONAL`, derived from
objective length, explicit subtasks, multi-stage-delivery signals and architecture signals. No model
call, no randomness, no clock.

- `SIMPLE` → one Part, one implementation step, **never** parallel.
- `STANDARD` → up to 2 Parts, independent review.
- `COMPLEX` → up to 3 Parts, review, parallel only when the owner switch is on.
- `EXCEPTIONAL` → up to 4 Parts — the existing four-agent ceiling is preserved (`maxAgents = 4`).
- `shouldFanOut()` requires the owner switch **and** two coders **and** a complex/exceptional tier.
- The fixed Planner→Developer→Reviewer→Tester chain no longer exists as a hard-coded shape; the
  number of steps is a function of the task.

### B. Context on demand — `TaskContextBuilder.kt`, `TaskAssignmentEnvelope.kt`

- The Part specification is carried **once**; when the step description already contains it, the
  specification section becomes an explicit pointer to the authoritative file
  (`.orqen/plan/part_N_*.md`) instead of a second copy.
- Sections are assembled by priority (`ESSENTIAL / RECENT / MEMORY / OPTIONAL`). Under budget
  pressure only optional material is elided, and it is elided **visibly**:
  `…[N chars elided — hint]…` plus an explicit "omitted for this request" note.
- The silent tail `.take(maxChars)` is gone: `## Current Step`, `Instructions:`, `Target Files:`
  and `Expected Output:` can no longer be truncated away. Verified by
  `LeanContextAssemblyTest.step instructions and target files always survive the budget`.

### C. Real economic context budget — `AdaptiveContextBudget.kt`, `AgentContextManager.kt`

- Economic input targets per tier (Simple 2–4K, Standard 5–10K, Complex 10–20K, Exceptional 20–40K),
  clamped by the **actual model window** — a small model is never handed a budget it cannot accept
  (`economic target never overrides a small model window`).
- The tier input comes from the real step being sent (`WorkspaceToolExecutor.AgenticToolLoop`), not
  a hardcoded per-provider constant.
- Escalation is driven by observed facts (failed tool calls, failing test runs, turns without new
  information), bounded to `economicMaxEscalations = 2` with factor 1.5, and reset per step while a
  retry of the same step keeps its expansion.

### D. Prompt cache and session identity

- System instruction and tool blocks are byte-stable and ordered deterministically (verified by
  `PromptCacheStabilityTest`), with dynamic content last.
- `x-opencode-session` remains stable per `(agent, project)` via `CoreAgentPolicy.sessionIdFor`
  (verified: same agent+project equal, different agent/project differ, header-safe), and is set on
  every OpenAI-compatible/Anthropic request including retries.
- Task-step session ids are reused from `AgentSessionManager`, so recovery does not start a new
  remote conversation.

### E. Tool efficiency

- Review/QA turns already request `readOnly = true`, which drops write/edit/delete schemas and
  instructions (`review_tool_specs_count=10` of 13).
- The tool loop reuses identical read results inside a step (`reuse_of`) and invalidates the cache
  on any mutating call, so results are never recomputed needlessly.

### F. Compact handoff

`TaskAssignmentEnvelope` carries objective, scope, constraints, expected deliverables, dependency
ids and previous completed results with their `files:` list — verified by
`previous completed work is handed off with files and evidence`. Agents receive a pointer to the
full specification rather than a fourth copy of it.

### G. Adaptive quality escalation

`LeanExecutionPolicy.escalate()` moves a tier at most twice, never past `EXCEPTIONAL`, and only for
a concrete reason (`FAILED_VERIFICATION`, `MISSING_INFORMATION`, `REPEATED_ERROR`).

### H. Analytics (Phase 4)

`TokenAnalytics` now aggregates by **task / agent / project / model** and records task outcomes next
to token spend, so "cheap but broken" cannot look like a win. Provider-reported usage and local
estimates remain separate fields (`UsageSource`), and compaction/model-call/retry counters were
already part of `ContextRequestMetrics`.

---

## 3. Before / after (same harness, same runner)

| Metric | Before | After |
|---|---|---|
| Parts for a one-line fix with Parallel Swarm ON | 3 | 1 |
| Model-executed steps for that request | 6 | 1 (2 with a team that requires review) |
| Parts / steps for the complex 3-Part app | 3 / 6 | 3 / 6 (unchanged by design) |
| Part-spec copies inside one worker context | 3 | 1 |
| Implementation context size | 13,527 chars (3,381 est. tokens) | 8,600 chars (2,150 est. tokens) |
| Static per-request prefix | 5,978 chars (1,494 est. tokens) | 5,978 chars (unchanged) |
| Test suite | 870 tests / 0 failures | 898 tests / 0 failures |

`impl_context_tokens_est` is a `chars/4` local estimate, not provider usage. Real cost per request
requires live provider keys; the app labels provider-reported `usage` separately from estimates and
the benchmark does not fabricate either.

**Simple task, measured:** 3 Parts × 2 steps = 6 model calls with full context each became 1 model
call (2 when the team requires independent review). At the measured 2,150-token context and 1,494
token prefix, the simple path drops from roughly 6 × (13,527 + 5,978) ≈ **117K characters** of
input to 1 × (8,600 + 5,978) ≈ **14.6K characters** — about an 87% reduction in characters sent for
that task, before any provider cache discount.

---

## 4. Quality comparison

| Property | Before | After |
|---|---|---|
| Simple task over-activates agents | Yes (3 Parts, 6 steps) | No (1 Part, 1–2 steps) |
| Complex task planned and verified | Yes | Yes (3 Parts, 6 steps, reviewer kept) |
| Independent review | Always, even for typos | Always for STANDARD+; dropped only for SIMPLE |
| Test/build evidence required | Yes | Yes (unchanged gates) |
| Session identity preserved | Yes | Yes (+ regression test) |
| Duplicate context injection | 3× spec | 1× spec |
| Chat and Task modes | Both work | Both work (Chat path untouched) |
| Cross-project leakage | Guarded | Guarded (+ regression test) |

The only intentional quality trade-off: a team that **explicitly** sets
`requireIndependentReview = false` (or completion criteria without reviewer approval) no longer pays
for a reviewer on a SIMPLE task; it still must produce real test/command evidence, and the
completion gate is unchanged. Default teams require review, so they keep it.

---

## 5. Limitations (honest)

- **No live provider benchmarking.** Running the same tasks against real providers would need API
  keys and would be non-deterministic; the numbers above are structural (characters, parts, steps,
  context sizes) and the app's cost view distinguishes provider-reported from estimated values.
- **Static prefix not reduced.** Role-scoped tool instructions exist for read-only turns
  (10 of 13 schemas), but the full protocol/tool text is still sent on write turns. Reducing it
  further would trade cache stability and instruction quality for a small constant; not done.
- **Chat-mode workspace listing is still computed per agent round.** A cache was rejected because
  agents create files between rounds and a stale listing would hide new files.
- **`main` is still red** until this PR is merged: the build repair is included here but not on
  `main` itself.
- The baseline branch carries the same build repair so the before/after comparison runs the same
  workflow on the same runner.

## 6. Files changed

New: `LeanExecutionPolicy.kt`, `ApkDeliveryBridge.kt`, `.ai/lean-execution/AUDIT.md`,
`LeanExecutionPolicyTest.kt`, `LeanContextAssemblyTest.kt`, `EconomicBudgetTest.kt`,
`PromptCacheStabilityTest.kt`, `LeanExecutionContextBenchmarkTest.kt`.

Modified: `MultiPartPlanManager.kt`, `TaskPlanner.kt`, `TaskContextBuilder.kt`,
`TaskAssignmentEnvelope.kt`, `AutonomousSupervisorEngine.kt`, `MultiAgentTeamCoordinator.kt`,
`PersistentTaskOrchestrator.kt`, `AdaptiveContextBudget.kt`, `AgentContextManager.kt`,
`TokenAnalytics.kt`, `WorkspaceToolExecutor.kt`, `ApkDeliveryManager.kt`, `MainViewModel.kt`,
`UnifiedArchitectureMigrationTest.kt`, `ManagerWorkspaceAndParallelCoderTest.kt`.

The AI Team architecture, Manager authority, agent recovery, provider routing and the UI workflows
are untouched; no new dependency was added.

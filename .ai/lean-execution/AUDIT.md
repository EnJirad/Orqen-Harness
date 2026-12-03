# ORQEN — Lean Agent Execution & Token Economy — Phase 1 Audit

Audited head: `6d963b6` (main). Build repair for the pre-existing red HEAD: `96336f9`.
Measurement harness: `app/src/test/java/com/jarves/mh/multiagent/engine/LeanExecutionContextBenchmarkTest.kt`
(run on GitHub Actions; numbers recorded in §6 and in the PR run summaries).

> `.ai/office/QUICK_START.md` does not exist in this repository at the audited head. The instruction
> files that do exist were read first: `.ai/agent-swarm/*`, `.ai/performance/engineering-report.md`,
> `.ai/developer-intelligence/*`, `.ai/team-autonomy/architecture-plan.md`.

---

## 1. Every model-request path (complete inventory)

| Path | Entry point | Model call | Carries |
|---|---|---|---|
| Chat, CLI runtimes | `MainViewModel.startPrompt` → `Claude/Dsh/AntigravityRuntimeBridge` | CLI process | one flat prompt (workspace preamble + filtered history + request) |
| Chat, API provider (single agent) | `MainViewModel` → `TeamAgentRunner.executeTurn` | `AgenticToolLoop` | system + one user prompt + tool schemas |
| Team Chat (CEO → Coder → QA) | `MainViewModel:11957/12053/12132` | 3+ `executeTurn` calls per round, up to 4 rounds | full system + per-agent prompt + tool schemas |
| Task Mode (orchestrator) | `PersistentTaskOrchestrator.runTaskLoop:302` → `RuntimeStepExecutionAdapter.executeStep:49` → `AIExecutionRuntime.execute` → `TeamAgentRunner` → `AgenticToolLoop` | one loop per step | system + `compactContext` + tool schemas |
| Task Mode (supervisor) | `AutonomousSupervisorEngine.preparePlan:681` → `runTaskLoop` | same as above | same |
| MultiAgentTeamCoordinator | `MultiAgentTeamCoordinator.submit…:301` | same | same |
| Background/recovery | `ExecutionRecoverySupervisor`, `TaskRecoveryJobService`, `ModelSwitchInstantResume` probes | same path; probes only on model switch | same |

Deterministic (no model call) and therefore *not* a cost: plan creation
(`MultiPartPlanManager.createPlan`), complexity scoring, routing, status transitions, workspace
inspection. There is **no** Manager "status check" LLM call in this codebase — verified by grepping
model-call sites (`sendChatCompletion`, `executeTurn`, `executeStep`); all of them are listed above.

---

## 2. The five largest sources of unnecessary tokens

### RC1 — Forced parallel fan-out ignores task size (multiplicative)

`teamParallelSwarmEnabled` defaults to **true** (`MainViewModel.kt:341`). It is passed straight
into plan creation (`MainViewModel.kt:8140, 8368, 8714, 8728, 10600, 11150`), and
`MultiPartPlanManager.createPlan` tests it **before** complexity:

```kotlin
// MultiPartPlanManager.kt (before)
forceParallelAllAgents && effectiveCoders.size >= 2 -> buildParallelSwarmBreakdown(...)
complexity == TaskComplexityTier.LARGE -> ...
```

`AutonomousSupervisorEngine.kt:795` sets `forceParallelAllAgents = parallelSwarmEnabled && coderAgentIds.size >= 2`.
With three coders enabled, "fix the crash on Save" becomes 3 Parts → 3 implementation steps +
3 review steps, each carrying the full system prompt, tool schemas and the shared project context.
Nothing about the task justified the split; the work is not parallelisable and the agents contend
for the same files.

### RC2 — Fixed 3-agent chain for every Team Chat request

`MainViewModel.kt` runs CEO planning, then Coder, then QA for **every** request, and repeats the
Coder/QA pair up to 4 rounds (`:11957 → :12053 → :12132`, loop bound at `:12190`+). The CEO plan is
re-injected into the coder prompt and the developer report into the reviewer prompt each round.
The request never decides whether planning/review is warranted; the workflow does.

### RC3 — The Part specification is injected three times, then the real instructions are truncated

`TaskPlanner.planFromMultiPart` embeds up to 4 000 chars of the Part spec into `step.description`
(`TaskPlanner.kt:113-129`). `TaskContextBuilder.buildStepContext` then:

1. puts the whole `step.description` (with the spec) into `currentScope` (`:82`),
2. appends the specification file again as envelope section 3 (`:79`, capped 2 500 chars),
3. appends `step.description` again as `Instructions:` (`:192`),
4. and finally applies `.take(maxChars)` with `maxChars = 16_000` (`:210`), which cuts from the
   **end** — exactly where `Target Files`, `Expected Output` and the review-output format live.

Measured on the audit fixture (`BENCH|spec_marker_repetitions`): a distinctive line of the Part
specification appears **3 times** inside one implementation context. The final `.take(16_000)` is a
second, latent defect: it cuts from the end, so on a long step it removes `Instructions:`,
`Target Files:` and `Expected Output:` before it removes a byte of the triplicated spec. The audit
fixture measured `impl_context_chars=13527`, i.e. it did **not** reach the cap, so the truncation
was confirmed by reading the code, not just by the fixture.

### RC4 — Static prompt and every tool schema re-sent on every request

`TeamAgentRunner.kt:1111-1140` builds a system instruction from the agent role + the
2 287-char engineering protocol (`CoreAgentPolicy.antigravityExecutionProtocol`) + the
2 363-char tool instructions block (`WorkspaceToolExecutor.toolPromptInstructions`), and
`toolSpecs()` adds the full native schemas for every tool regardless of the agent's role — a
reviewer that must not write files still receives `write_file`/`edit_file`/`delete_file` schemas and
their instructions. `RuntimeStepExecutionAdapter.kt:66-93` additionally prepends a swarm-capability
directive to the user prompt of **every** step, even though the protocol says it is supplied once.

### RC5 — Repeated workspace scans injected per agent per round

`MainViewModel.workspaceFileListingSummary` (`:11487`) walks the workspace (`walkTopDown`,
maxDepth 4) and injects up to 60 paths. It is called for the CEO prompt (`:11948`), for every Coder
round (`:12037`) and for every QA round (`:12138`), all inside one user request.
In Task Mode the same shape exists on the plan side: `TaskContextBuilder` re-reads the plan JSON and
the whole Part spec file on **every** step (`TaskContextBuilder.kt:57,64`), and
`MultiPartPlanManager.readPartSpecification` (`:994`) has no size cap at all.

### Contributing, lower impact

- `AIExecutionRuntime` still reports `ESTIMATED_LOCAL` usage only (`AIExecutionRuntime.kt:144-150`):
  per-step token numbers in the UI are `chars/4`, not provider usage.
- `HierarchicalMemoryManager.compactConversationIfNeeded` (`:456`) exists but has no production call
  site — compaction only happens through the context engine's message governance.
- Chat-mode history is re-sent by the CLI bridges with front-truncation
  (`RuntimeBridge.recentWithinCharacterBudget`), which breaks the cacheable prefix once the budget
  binds.

---

## 3. What already works (from the previous context-engine work)

- `AgentContextManager` / `AgentContextSession` isolate contexts per `MODE|agent|project|task|conversation`.
- `ToolResultCompactor` summarises files, preserves error/test lines, dedupes with `reuse_of`, and
  elides explicitly.
- `AdaptiveContextBudget` derives the budget from the real model window minus output reservation,
  fixed system/tool cost and a safety margin.
- `TokenAnalytics` separates provider-reported usage from local estimates.
- `x-opencode-session` is stable per (agent, project) via `CoreAgentPolicy.sessionIdFor` and is set
  by both Anthropic and OpenAI-compatible adapters on every request.

The audit therefore targets the **execution shape** and the **context assembly**, not the loop.

---

## 4. Reference study — Mobile Harness (`techjarves/Mobile-Harness` @ `60e1172`)

- **Stable provider session identity**: `DshRuntimeBridge.kt:808-826` derives `x-opencode-session`
  from the conversation id and documents that it must stay stable for cache warmth. ORQEN already
  does the equivalent; no change needed.
- **Server-side conversation** (`AntigravityRuntimeBridge.kt:750-762`): history is not re-sent at all
  for Antigravity. ORQEN cannot adopt this for API providers, but the principle — do not re-send
  what the provider already has — is what `ToolResultCompactor`'s references implement.
- **Path references instead of content** (`AgentSkillSession.kt:17-24`): ORQEN already passes
  attachments by path; adopted for the specification pointer.
- **Deterministic decisions instead of an LLM call** (`MainViewModel.kt:5174-5192` in MH): adopted
  for tiering and fan-out.
- **Not adopted**: MH's front-truncating history window (it destroys the cacheable prefix exactly
  when context is long) and its absence of cost accounting.

---

## 5. Measurement method

`LeanExecutionContextBenchmarkTest` builds the real artefacts — `createPlan` → `persistPlan` →
`DynamicTeamPlanCompiler` → `InMemoryOrqenTaskStore` → `TaskContextBuilder` — and prints:

- `BENCH|simple_parts_forced_parallel` / `simple_steps_forced_parallel`
- `BENCH|impl_context_chars` / `impl_context_tokens_est`
- `BENCH|spec_marker_repetitions`
- `BENCH|impl_has_instructions_line` / `impl_has_target_files_line` / `impl_context_truncated_at_cap`
- `BENCH|protocol_chars` / `tool_instructions_*_chars` / `tool_specs_chars` / `static_request_chars`

Before/after numbers are taken from the same test on the same runner: the baseline branch
`feat/lean-baseline` (build repair + harness only) and the optimisation branch
`feat/lean-agent-execution`.

---

## 6. Measured before/after

Same test, same runner, two branches:

- before: `feat/lean-baseline` (build repair + harness only), run `47103825676`
- after: `feat/lean-agent-execution`, run `47108211304`

| Metric (`BENCH|` key) | Before | After |
|---|---|---|
| `simple_parts_forced_parallel` (parts for a one-line fix with Parallel Swarm on) | 3 | 1 |
| `simple_steps_forced_parallel` (compiled model-executed steps) | 6 | 1 |
| `complex_parts_forced_parallel` (3-Part app) | 3 | 3 |
| `complex_steps_forced_parallel` | 6 | 6 |
| `spec_marker_repetitions` (spec copies per worker context) | 3 | 1 |
| `impl_context_chars` | 13,527 | 8,600 |
| `impl_context_tokens_est` (chars/4, local estimate) | 3,381 | 2,150 |
| `review_context_chars` | 7,892 | 7,848 |
| `static_request_chars` (protocol + tool instructions + schemas) | 5,978 | 5,978 |

`impl_context_tokens_est` is a local estimate (`chars/4`), not provider-reported usage; real usage
requires live provider keys and is labelled separately everywhere in the app.

The simple-task delta is the headline: 3 Parts / 6 model-executed steps became 1 Part / 1 step
(2 steps when the team explicitly requires an independent reviewer, which is the default team
configuration and is enforced by the supervisor's override). The surviving context is 36% smaller
because the specification is carried once instead of three times.

Test suites: baseline `870 tests / 0 failures`; after `898 tests / 0 failures` (28 new regression
tests, none removed).

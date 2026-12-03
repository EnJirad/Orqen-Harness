# ORQEN — Intelligent Context & Token Optimization

> Scope: every API-backed agent execution path (Chat Mode, Task Mode, parallel swarm, background
> supervisor). CLI (Antigravity/Claude/DeepSeek harness) requests are unchanged except that the
> engineering protocol is no longer duplicated into their wrapper prompt when the API path already
> injects it.

## 1. Root-cause analysis

The symptom was **not** provider behaviour. It was ORQEN's request construction: every tool result
was written into the conversation verbatim and then re-sent on every subsequent turn, and the only
bound on the conversation was a *message count*.

| # | Root cause | Exact location (before this change) | Effect |
|---|-----------|-------------------------------------|--------|
| RC1 | `read_file` returns up to 24 000 chars per call | `runtime/WorkspaceToolExecutor.kt:343` (`take(24_000)`) | one file read ≈ 6 K tokens |
| RC2 | Every tool result is injected at up to 16 000 chars, up to 8 calls per turn | `runtime/CoreAgentPolicy.kt:51`, `runtime/WorkspaceToolExecutor.kt:1632`, `:1826` | one turn of parallel reads ≈ 128 KB of prompt |
| RC3 | The window is bounded by **message count only** (24), never by tokens/bytes | `runtime/CoreAgentPolicy.kt:58`, `WorkspaceToolExecutor.kt:1597` (`pruneContextWindow`) | 24 messages × 16 KB ≈ 384 KB legal payload; no model-window awareness anywhere |
| RC4 | Full tool history is re-sent on every iteration until the count bound drops it | `WorkspaceToolExecutor.kt` loop appends `assistant` + `tool`/`user` messages and re-sends the whole list | input tokens grow 1 K → 36 K within one session |
| RC5 | The engineering protocol is concatenated in **three** places for an API task agent | `TeamAgentRunner.kt:1032-1046` (system), `AntigravityRuntimeBridge.kt:725,747` (prompt wrapper), `RuntimeStepExecutionAdapter.kt:66-78` (swarm directive) | ~1.5 KB duplicated on every request |
| RC6 | Provider-reported usage is discarded; local estimate ignores native tool messages | `provider/adapters/*` (no `usage` parsing), `AIExecutionRuntime.kt:144` (`prompt.length/4`) | the number shown was neither provider nor a correct estimate |
| RC7 | Conversation compaction exists but is **never called** in production | `session/HierarchicalMemoryManager.kt:456` `compactConversationIfNeeded` — only test call sites | long sessions have no lifecycle-level compaction at all |
| RC8 | Recovery re-probes the same model on every supervisor tick | `runtime/TeamAgentRunner.kt` `probeModelForRecovery` (no cache/coalescing) | duplicate requests during an outage |
| RC9 | A retried step restarts with a blank loop context | orchestration → new `AgenticToolLoop.run` per attempt | repeated reads/probes and lost task state |
| RC10 | Each execution path assembled its own prompt independently | `PersistentTaskOrchestrator.kt:548`, `AutonomousSupervisorEngine.kt:1310,2356`, `RuntimeStepExecutionAdapter.kt:78` | no single place could enforce a budget |

**Measured consequence.** With the previous code, a 10-turn step doing one 24 KB `read_file` per
turn built requests up to ≈163 KB (≈40 K tokens) and kept growing until the 24-message count bound
started dropping messages one by one — which could also orphan a `tool` message from its
`assistant` tool-call message, producing provider 400s.

## 2. Architecture: one Context Manager for every API path

New package `com.jarves.mh.context` (plain JVM Kotlin, no Android dependency):

```
AgentContextManager                 one instance per process (TeamAgentRunner)
 └── AgentContextSession           one per (mode, agent, project, task, conversation)
      ├── system instruction       stored once per session, never concatenated
      ├── TaskExecutionContext     objective, constraints, decisions, errors,
      │                            file refs, verification evidence, completed steps
      ├── delivered tool results   reference ids + content hashes + liveness
      ├── retry read cache         pure reads keyed by file fingerprint
      └── request analytics        recorded into TokenAnalytics
AdaptiveContextBudget               model window → output reserve → safety margin
                                    → system/tool cost → task complexity → message budget
ToolResultCompactor                 file summaries, relevant excerpts, log elision,
                                    explicit omission markers, dedupe-by-reference
TokenAnalytics                      provider-reported vs locally estimated per request
```

### 2.1 Identity and isolation

`ContextIdentity(agentId, conversationId, taskId, projectId, stepId)` is hashed into
`MODE|agent|project|task|conversation`. Two agents, tasks or conversations can never resolve to the
same session; Chat Mode and Task Mode are separate buckets. Durable state records its identity and
`restoreJson` refuses a record whose agent/project/task/conversation does not match, so a resumed
task cannot leak into an unrelated agent.

### 2.2 Adaptive budget (no universal limit)

```
inputBudget   = contextWindow − outputReserve − safetyMargin
messageBudget = (inputBudget − systemTokens − toolSchemaTokens)
                × lerp(minUsable, maxUsable, taskComplexity)
trigger       = messageBudget × compactionTriggerFraction
hardLimit     = messageBudget × hardLimitFraction
```

* Window comes from `ModelContextProfileRegistry` (GPT-4.1/4o 128 K, Claude 200 K, Gemini 1 M,
  DeepSeek 128 K, …), with per-model and per-session overrides and an explicit configurable fallback
  for unknown models.
* Output reserve is the model's real max output, bounded by configurable fractions/tokens.
* Safety margin defaults to 8 % (min 400 tokens) and is configurable.
* Task complexity scales between 55 % and 85 % of the post-reserve window using observable inputs
  (step count, step description size, target files, pending steps, memory size).
* `ContextBudgetConfig` exposes every constant; nothing is hard-coded per provider.

When the window crosses the trigger the session compacts older groups into the pinned first message:
task state (objective/constraints/decisions/errors/evidence/files) is re-emitted from
`TaskExecutionContext`, completed tool operations are summarised, and the newest turns stay verbatim.
If one pathological message still exceeds the hard limit, its body is elided with an explicit marker
rather than letting the provider reject the request. Compaction is idempotent (the summary is folded
into the pinned message, never appended as a new message), so repeated compactions cannot grow the
window and Anthropic's role-alternation rule is never violated.

### 2.3 Tool-result policy

* Reads larger than 6 KB become `[FILE SUMMARY path=… total_lines=… retained_lines=…]` plus excerpts
  with exact `@@ start-end @@` ranges; omitted ranges are listed and every omission is explicit.
* Command/build/test logs keep the head, the tail and **every** failure line (`BUILD FAILED`, `e:`,
  `unresolved reference`, `Tests failed`, `panic`, `permission denied`, …) verbatim, then elide the
  middle with `…[N chars elided]…`.
* `stderr` is preserved up to its own share of the budget.
* An identical repeat of a result that is still in the live window becomes
  `[TOOL_RESULT … reuse_of="tr_N"]`; once the original is compacted away the reference is marked dead
  and the next identical call returns the full body again. Full content is therefore always
  reachable — never silently discarded.
* Every result carries a stable `ref="tr_N"` and the session records which refs are still present.

### 2.4 Recovery and retry

* `probeModelForRecovery` coalesces concurrent probes and reuses a result for 20 s.
* `enterStep()` distinguishes a first attempt from a retry and counts retries honestly.
* A retry reuses the session's durable `TaskExecutionContext` (objective, decisions, errors,
  evidence, files) instead of rebuilding it.
* Pure reads whose file fingerprint (`lastModified xor length`) is unchanged are served from the
  retry cache instead of being executed again; mutations/commands/tests are never cached.
* The loop's own per-turn timeout and step budget are unchanged, so recovery cannot loop forever.

### 2.5 Analytics

`TokenAnalytics` keeps a bounded (500) thread-safe ring of `ContextRequestMetrics`:

agent/task/step/session/conversation IDs, provider/model/mode, system and tool-schema sizes,
estimated input tokens, provider-reported input/output/reasoning/cache-read/cache-write tokens
(`providerReportedUsage` flag), output chars, request payload bytes, tool-result bytes, message and
tool-result counts, context size before/after compaction, compaction count, deduplicated tool results,
retry/recovery counts, estimated cost (known models only) and actual cost (only when a provider
reports one). `snapshot()` aggregates totals, per-agent growth and token mass per component
(`tool_results`, `system_instruction`, `tool_schemas`, `conversation_messages`) and names the largest
contributor.

## 3. Integration points

| Path | File | Change |
|------|------|--------|
| Tool loop (all API agents) | `runtime/WorkspaceToolExecutor.kt` `AgenticToolLoop.run` | optional `contextManager`/`contextIdentity`/`contextMode`; tool results rendered through the session; governance replaces message-count pruning; per-turn provider usage captured; correct token accounting |
| Agent runner | `runtime/TeamAgentRunner.kt` | owns the process-wide manager with a file-backed durable store; passes identity, mode, objective and constraints; records provider-reported usage when complete; probe dedupe |
| Runtime request | `multiagent/engine/AIExecutionRuntime.kt`, `RuntimeStepExecutionAdapter.kt` | objective/constraints seeded from the real task; duplicate protocol removed from the swarm directive |
| Prompt wrapper | `runtime/AntigravityRuntimeBridge.kt` | `includeProtocol=false` for API agents (CLI keeps it) |
| Providers | `provider/adapters/{OpenAiCompatible,Anthropic,Gemini}Adapter.kt` | real `usage` parsed; OpenAI-compatible asks for `stream_options.include_usage` (not for custom gateways) |
| OpenCode session | unchanged semantics | `ProviderRequestOptions.sessionId` is forwarded on every request, including tool turns and background agents |

Backward compatibility: every new parameter has a default, the legacy message-count pruning still
runs when no manager is supplied, and no tool, mode or parallelism was removed.

## 4. Measurements (from the regression suite, not hand-written)

`AgenticToolLoopContextRegressionTest` drives the real `AgenticToolLoop` against a scripted provider
and a 1 400-line file per read, so the numbers are produced by the shipping code path.

| Scenario | Legacy (message-count window) | With context engine |
|---|---|---|
| 10-turn step, one 24 KB read per turn — largest request | **161 178 chars (~40 K tokens)** | **24 381 chars (~6.1 K tokens)** |
| 12-turn step, 16 K-token model budget — largest request | n/a (no budget) | 21 945 chars, 1 compaction |
| Per-request growth (engine, 12 turns) | monotonic until 24 messages, then drops whole pairs | `30 → 2 465 → 4 900 → … → 21 945 → 15 274` (compaction pulls it back down) |
| Same file read twice in one step | full body sent twice | second is `reuse_of="tr_N"` (~200 chars) |
| Retry after a disconnect | reads executed again | `reusedReadCount ≥ 1` (no re-execution while the file fingerprint is unchanged) |

Reduction on the worst-case request: **161 KB → 24 KB (≈ −85 %)**. The payload now plateaus instead
of growing every turn, and the reported symptom (1 K → 36 K input tokens on the same session) is
consistent with the legacy 40 K-token request measured here.

## 5. Verification

Run with `gradle :app:testOnlineDebugUnitTest --tests …` (pure JVM, no emulator):

| Suite | Tests | Result |
|---|---|---|
| `context.ContextEngineTest` (budget, compaction, isolation, dedupe, analytics, persistence) | 21 | pass |
| `runtime.AgenticToolLoopContextRegressionTest` (long loop, parallel reads, dedupe, isolation, compaction, disconnect recovery, restart, chat mode, OpenCode header, legacy fallback) | 12 | pass |
| `runtime.NativeToolCallingLoopTest`, `runtime.ToolResultElisionTest`, `runtime.CoreAgentPolicyTest` | 15 | pass |
| `provider.*` (tool calling over OpenAI/Anthropic wire formats) | 18 | pass |
| `multiagent.PartA4ProductionIntegrationTest`, `ProductionReadinessCoreTest`, `OverhaulEfficiencyAndReliabilityTest`, `ModelSwitchInstantResumeTest` | 39 | pass |
| `runtime.*`, `multiagent.engine.*`, `multiagent.session.*` (broader regression) | 347 | 346 pass; the single failure is `Part1CoreLogicAndModelsTest > ai office exposes owner avatar …`, which asserts the office avatar animation and does not touch any file changed here (see §1 of the report) |

Chat Mode is exercised both by `chat mode runs without tools and is labelled as chat` and by the
provider suite; per-agent isolation is asserted for parallel agents, separate tasks and a durable
state file that refuses a mismatched identity.

## 6. Remaining limitations

* Token counts are estimated at ~4 chars/token unless the provider reports usage; local estimates are
  labelled `ESTIMATED_LOCAL` and never presented as actual.
* Reasoning/cache-write tokens are only recorded when a provider reports them (none of the current
  wire formats exposes a cache-write count on the streaming path).
* File summaries select excerpts using the task vocabulary; a file whose content does not share any
  vocabulary with the prompt falls back to its head (imports/signatures), which is intentional but may
  require a follow-up ranged read.
* Durable context state is per-device (`files/orqen/context`); it is not synced across devices.
* The swarm prompt still carries the team roster and step context; the budget governs their size but
  does not remove them, because they are genuinely required to work.

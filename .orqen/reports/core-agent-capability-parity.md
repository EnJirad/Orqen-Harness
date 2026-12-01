# Core Agent Capability Parity — every ORQEN agent runs the same engine

> The Owner asked, in effect: *are all the AIs as capable as each other yet?* They were not.
> This report states what was unequal, what was changed, and the evidence that it is now equal.

## 1. What "equally capable" was actually asking about

The previous audit found that ORQEN ran **two different agent loops** and that an agent's ability
depended on the transport it happened to be bound to, not on its role:

| execution path | loop | turn budget | tool channel |
|---|---|---|---|
| Solo / chat (Claude Code CLI) | the CLI's own loop | 25 (`--max-turns 25`) | native CLI tools |
| Team agent on **Antigravity** | the CLI's own loop | CLI-managed | native CLI tools |
| Team agent on **any API provider** | `AgenticToolLoop` | **18**, clamped to 20 | ORQEN-parsed `[TOOL_CALL ...]` prose |
| `AgenticToolLoop` default | — | **10** | — |

So a Developer agent with the same role, same project and same permissions gave up at turn 18 on an
API provider where the identical agent on a CLI would have continued to 25. Worse, the API lane had
no native function calling at all: tools were requested by regex-parsing the model's own prose,
which means typed arguments, parallel calls, provider-side validation and error signalling were all
missing. That is the concrete meaning of "some agents are worse".

`SharedAgentExecutionEngine.kt` — which contains `AgentPermissionGuard` and `AgentSessionManager` —
was already present in the tree but **never called from any execution path** (verified by grep), so
it provided parity on paper only.

## 2. What changed

### 2.1 One capability policy (`runtime/CoreAgentPolicy.kt`, new)

A single source of truth for everything an agent may spend or do:

- `MAX_TURNS = 24` — used by the API loop **and** passed to the Claude CLI as `--max-turns`.
- `PER_TURN_TIMEOUT_MS = 10 min` — a ceiling for **one model request**.
- `STEP_BUDGET_MS = 90 min` — a ceiling for the step, checked **between** turns.
- `MAX_TOOL_RESULT_CHARS = 8 000`, `MAX_CONTEXT_MESSAGES = 8`, `MAX_TOOL_CALLS_PER_TURN = 6`.
- `supportsNativeTools(protocol)` — decides native vs fallback honestly.
- `sessionIdFor(agent, project)` — stable per-agent, per-project conversation identity.

### 2.2 Native tool calling (`provider/core/ToolProtocol.kt`, new)

- `ToolSpec` — provider-neutral tool schema.
- `StreamToolCallAccumulator` — reassembles fragmented streaming tool calls for **three different
  wire formats** (OpenAI index-keyed `delta.tool_calls`, Anthropic `content_block_start` +
  `input_json_delta`, Gemini whole-`functionCall`), with a hard per-call cap so a runaway stream
  cannot grow a buffer without limit.
- `ToolSchemaRenderer` — `tools` for OpenAI (`type:function`), Anthropic (`input_schema`), Gemini
  (`functionDeclarations`).
- `ToolMessageRenderer` — canonical assistant tool-call / tool-result messages rendered per provider.

`ProviderAdapter.sendChatCompletion` gained a defaulted `options: ProviderRequestOptions`, so no
existing caller changed and only the agent loop passes tools.

### 2.3 Adapters

`OpenAiCompatibleAdapter`, `AnthropicAdapter`, `GeminiAdapter`: send `tools`, parse streamed tool
calls, and render tool turns in their own protocol. `CustomProviderAdapter` delegates;
`AntigravityAdapter` ignores them (its CLI executes tools itself).

Anthropic-specific hazard, handled: the loop emits one `tool` message per result, which is a run of
consecutive same-role turns. The adapter merges them into a single `user` turn of `tool_result`
blocks, **and flushes the buffer after the loop** — without that flush the final turn's results were
dropped, which the socket test caught (see §4.2).

### 2.4 The loop (`runtime/WorkspaceToolExecutor.kt`)

- Prefers the provider's tool-call channel; **falls back to the text protocol** when a provider or
  model has no native support. The fallback is a compatibility path, not a downgrade.
- The system prompt no longer teaches `[TOOL_CALL ...]` syntax when native tools are active.
- Tool results are returned as real `tool` messages keyed by the provider's call id.
- Context pruning removes a whole call group at a time, so a `tool` result can never be orphaned
  from the assistant tool call that produced it.
- Results are held positionally, so two identical calls in one turn are two real executions.
- One wall-clock `withTimeout` around the entire loop was **removed**: it killed agents that were
  progressing. Requests are now bounded individually and an exhausted step budget is reported as
  `[INCOMPLETE]` rather than as success.

### 2.5 Tool advertisement is derived from the same flags

`WorkspaceToolExecutor.toolSpecs(...)` and `toolPromptInstructions(...)` take the same four
capability flags, so the schemas the model receives and the prose it reads cannot drift apart.

### 2.6 Session identity

The `x-opencode-session` header was `orqen-<providerConfigId>` — one id shared by **every agent in
every project** on that provider. It is now the caller's per-agent, per-project identity, so
unrelated work can no longer share a remote conversation.

## 3. Files

New:

- `app/src/main/java/com/jarves/mh/provider/core/ToolProtocol.kt`
- `app/src/main/java/com/jarves/mh/runtime/CoreAgentPolicy.kt`

Modified:

- `provider/core/ProviderCore.kt` — `ToolCallDelta`, `AiStreamChunk.toolCallDelta`, `options` param.
- `provider/adapters/{OpenAiCompatible,Anthropic,Gemini,Custom,Antigravity}Adapter.kt`
- `runtime/WorkspaceToolExecutor.kt` — `toolSpecs`, native prompt mode, native loop, pruning.
- `runtime/TeamAgentRunner.kt` — native tools, session id, policy turn budget, no whole-loop timeout.
- `runtime/ClaudeRuntimeBridge.kt` — CLI turn budget now comes from the policy.

Tests added (28):

- `provider/ToolProtocolTest.kt` (12) — fragments, ordering, overflow, schemas, message rendering.
- `provider/OpenAiToolCallingAdapterTest.kt` (3) — real localhost socket: request body, streamed
  fragments, tool-message wire shape, session header.
- `provider/AnthropicToolCallingAdapterTest.kt` (2) — `input_schema`, `tool_use` streaming, parallel
  `tool_result` merging **and flush**.
- `runtime/NativeToolCallingLoopTest.kt` (4) — real loop: native call executes a real tool and its
  result reaches the model as a `tool` message; text fallback still works; schema/prompt parity.
- `runtime/CoreAgentPolicyTest.kt` (6) — budget equality, clamping, native-support matrix, isolation.

## 4. Evidence

### 4.1 Full gate

```
./gradlew :app:testOnlineDebugUnitTest   -> BUILD SUCCESSFUL
638 tests / 80 suites, 0 failures, 0 errors, 0 skipped
```

(610 before this change; 28 added here.)

### 4.2 The socket tests found two real bugs before release

1. **Dropped final tool results (Anthropic).** `parallel tool results are merged into one user turn`
   failed with 2 messages instead of 3: the buffered `tool_result` blocks were only flushed when a
   *following* non-tool message appeared, and the loop always ends on tool results. On a real Claude
   request the model would have received a `tool_use` with no answer and the turn would have stalled.
   Fixed by flushing after the loop; the test now pins it.

2. (Earlier in this suite) a malformed argument fragment was silently assembled into invalid JSON;
   covered so the executor fails loudly instead of acting on a truncated path.

### 4.3 Release artifact and CI

Built from this tree, then published:

```
versionCode 14, versionName 1.0.13
size      73,877,717 bytes
sha256    f9a7c125fa0c990059a36949c227e130b557955ba9224a727bf405c85d2e70d1
signer    CN=ORQEN CI Debug, OU=CI, O=ORQEN, C=TH
cert SHA-256 f506e213145a52d321dc89cc9bfdc02c6a7b99f8a3ba37e2dc4a97a6deb26c7c
```

Release: <https://github.com/EnJirad/Orqen-Harness/releases/tag/v1.0.13>. The updater manifest
`releases/latest/download/orqen-update.json` answers **HTTP 200** with `versionCode: 14`, and the
asset downloaded from the release hashes to the same sha256.

GitHub Actions ran on the pushed commit `e148fc2` (run
[46756170559](https://github.com/EnJirad/Orqen-Harness/actions/runs/46756170559)) and finished
**success**. Its artifact was downloaded back into this project exactly as the Owner asked
(`apk/orqen-online-github.apk`), and both APKs carry the *same* certificate:

```
apk/orqen-online.apk          f506e213145a52d321dc89cc9bfdc02c6a7b99f8a3ba37e2dc4a97a6deb26c7c
apk/orqen-online-github.apk   f506e213145a52d321dc89cc9bfdc02c6a7b99f8a3ba37e2dc4a97a6deb26c7c
```

### 4.4 What is *not* claimed

- No live provider call was made: this environment has no API credentials. The wire format is proven
  against a real HTTP socket with real SSE payloads, not against a paid endpoint.
- No on-device run.

## 5. Remaining gaps (honest)

| Item | Status | Why |
|---|---|---|
| Cross-step transcript persistence | **not done** | Within a step an agent now has its full native tool history. Across steps, `TaskContextBuilder` still rebuilds a compact context; persisting a message list needs a new table + migration. |
| Solo/API lane | **unchanged by design** | Solo chat runs through an installed CLI runtime; there is no API-provider solo lane to upgrade. |
| `AgentPermissionGuard` wiring | **not done** | Role→permission mapping still lives in call sites (`readOnlyTools`). Wiring it would make reviewers read-only, a behaviour change not requested here. |
| Newer Anthropic tool-result content-block form | note | Results are sent as `tool_result` with string content, which every current model accepts. |
| Benchmark vs Mobile Harness | **blocked** | No credentials, no device. The harness is described in `core-agent-benchmark.md`. |

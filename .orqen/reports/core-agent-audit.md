# ORQEN Core Agent Runtime — Architecture Audit (Phase 0)

> Read-only audit. No Gradle build was run (Gradle is held by another process). Every behavioural
> claim is read from source at the cited `path:line`. Anything needing a running device is marked
> **unverified**.

## 0. Inputs read

All of `.ai/`: `agent-swarm/{architecture,architecture-diagram,benchmark,gap-analysis,handoff,implementation-plan,known-issues,progress,research,test-results}.md`,
`orqen-upgrade/{handoff,implementation-plan,known-issues,progress,test-results}.md`,
`performance/engineering-report.md`, `team-autonomy/architecture-plan.md`; plus `ARCHITECTURE.md`.

**`.ai/office/QUICK_START.md` does not exist in this repository** — there is no `.ai/office/`
directory. `.ai/` holds exactly four sub-directories: `agent-swarm/`, `orqen-upgrade/`,
`performance/`, `team-autonomy/`. Any plan pointing at `.ai/office/QUICK_START.md` is stale.

Scale for context: `ui/MainViewModel.kt` 11,235 lines, `multiagent/` 35,717 lines, `runtime/` ~60k.
The agent loop itself is ~600 lines in three files.

## 1. Current ORQEN architecture

ORQEN runs **two independent execution lanes**. They share no agent loop, and the weaker one carries
most autonomous work.

**Lane A — Solo/chat (CLI-driven, capable).** Compose → `MainViewModel` → `activeRuntime()`
(`ui/MainViewModel.kt:528-529`) → `AgentRegistry.require(kind)` (`runtime/AgentDriver.kt:32-42`) →
Claude/DSH/Antigravity bridge → `RuntimeInstaller.process()` (PRoot) → the CLI's **own native tool
loop** → `RuntimeEvent` stream (`model/Models.kt:323-357`) → reducer (`ui/MainViewModel.kt:6761-6860`).
The loop is *not ORQEN code*: Claude Code is launched `-p <prompt> --output-format stream-json
--max-turns 25` (`ClaudeRuntimeBridge.kt:167-181`), and ORQEN only parses its events including
`tool_use`/`tool_result` (`ClaudeRuntimeBridge.kt:475-570`).

**Lane B — Autonomous team (supervisor → API text protocol).**

```
ui/MainViewModel.startTeamWork()                    ui/MainViewModel.kt:7501
 -> AutonomousSupervisorEngine.submitAndSupervise   ui/MainViewModel.kt:7722
 -> AutonomousSupervisorEngine.superviseTask        supervisor/AutonomousSupervisorEngine.kt:567
      guards: budget/lease/lock/replan              :636-746
      context: TaskContextBuilder (<=16k chars)     engine/TaskContextBuilder.kt:29, :186, :193
      parallel batch <= adaptiveLimit               supervisor/AutonomousSupervisorEngine.kt:782-808
      executeStep                                   :907, :1515
 -> RuntimeStepExecutionAdapter.executeStep        engine/RuntimeStepExecutionAdapter.kt:49
 -> AIExecutionRuntime.execute                      engine/AIExecutionRuntime.kt:92-155
 -> TeamAgentRunner.executeTurn                     runtime/TeamAgentRunner.kt:138
      Antigravity provider -> runAntigravityCli     :200, :274   (real `agy` CLI, native tools)
      any other provider   -> runApiProvider        :250, :582   (text tool protocol)
 -> AgenticToolLoop.run                             runtime/WorkspaceToolExecutor.kt:1254
 -> WorkspaceToolExecutor.executeTool               runtime/WorkspaceToolExecutor.kt:217
```

Team chat uses the same entry point (`ui/MainViewModel.kt:9918` → `:10005`), so the split applies there too.

**Provider layer.** `ProviderAdapter.sendChatCompletion(config, apiKey, messages, systemInstruction,
modelId, temperature, maxTokens)` (`provider/core/ProviderCore.kt:96-115`) — **no `tools` parameter**.
Adapters are hand-written `HttpURLConnection` SSE clients (`OpenAiCompatibleAdapter.kt:125-230`,
`AnthropicAdapter.kt:122-227`, `GeminiAdapter.kt:128-...`).

**Tool layer.** `executeTool` dispatches `read_file :226`, `write_file :276`, `edit_file :347`,
`delete_file :448`, `mcp_call :546`, `list_dir :579`, `search_files :641`, `run_command :686`,
`verify_apk :905`, `web_* :936/:979/:1001/:1034` in `WorkspaceToolExecutor.kt`. Backend is PRoot via
`ProotWorkspaceCommandRunner` (`:114-190`), lock-aware (`:307-328`), path-validated.

**Persistence/context.** SQLite WAL (`SqliteOrqenTaskDatabase.kt`) with projects, tasks, task_steps,
agent_executions, checkpoints, agent_messages, task_events, `agent_sessions` (`:687`), reviews,
verification_evidence. Plans are markdown under `.orqen/plan/` (`MultiPartPlanManager.kt:144`). Step
context is rebuilt from scratch per step (`TaskContextBuilder.kt:29`, `:186`).

## 2. Reference architecture — techjarves/Mobile-Harness

Fetched over HTTP 200:
- Tree <https://api.github.com/repos/techjarves/Mobile-Harness/git/trees/HEAD?recursive=1> (HEAD `60e1172082f43f1e38fdf57da5a0b1502df041dc`)
- <https://raw.githubusercontent.com/techjarves/Mobile-Harness/HEAD/app/src/main/java/com/jarves/mh/runtime/WorkspaceGit.kt>

For line-exact citation of further files I cloned that same HEAD (`git clone --depth 1
https://github.com/techjarves/Mobile-Harness.git`); blob URLs below let each claim be checked.

The reference is a **single-agent, CLI-first harness**: packages are `CrashGuard, MainActivity,
backup, data, model, network, runtime, ui, update`. There is **no `multiagent/`, no team engine, no
supervisor, no `provider/adapters`, and no SQLite/Room** (`grep SQLiteOpenHelper|RoomDatabase` → 0
hits). It is a better *single agent*; ORQEN is the only one with a *team runtime*.

What it does differently/better:

1. **One agent loop — the CLI's.** Every protocol, including OpenAI, is mapped onto
   `ANTHROPIC_BASE_URL` plus a local format gateway (`runtime/RuntimeBridge.kt:52-120`), so the Claude
   Code binary always runs and always owns tool execution. No text tool protocol exists anywhere
   (`grep TOOL_CALL|AgenticToolLoop|WorkspaceToolExecutor` → 0 hits).
2. **Skills with real tool allow-lists.** `--allowedTools <rules>` is passed into the CLI
   (`runtime/AgentSkillSession.kt:129`) and `Read $path/SKILL.md and follow it` is prepended to the
   prompt (`:17-23`). Skills are executable constraints, not prompt prose.
3. **Bounded structured git.** `status()` = `git status --porcelain=v1 -z --no-renames` with a 1 MB cap
   that rejects partial records (`WorkspaceGit.kt:39-47`); `diff()` returns staged/working hunks per
   path with a 64 KB cap (`:49-68`); both run through PRoot with `GIT_TERMINAL_PROMPT=0`,
   `--literal-pathspecs`, 12 s timeout (`:69-105`).
4. **Per-conversation session identity.** `openCodeGoSessionId(conversationId)` → `ses_<digits>`, and
   `withOpenCodeGoSession(...)` adds `x-opencode-session` per conversation
   (`runtime/DshRuntimeBridge.kt:808-830`); same in the client (`network/ProviderApiClient.kt:392-401`).
5. **Conversation id round-trip** (`data/AppPreferences.kt:106-110`) and an explicit reviewed
   commit-and-push flow (`ui/MainViewModel.kt:880-890` → `gitCommitAndPushScript` `:5715`).

Where ORQEN is clearly ahead (must not regress): durable task/step/checkpoint state, leases,
`FileLockManager`, JobScheduler recovery, plan persistence, the review evidence gate, typed
test/build evidence with exit codes and `timedOut` flags, parallel multi-agent scheduling.

## 3. Capability comparison

| Capability | ORQEN | Mobile Harness | Gap |
|---|---|---|---|
| Iterative tool loop | CLI lane native, `--max-turns 25` (`ClaudeRuntimeBridge.kt:179-180`). API lane regex protocol, `maxTurns` 10 default / 18 team, clamped to 20 (`WorkspaceToolExecutor.kt:1268`,`:1291`; `TeamAgentRunner.kt:675`) | CLI native only (`RuntimeBridge.kt:52-120`) | **Large** for team lane |
| FS read/write/search/patch | read/write/edit/delete/list/search (`:226-684`); **no patch tool** (`edit_file` = literal replace `:347-446`); read cap 500 lines/24 KB (`:257-261`); search cap 80 hits, 512 KB, depth 6 (`:652-681`) | CLI's Read/Edit/Grep/Glob | Subset reimplementation, tighter caps, no atomic patch |
| Terminal exec + exit codes | Real PRoot bash, real `exitCode`, completion-driven (`:127-150`, `:797-808`); **stderr forced empty** (`:151-158`) | CLI-owned | Diagnostics lost (see RC9) |
| Web fetch/search | Direct → Jina → DDG (`WebIntelligence.kt:132-171`), always advertised (`:1091-1095`) | Absent | ORQEN ahead; needs key or scraping fallback |
| Git diff | **No agent tool.** Internal `SiveFacade` uses host `ProcessBuilder("git")` (`SiveRuntime.kt:56-61`) → inert on Android (`:76`). Push = `git add -A`, fixed message (`MainViewModel.kt:8899-8901`) | First-class bounded `status()`/`diff()` (`WorkspaceGit.kt:39-68`) | **Large**, and current code misleads |
| Tests | Strong: commit-keyed `VerificationLedger` + TTL + non-determinism filter (`VerificationLedger.kt:39-94`), typed evidence incl. `timedOut` (`WorkspaceToolExecutor.kt:44-66`), count parsing (`:1120-1129`) | None | ORQEN ahead, but see RC5 |
| Session persistence | `agent_sessions` metadata (`SqliteOrqenTaskDatabase.kt:687`, `:1285-1324`; `PersistentEntities.kt:370-382`) — **no transcript** | Conversation id in prefs (`AppPreferences.kt:106-110`) | Neither persists the transcript |
| Session header | Only OpenAI adapter, from `config.id`, only when URL/name has "opencode" (`OpenAiCompatibleAdapter.kt:20-29`) | Per-conversation `ses_…` (`DshRuntimeBridge.kt:808-830`) | Static per provider, not per conversation |
| Streaming tool calls | CLI lane yes (`ClaudeRuntimeBridge.kt:475-570`). API lane **no** — chunks buffered, only final text parsed (`WorkspaceToolExecutor.kt:1302-1307`) | CLI-owned | API lane cannot stream tool calls |
| Parallel tool calls | Read-only batch concurrent (`:1326-1343`); steps parallel across agents (`AutonomousSupervisorEngine.kt:782-808`) | CLI-owned | ORQEN ahead at orchestration, within-turn read-only only |
| Error recovery | Classifier + retry gate + failover + reassignment (`RequestExecutionPolicy.kt:40-209`, `AutonomousRecoveryEngine.kt:84-95`); JobScheduler reconcile (`TaskRecoveryJobService.kt:39-120`) | Process retry | ORQEN ahead |
| Model routing | `ProviderOrchestrator.kt:25-97`, `TeamModelIntelligence.kt:69-229` | Per-agent picker | ORQEN ahead |

## 4. Root causes

### RC1 — Native function calling is absent from the provider layer (highest impact)
`sendChatCompletion` has no `tools`/`tool_choice` (`ProviderCore.kt:104-112`), so no adapter ever sends
a schema: OpenAI body is model/messages/temperature/max_tokens/stream (`OpenAiCompatibleAdapter.kt:186-192`),
Anthropic is model/messages/max_tokens/temperature/stream (+system) (`AnthropicAdapter.kt:183-196`),
Gemini is `contents` + `generationConfig` (`GeminiAdapter.kt:170-171`). The model already *has*
`AiMessage.toolCalls`/`toolCallId` (`ProviderCore.kt:76-77`) and `AiStreamChunk.toolCall` (`:93`), but
they are never serialized (`OpenAiCompatibleAdapter.kt:163-184` writes only role/content/name) and
never populated: the OpenAI parser emits only `delta.content` (`:212-227`), the Anthropic parser handles
only `content_block_delta` text and `message_stop`, discarding `tool_use`/`input_json_delta`
(`AnthropicAdapter.kt:210-225`). API agents can only call tools by writing prose a regex understands.

### RC2 — The only API-lane loop is a regex protocol with a 1.6 KB result budget
Schema is prose in the system prompt (`WorkspaceToolExecutor.kt:1069-1100`); parsing is a hand-rolled
brace matcher (`:1190-1252`) capped at 6 calls/turn (`:1315`); the loop is
`for (turn in 1..maxTurns.coerceIn(1, 20))` (`:1291`) with default `maxTurns = 10` (`:1268`) and 18 for
team steps (`TeamAgentRunner.kt:675`); results are cut to **1,600 chars** (`:1272`, applied `:1363`)
while evidence holds 16 KB (`:803`); older context is deleted (`:1379-1381`, `maxContextMessages = 8`
`:1271`); no parsed call means `break` (`:1316-1318`), so a prose answer silently ends the loop.

### RC3 — Continuations are new prompts, not conversation state
Every "continue with the results" step re-invokes the runtime with a concatenated, truncated prompt:
MCP follow-up uses `finalOutputText.take(2000)` (`RuntimeStepExecutionAdapter.kt:275-282`); the HELP
resume uses `.take(1800)` + `.take(2000)` (`:246-253`). `runApiProvider` has no conversation id at all
(`TeamAgentRunner.kt:582-600`), and `AgenticToolLoop.run` starts a fresh `messages` list from the new
prompt (`WorkspaceToolExecutor.kt:1277-1279`). The model never sees its own prior turn as a message.

### RC4 — Team agents cannot reach the capable CLI runtimes
`executeTurn` branches only on Antigravity (`TeamAgentRunner.kt:177-179` → `:200`), else `runApiProvider`
(`:250`). The file has zero references to `claude`/`dsh`. Yet `AgentRegistry.builtIns` registers Claude
Code and DSH with `RESUME`/`INTERACTIVE_APPROVALS` (`runtime/AgentDriver.kt:44-84`), reachable only via
`activeRuntime()` (`ui/MainViewModel.kt:528-529`) — solo/chat. A team agent on Anthropic/OpenAI gets
RC2's text loop; on Antigravity it gets the real CLI.

### RC5 — Verification evidence can be silently stale
`run_command` reuses a PASSED result via `findReusable(cmd, workspaceCommit, now)`
(`WorkspaceToolExecutor.kt:765-784`) where `workspaceCommit` is raw `HEAD` (`:757-759`,
`GitRevision.readHeadCommit` `:78-103`); the key is `commit|command` with 24 h TTL
(`VerificationLedger.kt:47-50`, `:83-94`). Uncommitted edits do not change `HEAD`, and a non-git
workspace collapses to `"no-commit"` (`:48`). Edit → test → pass → edit again → the second run is
skipped and the agent is told "Reused verified evidence for commit …" (`:775-777`). Green tests can be
reported for code that never ran.

### RC6 — A response cache can replay a previous turn
`executeTurn` keys on `slot|providerId|modelId|promptHash|workspaceSignature` (`TeamAgentRunner.kt:164-167`)
and returns the stored result on a hit (`:169-175`), storing only when `writtenFiles.isEmpty()`
(`:268-270`). The supervisor path enables it: `enableCache = true` (`AIExecutionRuntime.kt:115`).
Identical prompt + identical file sizes/mtimes is not proof the step is satisfied; a step can
"complete" with zero tool execution.

### RC7 — Session persistence stores metadata, never the transcript
`AgentSessionEntity` has ids/provider/model/`nativeConversationId`/status only
(`PersistentEntities.kt:370-382`). `AgentSessionManager` only creates/refreshes and writes the native id
(`SharedAgentExecutionEngine.kt:98-162`); the adapter updates it only when the runtime returns one
(`RuntimeStepExecutionAdapter.kt:162-164`), which for API providers is never
(`AIExecutionRuntime.kt:153`, set only by the `agy` parser `TeamAgentRunner.kt:458-466`). The only writer of
conversation turns is the chat controller (`MultiSessionChatController.kt:133`); the only other
caller is a disk-restore path (`DurableTaskRepositories.kt:713`). Agent steps persist no turns. "Resume" is therefore reconstructed by
`TaskContextBuilder`: prior steps to 200 chars (`:86`), messages to 200 (`:161`), findings to 220
(`:154`), whole prompt cut at `maxChars` (`:186`).

### RC8 — The permission model is dead code
`AgentPermissionGuard` (`SharedAgentExecutionEngine.kt:46-91`) and `createToolExecutor` (`:321-333`) are
referenced **only from tests** (`app/src/test/java/com/jarves/mh/multiagent/AiTeamArchitectureRebuildTest.kt:206-214`).
Live enforcement is scattered booleans: `readOnly`/`allowShellCommands` (`WorkspaceToolExecutor.kt:202-205`),
`BuildModePolicy.githubOnly` (`BuildModePolicy.kt:9-17`), six regexes (`WorkspaceToolExecutor.kt:208-215`).
There is no single decision point in front of `executeTool`, as `known-issues.md:31-33` already admits.

### RC9 — Tool output fidelity is lost three times
PRoot merges stderr into stdout and hard-codes `stderr = ""` (`WorkspaceToolExecutor.kt:151-158`),
tailing 64 KB (`:151`); evidence keeps 16 KB/8 KB (`:803-804`); the loop shows 1,600/800 chars
(`:1363-1366`). Exit code survives (`:802`, `:805`), so pass/fail is honest, but the diagnostic text the
fix step needs is usually gone.

### RC10 — No patch/diff tool, and the diff helper cannot work on device
Dispatch has no `apply_patch`/`git_diff`/`git_status` (`:226-1065`). `SiveFacade.planForWorkspace` calls
host `ProcessBuilder("git", "-C", …)` (`SiveRuntime.kt:56-61`); Android has no host `git`, so
`runCatching` yields null and callers fall back to "change impact unknown" (`:76`) — the change-impact
planner is likely inert (**unverified at runtime**). The team push stages everything with `git add -A`
and a fixed message (`MainViewModel.kt:8899-8901`), leaving no reviewable diff surface.

### RC11 — Docs and code disagree on the 1-hour deadline
`ARCHITECTURE.md:91` claims `--print-timeout 60m` in `AntigravityRuntimeBridge.kt` "is replaced". It is
still passed: `addAll(listOf("--print-timeout", "60m"))` (`AntigravityRuntimeBridge.kt:700`, inside
`antigravityCommand` `:696-708`). Production does enable rolling slices
(`RecoveryLimitsConfig(autoContinueAfterCheckpoint = true)` `ui/MainViewModel.kt:872-874`), but the
CLI-level cap and the 1 h `maxTotalTaskDurationMs` default (`AutonomousRecoveryEngine.kt:91-92`) remain.
Planning from the doc would be wrong.

### RC12 — The tool prompt advertises tools that may not exist
`toolPromptInstructions` always lists `web_*`, `verify_apk`, `mcp_call`, `delete_file`
(`WorkspaceToolExecutor.kt:1081-1095`) regardless of whether `WebIntelligenceProvider` is installed
(`WebIntelligence.kt:531-543`) or any MCP server is connected (`:546-566`). The model sees a capability
list that does not match reality — a direct cause of repeated retries on impossible tools.

## 5. Recommended implementation sequence

**P0 — stop false successes (hours, no API change)**
1. `AIExecutionRuntime.kt:115` → `enableCache = false` for supervised steps (kills RC6).
2. Key the verification ledger on `commit + dirty-fingerprint + command`
   (`WorkspaceToolExecutor.kt:757-784`, `VerificationLedger.entryKey` `:47-50`; reuse the existing
   fingerprint idea at `RuntimeStepExecutionAdapter.kt:499-505`). ~20 lines, protects the whole gate.
3. Pass real capabilities into `toolPromptInstructions` (`:1070-1100`) so RC12 disappears.
4. Return stdout/stderr separately from `ProotWorkspaceCommandRunner` (`:151-158`) and raise
   `maxToolResultChars` to ~8 KB with head/tail elision (`:1363-1366`).

**P1 — give the API lane a real tool loop (1–2 days, highest leverage)**
5. Add `tools` to `sendChatCompletion` (`ProviderCore.kt:104-112`); emit it in the OpenAI/Anthropic
   bodies (`OpenAiCompatibleAdapter.kt:186-192`, `AnthropicAdapter.kt:183-196`); serialize
   `toolCalls`/`toolCallId` (`:163-184`); parse streamed `tool_calls` and `tool_use`/`input_json_delta`
   (`:212-227`, `AnthropicAdapter.kt:210-225`).
6. Convert `AgenticToolLoop` to a message loop: append `assistant(tool_calls)` and
   `tool(tool_call_id, content)` instead of a synthetic user turn (`WorkspaceToolExecutor.kt:1350-1381`),
   keep full results, and make the turn cap a policy value (`:1268`, `:1291`). Keep the regex parser as
   a fallback for providers without tool support.

**P2 — stateful continuation (1–2 days)**
7. Persist the session message list (extend `agent_sessions` at `SqliteOrqenTaskDatabase.kt:687` or add
   a sibling table) and have `RuntimeStepExecutionAdapter` continue the same conversation instead of
   `request.copy(prompt = …)` (`:246-253`, `:275-282`). This is what turns "answers" into "finishes".

**P3 — one runtime, not two (2–3 days)**
8. Route team agents through `AgentRegistry` CLI drivers when the provider supports it
   (`TeamAgentRunner.kt:177-180` + `AgentDriver.kt:44-84`), keeping `runApiProvider` as fallback.
   Removes RC4 without new machinery.

**P4 — one permission decision point (1 day)**
9. Wire `AgentPermissionGuard` (`SharedAgentExecutionEngine.kt:46-91`) into `executeTool` (`:217`) as a
   single `decide(agentId, role, tool, args)` gate before exposing four Owner-facing modes.

**P5 — diff/patch surface (2–3 days)**
10. Add `git_status`/`git_diff` tools that run git **inside PRoot** (mirroring `WorkspaceGit.kt:39-68`
    through `RuntimeInstaller.process`), plus `apply_patch`; re-point `SiveFacade.planForWorkspace`
    (`SiveRuntime.kt:51-70`) off the host `ProcessBuilder`.

**Must NOT be rewritten**
- `AutonomousSupervisorEngine` step/budget/lease/lock/replan machinery (`:567-1250`) — the reason ORQEN
  has a team at all; the reference has no equivalent.
- `ReviewProtocol` / `ReviewEvidenceGate` / typed test-build evidence
  (`RuntimeStepExecutionAdapter.kt:464-542`, `WorkspaceToolExecutor.kt:44-78`) — the strongest asset
  here; change only the ledger key (P0.2).
- CLI stream parsers (`ClaudeRuntimeBridge.kt:475-570`, `AntigravityRuntimeBridge` parser,
  `DshSdkProtocolParser`) — the only working native-tool path today.
- `antigravityCommand` flag assembly (`AntigravityRuntimeBridge.kt:696-708`) — only the
  `--print-timeout` value (RC11) is worth revisiting, with tests.
- Solo streaming batching in `MainViewModel.kt:1160-1180` — already fixes O(n²) deltas.

## 6. Explicitly unverified

- Any runtime behaviour on a device (no build/run permitted; Gradle busy elsewhere).
- Whether `SiveFacade.planForWorkspace` ever succeeds on Android (RC10) — code says no, not executed.
- Whether any configured provider actually requires `x-opencode-session` today.
- Token/cost impact of the 1,600-char truncation — asserted from code, not measured.
- Whether any team provider config uses a CLI-capable provider other than Antigravity (RC4) — depends
  on persisted settings, not source.

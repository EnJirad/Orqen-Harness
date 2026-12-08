# Native Agent Token Economy — Audit and Refactor

Reference architecture: [techjarves/Mobile-Harness](https://github.com/techjarves/Mobile-Harness) @ `60e1172`
Target repository: Orqen-Harness @ `76e3e0d` (landed on `main`)

## 1. How the audit was done

The two trees were cloned side by side and compared file by file: every code path that can reach
an AI provider (CLI spawn, adapter HTTP, local gateways, remote executor) was traced from the
"send" tap. Nothing below is inferred from README files; each claim carries a `file:line`.

Repository sizes explain most of the behaviour difference up front: Orqen is 122k Kotlin lines in
234 files, the reference is 34k in 61 files. Orqen's extra mass is the AI-Team (multi-agent) layer,
which is **not** on the default chat path.

## 2. Confirmed root causes

### RC-1 — The default lane replays up to 160,000 characters of history on every send

`app/src/main/java/com/jarves/mh/runtime/ClaudeRuntimeBridge.kt:1126` (and the identical
`DshRuntimeBridge.kt:718`) define `MAX_CONVERSATION_HISTORY_CHARACTERS = 160_000`, applied at
`ClaudeRuntimeBridge.kt:702` through `recentWithinCharacterBudget`.

That is roughly 40k input tokens on **every** turn, and the cost grows quadratically with
conversation length: turn N re-sends everything before it. The provider is billed for the whole
prefix each time, and because a fresh `claude -p` process starts from a new session id
(`ClaudeRuntimeBridge.kt:98`, `val sessionId = UUID.randomUUID().toString()`), the prompt cache
never warms across turns.

Additionally the old truncation helper cut the *oldest kept message mid-text*
(`RuntimeBridge.kt:51`, `message.text.takeLast(remaining)`), so a code block's opening could be
dropped while its tokens were still billed.

### RC-2 — The provider's measured usage was thrown away

Claude Code's terminal `result` event carries `usage` (input, output, cache read, cache write) and
`total_cost_usd`. Both repositories matched `"result"` and read only `is_error`/`result`
(`ClaudeRuntimeBridge.kt:709` in Orqen, `:615` in the reference), discarding the accounting.

What remained were four competing *estimates*: a per-million table (`TokenAnalytics.kt:199`), a flat
`$3/M` (`ProviderManager.kt:245`), a name-substring heuristic (`ArchitectureContracts.kt:184`), and
`$1.50/M` (`MainViewModel.kt:11765`). None priced cache traffic, and the ledger that did hold
provider-reported numbers (`TokenAnalytics`) had no readers. The number a user saw was therefore not
the provider's bill.

### RC-3 — A throttle was treated as a broken credential

`MainViewModel.kt:7506` (`isApiKeyFailure`) matched `"http 429"`, `"quota"` and `"rate limit"`, and
`retryWithNextApiKey` responded by rotating to the next saved key 300 ms later
(`MainViewModel.kt:7443-7457`), re-running the whole CLI boot and re-sending the full prompt. One
rate limit therefore cost a second full-price request.

### RC-4 — Cache tokens were priced at the wrong rate (in both directions)

`estimateUsd(model, input, output)` had no cache parameters (`TokenAnalytics.kt:217`). Anthropic's
`input_tokens` excludes cache reads, so cached prompts were billed at $0; OpenAI/Gemini counters
include them, so the same tokens were billed at the full input rate. Both are wrong: a cache read is
about a tenth of the input rate.

## 3. Execution path before and after

Before:

```
sendPrompt (MainViewModel:6874)
  -> startPrompt (6940)  history = all messages
  -> ClaudeRuntimeBridge.startSession (97)
       sessionId = random UUID            <- new native session every turn
       buildContextPrompt(all history)    <- up to 160k chars re-sent
       spawn claude -p <huge prompt>
       result event: text only            <- usage discarded
  -> on 429: rotate key, replay everything
```

After:

```
sendPrompt (unchanged)
  -> startPrompt: history passed unchanged, but only used when the session is not resumable
  -> ClaudeRuntimeBridge.startSession
       session = NativeSessionStore.resolve(project)   <- stable id per conversation
       probe once: CLI supports --resume/--session-id  <- cached in a marker file
       turn 1:  claude -p <preamble + message> --session-id <id>
       turn N:  claude -p <preamble + message> --resume <id>   <- history not re-sent
       result event: usage + total_cost_usd -> NativeUsageLedger (measured, cache-aware)
  -> on 429/5xx: same key, exponential backoff, bounded attempts
  -> on 401/403: rotate key (unchanged)
```

## 4. Files changed

| File | Change |
| --- | --- |
| `runtime/NativeSessionStore.kt` | **new** — per-conversation native session id, persisted, JVM-testable |
| `runtime/NativeUsageLedger.kt` | **new** — provider-reported usage, cache-aware pricing, purpose tagging, measured/estimated split |
| `runtime/RuntimeFailureClassifier.kt` | **new** — AUTH vs RATE_LIMIT vs TRANSIENT vs FATAL, bounded backoff |
| `runtime/RuntimeBridge.kt` | history budget now keeps whole messages only |
| `runtime/ClaudeRuntimeBridge.kt` | session resolve/resume, resume capability probe, history suppression on resume, usage capture, session invalidation on a lost transcript |
| `ui/MainViewModel.kt` | throttle retries the same key with backoff; only auth errors rotate keys; retry counter reset per task |
| `provider/manager/ProviderManager.kt` | flat `$3/M` replaced by the cache-aware model table; accepts provider-reported cost |
| `test/.../NativeSessionAndUsageTest.kt` | **new** — 16 regression tests |
| `test/.../MemoryBoundsTest.kt` | updated to the whole-message history contract |

No code was copied from the reference repository; the reference was used to establish which
behaviours matter, and every changed line above is newly written. No credential or secret was
copied from either repository.

## 5. Regression coverage added

- history budget keeps whole messages and never truncates one mid-text
- a fresh turn is not resumable; the second turn resumes the same native id
- a missing transcript forces a new id instead of a broken `--resume`
- session state survives a store restart, and `invalidate` clears it
- Claude `result` usage is parsed and the billed amount wins over local arithmetic
- non-result events and empty usage are ignored; per-model buckets aggregate
- cache reads cost a tenth of fresh input and are not double-billed when folded into prompt tokens
- the ledger separates measured from estimated spend and reports cache hit rate
- a 429 is classified as RATE_LIMIT, never as AUTH, so it cannot rotate a healthy key
- backoff grows and is capped; FATAL has a single attempt

## 6. Remaining limitations (stated, not hidden)

- The AI-Team lane (`TeamAgentRunner`, `AutonomousSupervisorEngine`) still sends up to 32 requests
  per step and has its own continuation/relay turns. It is opt-in and off the default path, so it
  was left functionally untouched; it now benefits only from the corrected pricing.
- DSH and Antigravity executors have no equivalent session-resume flag, so they keep the replay
  path. They do get whole-message truncation.
- The resumed turn still carries the workspace preamble (~1.9k chars). It is stable text at the
  head of the prompt, which is exactly what provider prompt caching rewards, so it was kept.
- `TokenAnalytics` and the AI-Team orchestrators remain as-is; consolidating the four cost formulae
  into one ledger is follow-up work, partially done via `NativeUsageLedger`.
- Local full-suite verification is memory-bound in this environment; CI runs the complete
  `testOnlineDebugUnitTest` + `assembleOnlineDebug` gate.
- The git tests in the local suite (`LocalFirstGitEngineTest`, `LocalGitStatusReaderTest`,
  `WorkspaceSyncEndToEndIntegrationTest`) fail on this workstation because its git is 2.25.1 and
  they call `git init --bare -b main`, which needs git 2.28. They are untouched by this change and
  pass on CI's newer git.
- `NativeUsageLedger` captures the measured usage; wiring a dedicated cost screen that reads
  `totals()` is UI work that remains. The numbers are recorded from this change onward.
- No end-to-end provider benchmark was run here: doing so needs live credentials and a paired
  Mobile-Harness install. The measured-cost plumbing exists so the benchmark can report real
  numbers rather than estimates; the claim in this report is limited to removing duplicate
  requests and replayed history, not to a verified dollar figure.

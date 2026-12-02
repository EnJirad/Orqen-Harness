# ORQEN — Reliability Baseline

> **Baseline Commit:** `a6b9c44b62f8f9e115398e0fc946ee66c86537e5` (`origin/main`)  
> **Captured:** 2026-12-02

---

## 1. CI & Test Baseline

| Gate | Command / Source | Result |
| --- | --- | --- |
| GitHub Actions `android-build` (run `46799565745`, commit `a6b9c44`) | `./gradlew testOnlineDebugUnitTest` + `./gradlew assembleOnlineDebug` | **SUCCESS** (all unit tests green + debug APK uploaded) |
| Local JVM Unit Tests (`P0ExecutionReliabilityTest` + `AutoUnblockAndCycleRecoveryTest` + `Phase7CommandCenterUiTest`) | `:app:testOnlineDebugUnitTest --tests ...` | **PASS** (exit 0) |
| Local Full Suite (run on `073af28` + targeted fix) | `:app:testOnlineDebugUnitTest` | **647/647 PASS** (+ 10 new P0 tests in `a6b9c44` = 657 tests) |

## 2. Known Remaining Gaps Targeted in This Mission

1. `ProviderApiClient.kt`: add `x-opencode-session` header on OpenCode Zen endpoints.
2. `TeamAgentRunner.kt`: pass `ProviderRequestOptions(sessionId = conversationSessionId)` in the non-tool API branch so background/chat/subagent OpenCode requests preserve isolated sessions.
3. `OpenAiCompatibleAdapter.kt`: ensure `conn.disconnect()` is always called in `finally` during streaming & quota checks to prevent socket/FD leaks on cancellation.
4. `ToolExecutionWatchdog.kt` (`ProcessLifecycleManager`): add `terminationReason` to `ProcessExecutionRecord` and bound retained finished records (`maxRetainedCompletedRecords = 256`) for multi-day Android memory stability.
5. Add comprehensive Phase 11 regression tests covering sections A–F (Tool Execution, Model Communication, Multi-Agent, Supervisor, Persistence, End-to-End).

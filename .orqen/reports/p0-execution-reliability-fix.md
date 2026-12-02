# ORQEN — P0 Critical Agent Execution Reliability Fix Report

> **Base commit audited:** `073af2800d1acaa5661cf740682a2bfe95e5f327` (`origin/main`, CI run `46784909372` green)  
> **Repository:** `https://github.com/EnJirad/Orqen-Harness.git`

---

## 1. Source-Code Audit Findings

1. **Exact cause of `"Tool execution timeout (600s running Bash)"` (`TeamAgentRunner.kt:367, 391, 405`):**
   - `toolTimeoutMs` was computed as `(idleStreamTimeoutMs * 2L).coerceAtLeast(480_000L)` = `600,000ms` (600s).
   - When stdout/stderr bytes arrived (`available > 0L`), line 405 updated `lastActivityAtMs` **but never updated `toolStartedAtMs`**. As soon as total Bash duration crossed 600s, the very next 150ms poll with `available <= 0L` triggered `now - toolStartedAtMs >= 600_000L`, killing an actively progressing Bash/Gradle/Test command.
   - Additionally, `runAntigravityCli` wrapped the entire CLI turn in `withTimeout(defaultPolicy.requestTimeoutMs)`, and `ProotWorkspaceCommandRunner` (`WorkspaceToolExecutor.kt:143`) used a fixed `withTimeout(timeoutMs) { proc.waitFor() }`.
2. **Process Lifecycle & Orphan Risk (`TeamAgentRunner.kt:98, 576–577`, `WorkspaceToolExecutor.kt:164–188`):**
   - Processes were destroyed fire-and-forget without PID tracking, execution identity, process-group kill, exit confirmation (`waitFor`), or workspace execution serialization to stop retries from colliding with an old process.
3. **Antigravity CLI Blank Reply Fabricated Completion (`TeamAgentRunner.kt:537`):**
   - When `reply.isBlank()`, `runAntigravityCli` returned `"Task step completed in /workspace/$projectSlug."` with `isError = false`, falsely marking unverified turns as `COMPLETED`.

---

## 2. Implementation Evidence

| File | Changes |
| --- | --- |
| `app/src/main/java/com/jarves/mh/runtime/ToolExecutionWatchdog.kt` | Added `ToolTimeoutPolicy` (separating request, tool inactivity, idle stream, and configurable hard safety limit), `ToolExecutionWatchdog` (injectable clock, tracks stdout/stderr bytes, workspace mutations, and heartbeats), `ProcessExecutionRecord` (unique `executionId`, `pid`, `taskId`, `stepId`, `agentId`, `workspaceKey`, `startedAtMs`, `lastActivityAtMs`, `status`), and `ProcessLifecycleManager` (exclusive workspace execution gate + safe process-tree `terminateAndConfirm()`). |
| `app/src/main/java/com/jarves/mh/runtime/TeamAgentRunner.kt` | Replaced fixed 600s `toolStartedAtMs` timeout and whole-turn `withTimeout` in `runAntigravityCli` with `ToolExecutionWatchdog` + `ProcessLifecycleManager`; terminated stale processes for the same `(taskId, stepId)` before spawning; wired `cancelRequest()` to `terminateAndConfirm()`; fixed blank CLI reply so unverified empty turns return `isError = true, isRecoverable = true` while preserving all `writtenFiles` and tool/test evidence. |
| `app/src/main/java/com/jarves/mh/runtime/WorkspaceToolExecutor.kt` | Upgraded `ProotWorkspaceCommandRunner` to register every PRoot Bash command in `ProcessLifecycleManager`, poll stdout growth via `ToolExecutionWatchdog` (allowing active commands >600s up to hard safety limit), and call `terminateAndConfirm()` on timeout/cancellation. |
| `app/src/test/java/com/jarves/mh/multiagent/P0ExecutionReliabilityTest.kt` | Added 10 deterministic P0 regression tests (mock clock, zero real 600s waits). |

---

## 3. Test Evidence

Command executed:
```bash
timeout 10m gradle -Dorg.gradle.jvmargs= --no-daemon --max-workers=2 --offline \
  --init-script /root/.gradle/init.d/pocketdev-android.gradle \
  -Pandroid.aapt2FromMavenOverride=/root/android-sdk/build-tools/35.0.0/aapt2 \
  :app:testOnlineDebugUnitTest \
  --tests "com.jarves.mh.multiagent.P0ExecutionReliabilityTest" \
  --tests "com.jarves.mh.multiagent.AutoUnblockAndCycleRecoveryTest" \
  --tests "com.jarves.mh.multiagent.Phase7CommandCenterUiTest" \
  --console=plain
```

**Result:** `BUILD SUCCESSFUL in 3m 25s` (exit code `0`) — all 10 P0 regression tests + `AutoUnblockAndCycleRecoveryTest` + `Phase7CommandCenterUiTest` passed with 0 failures.

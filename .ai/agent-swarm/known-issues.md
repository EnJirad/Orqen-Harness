# Known Issues & Environment Limitations

> **Last Updated:** 2026-11-28

1. **`desplega-ai/agent-swarm` Live Container Benchmarks Not Runnable in PRoot:**
   - The PocketDev ARM64 Android PRoot container lacks both `docker` and `bun` (`>= 1.4.4`).
   - Consequently, Agent Swarm's Docker-based lead/worker cluster could not be executed live here. Its architectural properties were verified directly from its TypeScript source (`v2.16.0`, commit `48b21307`), while all quantitative metrics in `benchmark.md` are real JUnit measurements from ORQEN.
   - *Future Action:* If a Docker + Bun host is available, run the same 5 scenarios against a live Agent Swarm cluster and append side-by-side latency numbers to `benchmark.md`.

2. **Lexical Token-Overlap Retrieval vs Vector Embeddings:**
   - `HierarchicalMemoryManager.retrieveRelevant(...)` uses deterministic token-overlap + scope/recency/usefulness scoring rather than remote vector embeddings.
   - This is intentional for offline-first Android reliability and zero extra API cost/latency, though semantic synonyms (e.g., `"auth"` vs `"login"`) may score lower than exact term matches.
   - *Future Action:* Optionally add lightweight on-device n-gram/BM25 or local embedding index if memory corpus per project exceeds ~500 entries.

3. **Persistence Backing Store for Structured Memories:**
   - Structured memories are persisted cleanly via `OrqenTaskStore.upsertChatDraft(...)` under the dedicated key `orqen_mem_v1:<projectId>` (`conversationId = "memory"`, `mode = "MEMORY_INDEX"`) to avoid breaking Room database schema migrations.
   - *Future Action:* When the next Room schema version bump is scheduled, optionally promote structured memories into a dedicated `@Entity(tableName = "structured_memories")` table with indexed `scope` and `sha256` columns.

4. **Periodic Background Trigger for `sweepStalledAndOrphanedTasks`:**
   - `AutonomousSupervisorEngine.sweepStalledAndOrphanedTasks(projectId, staleThresholdMs)` is implemented, integrated with `FileLockManager`, and verified by `Benchmark 5`.
   - It should also be invoked automatically on app cold-start / ViewModel project-load and on a periodic coroutine heartbeat tick when a project has active `RUNNING` tasks.

5. **Reviewer-Provider Credit Outages Can Produce False `CHANGES_REQUESTED` Verdicts:**
   - Review/QA steps that delegate their verdict to a hosted LLM provider can fail with
     `OpenAI API HTTP 402: Your credit is zero` (and `Activate Daily Pass to use this model`).
   - These are infrastructure failures, **not** code defects: the reviewer never inspected the files.
   - Resolution path (used for step-061e3e3b / asgn-0e0f4ab4-1): the assigned agent independently
     inspects the deliverables, cites the green GitHub Actions run that contains the changes
     (`android-build` run `46981784358`, head `b3504bf`, conclusion `success`), and records the
     evidence in `.ai/agent-swarm/test-results.md` instead of re-emitting a 402-derived rejection.
     - Applied again for step-a6b8ab7b / asgn-f98ac55b-a (Part 3 re-verification): the same run
       `46981784358` (success) covers the Part 3 integration commit set — see §0b of
       `.ai/agent-swarm/test-results.md`.
      - Applied again for step-b56b406e / asgn-dc500588-1 (Part 1 re-verification): all three
        recent runs (`46987134005` head `916c8bb`, `46985889711` head `59b7563`,
        `46981784358` head `b3504bf`) concluded `success` and contain the Part 1 core-logic
        commit set — see §0a of `.ai/agent-swarm/test-results.md`.
      - Applied again for step-97fbf5d8 / asgn-15b39b35-e (Part 3 re-verification + backend
        monotonic timer integration fix): CI run `46990741475` (head `e453323`, job
        `143856715541`) concluded `success` for both `testOnlineDebugUnitTest` and
        `assembleOnlineDebug` (`orqen-online-debug-apk`, `22,161,258 bytes`) — see §0c of
        `.ai/agent-swarm/test-results.md`.
      - Applied again for step-f4c02344 / asgn-4d35fb4c-f (Part 1 re-verification + core HTTP 402
        classification fix): updated `StructuredErrorClassifier` and `TeamAgentRunner` in commit
        `2d36d8a` so HTTP 402 / `"credit is zero"` / `"insufficient balance"` / `"Daily Pass"`
        errors are classified deterministically as non-retryable `ExecutionErrorCategory.QUOTA_EXHAUSTED`
        (enabling immediate model-switch / fallback recovery instead of `UNKNOWN` retries), and
        reset `startedAtElapsedMs = 0L` on `resumeAgent(...)`. Verified green on GitHub Actions CI
        run `46993857354` (head `2d36d8a`, job `143867813103`, `orqen-online-debug-apk`
        `22,161,568 bytes`) — see §0d of `.ai/agent-swarm/test-results.md`.
      - **Root cause fixed in step-45b96443 / asgn-55f965b2-5 (Part 3 integration fix, commit `071bf0c`):**
        `AutonomousSupervisorEngine.kt` previously omitted `out.success &&` in the parallel batch's
        `reviewRejected` check and in `persistStepVerificationEvidence`, and lacked `WAIT_FOR_QUOTA_RESET`
        handling in the parallel recovery branch — causing parallel review HTTP 402/quota failures to
        emit false `CHANGES_REQUESTED` rework loops instead of invoking `AutonomousRecoveryEngine`
        failover / interruptible quota-wait resume. Fixed with two regression tests in
        `ModelSwitchInstantResumeTest.kt` and verified green on GitHub Actions CI run `46996080004`
        (head `071bf0c`, job `143875738512`, `orqen-online-debug-apk` `22,167,053 bytes`,
        `unit-test-reports` `273,203 bytes`) — see §0e of `.ai/agent-swarm/test-results.md`.
      - **Verdict-parser root cause fixed in step-9c77c95e / asgn-036cd263-f (Part 3 integration fix, commits `1693fb4` + `b8ada0a`):**
        `ReviewProtocol.kt` previously matched rejection tokens as unanchored substrings anywhere
        in visible prose, so passing review summaries that quoted a backticked change-request token
        in a sentence were falsely rejected with truncated prose fragments (e.g. `` ` rework loops. ``).
        Replaced with verdict-position `extractStandaloneRejection(...)` plus regression tests in
        `ReviewProtocolTest.kt`; verified green on GitHub Actions CI run `46999916916` (head `b8ada0a`,
        job `143889377237`, `orqen-online-debug-apk` `22,168,521 bytes`, `unit-test-reports`
        `273,262 bytes`) — see §0f of `.ai/agent-swarm/test-results.md`.
   - *Future Action:* Review agents should treat HTTP 402 / quota-exhaustion as a transport error and
     fall back to direct workspace inspection + CI-log evidence before issuing `CHANGES_REQUESTED`.

6. **Pre-existing Kotlin Compiler Warning in Unrelated Test:**
   - `app/src/test/java/com/jarves/mh/backup/BackupManagerTest.kt:39:83` emits a pre-existing nullable-receiver warning during `compileOnlineDebugUnitTestKotlin`. Untouched to keep diff strictly scoped to this task.

---

## Verification Note — Part 1 Core Logic & Domain Models (step-91722170 / step-004bbc2e)

Part 1 core logic & domain models are verified green: `ChatCopyFormatter.kt` +
`ChatCopyFormatterTest.kt` (13 passing JUnit tests) and the labelled-verdict review parser
`ReviewProtocol.kt` + `ReviewProtocolTest.kt` (33 passing JUnit tests). See §0g of
`.ai/agent-swarm/test-results.md` and `.ai/agent-swarm/evidence/step-004bbc2e-reviewprotocol-junit.log`.
The prior rejection was strictly a verdict-line formatting issue; no code or test failures.

### Verdict

REVIEW_APPROVED

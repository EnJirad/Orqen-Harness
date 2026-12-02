# 03 — Autonomous Recovery Audit

## Status: FIXED

## Findings & Fixes
1. **Non-Atomic Stale Claim Takeover in `RetryGate` (`RetryController.kt:208`) — P1 — FIXED**
   - **Root Cause:** `RetryGate.tryClaim` used `inFlight[key] = nowMillis` after checking `nowMillis - previous > staleAfterMillis`, allowing two concurrent threads to both claim an expired retry slot.
   - **Fix:** Replaced with atomic `inFlight.replace(key, previous, nowMillis)`.
   - **Evidence:** `ProductionReadinessCoreTest.retryGateStaleClaimIsAtomicUnderConcurrency` (8 concurrent threads; strictly 1 winner).

2. **Non-Thread-Safe & Unbounded `decisionAudit` (`AutonomousRecoveryEngine.kt:150`) — P1 — FIXED**
   - **Root Cause:** `ConcurrentHashMap<String, MutableList<SupervisorDecisionRecord>>` used an unsynchronized `ArrayList` with no eviction cap, risking `ConcurrentModificationException` under parallel agents and unbounded RAM growth.
   - **Fix:** Switched to `CopyOnWriteArrayList` with synchronized bounded eviction (`MAX_AUDIT_ENTRIES_PER_TASK = 500`), bounded `processedRecoveryIds` (`MAX_PROCESSED_RECOVERY_IDS = 2_000`), and added `clearTaskState(taskId)`.
   - **Evidence:** `ProductionReadinessCoreTest.recoveryEngineHandlesFaultInjectionReleasesDynamicLocksAndBoundsMemory`.

3. **Fault-Injection Coverage — PASS**
   - HTTP 500 transient error → bounded retry with exponential backoff + jitter.
   - HTTP 429 rate limit → immediate cross-provider failover.
   - HTTP 401 unauthorized → classified `DETERMINISTIC`, zero wasted retries.
   - Duplicate `recoveryKey` → suppressed idempotently.

# Part 03: Autonomous Recovery System

- **Scope:** Bounded retries, error classification (transient vs deterministic), atomic retry gate, exponential backoff with jitter, provider/model failover, lease & lock cleanup.
- **Assigned Agent:** `agent-02`
- **Dependencies:** `part_02_agent_reliability.md`

## Implementation
- `RetryController.kt` (`RetryGate.tryClaim`): replaced non-atomic map overwrite on stale claims with atomic `inFlight.replace(key, previous, nowMillis)` CAS.
- `AutonomousRecoveryEngine.kt`: hardened concurrent `recordDecision` with `CopyOnWriteArrayList` + synchronized bounded eviction (`MAX_AUDIT_ENTRIES_PER_TASK = 500`), bounded `processedRecoveryIds` (`MAX_PROCESSED_RECOVERY_IDS = 2_000`), and added `clearTaskState(taskId)`.

## Verification
- `ProductionReadinessCoreTest.retryGateStaleClaimIsAtomicUnderConcurrency`
- `ProductionReadinessCoreTest.recoveryEngineHandlesFaultInjectionReleasesDynamicLocksAndBoundsMemory`

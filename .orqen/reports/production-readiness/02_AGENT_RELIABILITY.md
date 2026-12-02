# 02 — Multi-Agent Engine Reliability Audit

## Status: FIXED

## Findings & Fixes
1. **Dynamic Agent File-Lock Leak on Recovery (`AutonomousRecoveryEngine.kt:215`) — P1 — FIXED**
   - **Root Cause:** Recovery previously released locks only via `AgentSlot.fromId(failedAgent.agentId)?.let { fileLockManager.releaseAllForAgent(it) }`. Dynamic agent IDs (e.g. `"agent-developer"`) returned `null` from `AgentSlot.fromId(...)`, leaving their file locks active and blocking replacement agents.
   - **Fix:** Added `fileLockManager.releaseAllForAgentId(failedAgent.agentId)` before the legacy slot fallback.
   - **Evidence:** `ProductionReadinessCoreTest.recoveryEngineHandlesFaultInjectionReleasesDynamicLocksAndBoundsMemory`.

2. **Concurrency Queue Drift on Cancellation (`AgentGovernanceAndOrchestration.kt:228`) — P1 — FIXED**
   - **Root Cause:** `AgentResourceManager.withAgentPermit` incremented `queuedCount` before suspending on `globalSemaphore` / `provSem`, but only decremented inside the acquired permit block. Cancelling a queued coroutine leaked `queuedCount` permanently.
   - **Fix:** Added `var dequeued = false` with `try { ... } finally { if (!dequeued) queuedCount.decrementAndGet() }`.
   - **Evidence:** `ProductionReadinessCoreTest.agentResourceManagerDoesNotLeakQueuedCountOnCancellation`.

3. **Verified Existing Safeguards — PASS**
   - `AgentReviewManager.submitReview` blocks self-approval (`reviewerAgentId != implementingAgentId`).
   - `AgentConsensusManager.evaluateProposals` blocks proposals failing security or requirements.
   - `PersistentTaskOrchestrator` enforces step dependencies, cycle detection, and durable Pause/Resume/Stop.

# Part 07: Performance & Memory Optimization

- **Scope:** Bounded RAM retention, socket/FD leak elimination, concurrency queue accuracy, context window pruning, log/record caps.
- **Assigned Agent:** `agent-02`
- **Dependencies:** `part_03_recovery.md`, `part_05_provider_tooling.md`

## Implementation
- Eliminated `BufferedReader` and `HttpURLConnection` FD/socket leaks in `AnthropicAdapter.kt`, `GeminiAdapter.kt`, `OpenAiCompatibleAdapter.kt`, and `ProviderApiClient.kt`.
- Bounded `AutonomousRecoveryEngine.decisionAudit` (`MAX_AUDIT_ENTRIES_PER_TASK = 500`) and `processedRecoveryIds` (`MAX_PROCESSED_RECOVERY_IDS = 2_000`) and added `clearTaskState(taskId)` to prevent unbounded heap growth over multi-hour runs.
- Fixed `AgentResourceManager.queuedCount` leak on coroutine cancellation.
- Verified `TeamEventBus` uses bounded `MutableSharedFlow(extraBufferCapacity = 64)`, `ProcessLifecycleManager` caps completed history at 256, and `ContextWindowPruner` compresses long histories.

## Verification
- `ProductionReadinessCoreTest.recoveryEngineHandlesFaultInjectionReleasesDynamicLocksAndBoundsMemory`
- `ProductionReadinessCoreTest.agentResourceManagerDoesNotLeakQueuedCountOnCancellation`
- Physical Android 16 (Xiaomi 15T Pro 12 GB RAM) profiling remains `DEVICE-VERIFICATION-REQUIRED`.

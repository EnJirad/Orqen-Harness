# 08 — Automated Test & CI Verification Results

## Build & Test Policy
- Local Gradle execution is disabled on this device (`Build APK on GitHub` enabled).
- All JVM unit/integration tests (`./gradlew testOnlineDebugUnitTest`) and debug APK assembly (`./gradlew assembleOnlineDebug`) run exclusively on GitHub Actions (`.github/workflows/android-build.yml`).

## New Scenarios Added (`ProductionReadinessCoreTest.kt`)
1. `openCodeSessionPropagatesConsistentlyAcrossAnthropicCustomAndOpenAiAdapters` — Verifies `x-opencode-session` & `x-session-id` stability across Anthropic, Custom, and OpenAI adapters over real loopback `ServerSocket`.
2. `providerApiClientReusesStableOpenCodeSessionIdAcrossRequests` — Verifies explicit and default stable OpenCode session reuse across `discoverModels` and `validate`.
3. `anthropicAndGeminiAdaptersPropagateHttpErrorsCleanly` — Verifies HTTP 429 error propagation and clean disconnect on both adapters.
4. `permissionGuardBlocksPrivilegeEscalationAndEnforcesToolPolicies` — Verifies Chat Mode block, Reviewer read-only, `allowDelete=false`, `allowShell=false`, `allowMcp=false`, anti-privilege-escalation `delegatePermissions`, and MCP secret redaction.
5. `recoveryEngineHandlesFaultInjectionReleasesDynamicLocksAndBoundsMemory` — Verifies HTTP 500 retry + backoff, HTTP 429 cross-provider failover, dynamic agent ID file lock release, parallel `recordDecision` thread safety, and `<= 500` memory cap.
6. `retryGateStaleClaimIsAtomicUnderConcurrency` — Verifies 8-thread concurrent stale-claim race yields strictly 1 winner, plus deterministic vs transient classification.
7. `agentResourceManagerDoesNotLeakQueuedCountOnCancellation` — Verifies queued coroutine cancellation leaves `activeAgentCount == 0` and `queuedAgentCount == 0`.
8. `fileBackedStorePreservesCompletedStepsAcrossSimulatedProcessRestart` — Verifies durable task & step reload across simulated process restart.

## GitHub Actions Execution Evidence
- Status: Pending push to `origin/main` (will be updated with exact Run ID, Exit Code, and Conclusion immediately after CI completes).

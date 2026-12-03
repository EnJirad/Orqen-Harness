# Part 01: Project Safety & Baseline

- **Scope:** Repository safety check, `origin/main` SHA baseline, architecture & dependency audit, P0/P1/P2 issue registry.
- **Assigned Agent:** `agent-02` (Core Logic & Domain Models)
- **Dependencies:** None

## Baseline Evidence
- Local `HEAD` at start: `ef7354f9c492d917697e5a4a2f79373be8e3cbbf`
- Remote `origin/main`: `d3078ba189dfd3d22c5c60687c5d540cfaf1a101`
- CI Workflow: `.github/workflows/android-build.yml` (`testOnlineDebugUnitTest` + `assembleOnlineDebug`, pinned `ci/debug.keystore`, JDK 17, NDK 28.2.13676358)
- Uncommitted live orchestrator state files preserved untouched (`.orqen/state/*`, `.orqen_chat.json`, `.orqen/verification-ledger.tsv`).

## Prioritized Issue Registry
| ID | Severity | Component | Defect | Status |
|---|---|---|---|---|
| PR-01 | P0 | `SharedAgentExecutionEngine.kt`, `WorkspaceToolExecutor.kt` | `AgentPermissionGuard` was never enforced at tool execution boundary and lacked `evaluateTool()` and anti-privilege-escalation `delegatePermissions()` | FIXED |
| PR-02 | P0 | `AnthropicAdapter.kt`, `ProviderApiClient.kt`, `OpenAiCompatibleAdapter.kt` | OpenCode `x-opencode-session` missing in `AnthropicAdapter`; `ProviderApiClient` minted a new UUID per request and only matched `https://opencode.ai/zen/` | FIXED |
| PR-03 | P0 | `AnthropicAdapter.kt`, `GeminiAdapter.kt`, `OpenAiCompatibleAdapter.kt`, `ProviderApiClient.kt` | `BufferedReader` and `HttpURLConnection.disconnect()` not wrapped in `.use` / `try-finally`, leaking sockets/FDs on cancellation or HTTP error | FIXED |
| PR-04 | P1 | `AutonomousRecoveryEngine.kt` | Non-thread-safe `mutableListOf()` in `decisionAudit` + unbounded RAM growth in `decisionAudit` & `processedRecoveryIds`; dynamic agent IDs did not release file locks on recovery | FIXED |
| PR-05 | P1 | `RetryController.kt` (`RetryGate`) | Stale-claim takeover used non-atomic `inFlight[key] = nowMillis`, allowing two concurrent threads to both claim an expired retry slot | FIXED |
| PR-06 | P1 | `AgentGovernanceAndOrchestration.kt` (`AgentResourceManager`) | Coroutine cancellation while waiting on permits leaked `queuedCount` permanently | FIXED |
| PR-07 | P1 | `WorkspaceToolExecutor.kt` | `mcp_call` tool output was not passed through `SecretSanitizer.sanitize(...)` before persisting in `ToolExecutionEvidence` | FIXED |
| PR-08 | P2 | Device Soak & Live Hardware | Physical Xiaomi 15T Pro / Android 16 multi-hour Doze & network drop soak test | DEVICE-VERIFICATION-REQUIRED |

## Verification & Completion Evidence
- All P0 and P1 defects verified by `ProductionReadinessCoreTest.kt` and GitHub Actions `android-build` CI.

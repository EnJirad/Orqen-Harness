# 05 — Provider & Tool Execution Audit

## Status: FIXED

## Findings & Fixes
1. **OpenCode `x-opencode-session` Missing in `AnthropicAdapter` (`AnthropicAdapter.kt`) — P0 — FIXED**
   - **Root Cause:** `AnthropicAdapter` (also used by `CustomProviderAdapter` when `protocol == ApiProtocol.ANTHROPIC_MESSAGES`) never injected `x-opencode-session` for OpenCode endpoints.
   - **Fix:** Added `applyProviderHeaders` matching `OpenAiCompatibleAdapter` contract (propagates `options.sessionId`, falls back to stable `"orqen-${config.id}"`, sets both `x-opencode-session` and `x-session-id`).

2. **`ProviderApiClient` Minted New Session UUID Per Request (`ProviderApiClient.kt:192`) — P0 — FIXED**
   - **Root Cause:** `ProviderApiClient.request` only matched `endpoint.startsWith("https://opencode.ai/zen/")` and generated `"session-${UUID.randomUUID()}"` on every single call instead of preserving session continuity.
   - **Fix:** Added optional `sessionId: String? = null` across `discoverModels`, `validate`, and `request`; reused stable `defaultOpenCodeSessionId` when caller omits `sessionId`; broadened match to `endpoint.contains("opencode", ignoreCase = true)`.

3. **Streaming `BufferedReader` & `HttpURLConnection` Leaks (`AnthropicAdapter.kt`, `GeminiAdapter.kt`, `OpenAiCompatibleAdapter.kt`, `ProviderApiClient.kt`) — P0 — FIXED**
   - **Root Cause:** `AnthropicAdapter.sendChatCompletion` and `GeminiAdapter.sendChatCompletion` did not close `BufferedReader` with `.use` and never called `conn.disconnect()` in `finally`. Non-streaming methods also lacked `finally { conn?.disconnect() }`.
   - **Fix:** Wrapped all streaming readers in `.use` and all `HttpURLConnection` lifecycles in `try/finally { runCatching { conn?.disconnect() } }`.

## Evidence
- `ProductionReadinessCoreTest.openCodeSessionPropagatesConsistentlyAcrossAnthropicCustomAndOpenAiAdapters`
- `ProductionReadinessCoreTest.providerApiClientReusesStableOpenCodeSessionIdAcrossRequests`
- `ProductionReadinessCoreTest.anthropicAndGeminiAdaptersPropagateHttpErrorsCleanly`

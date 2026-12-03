# Part 05: Provider & Tool Execution Reliability

- **Scope:** OpenAI/OpenCode, Anthropic, Gemini, Custom adapters, `ProviderApiClient`, streaming FD cleanup, OpenCode `x-opencode-session` propagation across all execution paths.
- **Assigned Agent:** `agent-02`
- **Dependencies:** `part_01_baseline.md`

## Implementation
- `AnthropicAdapter.kt`: added `applyProviderHeaders` propagating `x-opencode-session` & `x-session-id` for OpenCode endpoints without minting new UUIDs across turns; wrapped `BufferedReader` in `.use` and all `HttpURLConnection` instances in `try/finally { conn.disconnect() }`.
- `GeminiAdapter.kt`: wrapped `BufferedReader` in `.use` and all `HttpURLConnection` instances in `try/finally { conn.disconnect() }`.
- `OpenAiCompatibleAdapter.kt`: added `x-session-id` alongside `x-opencode-session` and wrapped `testConnection`/`discoverModels` in `try/finally { conn.disconnect() }`.
- `ProviderApiClient.kt`: added optional `sessionId: String? = null` to `discoverModels`, `validate`, and `request`; reused stable `defaultOpenCodeSessionId` instead of minting a fresh UUID per request; broadened OpenCode matching (`endpoint.contains("opencode", ignoreCase = true)`); wrapped `connection.disconnect()` in `try/finally`.

## Verification
- `ProductionReadinessCoreTest.openCodeSessionPropagatesConsistentlyAcrossAnthropicCustomAndOpenAiAdapters`
- `ProductionReadinessCoreTest.providerApiClientReusesStableOpenCodeSessionIdAcrossRequests`
- `ProductionReadinessCoreTest.anthropicAndGeminiAdaptersPropagateHttpErrorsCleanly`

# 07 — Performance & Memory Optimization Audit

## Status: FIXED (JVM Core) / DEVICE-VERIFICATION-REQUIRED (Android 16 On-Device Profiling)

## Before vs. After Core Memory & Resource Fixes
| Resource / Risk | Before | After | Status |
|---|---|---|---|
| `AnthropicAdapter` & `GeminiAdapter` streaming `BufferedReader` & `HttpURLConnection` | Unclosed reader + missing `disconnect()` in `finally` (FD/socket leak on error/cancel) | `BufferedReader.use` + `try/finally { conn.disconnect() }` on all methods | FIXED |
| `OpenAiCompatibleAdapter` & `ProviderApiClient` non-streaming connections | Missing `finally { disconnect() }` on error paths | Guaranteed `finally { conn?.disconnect() }` | FIXED |
| `AutonomousRecoveryEngine.decisionAudit` | Unsynchronized `MutableList` with unbounded growth | Thread-safe `CopyOnWriteArrayList` capped at `500` records/task + `clearTaskState()` | FIXED |
| `AutonomousRecoveryEngine.processedRecoveryIds` | Unbounded `ConcurrentHashMap.newKeySet` | Bounded at `2,000` entries | FIXED |
| `AgentResourceManager.queuedCount` | Leaked on coroutine cancellation before permit acquisition | Exact `try/finally` decrement on cancel | FIXED |
| `TeamEventBus` & `ProcessLifecycleManager` | Already bounded (`extraBufferCapacity = 64`, `maxRetainedCompletedRecords = 256`) | Verified intact | PASS |
| Physical Xiaomi 15T Pro (12 GB RAM, Android 16) multi-hour heap/UI/ANR profile | Not runnable in headless CI | Requires on-device profiler run with CI APK | DEVICE-VERIFICATION-REQUIRED |

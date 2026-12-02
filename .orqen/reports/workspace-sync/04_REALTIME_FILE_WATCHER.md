# 04 — Real-Time File Watcher

## Implementation
- `app/src/main/java/com/jarves/mh/multiagent/workspace/LocalWorkspaceWatcher.kt`

## Capabilities
- Native `java.nio.file.WatchService` (supported on Android API 28+ and JVM) with recursive directory registration.
- Automatically registers newly created nested directories upon `ENTRY_CREATE` and snapshots their contents so rapid nested creations are never missed.
- Excludes `.git`, `node_modules`, `build`, `.gradle`, `.orqen_chat.json`, and internal `.orqen.tmp.*` atomic write temp files.
- Debounces bursts (`debounceMs = 120L`) and deduplicates paths before computing and emitting `WorkspaceWatchEvent` via `SharedFlow`.
- Bounded polling fallback (`fallbackPollIntervalMs = 3_000L`) ensures resilience if OS notifications overflow or are unavailable.
- Full lifecycle support: `start()`, `stop()`, `restart()`, `switchWorkspace()`, and `triggerManualRefresh()`.
- **Note:** On-device Android OEM background/doze WatchService longevity is marked `DEVICE-VERIFICATION-REQUIRED`.

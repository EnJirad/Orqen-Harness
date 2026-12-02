# 04 — Real-Time Local File Watcher

- **Implementation:** `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/LocalWorkspaceFileWatcher.kt`

## Architecture & Guarantees
- **Mechanism:** `java.nio.file.WatchService` (supported natively on Android API 28+ and JVM), registering `ENTRY_CREATE`, `ENTRY_MODIFY`, `ENTRY_DELETE`, and `OVERFLOW`.
- **Recursive Registration & Dynamic Subdirectories:**
  - Walks the canonical workspace tree up to depth 32 on startup via `Files.walkFileTree` (with `WorkspacePathValidator.isPathInsideRoot` symlink/boundary check).
  - Automatically registers newly created directories (`ENTRY_CREATE`) and collects any descendants created during fast `mkdir -p && touch` bursts.
  - Unregisters watch keys recursively on `ENTRY_DELETE`.
- **Ignored Directories & Temp Files:**
  - Never watches `.git`, `node_modules`, `build`, `.gradle`, `.cxx`, `intermediates`, `.idea`, `.orqen_chat.json`, or `.orqen-tmp-` atomic save staging files.
- **Burst Debouncing & Deduplication:**
  - Coalesces concurrent agent write bursts via `pendingPaths` / `pendingKinds` with `debounceMs = 120L` and `maxCoalesceMs = 400L`.
- **Lifecycle & Process Recovery:**
  - `TeamFilesTab` keeps the watcher active even while `selectedFile != null`, closes it deterministically in `DisposableEffect.onDispose`, recreates it cleanly when `workspaceDir.canonicalPath` changes (project switching), and calls `requestImmediateResync()` on `Lifecycle.Event.ON_RESUME`.
- **Bounded Polling Fallback:**
  - Falls back automatically to `WatcherTransportMode.POLLING_FALLBACK` (using `computeFullWorkspaceSignature`) if `WatchService` fails, is unavailable, or exceeds `MAX_WATCHED_DIRS = 2048`.

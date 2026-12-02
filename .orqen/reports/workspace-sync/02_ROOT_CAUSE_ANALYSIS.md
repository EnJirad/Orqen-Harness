# 02 — Root Cause Analysis

## Confirmed Root Causes

1. **File Monitoring Halts While Editor Is Open (`TeamWorkspaceScreen.kt:833-834`)**
   - `LaunchedEffect(workspaceDir, selectedFile)` immediately returns when `selectedFile != null`. Any external AI or terminal file changes are completely ignored while a file is open in the editor.
2. **Hardcoded 400-File & Depth-7/8 Truncation (`TeamWorkspaceScreen.kt:870, 878, 2344, 2355`)**
   - `computeWorkspaceFingerprint` stops at `maxDepth(7)` and `count >= 400`.
   - `visibleNodes` stops collecting at `depth > 8` or `result.size >= 400`.
   - Projects with >400 files or >7 directory levels silently fail to trigger refresh or display files.
3. **No Real-Time Filesystem Observer**
   - File refresh relied solely on a 3-second polling loop of the truncated fingerprint. Newly created nested directories and external modifications had no real-time event stream.
4. **Unsafe Editor Synchronization (`TeamWorkspaceScreen.kt:815-831, 939-942`)**
   - No `FileVersionStamp` tracking, no external modification detection while open, no unsaved-change conflict guard, and non-atomic `currentFile.writeText(fileContent)`.
5. **Project ID vs Slug Fallback Split-Brain (`TeamAgentRunner.kt:123, 131`)**
   - When self-healing invalid/guest paths, `TeamAgentRunner` fell back to `team_workspaces/$safeSlug` while `TeamWorkspaceScreen` and `MainViewModel` used `team_workspaces/${project.id}`, risking duplicate workspaces.
6. **Coupled Local Commit & Remote Push (`GitHubSyncCoordinator.kt:50-66`)**
   - `pushCheckpoint` executed `git add`, `git commit`, and `git push` unconditionally in one call without policy gating, structured error reporting, detailed Added/Modified/Deleted/Renamed status, or safe pull protection against destroying local changes.

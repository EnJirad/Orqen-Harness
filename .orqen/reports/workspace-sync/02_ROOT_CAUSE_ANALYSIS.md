# 02 — Root Cause Analysis

## Confirmed Root Causes

1. **File Monitoring Halts While Editor Is Open (`TeamWorkspaceScreen.kt:833-834`)**
   - `LaunchedEffect(workspaceDir, selectedFile)` immediately returned when `selectedFile != null`. Any external AI or terminal file changes were completely ignored while a file was open in the editor. *(Fixed in Part 2)*
2. **Hardcoded 400-File & Depth-7/8 Truncation (`TeamWorkspaceScreen.kt:870, 878, 2344, 2355`)**
   - `computeWorkspaceFingerprint` stopped at `maxDepth(7)` and `count >= 400`.
   - `visibleNodes` stopped collecting at `depth > 8` or `result.size >= 400`.
   - Projects with >400 files or >7 directory levels silently failed to trigger refresh or display files. *(Fixed in Part 1 core + Part 2 UI)*
3. **No Real-Time Filesystem Observer**
   - File refresh relied solely on a 3-second polling loop of the truncated fingerprint. Newly created nested directories and external modifications had no real-time event stream. *(Fixed in Part 1 core + Part 2 UI)*
4. **Unsafe Editor Synchronization (`TeamWorkspaceScreen.kt:815-831, 939-942`)**
   - No `FileVersionStamp` / `FileDiskVersion` tracking, no external modification detection while open, no unsaved-change conflict guard, and non-atomic `currentFile.writeText(fileContent)` on the Main thread. *(Fixed in Part 1 core + Part 2 UI)*
5. **Project ID vs Slug Fallback Split-Brain & Display Mismatch (`TeamAgentRunner.kt:123, 131`, `TeamWorkspaceScreen.kt:560`)**
   - `TeamAgentRunner` fell back to `team_workspaces/$safeSlug` while `TeamWorkspaceScreen` and `MainViewModel` used `team_workspaces/${project.id}`, and `TeamDashboardScreen` displayed `/team_workspaces/${project.slug}`. *(Fixed in Part 1 + Part 2)*
6. **Coupled Local Commit & Remote Push (`GitHubSyncCoordinator.kt:50-66`)**
   - `pushCheckpoint` executed `git add`, `git commit`, and `git push` unconditionally in one call without policy gating, structured error reporting, detailed Added/Modified/Deleted/Renamed status, or safe pull protection against destroying local changes. *(Fixed in Part 1 + read-only UI status/diff dialog in Part 2)*

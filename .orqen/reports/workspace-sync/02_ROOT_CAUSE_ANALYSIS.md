# 02 — Root Cause Analysis (`TeamWorkspaceScreen.kt`)

Inspected `app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt` prior to modification and confirmed 7 UI/synchronization root causes:

1. **Monitoring stopped when a file was open (`selectedFile != null`):**
   - `LaunchedEffect(workspaceDir, selectedFile)` exited immediately with `if (selectedFile != null) return@LaunchedEffect`. Any AI agent or terminal edit made while viewing or editing a file was invisible until closing and reopening the file.
2. **Open editor did not detect external modifications or protect unsaved edits:**
   - `selectedFile` loaded raw text once into a plain `fileContent` string with no disk version metadata (`lastModifiedMs`, `sizeBytes`, SHA-256), no external change detection, no conflict guard, and saved via `currentFile.writeText(fileContent)` directly on the Main UI thread.
3. **Workspace fingerprint capped at 400 files (`computeWorkspaceFingerprint`):**
   - `computeWorkspaceFingerprint` broke out of traversal at `if (count >= 400) break` and skipped directory entries, so workspaces with >400 files missed change detection in both Files and Preview tabs.
4. **File tree listing capped at 400 entries and depth 8:**
   - `collectChildren` stopped at `if (depth > 8 || result.size >= 400) return`, hiding files in larger or deeply nested projects without pagination.
5. **Relied solely on 3000ms polling:**
   - No `WatchService` or recursive directory registration existed; newly created nested directories/files relied on slow, 400-capped polling.
6. **Stale expanded directory state and main-thread `file.length()`:**
   - Deleted directories remained in `expandedDirs`; `node.file.length()` was invoked directly during Compose item rendering.
7. **Displayed workspace path mismatch & missing local Git status/diff visibility:**
   - `TeamDashboardScreen` displayed `/team_workspaces/${project.slug}` instead of `/team_workspaces/${project.id}`, and Files tab lacked a read-only local-first Git status & diff view before Push.

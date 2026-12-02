# ORQEN Master Execution Plan (v1)

- **Plan ID:** `plan-408097ef`
- **Task ID:** `T-D2DB206A`
- **Stage:** `PLAN_PERSISTING`
- **Objective:** ## Normalized Task Brief
**Primary Objective:** ORQEN — LOCAL-FIRST WORKSPACE & REAL-TIME FILE SYNCHRONIZATION REPAIR

OBJECTIVE

Audit and fix the existing ORQEN Team Workspace file synchronization architecture.

The Files tab must always display the actual latest files from the active project's local workspace.

LOCAL-FIRST IS MANDATORY.

AI agents must modify real files inside the shared local project workspace first. GitHub must remain a remote version-control destination, not the primary filesystem used by AI agents.

Do not implement direct GitHub file editing as a replacement for local filesystem operations.

PHASE 1 — TRACE THE ACTUAL EXECUTION PATH

Inspect the complete execution flow:

- TeamWorkspaceScreen.kt
- WorkspaceToolExecutor.kt
- GitCoordinator.kt
- GitHubSyncCoordinator.kt
- Project workspace initialization
- PRoot workspace mounting
- Agent tool execution
- Terminal command execution
- File editor save operations
- File listing and refresh logic
- Auto Push Git implementation

Verify that all execution paths use the exact same canonical local workspace directory.

Check for:

- Different workspace paths between UI and AI agents.
- Project ID versus project slug mismatches.
- PRoot mounting to a different directory.
- Duplicate workspace directories.
- Files written to cache or temporary directories instead of the active project workspace.
- Remote execution artifacts not being downloaded into the local workspace.
- GitHub API operations bypassing the local workspace.

Create a documented execution-path diagram and identify the actual root cause before changing code.

PHASE 2 — FIX FILE REFRESH BUGS

Fix the existing refresh implementation in TeamWorkspaceScreen.kt.

Known issues to investigate and fix:

1. File monitoring stops when selectedFile is not null.
2. Open editor content does not automatically reload when the same file changes externally.
3. Workspace fingerprint scans only up to 400 files.
4. File listing is limited to 400 entries.
5. New nested files may not trigger reliable refresh.
6. Directory expansion can display stale contents.
7. File metadata may not update after external modifications.

Requirements:

- Keep file monitoring active while viewing a file.
- Do not reload over unsaved user edits.
- Detect external file changes while the editor is open.
- Detect new files, modified files, deleted files, renamed files and directory changes.
- Refresh only affected UI data where possible.
- Provide a manual Refresh action as fallback.
- Remove arbitrary file-count restrictions from normal file browsing.
- Use safe pagination or lazy loading for very large workspaces.

PHASE 3 — IMPLEMENT REAL-TIME LOCAL FILE WATCHING

Implement a production-ready filesystem change notification mechanism.

Prefer Android/JVM filesystem observation using an appropriate FileObserver or WatchService implementation supported by the actual runtime.

Requirements:

- Observe the project workspace recursively.
- Handle newly created directories and register watchers for them.
- Handle modified, created, deleted and moved files.
- Debounce bursts of filesystem events.
- Avoid duplicate event processing.
- Avoid excessive CPU and RAM consumption.
- Correctly handle watcher lifecycle during project switching and screen navigation.
- Restart watchers after app process recovery.
- Never watch .git, node_modules, build and .gradle unnecessarily.
- Preserve a bounded polling fallback when filesystem notifications are unavailable or incomplete.

Important: Filesystem observers are not fully recursive by default. Implement recursive directory registration rather than assuming one observer covers the whole workspace.

PHASE 4 — LIVE FILE EDITOR SYNCHRONIZATION

The editor must reflect actual disk contents.

Implement:

- External modification detection.
- File version tracking using modification time, size and content hash when necessary.
- Unsaved-change protection.
- Conflict detection when both the user and AI modify the same file.
- Reload Latest Version action.
- Clear indication when the displayed content is outdated.
- Safe save operations.
- Atomic writes where appropriate.

Never silently discard unsaved user content.

If an AI modifies a file currently open in the editor, notify the UI and allow safe synchronization without losing user edits.

PHASE 5 — SHARED WORKSPACE GUARANTEES

Verify and enforce a single canonical workspace per project.

All components must operate on the same workspace:

- Developer agents
- Reviewer agents
- Tester agents
- Manager tools
- WorkspaceToolExecutor
- Team Terminal
- File Editor
- Files browser
- Preview engine
- Git operations

Use canonical paths and existing WorkspacePathValidator security protections.

Do not create additional independent copies of project source files.

If Remote Execution is enabled, its output artifacts must be transferred and safely applied to the local workspace before the Files tab is expected to display them.

PHASE 6 — GIT LOCAL-FIRST WORKFLOW

Git must operate against the same local project workspace.

Expected workflow:

1. AI modifies local files.
2. Files tab reflects modifications.
3. Git status detects local changes.
4. Reviewer checks local changes.
5. Tester tests local changes.
6. User can inspect Git Diff.
7. User explicitly approves Commit and Push, unless a previously enabled Auto Push policy authorizes the operation.

Requirements:

- Separate local changes from remote synchronization.
- Show Added / Modified / Deleted / Renamed states.
- Show uncommitted changes.
- Show local commits ahead of remote.
- Detect remote changes and merge conflicts.
- Never silently discard local modifications during pull.
- Never automatically overwrite local files with remote versions.
- Never push incomplete or unverified work unless explicitly authorized.
- Preserve the existing GitHub authentication implementation.
- Ensure Git Push errors are visible and recoverable.

Do not automatically commit every individual file write.

Support logical checkpoints and atomic commits at appropriate task boundaries.

PHASE 7 — TESTING

Add automated tests covering:

1. AI creates a file and Files tab detects it.
2. AI modifies an existing file and UI reflects the new content.
3. AI deletes a file and UI removes it.
4. AI renames a file and UI reflects the new path.
5. Terminal modifies a file and UI detects it.
6. Editor modifies a file and Git detects it.
7. External modification while editor is open.
8. Unsaved editor changes are not overwritten.
9. New nested directory detection.
10. More than 400 files.
11. More than 7 directory levels where supported.
12. Rapid concurrent Agent file modifications.
13. Project switching.
14. Watcher cleanup and recreation.
15. Git status reflects local modifications before Push.
16. Push uploads the correct local commit.
17. Remote Pull does not silently destroy local modifications.
18. Workspace path consistency between PRoot and Android filesystem.

Tests must use actual filesystem operations in temporary test workspaces.

Do not use fake UI refresh callbacks as proof of filesystem synchronization.

PHASE 8 — ACCEPTANCE CRITERIA

The implementation is complete only when:

- All agents write to the same local project workspace.
- Files tab detects real filesystem changes.
- Open editor detects external changes.
- No arbitrary 400-file monitoring limit remains.
- Git sees local modifications before remote Push.
- No unintended GitHub write occurs during normal local file editing.
- Local changes survive app navigation and restart.
- No unsaved user changes are silently lost.
- Automated tests pass.
- GitHub Actions Android build passes.

For Android-specific behavior that cannot be proven through unit tests, explicitly mark DEVICE-VERIFICATION-REQUIRED.

REPORTING

Save reports under:

".orqen/reports/workspace-sync/"

Create:

- "01_EXECUTION_PATH_AUDIT.md"
- "02_ROOT_CAUSE_ANALYSIS.md"
- "03_LOCAL_WORKSPACE_FIXES.md"
- "04_REALTIME_FILE_WATCHER.md"
- "05_EDITOR_SYNC.md"
- "06_GIT_LOCAL_FIRST.md"
- "07_TEST_EVIDENCE.md"
- "08_REMAINING_ISSUES.md"

Every PASS must have actual test evidence.

Do not report completion merely because the code compiles.

EXECUTION RULES

- Use the existing architecture wherever possible.
- Do not create duplicate filesystem engines.
- Do not replace the existing Git implementation unnecessarily.
- Do not change unrelated UI.
- Use no more than four agents.
- Developer implements.
- Reviewer checks correctness and security.
- Tester verifies actual disk behavior.
- Manager coordinates and validates completion.
- Preserve existing user data.
- Fetch latest main SHA before editing.
- Build only through GitHub Actions.

Start with Phase 1, identify the exact root cause, then implement and verify all required fixes.

The final result must guarantee:

EDIT LOCALLY → FILES UPDATE → REVIEW → TEST → GIT COMMIT → GITHUB PUSH

BEGIN EXECUTION.





เพิ่มเติมครับอยากให้เพิ่มระบบนี้ด้วยครับช่วยปรับแก้ให้หน่อยครับ
- **Progress:** 0/3 Parts Completed

## Sequential Execution Parts
- [ ] **Part 1: Core Logic & Domain Models** (`part-1` · `READY`)
  - Spec: `.orqen/plan/part_1_core-logic-domain-models.md` | Report: `.orqen/reports/part_1_report.md`
  - Agent: `agent-02` | Dependencies: `none`
- [ ] **Part 2: UI Components & Screens** (`part-2` · `READY`)
  - Spec: `.orqen/plan/part_2_ui-components-screens.md` | Report: `.orqen/reports/part_2_report.md`
  - Agent: `agent-03` | Dependencies: `none`
- [ ] **Part 3: Integration, Tests & APK Build** (`part-3` · `PENDING`)
  - Spec: `.orqen/plan/part_3_integration-tests-apk-build.md` | Report: `.orqen/reports/part_3_report.md`
  - Agent: `agent-01` | Dependencies: `part-1, part-2`

## Plan Revisions
- v1: Initial SPV multi-part master plan

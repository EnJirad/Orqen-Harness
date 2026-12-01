# ORQEN Upgrade v3.0 — Handoff

## Where things stand

Base SHA for this pass: `c0f9592`. The repository already contains the SIVE verification work
(ReviewProtocol, SiveVerification, SiveRuntime, VerificationLedger, FailureDiagnosis, GitRevision,
RetryController, VerificationCycleBudget) plus the chat/runtime fixes from earlier sessions.

This pass added the Phase 0 deliverables in `.ai/orqen-upgrade/` and the active-project chip in the
chat header. No other code was changed, because the remaining items are UI/state work that cannot
be compiled or executed on this device.

## Read these first

1. `.ai/orqen-upgrade/implementation-plan.md` — audit, real gaps, sequencing, guardrails.
2. `.ai/orqen-upgrade/progress.md` — per-phase state (DONE / CODE / TODO).
3. `.ai/orqen-upgrade/known-issues.md` — root causes already fixed + open risks.
4. `.ai/orqen-upgrade/test-results.md` — what was actually executed.
5. `docs/SIVE-CHECKLIST.md` — verification engine detail.

## Exact places to touch next

| Feature | File(s) | Notes |
|---|---|---|
| Streaming batching | `ui/MainViewModel.kt` (`RuntimeEvent.AssistantDelta`) | Buffer deltas ~60 ms; flush before any non-delta event so message finalisation cannot race |
| Plan button | `ui/PocketDevApp.kt` (`ChatTab` tab row), `MultiPartPlanManager` | Read-only; no second plan store |
| Manager status | `multiagent/ui/ManagerWorkspaceScreen.kt` + supervisor snapshots | Bind to real events, not a UI copy |
| Git dialog | `multiagent/ui/CentralGroupChatScreen.kt`, `multiagent/git/GitCoordinator.kt` | `git status --porcelain`, `git diff <path>`, `git add <paths>` only |
| Permission modes | `runtime/SharedAgentExecutionEngine.kt`, `runtime/WorkspaceToolExecutor.kt` | One decision function in front of `executeTool`; must not be UI-only |
| Resume button | `ui/MainViewModel.kt` task state + `PocketDevApp.kt` home action | Derive from persisted task, never from last chat text |
| Notifications | `runtime/RuntimeExecutionService.kt` | Drive from real task events; keep the ongoing channel |
| Backup scopes | `backup/BackupManager.kt`, `BackupRestoreUi.kt` | Keep `.mhbackup` compatibility; add manifest + scopes |

## Non-negotiables carried from the spec

- Preserve the existing ORQEN UI; do not port AndroidHarness screens.
- No duplicate engines, databases, plan stores or backup systems.
- No UI-only permission enforcement.
- No fabricated token usage, progress or Git state.
- No unencrypted backups.
- No destructive git operation without showing the exact file list.

## First command in the next session

```bash
git fetch origin main && git status --short && git rev-parse HEAD
```

Then run the real gate (`scripts/run-sive-unit-tests.sh`, `./gradlew testDebugUnitTest`,
`./gradlew assembleDebug`) before writing new code, so the starting point is known-good.

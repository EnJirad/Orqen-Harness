# 04 — Persistence & Context Continuity Audit

## Status: PASS

## SQLite & Storage Verification
- **WAL & Concurrency:** `OrqenTaskDatabaseHelper` enables `setWriteAheadLoggingEnabled(true)`, `db.enableWriteAheadLogging()`, `PRAGMA busy_timeout = 10000`, and `PRAGMA synchronous = NORMAL`.
- **Foreign Keys:** `db.setForeignKeyConstraintsEnabled(true)` enabled in `onConfigure`.
- **Safe Upserts:** `SqliteOrqenTaskDatabase` and `SqliteCollaborationStore` use `UPDATE`-then-`INSERT` on parent tables (`projects`, `conversations`, `tasks`, `task_steps`, `agent_profiles`, `agent_teams`) to avoid destructive `CONFLICT_REPLACE` cascades.
- **Migrations:** Non-destructive sequential migrations `v1 -> v9` preserved untouched.
- **Crash Recovery:** `FileBackedOrqenTaskStore` persists and reloads tasks and steps across simulated process restarts (`ProductionReadinessCoreTest.fileBackedStorePreservesCompletedStepsAcrossSimulatedProcessRestart`).
- **Cross-Project Isolation:** `CrossProjectRetrievalEngine` enforces strict `ownerId` filtering, per-project `allowCrossProjectExport`/`allowCrossProjectImport` opt-out, mandatory review gate, and `SecretSanitizer.neutralizePromptInjection(...)`.

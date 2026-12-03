# Part 04: Persistence & Context Continuity

- **Scope:** SQLite WAL & foreign keys, non-destructive migrations, safe upserts (`UPDATE`-then-`INSERT` on parent tables), durable step/checkpoint recovery, strict cross-project isolation.
- **Assigned Agent:** `agent-02`
- **Dependencies:** `part_01_baseline.md`

## Audit & Verification
- Verified `OrqenTaskDatabaseHelper` enables WAL (`setWriteAheadLoggingEnabled(true)`, `enableWriteAheadLogging()`), `setForeignKeyConstraintsEnabled(true)`, `PRAGMA busy_timeout = 10000`, `PRAGMA synchronous = NORMAL`, and non-destructive migrations v1 → v9.
- Verified `SqliteOrqenTaskDatabase` and `SqliteCollaborationStore` use safe `UPDATE`-then-`INSERT` on parent tables (`projects`, `conversations`, `tasks`, `task_steps`, `agent_profiles`, `agent_teams`) avoiding `CONFLICT_REPLACE` cascade deletion.
- Verified `CrossProjectRetrievalEngine` enforces owner isolation, per-project export/import opt-out, mandatory review gate, and `SecretSanitizer.neutralizePromptInjection(...)`.
- Added restart durability test `ProductionReadinessCoreTest.fileBackedStorePreservesCompletedStepsAcrossSimulatedProcessRestart`.

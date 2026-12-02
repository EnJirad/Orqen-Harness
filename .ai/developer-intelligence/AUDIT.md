# ORQEN Developer Intelligence & Persistent Experience — Existing System Audit (Phase 0)

- **Audit Baseline Commit SHA:** `d533a70ab796ac2d15bb83a0caadea7718a065fb` (`main`)
- **Repository:** `https://github.com/EnJirad/Orqen-Harness.git`
- **Target Runtime:** Android Native / Kotlin / Jetpack Compose (compileSdk 36, minSdk 24+)

## 1. Existing Systems Inspected & Call-Site Verification

### 1.1 Memory Data Structures & Storage
- **`HierarchicalMemoryManager`** (`app/src/main/java/com/jarves/mh/multiagent/session/HierarchicalMemoryManager.kt`):
  - Implements 5 scopes: `PROJECT`, `AGENT`, `TASK`, `EXECUTION`, `DECISION`.
  - Uses SHA-256 deduplication (`sha256Hex("${scope.name}|${projectId.trim()}|${cleanContent.lowercase()}")`), noise floor (`MIN_LEARNING_CHARS = 24`), secret scrubbing via `SecretSanitizer`, and bounded retention (`MAX_ENTRIES_PER_PROJECT = 160`, `MAX_CACHED_PROJECTS = 8`).
  - **Storage Finding:** Structured memory entries are currently serialized as JSON arrays inside `PersistentChatDraftEntity` (`mode = "MEMORY_INDEX"`, `draftKey = "orqen_mem_v1:$projectId"`). Suitable for small per-project caches, NOT suitable for a growing cross-project developer intelligence & experience repository.
  - **Verified Call Sites:**
    - Instantiated in `AutonomousSupervisorEngine.kt:138` (`val memoryManager = HierarchicalMemoryManager(taskStore)`) and `MainViewModel.kt:1131`.
    - `distillFromCompletedStep()` called at `AutonomousSupervisorEngine.kt:972`.
    - `distillFromDecision()` called at `AutonomousSupervisorEngine.kt:211`, `1332`.
    - `buildRelevantMemoryPromptBlock()` called at `TaskContextBuilder.kt:102`.
    - `trimInMemoryCache()` called at `MainViewModel.kt:1948`.

### 1.2 Persistence & SQLite Schema
- **`OrqenTaskStore` / `InMemoryOrqenTaskStore`** (`app/src/main/java/com/jarves/mh/multiagent/persistence/OrqenTaskStore.kt`) and **`OrqenTaskDatabaseHelper` / `SqliteOrqenTaskStore`** (`app/src/main/java/com/jarves/mh/multiagent/persistence/SqliteOrqenTaskDatabase.kt`):
  - Current schema version: **v8** (`DATABASE_VERSION = 8`, `CURRENT_SCHEMA_VERSION = 8`).
  - Uses WAL mode, `PRAGMA foreign_keys = ON`, `upsertSafe()` (UPDATE-then-INSERT to avoid `CONFLICT_REPLACE` cascade deletion), and non-destructive migrations (`v1 -> v8`).
  - Already persists `projects`, `conversations`, `conversation_messages`, `tasks`, `task_steps`, `agent_executions`, `checkpoints`, `agent_messages`, `task_events`, `idempotency_records`, `agent_sessions`, `verification_evidence`, `chat_drafts`, plus collaboration and MCP tables.
  - **Gap:** No tables for developer preferences, structured cross-project experience memories, experience revisions, cross-project knowledge reviews, reuse events, learning pipeline events, project knowledge sharing policies, or adaptive configuration history.

### 1.3 Task Context Assembly & Prompt Construction
- **`TaskContextBuilder`** (`app/src/main/java/com/jarves/mh/multiagent/engine/TaskContextBuilder.kt`):
  - Enforces strict project isolation (`require(task.projectId == project.projectId)`).
  - Assembles `TaskAssignmentEnvelope`, project memory, `HierarchicalMemoryManager.buildRelevantMemoryPromptBlock()`, plan overview, checkpoints, review feedback, and isolated agent messages.
  - **Gap:** Does not inject task-relevant developer preferences, approved cross-project experience reports, role-specific intelligence (SPV/Dev/QA/Reviewer), prompt-injection framing for historical data, or emit retrieval metrics.

### 1.4 Verification & Evidence Lifecycle
- **`ResultVerifier`** (`app/src/main/java/com/jarves/mh/multiagent/engine/ResultVerifier.kt`) and **`VerificationEvidenceEntity`** (`PersistentEntities.kt:387`):
  - Enforces real evidence (`FILE_VERIFICATION`, `COMMAND_VERIFICATION`, `TEST_VERIFICATION`, `BUILD_VERIFICATION`, `MANUAL_APPROVAL`, `AUTOMATED_VERIFICATION`). Rejects prose `TESTS_PASSED` without `TestExecutionEvidence`.
  - **Gap:** Verification evidence is stored per task/step, but not fed into a Hybrid Learning Pipeline to promote candidate experiences to `VERIFIED` or track failed approaches.

### 1.5 Model Selection & Resource Management
- **`TeamModelIntelligence`** (`app/src/main/java/com/jarves/mh/multiagent/supervisor/TeamModelIntelligence.kt`):
  - Evaluates actual configured providers/models (`buildModelPool`, `scoreModel`, `recommendModelAssignments`) across `BALANCED`, `LOW_COST`, `HIGH_QUALITY`, `ANDROID_DEVELOPMENT`.
  - **Gap:** Does not yet incorporate historical verified task outcomes (cost per verified task, rework/retry counts, test/build pass rates), developer preferences, 8 task presets, device memory pressure, or configuration rollback history.
- **`AgentResourceManager`** (`app/src/main/java/com/jarves/mh/multiagent/runtime/AgentResourceManager.kt`):
  - Provides `ByteBoundedLruCache`, `BoundedStreamBuffer`, and `MemoryPressureLevel` (`NORMAL`, `MODERATE`, `HIGH`, `CRITICAL`). Ready for reuse by Experience Repository caching and Adaptive Configuration.

### 1.6 Security & Secret Sanitization
- **`SecretSanitizer`** (`app/src/main/java/com/jarves/mh/multiagent/persistence/PersistentEntities.kt:64`):
  - Currently redacts `Bearer`, `x-api-key`, `Authorization`, `sk-*`, `AIza*`, `ghp_*`.
  - **Gap:** Missing patterns for PEM private keys, `password=`/`secret=`/`token=`/`cookie=` assignments, `Set-Cookie`/`Cookie` headers, `refresh_token`/`access_token` JSON fields, `glpat-`/`github_pat_`/`xoxb-` tokens, sensitive env vars (`AWS_SECRET_ACCESS_KEY`, `DATABASE_URL` credentials), and prompt-injection defense helpers.

## 2. Classification Summary

| Category | Components |
|---|---|
| **Works & Must Be Preserved** | 5-scope `HierarchicalMemoryManager`, `OrqenTaskStore` / `SqliteOrqenTaskStore` WAL + `upsertSafe`, `ResultVerifier`, `VerificationEvidenceEntity`, `TeamModelIntelligence`, `AgentResourceManager`, `TaskContextBuilder` isolation |
| **Partially Implemented (Extend)** | `SecretSanitizer`, `TaskContextBuilder`, `OrqenTaskStore` (extend to v9), `TeamModelIntelligence` (extend via `AdaptiveConfigurationAdvisor`) |
| **Missing (Implement)** | Developer Profile & Preference learning engine, Persistent Experience Repository with Bug Fingerprinting & Semantic Deduplication, Hybrid Learning Pipeline, Cross-Project Retrieval & Mandatory Review Gate, Knowledge Evolution (confidence, revisions, negative learning, category freshness decay), AI Team Role-Filtered Shared Intelligence, Privacy/Ownership/Opt-Out Controls |
| **Must Not Duplicate** | SQLite database (extend `orqen_autonomous_tasks.db` to v9), 5-scope project memory (`HierarchicalMemoryManager`), Model Router (`TeamModelIntelligence`), Verification Engine (`ResultVerifier`), Resource/Cache primitives (`ByteBoundedLruCache`) |

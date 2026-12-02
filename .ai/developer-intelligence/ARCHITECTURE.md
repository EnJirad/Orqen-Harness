# ORQEN Developer Intelligence & Persistent Experience — Architecture

## 1. Design Principles
- **Zero Duplicate Subsystems:** Extends existing `OrqenTaskStore` / `SqliteOrqenTaskDatabase` (schema v9), `SecretSanitizer`, `TaskContextBuilder`, `HierarchicalMemoryManager`, `ResultVerifier`, `TeamModelIntelligence`, and `ByteBoundedLruCache`.
- **Android-First & Pure Unit-Testable Core:** All domain models and engines live in `com.jarves.mh.multiagent.intelligence` with zero UI coupling and full compatibility with `InMemoryOrqenTaskStore` (JVM unit tests) and `SqliteOrqenTaskStore` (Android runtime).
- **HYBRID Learning Mode + Mandatory REVIEW Gate:** Automatic extraction and candidate creation from real task outcomes, gated by real verification evidence (`ResultVerifier` / `VerificationEvidenceEntity`) and mandatory cross-project review (`CrossProjectReviewDecision`) before any cross-project experience enters an agent's context.
- **Security & Ownership First:** All inputs pass through strengthened `SecretSanitizer` prior to persistence, hashing, indexing, or retrieval. Every developer-owned record has an explicit `ownerId`; cross-project retrieval validates `ownerId`, project opt-out, developer opt-out, and wraps retrieved records as untrusted historical data.

## 2. Module Layout (`com.jarves.mh.multiagent.intelligence`)

| File | Responsibility |
|---|---|
| `DeveloperIntelligenceModels.kt` | Versioned domain models, enums (`LearningMode`, `CrossProjectApprovalMode`, `ExperienceCategory` x13, `KnowledgeStatus`, `CrossProjectReviewDecision`, `LearningEventType`, `AdaptiveTaskPreset`), fingerprints, metrics, export bundle |
| `DeveloperProfileEngine.kt` | Phase 1: Persistent developer profile, observation ingestion, candidate-vs-confirmed lifecycle, explicit override priority, contradiction reconciliation, CRUD/export |
| `BugFingerprintAndDeduplicator.kt` | Phase 2: Multi-signal technical bug fingerprinting, SHA-256 + semantic similarity deduplication that preserves distinct root causes |
| `ExperienceRepositoryEngine.kt` | Phase 2 & 5: Persistent experience repository backed by `OrqenTaskStore` + `ByteBoundedLruCache`, confidence evolution, non-destructive revisions (`SUPERSEDED`), negative learning, category-aware freshness decay, bounded retention |
| `HybridLearningPipeline.kt` | Phase 3: End-to-end learning lifecycle (`EXTRACTION -> SCRUBBING -> DEDUP -> CANDIDATE -> EVIDENCE_REVIEW -> VERIFIED -> REUSABILITY_REVIEW -> APPROVED_CROSS_PROJECT`), failed-approach capture, chronological `LearningEventEntity` audit trail |
| `CrossProjectRetrievalEngine.kt` | Phase 4 & 6: Weighted relevance ranking, ownership & opt-out enforcement, mandatory `REVIEW` gate, SPV `CrossProjectReuseReport`, role-filtered Shared Intelligence (SPV/Dev/QA/Reviewer), prompt-injection framing, `RetrievalMetrics` |
| `AdaptiveConfigurationAdvisor.kt` | Phase 7: Integrates with `TeamModelIntelligence` + `AgentResourceManager` + developer preferences + verified historical outcomes across 8 task presets with Auto/Manual mode, cost ceilings, and rollback history |

## 3. Persistence Schema (SQLite v9 — Non-Destructive Migration `v8 -> v9`)
All new tables reside in `orqen_autonomous_tasks.db` alongside existing v1–v8 tables:
1. `developer_preferences` — Indexed on `(owner_id, active, category)` and unique `(owner_id, category, pref_key)`
2. `experience_memories` — Indexed on `(owner_id, status, category)`, `(source_project_id, status)`, `(content_sha256)`
3. `experience_revisions` — Indexed on `(experience_id, created_at_ms)`
4. `knowledge_reviews` — Indexed on `(experience_id, target_project_id, reviewed_at_ms)`
5. `experience_reuse_events` — Indexed on `(experience_id, target_project_id, timestamp_ms)`
6. `learning_events` — Indexed on `(owner_id, timestamp_ms DESC)` and `(project_id, timestamp_ms DESC)`
7. `project_knowledge_policies` — Primary key `(owner_id, project_id)` (supports global `__GLOBAL__` policy + per-project overrides)
8. `adaptive_config_history` — Indexed on `(owner_id, project_id, timestamp_ms DESC)`

# ORQEN Developer Intelligence & Persistent Experience — Implementation Plan

## Part 1 Scope: Core Logic, Persistence & Domain Engines (Disjoint from UI)
1. **Phase 0 — Audit & Architecture Docs**: Document existing subsystems, call sites, and target v9 schema.
2. **Phase 11 (Foundational Security) + Phase 8 (Persistence v9)**:
   - Strengthen `SecretSanitizer` with comprehensive secret/credential redaction and prompt-injection defense helpers.
   - Extend `OrqenTaskStore`, `InMemoryOrqenTaskStore`, and `SqliteOrqenTaskDatabase` (`v8 -> v9` non-destructive migration) with all 8 developer intelligence tables and safe upserts.
3. **Phase 1 — Developer Intelligence (`DeveloperProfileEngine`)**:
   - Versioned profile/preference model, candidate promotion requiring repeated evidence, explicit correction override, contradiction reconciliation, privacy isolation, CRUD/export.
4. **Phase 2 & 5 — Persistent Experience Repository & Knowledge Evolution**:
   - `BugFingerprintAndDeduplicator` (technical fingerprinting + root-cause-preserving deduplication).
   - `ExperienceRepositoryEngine` (bounded LRU cache, confidence evolution, revisions/superseding, negative learning, category-aware freshness decay, retention limits).
5. **Phase 3 — Hybrid Learning Pipeline (`HybridLearningPipeline`)**:
   - Evidence-gated lifecycle using `ResultVerifier` / `VerificationEvidenceEntity`, failed approach capture, chronological `LearningEventEntity` recording.
6. **Phase 4 & 6 — Cross-Project Knowledge Reuse & AI Team Shared Intelligence (`CrossProjectRetrievalEngine`)**:
   - Weighted relevance ranking, ownership & opt-out checks, mandatory `REVIEW` gate, SPV reuse report, role-specific filtering (SPV/Dev/QA/Reviewer), prompt-injection framing, retrieval metrics.
7. **Phase 7 — Adaptive AI Configuration Integration (`AdaptiveConfigurationAdvisor`)**:
   - Integrates `TeamModelIntelligence`, verified performance outcomes, developer preferences, `MemoryPressureLevel`, 8 task presets, manual override preservation, rollback history.
8. **Phase 9 — `TaskContextBuilder` Integration**:
   - Optional `DeveloperIntelligenceContext` parameter (default `null`) preserving 100% backward compatibility while injecting relevant preferences and approved cross-project knowledge in the recommended retrieval order.
9. **Phase 12 — Comprehensive Automated Unit Tests**:
   - Pure JVM unit tests covering Developer Intelligence, Experience Memory, Bug Fingerprinting & Deduplication, Hybrid Learning Pipeline & Verification Evidence, Cross-Project Isolation & Review Gate, Knowledge Evolution, Shared Intelligence, Adaptive Advisor, Security/Sanitization, and Persistence Migration (`v8 -> v9`).
   - Verified exclusively via GitHub Actions (`testOnlineDebugUnitTest` + `assembleOnlineDebug`).

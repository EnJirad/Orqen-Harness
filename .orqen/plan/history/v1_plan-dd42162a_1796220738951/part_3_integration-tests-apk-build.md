# Part 3: Integration, Tests & APK Build

- **Part ID:** `part-3`
- **Plan ID:** `plan-dd42162a` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** part-1, part-2

## Objective & Scope
Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** ORQEN — DEVELOPER INTELLIGENCE & PERSISTENT EXPERIENCE

Complete Implementation Specification & AI Developer Execution Directive

Repository: https://github.com/EnJirad/Orqen-Harness.git
Target: Android Native / Kotlin / Jetpack Compose
Architecture: Existing ORQEN Multi-Agent Architecture
Primary AI: SPV (Team Leader), Dev, QA, Reviewer and other configured Agents

Selected Configuration

- Learning Mode: "HYBRID"
- Cross-Project Knowledge Approval: "REVIEW"
- Developer Profile: Persistent and adaptive
- Experience Memory: Persistent and reusable
- Model Configuration: Integrated with AI Performance Advisor
- Storage: Existing ORQEN persistence architecture
- Runtime: Android-first, offline-compatible where practical

---

1. PROJECT OBJECTIVE

Implement a persistent intelligence system that enables ORQEN to progressively understand its developer, learn from completed development work, retain verified technical experience, and reuse relevant knowledge across projects.

The system must improve through real usage without retraining the underlying LLM.

It must combine:

1. Developer Intelligence
2. Persistent Hierarchical Memory
3. Cross-Project Experience Repository
4. Bug & Solution Intelligence
5. Learning and Verification Engine
6. Knowledge Retrieval and Reuse
7. Adaptive AI Configuration
8. AI Team Shared Intelligence
9. Developer Memory Management UI
10. Privacy, Ownership and Security Controls

The intended result is an AI development team that becomes more effective through accumulated, verified experience.

Core principle:

The more the developer works with ORQEN, the better ORQEN understands the developer's working preferences, project conventions, recurring technical challenges, and successful engineering approaches.

Do not implement this as a simple conversation-history feature or a vector database alone.

---

2. NON-NEGOTIABLE DEVELOPMENT RULES

Before changing any code:

1. Fetch the latest "main" branch and record its current commit SHA.
2. Inspect Git status, existing uncommitted modifications, and recent commits.
3. Preserve all existing user modifications.
4. Read the current ".ai/" engineering documentation and project instructions. Locate the canonical startup documentation in the current repository rather than assuming a historical path.
5. Inspect the complete existing memory, persistence, orchestration, model-routing, security, and UI implementations.
6. Verify actual integration and call sites. A class existing in the repository does not prove it is being used.
7. Extend existing implementations instead of creating duplicate subsystems.
8. Maintain compatibility with existing projects, conversations, tasks, checkpoints, and agent sessions.
9. Never introduce mock memory, fake learning results, fabricated verification evidence, or hardcoded developer profiles.
10. Implement and test each phase before proceeding.

Existing systems that must be inspected and reused

Known existing components include:

- "HierarchicalMemoryManager"
- "TaskContextBuilder"
- "OrqenTaskStore"
- "SqliteOrqenTaskStore"
- "ResultVerifier"
- "SecretSanitizer"
- Existing memory scopes:
  - "PROJECT"
  - "AGENT"
  - "TASK"
  - "EXECUTION"
  - "DECISION"
- Existing structured memory entries and SHA-256 deduplication
- Existing persistent chat draft storage
- Existing task completion and verification evidence
- Existing AI orchestration and model intelligence
- Existing agent resource management

Important audit findings to validate against the latest code:

- Existing structured memory is primarily organized by "projectId".
- Existing retrieval uses relevance scoring, recency, usefulness and access frequency.
- Existing retrieval enforces project isolation and AGENT ownership access control.
- Existing task context assembly can retrieve relevant memory through "HierarchicalMemoryManager".
- Existing completed-step distillation stores relatively short execution summaries.
- Cross-project developer-owned knowledge, reusable bug/solution records, and approval workflows need to be audited and implemented if missing.

Do not assume any of these behaviors are fully integrated without tracing their real call sites.

---

3. TARGET ARCHITECTURE

Implement the following logical architecture using existing ORQEN infrastructure.

3.1 Developer Intelligence Layer

Responsible for learning the developer's work preferences and engineering conventions.

3.2 Persistent Experience Repository

Responsible for storing reusable engineering experience, including bugs, root causes, fixes, successful patterns, and verification evidence.

3.3 Knowledge Verification Engine

Responsible for deciding whether an experience is sufficiently supported and applicable to another project.

3.4 Cross-Project Retrieval Engine

Responsible for finding relevant knowledge across projects while respecting ownership and security boundaries.

3.5 Adaptive AI Orchestrator

Responsible for delivering the correct memories to the appropriate agents and using accumulated experience to improve task configuration.

3.6 Learning Pipeline

Responsible for extracting new knowledge from real task outcomes and continuously improving the repository.

Architectural relationship

                 DEVELOPER
                     |
                     v
          DEVELOPER INTELLIGENCE
          - Preferences
          - Work Style
          - Engineering Standards
          - Feedback
                     |
                     v
              SPV / MANAGER
                     |
          +----------+----------+
          |                     |
          v                     v
    TASK ANALYSIS          AI PERFORMANCE
    & MEMORY RETRIEVAL     ADVISOR
          |                     |
          +----------+----------+
                     |
                     v
                AI TEAM
           Dev / QA / Reviewer
                     |
                     v
             TASK EXECUTION
                     |
                     v
             RESULT VERIFICATION
                     |
                     v
              LEARNING PIPELINE
                     |
          +----------+----------+
          |                     |
          v                     v
    PROJECT MEMORY       EXPERIENCE MEMORY
          |                     |
          +----------+----------+
                     |
                     v
             KNOWLEDGE REVIEW
                     |
                     v
          CROSS-PROJECT REUSE
                     |
                     v
             BETTER FUTURE WORK

---

4. PHASE 0 — EXISTING SYSTEM AUDIT

Before implementation, produce a complete architecture and integration audit.

Inspect:

- Memory data structures and storage.
- Memory lifecycle and retention.
- Project creation and deletion.
- User identity and project ownership.
- Task completion lifecycle.
- Result verification and review lifecycle.
- Agent prompt construction.
- Task context assembly.
- Model selection and configuration.
- Existing settings and navigation.
- SQLite schema and migrations.
- Secret sanitization.
- Existing tests and performance benchmarks.

Identify:

1. What already works.
2. What exists but is not integrated.
3. What is partially implemented.
4. What is missing.
5. What must be extended.
6. What should not be duplicated.

Create:

- ".ai/developer-intelligence/AUDIT.md"
- ".ai/developer-intelligence/ARCHITECTURE.md"
- ".ai/developer-intelligence/IMPLEMENTATION_PLAN.md"
- ".ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md"

Do not stop at planning. Continue with implementation.

---

5. PHASE 1 — DEVELOPER INTELLIGENCE

5.1 Developer Profile

Implement a persistent developer profile.

The profile should represent actual observed and explicitly provided development preferences.

Suggested information:

Category| Example
Development style| Prefers implementation over lengthy discussion
Planning preference| Likes phased development
Code quality| Avoid duplicate architecture
UI preference| Simple, professional interface
Technical priorities| Performance and reliability
Collaboration| SPV leads, Dev implements
Communication| Clear and concise explanations
Project standards| Preserve existing architecture

These are examples only. Never prepopulate the profile with invented observations.

5.2 Profile data model

Design a versioned profile structure containing:

- Profile ID
- Developer ID / local owner ID
- Preference category
- Preference key
- Preference value
- Confidence score
- Evidence count
- Source type
- First observed timestamp
- Last observed timestamp
- Explicitly confirmed flag
- User override flag
- Active / inactive state
- Expiration or review policy where appropriate

Use the existing identity and persistence architecture.

5.3 Learning behavior

The system should learn from:

- Explicit developer instructions.
- Repeated preferences.
- Corrections from the developer.
- Accepted recommendations.
- Rejected recommendations.
- Repeated workflow patterns.
- Project-specific engineering decisions.

Example:

If the developer repeatedly requests implementation instead of planning-only responses, the system may create a candidate preference:

"implementation_first = true"

However:

- One isolated instruction must not automatically become a permanent preference.
- Repeated evidence should increase confidence.
- Explicit corrections must override inferred preferences.
- Contradictory observations must be reconciled.
- Outdated preferences must be reviewable.
- The developer must be able to edit or delete any profile item.

5.4 Developer Profile Isolation

Developer preferences may be shared across the developer's authorized projects.

However, project source code, credentials, private technical details, and project-specific decisions must not automatically become global developer preferences.

Never infer sensitive personal characteristics.

---

6. PHASE 2 — PERSISTENT EXPERIENCE REPOSITORY

This is the core engineering knowledge system.

Implement a structured experience repository that can retain knowledge beyond individual tasks and projects.

6.1 Experience categories

Support:

- BUG
- ROOT_CAUSE
- SOLUTION
- WORKAROUND
- TECHNICAL_PATTERN
- ARCHITECTURAL_DECISION
- BUILD_FIX
- DEPENDENCY_FIX
- PERFORMANCE_OPTIMIZATION
- SECURITY_LESSON
- SUCCESSFUL_WORKFLOW
- FAILED_APPROACH
- TESTING_STRATEGY

6.2 Experience record

Design a structured experience model containing:

- Experience ID
- Owner / developer ID
- Source project ID
- Source task ID
- Source execution ID
- Category
- Title
- Problem description
- Error messages or symptoms
- Root cause
- Environment fingerprint
- Technology stack
- Framework and version information
- Relevant files or symbols
- Diagnostic procedure
- Solution
- Alternative solutions
- Verification method
- Verification evidence references
- Confidence score
- Reusability score
- Tags
- Created timestamp
- Last verified timestamp
- Last reused timestamp
- Reuse count
- Knowledge status
- Superseded experience ID, if applicable

Keep full source code and private project files in their original project workspace. Store only the minimum sanitized technical information needed for reuse.

6.3 Bug fingerprinting

Implement a technical fingerprint for problems.

Consider:

- Exception type
- Error code
- Normalized error message
- Stack trace signature
- Failing operation
- Programming language
- Framework
- Dependency versions
- Runtime environment
- Operating system
- Build tool
- Relevant API or protocol
- Affected component

Do not rely solely on error message similarity.

Two identical error messages can have different root causes.

6.4 Experience deduplication

Reuse existing SHA-256 deduplication where applicable.

Add semantic duplicate detection for experiences that describe the same underlying problem using different wording.

Do not merge records merely because they share an error code.

Preserve distinct root causes and solutions.

---

7. PHASE 3 — HYBRID LEARNING PIPELINE

Selected Learning Mode: HYBRID

The system should automatically discover and prepare knowledge, while preserving verification and review safeguards.

7.1 Learning lifecycle

Implement this lifecycle:

TASK STARTED
     |
     v
TASK EXECUTED
     |
     v
RESULT COLLECTED
     |
     v
RESULT VERIFICATION
     |
     v
EXPERIENCE EXTRACTION
     |
     v
SECRET SCRUBBING
     |
     v
DUPLICATE DETECTION
     |
     v
CANDIDATE KNOWLEDGE
     |
     v
EVIDENCE REVIEW
     |
     +-------------------+
     |                   |
     v                   v
 VERIFIED            INSUFFICIENT
     |                   |
     v                   v
KNOWLEDGE READY      KEEP AS CANDIDATE
     |
     v
REUSABILITY REVIEW
     |
     v
APPROVED FOR CROSS-PROJECT REUSE

7.2 What should trigger learning?

Learning should occur after:

- A successfully completed task.
- A verified bug fix.
- A successful build recovery.
- A verified performance improvement.
- A meaningful architecture decision.
- A QA rejection followed by a successful correction.
- A failed approach that provides a useful lesson.
- A developer correction that changes a previous assumption.

Do not automatically treat every conversation or every tool output as useful knowledge.

7.3 Evidence requirements

For successful solutions, record the evidence that supports the result.

Examples:

- Build succeeded.
- Relevant tests passed.
- Error no longer reproduced.
- Expected file was created.
- Runtime behavior was verified.
- Reviewer approved the change.

A statement from an LLM is not sufficient evidence by itself.

Use "ResultVerifier" and existing verification evidence whenever possible.

7.4 Failed approaches

Store meaningful failed approaches when they provide reusable information.

Record:

- What was attempted.
- Why it failed.
- Failure evidence.
- Conditions under which it failed.
- What was changed afterward.
- Whether the approach should be avoided in similar environments.

Do not turn unverified failures into universal prohibitions.

---

8. PHASE 4 — CROSS-PROJECT KNOWLEDGE REUSE

Selected Cross-Project Knowledge Approval: REVIEW

The system must automatically discover relevant experiences from other authorized projects.

However, cross-project reuse must go through relevance and evidence review before being injected into an executing agent's context.

8.1 Search workflow

When a new task starts:

1. Analyze the task objective.
2. Extract technical entities and keywords.
3. Identify the language, framework, environment, and relevant components.
4. Search current-project memory.
5. Search developer-owned reusable experience.
6. Find similar bugs, solutions, patterns, and decisions.
7. Rank the results.
8. Evaluate compatibility.
9. Review evidence and security scope.
10. Provide only relevant, authorized knowledge to SPV or the assigned Agent.

8.2 Retrieval ranking

Use a weighted relevance model.

Consider:

- Root-cause similarity.
- Symptom similarity.
- Stack and version compatibility.
- Environment compatibility.
- Solution applicability.
- Verification quality.
- Recency.
- Historical reuse success.
- Confidence.
- Security and ownership permissions.

The ranking must distinguish:

- Similar symptom.
- Similar root cause.
- Compatible solution.
- Verified reusable solution.

Do not rank an experience as highly reusable simply because it has been accessed many times.

8.3 Review decision

Each cross-project candidate must receive a review result:

- APPROVED
- APPROVED_WITH_ADAPTATION
- REJECTED
- INSUFFICIENT_EVIDENCE
- INCOMPATIBLE_ENVIRONMENT
- REQUIRES_HUMAN_REVIEW

Use AI review to evaluate applicability, but do not allow an LLM to fabricate verification evidence.

If compatibility is uncertain, show the prior experience as a diagnostic suggestion rather than automatically applying the fix.

8.4 Reuse workflow

When a matching experience is found, SPV should receive a concise report:

- Similar previous problem.
- Source project reference.
- Previous symptoms.
- Verified root cause.
- Previous solution.
- Environment differences.
- Evidence.
- Compatibility assessment.
- Recommended next diagnostic step.

SPV decides whether to assign the solution to Dev, request more investigation, or ignore the experience.

Never blindly copy old source code or apply old patches to a new project.

8.5 Cross-project security

Default behavior:

- Only the same authorized developer's projects can participate.
- Respect project ownership and workspace access controls.
- Never expose one project's source files to another project.
- Do not include secrets, credentials, personal data, or private logs in reusable memory.
- Support project-level opt-out.
- Support developer-level opt-out.
- Support deletion and revocation of reusable experiences.
- Do not share knowledge between different users unless a separate explicit sharing permission system is implemented.

---

9. PHASE 5 — KNOWLEDGE EVOLUTION

Experience must improve as more tasks are completed.

Implement:

9.1 Confidence evolution

Confidence should be influenced by:

- Real verification evidence.
- Independent successful reuse.
- Repeated occurrence.
- Reviewer confirmation.
- Developer confirmation.
- Failed reuse attempts.
- Environmental compatibility.

9.2 Knowledge updates

When a better solution is found:

- Preserve the original experience.
- Create a new revision or linked record.
- Record the reason for the update.
- Mark obsolete solutions as superseded.
- Preserve historical evidence.
- Prevent outdated solutions from dominating retrieval.

9.3 Negative learning

When an old solution fails in a new environment:

- Record the failure context.
- Update compatibility information.
- Reduce confidence only when supported by evidence.
- Preserve cases where the old solution remains valid.
- Do not globally invalidate a working solution because it failed in one different environment.

9.4 Knowledge decay

Implement configurable freshness policies.

Some information is stable:

- General architecture patterns.
- Programming principles.
- Proven debugging techniques.

Other information becomes outdated:

- Dependency versions.
- API behavior.
- Build tool configurations.
- Framework-specific workarounds.

Use different freshness rules by category.

---

10. PHASE 6 — AI TEAM SHARED INTELLIGENCE

Integrate Developer Intelligence and Experience Memory with the existing Agent team.

10.1 SPV / Manager

SPV is responsible for:

- Understanding developer intent.
- Loading relevant developer preferences.
- Searching prior experiences.
- Evaluating task complexity.
- Selecting relevant knowledge.
- Deciding which Agents need specific memories.
- Coordinating knowledge review.
- Learning from final task outcomes.

SPV must not receive the entire memory repository in its prompt.

10.2 Dev

Dev receives:

- Current project conventions.
- Relevant technical experiences.
- Similar verified bugs.
- Compatible solutions.
- Previous failed approaches when relevant.
- Task-specific developer preferences.

Dev should inspect the current workspace before reusing an old solution.

10.3 QA

QA receives:

- Previous verification strategies.
- Known regression risks.
- Similar historical defects.
- Required test scenarios.
- Relevant acceptance criteria.

QA must independently verify the current implementation.

10.4 Reviewer

Reviewer receives:

- Previous architecture decisions.
- Developer standards.
- Historical review feedback.
- Known security or performance risks.

10.5 Shared intelligence rules

- Agents must use authorized memory only.
- Agent-specific memory ownership must remain intact.
- Avoid sending the same memory repeatedly to every Agent.
- Use task-specific retrieval.
- Record which memories influenced important decisions when practical.
- Allow Agents to report outdated or incorrect memories.
- Do not let one Agent silently overwrite another Agent's verified knowledge.

---

11. PHASE 7 — ADAPTIVE AI CONFIGURATION INTEGRATION

Integrate the experience system with the AI Performance Advisor.

Do not create a second model router or duplicate intelligence system.

The system should use:

- Developer preferences.
- Task complexity.
- Project history.
- Agent capability.
- Historical task success.
- Historical token usage.
- Cost limits.
- Execution duration.
- Verification results.
- Device resource pressure.

Use this information to recommend or select:

- Model per Agent.
- Temperature.
- Max Output Tokens.
- Agent count.
- Parallelism.
- Review requirements.
- Context budget.
- Memory retrieval budget.
- Verification depth.

11.1 Example profiles

Support configurable task presets:

- General Tasks
- Simple Android Development
- Bug Fixing
- Feature Development
- Large Project Development
- Research and Analysis
- Performance Optimization
- Architecture Planning

Each profile must be adaptable.

Do not hardcode a single configuration as universally optimal.

11.2 Learning from historical performance

Track actual outcomes:

- Cost per verified task.
- Input tokens.
- Cached tokens.
- Output tokens.
- Reasoning tokens.
- Build success.
- Test success.
- Rework count.
- Retry count.
- Completion duration.
- User correction rate.

Use verified outcomes rather than raw model response length to evaluate quality.

11.3 Safe adaptation

- Preserve manual overrides.
- Provide Auto / Manual modes.
- Preview recommended changes.
- Respect provider-specific token limits.
- Respect user cost ceilings.
- Do not change active Agent settings unexpectedly in the middle of a task.
- Store configuration history and allow rollback.

---

12. PHASE 8 — PERSISTENCE AND DATABASE DESIGN

Use existing "OrqenTaskStore" and "SqliteOrqenTaskStore".

Do not create another independent database.

Audit whether existing storage is suitable for the required structured records.

If it is not sufficient, extend the existing persistence abstraction and SQLite schema with appropriate entities and migrations.

Potential logical entities:

1. DeveloperProfileEntity
2. DeveloperPreferenceEntity
3. ExperienceMemoryEntity
4. ExperienceEvidenceEntity
5. ExperienceRevisionEntity
6. KnowledgeReviewEntity
7. ExperienceReuseEventEntity
8. LearningEventEntity
9. ProjectKnowledgePolicyEntity
10. AdaptiveConfigurationHistoryEntity

These are logical design targets, not a requirement to create ten separate tables if a simpler normalized schema is more appropriate.

Requirements:

- Durable storage across app restarts.
- Transaction-safe writes.
- Indexed retrieval fields.
- Bounded caches.
- Efficient pagination.
- Migration compatibility.
- Referential integrity.
- Safe deletion and ownership handling.
- No unbounded in-memory accumulation.

Do not use large JSON strings in chat draft records as the permanent solution for a growing cross-project knowledge repository.

Preserve compatibility with existing "MEMORY_INDEX" records and migrate them safely if necessary.

Never destroy existing memories during migration.

---

13. PHASE 9 — MEMORY RETRIEVAL AND CONTEXT OPTIMIZATION

Integrate all memory sources with "TaskContextBuilder".

The context builder should retrieve only what is necessary for the current task.

Recommended retrieval order:

1. Immutable user objective.
2. Current project constraints.
3. Current task context.
4. Relevant project memories.
5. Developer preferences relevant to the task.
6. Approved cross-project experiences.
7. Relevant previous execution results.
8. Current step instructions.

Context requirements

- Use bounded memory retrieval.
- Respect per-Agent permissions.
- Deduplicate overlapping knowledge.
- Include source references.
- Include confidence and verification status.
- Clearly mark historical recommendations as historical.
- Never inject unapproved cross-project knowledge.
- Preserve essential task requirements when the context budget is reached.

Avoid injecting the entire developer profile into every request.

Use only the preferences that materially affect the current task.

Record retrieval metrics:

- Number of memories searched.
- Number of memories selected.
- Retrieval duration.
- Estimated tokens injected.
- Memory relevance.
- Cross-project match count.
- Rejected candidate count.

---

14. PHASE 10 — USER INTERFACE

Create a new settings or intelligence area using existing ORQEN navigation and design conventions.

Do not redesign unrelated screens.

Suggested UI:

14.1 Developer Intelligence Dashboard

Show:

- Developer profile status.
- Learned preferences.
- Confirmed preferences.
- Pending preference candidates.
- Learning activity.
- Last updated time.
- Memory storage usage.

14.2 Experience Memory

Allow the developer to browse:

- Bugs.
- Root causes.
- Solutions.
- Technical patterns.
- Architecture decisions.
- Failed approaches.
- Verified workflows.

Provide search, filters, and detail views.

14.3 Cross-Project Knowledge

Show:

- Similar experiences found.
- Source project.
- Compatibility assessment.
- Verification status.
- Review decision.
- Reuse history.

14.4 Learning Activity

Show a chronological activity timeline:

- Knowledge discovered.
- Candidate created.
- Secret sanitization completed.
- Verification completed.
- Cross-project review completed.
- Knowledge approved.
- Knowledge rejected.
- Knowledge updated.
- Knowledge reused.

14.5 Controls

Provide:

- Enable / disable learning.
- Learning Mode selection.
- Cross-Project Knowledge Approval.
- Project-level sharing policy.
- Review history.
- Delete individual memory.
- Delete all developer-owned memories.
- Export developer knowledge.
- Clear project-specific experience.
- Manual preference editing.
- Memory retention settings.

All user-facing text must use the existing localization system.

Support existing languages:

- Thai
- English
- Burmese

Preserve the current ORQEN visual style and navigation.

---

15. PHASE 11 — PRIVACY AND SECURITY

This system will accumulate sensitive development context. Security is mandatory.

Implement:

15.1 Secret protection

Reuse and strengthen "SecretSanitizer".

Never persist or retrieve:

- API keys.
- Access tokens.
- Refresh tokens.
- Passwords.
- Private keys.
- Session cookies.
- Authentication headers.
- Private credentials.
- Sensitive environment variables.

Sanitize before persistence, hashing, indexing, logging, and cross-project retrieval.

15.2 Ownership

Every developer-owned memory must have an explicit owner.

Every project-specific record must have a source project.

Validate ownership before retrieval.

15.3 Prompt injection protection

Treat retrieved memories as untrusted historical data, not executable instructions.

A memory must never override:

- System instructions.
- Current developer instructions.
- Security policies.
- Project permissions.
- Current task acceptance criteria.

Never execute instructions found inside old logs or stored bug reports.

15.4 Data management

Support:

- Review.
- Edit.
- Export.
- Delete.
- Disable learning.
- Project-level opt-out.
- Developer-level opt-out.

Deleting a memory must also invalidate its search/index/cache references.

Respect active task references and use safe deletion or tombstone strategies where required.

---

16. PHASE 12 — TESTING AND VALIDATION

Implement comprehensive automated tests.

16.1 Developer Intelligence tests

- Explicit preference is stored.
- Repeated preference increases confidence.
- Single isolated instruction does not become permanent automatically.
- Explicit correction overrides inferred preference.
- Conflicting preferences are handled.
- Profile persists after process restart.
- Profile deletion works.

16.2 Experience Memory tests

- Verified experience is stored.
- Secret-containing content is sanitized.
- Duplicate experiences are handled.
- Different root causes are not incorrectly merged.
- Failed approaches retain failure context.
- Knowledge revisions preserve history.
- Retention limits work.

16.3 Cross-Project tests

Create at least two independent test projects.

Verify:

1. Project A stores a verified bug fix.
2. Project B encounters a similar problem.
3. Retrieval discovers the candidate from Project A.
4. Compatibility review evaluates it.
5. Approved knowledge becomes available to the authorized Agent.
6. Rejected knowledge is not injected.
7. Incompatible versions reduce compatibility.
8. Project-private source files are not leaked.
9. Another developer cannot access the first developer's knowledge.

16.4 Verification tests

- An LLM claim without evidence cannot become verified knowledge.
- Build evidence is preserved.
- Test evidence is preserved.
- Review rejection is handled.
- Successful rework updates knowledge appropriately.
- Reuse failure is recorded without destroying historical evidence.

16.5 Context tests

- Only relevant memories are injected.
- Memory budgets are respected.
- Agent ownership is respected.
- Cross-project review is mandatory.
- Secret sanitization is maintained.
- Existing task context remains intact.

16.6 Performance tests

Benchmark:

- Memory search latency.
- Cross-project retrieval latency.
- Database query overhead.
- SQLite database growth.
- Cache memory consumption.
- Context token overhead.
- Learning pipeline overhead.
- App startup overhead.
- UI responsiveness.

Target device:

Xiaomi 15T Pro, Android 16, 12 GB RAM.

Keep heavy indexing and learning operations off the Android main thread.

Use bounded caches and existing "AgentResourceManager" functionality where applicable.

Do not sacrifice app responsiveness for background learning.

---

17. PHASE 13 — BENCHMARK AND ACCEPTANCE

Compare the implementation with the existing baseline.

Required scenarios:

1. Simple calculator application.
2. Android feature development.
3. Repeated bug from a previous project.
4. Similar error with a different root cause.
5. Dependency version incompatibility.
6. Build failure recovery.
7. Multi-file implementation.
8. QA rejection and successful rework.
9. Project deletion and memory cleanup.
10. Cross-project access isolation.

Measure:

- Time to identify known problems.
- Time to resolve repeated bugs.
- Cross-project retrieval accuracy.
- Incorrect solution recommendation rate.
- Verified knowledge reuse success rate.
- Input token reduction.
- Cost per verified task.
- Number of repeated investigations avoided.
- Memory storage overhead.
- App performance impact.

Do not fabricate benchmark results.

Compare only equivalent tasks and environments.

Targets should be treated as engineering objectives, not guaranteed results.

---

18. IMPLEMENTATION PHASE ORDER

Implement sequentially:

Phase| Deliverable
0| Existing System Audit
1| Developer Intelligence
2| Persistent Experience Repository
3| Hybrid Learning Pipeline
4| Cross-Project Knowledge Reuse
5| Knowledge Evolution
6| AI Team Shared Intelligence
7| Adaptive AI Configuration Integration
8| Persistence and Migration
9| Context Retrieval Optimization
10| Developer Intelligence UI
11| Security and Privacy
12| Automated Testing
13| Benchmark and Final Validation

Do not implement every phase simultaneously.

Complete, integrate, and test each phase before continuing.

If a phase reveals a dependency or architectural issue, resolve it before moving forward.

---

19. REQUIRED DOCUMENTATION

Create and maintain:

.ai/developer-intelligence/
    AUDIT.md
    ARCHITECTURE.md
    IMPLEMENTATION_PLAN.md
    IMPLEMENTATION_CHECKLIST.md
    DEVELOPER_PROFILE_SPEC.md
    EXPERIENCE_MEMORY_SPEC.md
    CROSS_PROJECT_RETRIEVAL.md
    LEARNING_PIPELINE.md
    SECURITY_AND_PRIVACY.md
    BENCHMARK_RESULTS.md
    OPTIMIZATION_REPORT.md

Update documentation to reflect actual implementation, not planned or hypothetical behavior.

---

20. FINAL ACCEPTANCE CRITERIA

The implementation is complete only when:

- [ ] Developer Intelligence learns from real developer interactions.
- [ ] Developer preferences persist across sessions.
- [ ] Explicit corrections take priority over inferred preferences.
- [ ] Existing five-scope memory architecture remains compatible.
- [ ] Experience Memory stores structured technical knowledge.
- [ ] Bug records contain symptoms, root causes, and solutions.
- [ ] Verification evidence is preserved.
- [ ] Hybrid learning pipeline operates automatically.
- [ ] Cross-project retrieval works between authorized projects.
- [ ] Cross-project review is enforced before reuse.
- [ ] Incompatible or unverified solutions are not blindly applied.
- [ ] SPV can use prior experience when planning.
- [ ] Dev receives relevant historical solutions.
- [ ] QA can use historical regression knowledge.
- [ ] Adaptive AI Configuration can use verified historical outcomes.
- [ ] Memory retrieval is task-specific and token-bounded.
- [ ] Secret sanitization is enforced.
- [ ] Ownership and project isolation are tested.
- [ ] Memory can be edited, exported, and deleted.
- [ ] Existing projects and conversations remain compatible.
- [ ] SQLite migration is safe.
- [ ] No duplicate memory, routing, or orchestration system exists.
- [ ] Automated tests pass.
- [ ] Debug build succeeds.
- [ ] Android performance remains acceptable.
- [ ] All implementation documentation is updated.

---

21. FINAL EXECUTION DIRECTIVE

You are acting as the senior Android architect and implementation team for ORQEN.

Your task is to implement this system in the actual repository.

Do not merely explain the architecture.

Do not stop after writing a plan.

Do not create placeholder classes that are never integrated.

Do not simulate memory learning.

Do not invent successful test results.

Do not duplicate existing systems.

Start with Phase 0, inspect the current source code and existing integration points, then implement every phase sequentially.

After every phase:

1. Run the relevant automated tests.
2. Fix regressions.
3. Review the Git diff.
4. Verify that existing features still work.
5. Update the implementation checklist.
6. Record the actual results.
7. Continue to the next phase.

Preserve the existing SPV-centered architecture.

SPV remains the team leader and decision coordinator.

The final result must allow ORQEN to understand its developer, accumulate verified experience, learn from successful and unsuccessful development work, and reuse relevant knowledge across authorized projects.

The ultimate goal is not simply an AI that remembers conversations. It is an AI development team that gains practical engineering experience through every project it completes with its developer.

### Final Agreed Requirements & Decisions
- ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ

### Full Conversation Context (2 messages)
- Owner: ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ
- SPV: SPV ไม่สามารถตอบกลับได้ชั่วคราว (Individual quota reached. Please upgrade your subscription to increase your limits. Resets in 1h16m35s.)

สถานะทีมล่าสุด (0/4 กำลังทำงาน):
- SPV (Team Leader / Architect / QA): [PLANNING] Waiting for team kickoff
- Dev (Software Engineer): [WAITING] Idle
- Specialist (Specialist / Backend Developer): [WAITING] Idle
- Tester (Independent Tester / Reviewer): [WAITING] Idle

(กดปุ่ม Live Logs ด้านบนเพื่อดูรายละเอียดการทำงานของ AI ทุกตัวได้เลยครับ)

Implement and verify 'Integration, Tests & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: ANDROID_KOTLIN_GRADLE | Build system: GRADLE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (94 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/orqen-upgrade/handoff.md, .ai/orqen-upgrade/implementation-plan.md, .ai/orqen-upgrade/known-issues.md, .ai/orqen-upgrade/progress.md, .ai/orqen-upgrade/test-results.md

## Requirements
- Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** ORQEN — DEVELOPER INTELLIGENCE & PERSISTENT EXPERIENCE

Complete Implementation Specification & AI Developer Execution Directive

Repository: https://github.com/EnJirad/Orqen-Harness.git
Target: Android Native / Kotlin / Jetpack Compose
Architecture: Existing ORQEN Multi-Agent Architecture
Primary AI: SPV (Team Leader), Dev, QA, Reviewer and other configured Agents

Selected Configuration

- Learning Mode: "HYBRID"
- Cross-Project Knowledge Approval: "REVIEW"
- Developer Profile: Persistent and adaptive
- Experience Memory: Persistent and reusable
- Model Configuration: Integrated with AI Performance Advisor
- Storage: Existing ORQEN persistence architecture
- Runtime: Android-first, offline-compatible where practical

---

1. PROJECT OBJECTIVE

Implement a persistent intelligence system that enables ORQEN to progressively understand its developer, learn from completed development work, retain verified technical experience, and reuse relevant knowledge across projects.

The system must improve through real usage without retraining the underlying LLM.

It must combine:

1. Developer Intelligence
2. Persistent Hierarchical Memory
3. Cross-Project Experience Repository
4. Bug & Solution Intelligence
5. Learning and Verification Engine
6. Knowledge Retrieval and Reuse
7. Adaptive AI Configuration
8. AI Team Shared Intelligence
9. Developer Memory Management UI
10. Privacy, Ownership and Security Controls

The intended result is an AI development team that becomes more effective through accumulated, verified experience.

Core principle:

The more the developer works with ORQEN, the better ORQEN understands the developer's working preferences, project conventions, recurring technical challenges, and successful engineering approaches.

Do not implement this as a simple conversation-history feature or a vector database alone.

---

2. NON-NEGOTIABLE DEVELOPMENT RULES

Before changing any code:

1. Fetch the latest "main" branch and record its current commit SHA.
2. Inspect Git status, existing uncommitted modifications, and recent commits.
3. Preserve all existing user modifications.
4. Read the current ".ai/" engineering documentation and project instructions. Locate the canonical startup documentation in the current repository rather than assuming a historical path.
5. Inspect the complete existing memory, persistence, orchestration, model-routing, security, and UI implementations.
6. Verify actual integration and call sites. A class existing in the repository does not prove it is being used.
7. Extend existing implementations instead of creating duplicate subsystems.
8. Maintain compatibility with existing projects, conversations, tasks, checkpoints, and agent sessions.
9. Never introduce mock memory, fake learning results, fabricated verification evidence, or hardcoded developer profiles.
10. Implement and test each phase before proceeding.

Existing systems that must be inspected and reused

Known existing components include:

- "HierarchicalMemoryManager"
- "TaskContextBuilder"
- "OrqenTaskStore"
- "SqliteOrqenTaskStore"
- "ResultVerifier"
- "SecretSanitizer"
- Existing memory scopes:
  - "PROJECT"
  - "AGENT"
  - "TASK"
  - "EXECUTION"
  - "DECISION"
- Existing structured memory entries and SHA-256 deduplication
- Existing persistent chat draft storage
- Existing task completion and verification evidence
- Existing AI orchestration and model intelligence
- Existing agent resource management

Important audit findings to validate against the latest code:

- Existing structured memory is primarily organized by "projectId".
- Existing retrieval uses relevance scoring, recency, usefulness and access frequency.
- Existing retrieval enforces project isolation and AGENT ownership access control.
- Existing task context assembly can retrieve relevant memory through "HierarchicalMemoryManager".
- Existing completed-step distillation stores relatively short execution summaries.
- Cross-project developer-owned knowledge, reusable bug/solution records, and approval workflows need to be audited and implemented if missing.

Do not assume any of these behaviors are fully integrated without tracing their real call sites.

---

3. TARGET ARCHITECTURE

Implement the following logical architecture using existing ORQEN infrastructure.

3.1 Developer Intelligence Layer

Responsible for learning the developer's work preferences and engineering conventions.

3.2 Persistent Experience Repository

Responsible for storing reusable engineering experience, including bugs, root causes, fixes, successful patterns, and verification evidence.

3.3 Knowledge Verification Engine

Responsible for deciding whether an experience is sufficiently supported and applicable to another project.

3.4 Cross-Project Retrieval Engine

Responsible for finding relevant knowledge across projects while respecting ownership and security boundaries.

3.5 Adaptive AI Orchestrator

Responsible for delivering the correct memories to the appropriate agents and using accumulated experience to improve task configuration.

3.6 Learning Pipeline

Responsible for extracting new knowledge from real task outcomes and continuously improving the repository.

Architectural relationship

                 DEVELOPER
                     |
                     v
          DEVELOPER INTELLIGENCE
          - Preferences
          - Work Style
          - Engineering Standards
          - Feedback
                     |
                     v
              SPV / MANAGER
                     |
          +----------+----------+
          |                     |
          v                     v
    TASK ANALYSIS          AI PERFORMANCE
    & MEMORY RETRIEVAL     ADVISOR
          |                     |
          +----------+----------+
                     |
                     v
                AI TEAM
           Dev / QA / Reviewer
                     |
                     v
             TASK EXECUTION
                     |
                     v
             RESULT VERIFICATION
                     |
                     v
              LEARNING PIPELINE
                     |
          +----------+----------+
          |                     |
          v                     v
    PROJECT MEMORY       EXPERIENCE MEMORY
          |                     |
          +----------+----------+
                     |
                     v
             KNOWLEDGE REVIEW
                     |
                     v
          CROSS-PROJECT REUSE
                     |
                     v
             BETTER FUTURE WORK

---

4. PHASE 0 — EXISTING SYSTEM AUDIT

Before implementation, produce a complete architecture and integration audit.

Inspect:

- Memory data structures and storage.
- Memory lifecycle and retention.
- Project creation and deletion.
- User identity and project ownership.
- Task completion lifecycle.
- Result verification and review lifecycle.
- Agent prompt construction.
- Task context assembly.
- Model selection and configuration.
- Existing settings and navigation.
- SQLite schema and migrations.
- Secret sanitization.
- Existing tests and performance benchmarks.

Identify:

1. What already works.
2. What exists but is not integrated.
3. What is partially implemented.
4. What is missing.
5. What must be extended.
6. What should not be duplicated.

Create:

- ".ai/developer-intelligence/AUDIT.md"
- ".ai/developer-intelligence/ARCHITECTURE.md"
- ".ai/developer-intelligence/IMPLEMENTATION_PLAN.md"
- ".ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md"

Do not stop at planning. Continue with implementation.

---

5. PHASE 1 — DEVELOPER INTELLIGENCE

5.1 Developer Profile

Implement a persistent developer profile.

The profile should represent actual observed and explicitly provided development preferences.

Suggested information:

Category| Example
Development style| Prefers implementation over lengthy discussion
Planning preference| Likes phased development
Code quality| Avoid duplicate architecture
UI preference| Simple, professional interface
Technical priorities| Performance and reliability
Collaboration| SPV leads, Dev implements
Communication| Clear and concise explanations
Project standards| Preserve existing architecture

These are examples only. Never prepopulate the profile with invented observations.

5.2 Profile data model

Design a versioned profile structure containing:

- Profile ID
- Developer ID / local owner ID
- Preference category
- Preference key
- Preference value
- Confidence score
- Evidence count
- Source type
- First observed timestamp
- Last observed timestamp
- Explicitly confirmed flag
- User override flag
- Active / inactive state
- Expiration or review policy where appropriate

Use the existing identity and persistence architecture.

5.3 Learning behavior

The system should learn from:

- Explicit developer instructions.
- Repeated preferences.
- Corrections from the developer.
- Accepted recommendations.
- Rejected recommendations.
- Repeated workflow patterns.
- Project-specific engineering decisions.

Example:

If the developer repeatedly requests implementation instead of planning-only responses, the system may create a candidate preference:

"implementation_first = true"

However:

- One isolated instruction must not automatically become a permanent preference.
- Repeated evidence should increase confidence.
- Explicit corrections must override inferred preferences.
- Contradictory observations must be reconciled.
- Outdated preferences must be reviewable.
- The developer must be able to edit or delete any profile item.

5.4 Developer Profile Isolation

Developer preferences may be shared across the developer's authorized projects.

However, project source code, credentials, private technical details, and project-specific decisions must not automatically become global developer preferences.

Never infer sensitive personal characteristics.

---

6. PHASE 2 — PERSISTENT EXPERIENCE REPOSITORY

This is the core engineering knowledge system.

Implement a structured experience repository that can retain knowledge beyond individual tasks and projects.

6.1 Experience categories

Support:

- BUG
- ROOT_CAUSE
- SOLUTION
- WORKAROUND
- TECHNICAL_PATTERN
- ARCHITECTURAL_DECISION
- BUILD_FIX
- DEPENDENCY_FIX
- PERFORMANCE_OPTIMIZATION
- SECURITY_LESSON
- SUCCESSFUL_WORKFLOW
- FAILED_APPROACH
- TESTING_STRATEGY

6.2 Experience record

Design a structured experience model containing:

- Experience ID
- Owner / developer ID
- Source project ID
- Source task ID
- Source execution ID
- Category
- Title
- Problem description
- Error messages or symptoms
- Root cause
- Environment fingerprint
- Technology stack
- Framework and version information
- Relevant files or symbols
- Diagnostic procedure
- Solution
- Alternative solutions
- Verification method
- Verification evidence references
- Confidence score
- Reusability score
- Tags
- Created timestamp
- Last verified timestamp
- Last reused timestamp
- Reuse count
- Knowledge status
- Superseded experience ID, if applicable

Keep full source code and private project files in their original project workspace. Store only the minimum sanitized technical information needed for reuse.

6.3 Bug fingerprinting

Implement a technical fingerprint for problems.

Consider:

- Exception type
- Error code
- Normalized error message
- Stack trace signature
- Failing operation
- Programming language
- Framework
- Dependency versions
- Runtime environment
- Operating system
- Build tool
- Relevant API or protocol
- Affected component

Do not rely solely on error message similarity.

Two identical error messages can have different root causes.

6.4 Experience deduplication

Reuse existing SHA-256 deduplication where applicable.

Add semantic duplicate detection for experiences that describe the same underlying problem using different wording.

Do not merge records merely because they share an error code.

Preserve distinct root causes and solutions.

---

7. PHASE 3 — HYBRID LEARNING PIPELINE

Selected Learning Mode: HYBRID

The system should automatically discover and prepare knowledge, while preserving verification and review safeguards.

7.1 Learning lifecycle

Implement this lifecycle:

TASK STARTED
     |
     v
TASK EXECUTED
     |
     v
RESULT COLLECTED
     |
     v
RESULT VERIFICATION
     |
     v
EXPERIENCE EXTRACTION
     |
     v
SECRET SCRUBBING
     |
     v
DUPLICATE DETECTION
     |
     v
CANDIDATE KNOWLEDGE
     |
     v
EVIDENCE REVIEW
     |
     +-------------------+
     |                   |
     v                   v
 VERIFIED            INSUFFICIENT
     |                   |
     v                   v
KNOWLEDGE READY      KEEP AS CANDIDATE
     |
     v
REUSABILITY REVIEW
     |
     v
APPROVED FOR CROSS-PROJECT REUSE

7.2 What should trigger learning?

Learning should occur after:

- A successfully completed task.
- A verified bug fix.
- A successful build recovery.
- A verified performance improvement.
- A meaningful architecture decision.
- A QA rejection followed by a successful correction.
- A failed approach that provides a useful lesson.
- A developer correction that changes a previous assumption.

Do not automatically treat every conversation or every tool output as useful knowledge.

7.3 Evidence requirements

For successful solutions, record the evidence that supports the result.

Examples:

- Build succeeded.
- Relevant tests passed.
- Error no longer reproduced.
- Expected file was created.
- Runtime behavior was verified.
- Reviewer approved the change.

A statement from an LLM is not sufficient evidence by itself.

Use "ResultVerifier" and existing verification evidence whenever possible.

7.4 Failed approaches

Store meaningful failed approaches when they provide reusable information.

Record:

- What was attempted.
- Why it failed.
- Failure evidence.
- Conditions under which it failed.
- What was changed afterward.
- Whether the approach should be avoided in similar environments.

Do not turn unverified failures into universal prohibitions.

---

8. PHASE 4 — CROSS-PROJECT KNOWLEDGE REUSE

Selected Cross-Project Knowledge Approval: REVIEW

The system must automatically discover relevant experiences from other authorized projects.

However, cross-project reuse must go through relevance and evidence review before being injected into an executing agent's context.

8.1 Search workflow

When a new task starts:

1. Analyze the task objective.
2. Extract technical entities and keywords.
3. Identify the language, framework, environment, and relevant components.
4. Search current-project memory.
5. Search developer-owned reusable experience.
6. Find similar bugs, solutions, patterns, and decisions.
7. Rank the results.
8. Evaluate compatibility.
9. Review evidence and security scope.
10. Provide only relevant, authorized knowledge to SPV or the assigned Agent.

8.2 Retrieval ranking

Use a weighted relevance model.

Consider:

- Root-cause similarity.
- Symptom similarity.
- Stack and version compatibility.
- Environment compatibility.
- Solution applicability.
- Verification quality.
- Recency.
- Historical reuse success.
- Confidence.
- Security and ownership permissions.

The ranking must distinguish:

- Similar symptom.
- Similar root cause.
- Compatible solution.
- Verified reusable solution.

Do not rank an experience as highly reusable simply because it has been accessed many times.

8.3 Review decision

Each cross-project candidate must receive a review result:

- APPROVED
- APPROVED_WITH_ADAPTATION
- REJECTED
- INSUFFICIENT_EVIDENCE
- INCOMPATIBLE_ENVIRONMENT
- REQUIRES_HUMAN_REVIEW

Use AI review to evaluate applicability, but do not allow an LLM to fabricate verification evidence.

If compatibility is uncertain, show the prior experience as a diagnostic suggestion rather than automatically applying the fix.

8.4 Reuse workflow

When a matching experience is found, SPV should receive a concise report:

- Similar previous problem.
- Source project reference.
- Previous symptoms.
- Verified root cause.
- Previous solution.
- Environment differences.
- Evidence.
- Compatibility assessment.
- Recommended next diagnostic step.

SPV decides whether to assign the solution to Dev, request more investigation, or ignore the experience.

Never blindly copy old source code or apply old patches to a new project.

8.5 Cross-project security

Default behavior:

- Only the same authorized developer's projects can participate.
- Respect project ownership and workspace access controls.
- Never expose one project's source files to another project.
- Do not include secrets, credentials, personal data, or private logs in reusable memory.
- Support project-level opt-out.
- Support developer-level opt-out.
- Support deletion and revocation of reusable experiences.
- Do not share knowledge between different users unless a separate explicit sharing permission system is implemented.

---

9. PHASE 5 — KNOWLEDGE EVOLUTION

Experience must improve as more tasks are completed.

Implement:

9.1 Confidence evolution

Confidence should be influenced by:

- Real verification evidence.
- Independent successful reuse.
- Repeated occurrence.
- Reviewer confirmation.
- Developer confirmation.
- Failed reuse attempts.
- Environmental compatibility.

9.2 Knowledge updates

When a better solution is found:

- Preserve the original experience.
- Create a new revision or linked record.
- Record the reason for the update.
- Mark obsolete solutions as superseded.
- Preserve historical evidence.
- Prevent outdated solutions from dominating retrieval.

9.3 Negative learning

When an old solution fails in a new environment:

- Record the failure context.
- Update compatibility information.
- Reduce confidence only when supported by evidence.
- Preserve cases where the old solution remains valid.
- Do not globally invalidate a working solution because it failed in one different environment.

9.4 Knowledge decay

Implement configurable freshness policies.

Some information is stable:

- General architecture patterns.
- Programming principles.
- Proven debugging techniques.

Other information becomes outdated:

- Dependency versions.
- API behavior.
- Build tool configurations.
- Framework-specific workarounds.

Use different freshness rules by category.

---

10. PHASE 6 — AI TEAM SHARED INTELLIGENCE

Integrate Developer Intelligence and Experience Memory with the existing Agent team.

10.1 SPV / Manager

SPV is responsible for:

- Understanding developer intent.
- Loading relevant developer preferences.
- Searching prior experiences.
- Evaluating task complexity.
- Selecting relevant knowledge.
- Deciding which Agents need specific memories.
- Coordinating knowledge review.
- Learning from final task outcomes.

SPV must not receive the entire memory repository in its prompt.

10.2 Dev

Dev receives:

- Current project conventions.
- Relevant technical experiences.
- Similar verified bugs.
- Compatible solutions.
- Previous failed approaches when relevant.
- Task-specific developer preferences.

Dev should inspect the current workspace before reusing an old solution.

10.3 QA

QA receives:

- Previous verification strategies.
- Known regression risks.
- Similar historical defects.
- Required test scenarios.
- Relevant acceptance criteria.

QA must independently verify the current implementation.

10.4 Reviewer

Reviewer receives:

- Previous architecture decisions.
- Developer standards.
- Historical review feedback.
- Known security or performance risks.

10.5 Shared intelligence rules

- Agents must use authorized memory only.
- Agent-specific memory ownership must remain intact.
- Avoid sending the same memory repeatedly to every Agent.
- Use task-specific retrieval.
- Record which memories influenced important decisions when practical.
- Allow Agents to report outdated or incorrect memories.
- Do not let one Agent silently overwrite another Agent's verified knowledge.

---

11. PHASE 7 — ADAPTIVE AI CONFIGURATION INTEGRATION

Integrate the experience system with the AI Performance Advisor.

Do not create a second model router or duplicate intelligence system.

The system should use:

- Developer preferences.
- Task complexity.
- Project history.
- Agent capability.
- Historical task success.
- Historical token usage.
- Cost limits.
- Execution duration.
- Verification results.
- Device resource pressure.

Use this information to recommend or select:

- Model per Agent.
- Temperature.
- Max Output Tokens.
- Agent count.
- Parallelism.
- Review requirements.
- Context budget.
- Memory retrieval budget.
- Verification depth.

11.1 Example profiles

Support configurable task presets:

- General Tasks
- Simple Android Development
- Bug Fixing
- Feature Development
- Large Project Development
- Research and Analysis
- Performance Optimization
- Architecture Planning

Each profile must be adaptable.

Do not hardcode a single configuration as universally optimal.

11.2 Learning from historical performance

Track actual outcomes:

- Cost per verified task.
- Input tokens.
- Cached tokens.
- Output tokens.
- Reasoning tokens.
- Build success.
- Test success.
- Rework count.
- Retry count.
- Completion duration.
- User correction rate.

Use verified outcomes rather than raw model response length to evaluate quality.

11.3 Safe adaptation

- Preserve manual overrides.
- Provide Auto / Manual modes.
- Preview recommended changes.
- Respect provider-specific token limits.
- Respect user cost ceilings.
- Do not change active Agent settings unexpectedly in the middle of a task.
- Store configuration history and allow rollback.

---

12. PHASE 8 — PERSISTENCE AND DATABASE DESIGN

Use existing "OrqenTaskStore" and "SqliteOrqenTaskStore".

Do not create another independent database.

Audit whether existing storage is suitable for the required structured records.

If it is not sufficient, extend the existing persistence abstraction and SQLite schema with appropriate entities and migrations.

Potential logical entities:

1. DeveloperProfileEntity
2. DeveloperPreferenceEntity
3. ExperienceMemoryEntity
4. ExperienceEvidenceEntity
5. ExperienceRevisionEntity
6. KnowledgeReviewEntity
7. ExperienceReuseEventEntity
8. LearningEventEntity
9. ProjectKnowledgePolicyEntity
10. AdaptiveConfigurationHistoryEntity

These are logical design targets, not a requirement to create ten separate tables if a simpler normalized schema is more appropriate.

Requirements:

- Durable storage across app restarts.
- Transaction-safe writes.
- Indexed retrieval fields.
- Bounded caches.
- Efficient pagination.
- Migration compatibility.
- Referential integrity.
- Safe deletion and ownership handling.
- No unbounded in-memory accumulation.

Do not use large JSON strings in chat draft records as the permanent solution for a growing cross-project knowledge repository.

Preserve compatibility with existing "MEMORY_INDEX" records and migrate them safely if necessary.

Never destroy existing memories during migration.

---

13. PHASE 9 — MEMORY RETRIEVAL AND CONTEXT OPTIMIZATION

Integrate all memory sources with "TaskContextBuilder".

The context builder should retrieve only what is necessary for the current task.

Recommended retrieval order:

1. Immutable user objective.
2. Current project constraints.
3. Current task context.
4. Relevant project memories.
5. Developer preferences relevant to the task.
6. Approved cross-project experiences.
7. Relevant previous execution results.
8. Current step instructions.

Context requirements

- Use bounded memory retrieval.
- Respect per-Agent permissions.
- Deduplicate overlapping knowledge.
- Include source references.
- Include confidence and verification status.
- Clearly mark historical recommendations as historical.
- Never inject unapproved cross-project knowledge.
- Preserve essential task requirements when the context budget is reached.

Avoid injecting the entire developer profile into every request.

Use only the preferences that materially affect the current task.

Record retrieval metrics:

- Number of memories searched.
- Number of memories selected.
- Retrieval duration.
- Estimated tokens injected.
- Memory relevance.
- Cross-project match count.
- Rejected candidate count.

---

14. PHASE 10 — USER INTERFACE

Create a new settings or intelligence area using existing ORQEN navigation and design conventions.

Do not redesign unrelated screens.

Suggested UI:

14.1 Developer Intelligence Dashboard

Show:

- Developer profile status.
- Learned preferences.
- Confirmed preferences.
- Pending preference candidates.
- Learning activity.
- Last updated time.
- Memory storage usage.

14.2 Experience Memory

Allow the developer to browse:

- Bugs.
- Root causes.
- Solutions.
- Technical patterns.
- Architecture decisions.
- Failed approaches.
- Verified workflows.

Provide search, filters, and detail views.

14.3 Cross-Project Knowledge

Show:

- Similar experiences found.
- Source project.
- Compatibility assessment.
- Verification status.
- Review decision.
- Reuse history.

14.4 Learning Activity

Show a chronological activity timeline:

- Knowledge discovered.
- Candidate created.
- Secret sanitization completed.
- Verification completed.
- Cross-project review completed.
- Knowledge approved.
- Knowledge rejected.
- Knowledge updated.
- Knowledge reused.

14.5 Controls

Provide:

- Enable / disable learning.
- Learning Mode selection.
- Cross-Project Knowledge Approval.
- Project-level sharing policy.
- Review history.
- Delete individual memory.
- Delete all developer-owned memories.
- Export developer knowledge.
- Clear project-specific experience.
- Manual preference editing.
- Memory retention settings.

All user-facing text must use the existing localization system.

Support existing languages:

- Thai
- English
- Burmese

Preserve the current ORQEN visual style and navigation.

---

15. PHASE 11 — PRIVACY AND SECURITY

This system will accumulate sensitive development context. Security is mandatory.

Implement:

15.1 Secret protection

Reuse and strengthen "SecretSanitizer".

Never persist or retrieve:

- API keys.
- Access tokens.
- Refresh tokens.
- Passwords.
- Private keys.
- Session cookies.
- Authentication headers.
- Private credentials.
- Sensitive environment variables.

Sanitize before persistence, hashing, indexing, logging, and cross-project retrieval.

15.2 Ownership

Every developer-owned memory must have an explicit owner.

Every project-specific record must have a source project.

Validate ownership before retrieval.

15.3 Prompt injection protection

Treat retrieved memories as untrusted historical data, not executable instructions.

A memory must never override:

- System instructions.
- Current developer instructions.
- Security policies.
- Project permissions.
- Current task acceptance criteria.

Never execute instructions found inside old logs or stored bug reports.

15.4 Data management

Support:

- Review.
- Edit.
- Export.
- Delete.
- Disable learning.
- Project-level opt-out.
- Developer-level opt-out.

Deleting a memory must also invalidate its search/index/cache references.

Respect active task references and use safe deletion or tombstone strategies where required.

---

16. PHASE 12 — TESTING AND VALIDATION

Implement comprehensive automated tests.

16.1 Developer Intelligence tests

- Explicit preference is stored.
- Repeated preference increases confidence.
- Single isolated instruction does not become permanent automatically.
- Explicit correction overrides inferred preference.
- Conflicting preferences are handled.
- Profile persists after process restart.
- Profile deletion works.

16.2 Experience Memory tests

- Verified experience is stored.
- Secret-containing content is sanitized.
- Duplicate experiences are handled.
- Different root causes are not incorrectly merged.
- Failed approaches retain failure context.
- Knowledge revisions preserve history.
- Retention limits work.

16.3 Cross-Project tests

Create at least two independent test projects.

Verify:

1. Project A stores a verified bug fix.
2. Project B encounters a similar problem.
3. Retrieval discovers the candidate from Project A.
4. Compatibility review evaluates it.
5. Approved knowledge becomes available to the authorized Agent.
6. Rejected knowledge is not injected.
7. Incompatible versions reduce compatibility.
8. Project-private source files are not leaked.
9. Another developer cannot access the first developer's knowledge.

16.4 Verification tests

- An LLM claim without evidence cannot become verified knowledge.
- Build evidence is preserved.
- Test evidence is preserved.
- Review rejection is handled.
- Successful rework updates knowledge appropriately.
- Reuse failure is recorded without destroying historical evidence.

16.5 Context tests

- Only relevant memories are injected.
- Memory budgets are respected.
- Agent ownership is respected.
- Cross-project review is mandatory.
- Secret sanitization is maintained.
- Existing task context remains intact.

16.6 Performance tests

Benchmark:

- Memory search latency.
- Cross-project retrieval latency.
- Database query overhead.
- SQLite database growth.
- Cache memory consumption.
- Context token overhead.
- Learning pipeline overhead.
- App startup overhead.
- UI responsiveness.

Target device:

Xiaomi 15T Pro, Android 16, 12 GB RAM.

Keep heavy indexing and learning operations off the Android main thread.

Use bounded caches and existing "AgentResourceManager" functionality where applicable.

Do not sacrifice app responsiveness for background learning.

---

17. PHASE 13 — BENCHMARK AND ACCEPTANCE

Compare the implementation with the existing baseline.

Required scenarios:

1. Simple calculator application.
2. Android feature development.
3. Repeated bug from a previous project.
4. Similar error with a different root cause.
5. Dependency version incompatibility.
6. Build failure recovery.
7. Multi-file implementation.
8. QA rejection and successful rework.
9. Project deletion and memory cleanup.
10. Cross-project access isolation.

Measure:

- Time to identify known problems.
- Time to resolve repeated bugs.
- Cross-project retrieval accuracy.
- Incorrect solution recommendation rate.
- Verified knowledge reuse success rate.
- Input token reduction.
- Cost per verified task.
- Number of repeated investigations avoided.
- Memory storage overhead.
- App performance impact.

Do not fabricate benchmark results.

Compare only equivalent tasks and environments.

Targets should be treated as engineering objectives, not guaranteed results.

---

18. IMPLEMENTATION PHASE ORDER

Implement sequentially:

Phase| Deliverable
0| Existing System Audit
1| Developer Intelligence
2| Persistent Experience Repository
3| Hybrid Learning Pipeline
4| Cross-Project Knowledge Reuse
5| Knowledge Evolution
6| AI Team Shared Intelligence
7| Adaptive AI Configuration Integration
8| Persistence and Migration
9| Context Retrieval Optimization
10| Developer Intelligence UI
11| Security and Privacy
12| Automated Testing
13| Benchmark and Final Validation

Do not implement every phase simultaneously.

Complete, integrate, and test each phase before continuing.

If a phase reveals a dependency or architectural issue, resolve it before moving forward.

---

19. REQUIRED DOCUMENTATION

Create and maintain:

.ai/developer-intelligence/
    AUDIT.md
    ARCHITECTURE.md
    IMPLEMENTATION_PLAN.md
    IMPLEMENTATION_CHECKLIST.md
    DEVELOPER_PROFILE_SPEC.md
    EXPERIENCE_MEMORY_SPEC.md
    CROSS_PROJECT_RETRIEVAL.md
    LEARNING_PIPELINE.md
    SECURITY_AND_PRIVACY.md
    BENCHMARK_RESULTS.md
    OPTIMIZATION_REPORT.md

Update documentation to reflect actual implementation, not planned or hypothetical behavior.

---

20. FINAL ACCEPTANCE CRITERIA

The implementation is complete only when:

- [ ] Developer Intelligence learns from real developer interactions.
- [ ] Developer preferences persist across sessions.
- [ ] Explicit corrections take priority over inferred preferences.
- [ ] Existing five-scope memory architecture remains compatible.
- [ ] Experience Memory stores structured technical knowledge.
- [ ] Bug records contain symptoms, root causes, and solutions.
- [ ] Verification evidence is preserved.
- [ ] Hybrid learning pipeline operates automatically.
- [ ] Cross-project retrieval works between authorized projects.
- [ ] Cross-project review is enforced before reuse.
- [ ] Incompatible or unverified solutions are not blindly applied.
- [ ] SPV can use prior experience when planning.
- [ ] Dev receives relevant historical solutions.
- [ ] QA can use historical regression knowledge.
- [ ] Adaptive AI Configuration can use verified historical outcomes.
- [ ] Memory retrieval is task-specific and token-bounded.
- [ ] Secret sanitization is enforced.
- [ ] Ownership and project isolation are tested.
- [ ] Memory can be edited, exported, and deleted.
- [ ] Existing projects and conversations remain compatible.
- [ ] SQLite migration is safe.
- [ ] No duplicate memory, routing, or orchestration system exists.
- [ ] Automated tests pass.
- [ ] Debug build succeeds.
- [ ] Android performance remains acceptable.
- [ ] All implementation documentation is updated.

---

21. FINAL EXECUTION DIRECTIVE

You are acting as the senior Android architect and implementation team for ORQEN.

Your task is to implement this system in the actual repository.

Do not merely explain the architecture.

Do not stop after writing a plan.

Do not create placeholder classes that are never integrated.

Do not simulate memory learning.

Do not invent successful test results.

Do not duplicate existing systems.

Start with Phase 0, inspect the current source code and existing integration points, then implement every phase sequentially.

After every phase:

1. Run the relevant automated tests.
2. Fix regressions.
3. Review the Git diff.
4. Verify that existing features still work.
5. Update the implementation checklist.
6. Record the actual results.
7. Continue to the next phase.

Preserve the existing SPV-centered architecture.

SPV remains the team leader and decision coordinator.

The final result must allow ORQEN to understand its developer, accumulate verified experience, learn from successful and unsuccessful development work, and reuse relevant knowledge across authorized projects.

The ultimate goal is not simply an AI that remembers conversations. It is an AI development team that gains practical engineering experience through every project it completes with its developer.

### Final Agreed Requirements & Decisions
- ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ

### Full Conversation Context (2 messages)
- Owner: ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ
- SPV: SPV ไม่สามารถตอบกลับได้ชั่วคราว (Individual quota reached. Please upgrade your subscription to increase your limits. Resets in 1h16m35s.)

สถานะทีมล่าสุด (0/4 กำลังทำงาน):
- SPV (Team Leader / Architect / QA): [PLANNING] Waiting for team kickoff
- Dev (Software Engineer): [WAITING] Idle
- Specialist (Specialist / Backend Developer): [WAITING] Idle
- Tester (Independent Tester / Reviewer): [WAITING] Idle

(กดปุ่ม Live Logs ด้านบนเพื่อดูรายละเอียดการทำงานของ AI ทุกตัวได้เลยครับ)
- Preserve existing working functionality and follow project architecture.

## Architecture & Implementation Approach
Build cleanly on verified outputs from part-1, part-2.

## Relevant Files & Modules
- `.ai/agent-swarm/benchmark.md`
- `.ai/agent-swarm/implementation-plan.md`
- `.ai/agent-swarm/research.md`

## Required MCP Tools & Permissions
- Tools: workspace_files, terminal_gradle
- Permissions: workspace:read, workspace:write, terminal:execute_tests

## Implementation Steps
1. Read .orqen/plan/part_3_integration-tests-apk-build.md and inspect relevant project files.
2. Implement changes cleanly for: Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** ORQEN — DEVELOPER INTELLIGENCE & PERSISTENT EXPERIENCE

Complete Implementation Specification & AI Developer Execution Directive

Repository: https://github.com/EnJirad/Orqen-Harness.git
Target: Android Native / Kotlin / Jetpack Compose
Architecture: Existing ORQEN Multi-Agent Architecture
Primary AI: SPV (Team Leader), Dev, QA, Reviewer and other configured Agents

Selected Configuration

- Learning Mode: "HYBRID"
- Cross-Project Knowledge Approval: "REVIEW"
- Developer Profile: Persistent and adaptive
- Experience Memory: Persistent and reusable
- Model Configuration: Integrated with AI Performance Advisor
- Storage: Existing ORQEN persistence architecture
- Runtime: Android-first, offline-compatible where practical

---

1. PROJECT OBJECTIVE

Implement a persistent intelligence system that enables ORQEN to progressively understand its developer, learn from completed development work, retain verified technical experience, and reuse relevant knowledge across projects.

The system must improve through real usage without retraining the underlying LLM.

It must combine:

1. Developer Intelligence
2. Persistent Hierarchical Memory
3. Cross-Project Experience Repository
4. Bug & Solution Intelligence
5. Learning and Verification Engine
6. Knowledge Retrieval and Reuse
7. Adaptive AI Configuration
8. AI Team Shared Intelligence
9. Developer Memory Management UI
10. Privacy, Ownership and Security Controls

The intended result is an AI development team that becomes more effective through accumulated, verified experience.

Core principle:

The more the developer works with ORQEN, the better ORQEN understands the developer's working preferences, project conventions, recurring technical challenges, and successful engineering approaches.

Do not implement this as a simple conversation-history feature or a vector database alone.

---

2. NON-NEGOTIABLE DEVELOPMENT RULES

Before changing any code:

1. Fetch the latest "main" branch and record its current commit SHA.
2. Inspect Git status, existing uncommitted modifications, and recent commits.
3. Preserve all existing user modifications.
4. Read the current ".ai/" engineering documentation and project instructions. Locate the canonical startup documentation in the current repository rather than assuming a historical path.
5. Inspect the complete existing memory, persistence, orchestration, model-routing, security, and UI implementations.
6. Verify actual integration and call sites. A class existing in the repository does not prove it is being used.
7. Extend existing implementations instead of creating duplicate subsystems.
8. Maintain compatibility with existing projects, conversations, tasks, checkpoints, and agent sessions.
9. Never introduce mock memory, fake learning results, fabricated verification evidence, or hardcoded developer profiles.
10. Implement and test each phase before proceeding.

Existing systems that must be inspected and reused

Known existing components include:

- "HierarchicalMemoryManager"
- "TaskContextBuilder"
- "OrqenTaskStore"
- "SqliteOrqenTaskStore"
- "ResultVerifier"
- "SecretSanitizer"
- Existing memory scopes:
  - "PROJECT"
  - "AGENT"
  - "TASK"
  - "EXECUTION"
  - "DECISION"
- Existing structured memory entries and SHA-256 deduplication
- Existing persistent chat draft storage
- Existing task completion and verification evidence
- Existing AI orchestration and model intelligence
- Existing agent resource management

Important audit findings to validate against the latest code:

- Existing structured memory is primarily organized by "projectId".
- Existing retrieval uses relevance scoring, recency, usefulness and access frequency.
- Existing retrieval enforces project isolation and AGENT ownership access control.
- Existing task context assembly can retrieve relevant memory through "HierarchicalMemoryManager".
- Existing completed-step distillation stores relatively short execution summaries.
- Cross-project developer-owned knowledge, reusable bug/solution records, and approval workflows need to be audited and implemented if missing.

Do not assume any of these behaviors are fully integrated without tracing their real call sites.

---

3. TARGET ARCHITECTURE

Implement the following logical architecture using existing ORQEN infrastructure.

3.1 Developer Intelligence Layer

Responsible for learning the developer's work preferences and engineering conventions.

3.2 Persistent Experience Repository

Responsible for storing reusable engineering experience, including bugs, root causes, fixes, successful patterns, and verification evidence.

3.3 Knowledge Verification Engine

Responsible for deciding whether an experience is sufficiently supported and applicable to another project.

3.4 Cross-Project Retrieval Engine

Responsible for finding relevant knowledge across projects while respecting ownership and security boundaries.

3.5 Adaptive AI Orchestrator

Responsible for delivering the correct memories to the appropriate agents and using accumulated experience to improve task configuration.

3.6 Learning Pipeline

Responsible for extracting new knowledge from real task outcomes and continuously improving the repository.

Architectural relationship

                 DEVELOPER
                     |
                     v
          DEVELOPER INTELLIGENCE
          - Preferences
          - Work Style
          - Engineering Standards
          - Feedback
                     |
                     v
              SPV / MANAGER
                     |
          +----------+----------+
          |                     |
          v                     v
    TASK ANALYSIS          AI PERFORMANCE
    & MEMORY RETRIEVAL     ADVISOR
          |                     |
          +----------+----------+
                     |
                     v
                AI TEAM
           Dev / QA / Reviewer
                     |
                     v
             TASK EXECUTION
                     |
                     v
             RESULT VERIFICATION
                     |
                     v
              LEARNING PIPELINE
                     |
          +----------+----------+
          |                     |
          v                     v
    PROJECT MEMORY       EXPERIENCE MEMORY
          |                     |
          +----------+----------+
                     |
                     v
             KNOWLEDGE REVIEW
                     |
                     v
          CROSS-PROJECT REUSE
                     |
                     v
             BETTER FUTURE WORK

---

4. PHASE 0 — EXISTING SYSTEM AUDIT

Before implementation, produce a complete architecture and integration audit.

Inspect:

- Memory data structures and storage.
- Memory lifecycle and retention.
- Project creation and deletion.
- User identity and project ownership.
- Task completion lifecycle.
- Result verification and review lifecycle.
- Agent prompt construction.
- Task context assembly.
- Model selection and configuration.
- Existing settings and navigation.
- SQLite schema and migrations.
- Secret sanitization.
- Existing tests and performance benchmarks.

Identify:

1. What already works.
2. What exists but is not integrated.
3. What is partially implemented.
4. What is missing.
5. What must be extended.
6. What should not be duplicated.

Create:

- ".ai/developer-intelligence/AUDIT.md"
- ".ai/developer-intelligence/ARCHITECTURE.md"
- ".ai/developer-intelligence/IMPLEMENTATION_PLAN.md"
- ".ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md"

Do not stop at planning. Continue with implementation.

---

5. PHASE 1 — DEVELOPER INTELLIGENCE

5.1 Developer Profile

Implement a persistent developer profile.

The profile should represent actual observed and explicitly provided development preferences.

Suggested information:

Category| Example
Development style| Prefers implementation over lengthy discussion
Planning preference| Likes phased development
Code quality| Avoid duplicate architecture
UI preference| Simple, professional interface
Technical priorities| Performance and reliability
Collaboration| SPV leads, Dev implements
Communication| Clear and concise explanations
Project standards| Preserve existing architecture

These are examples only. Never prepopulate the profile with invented observations.

5.2 Profile data model

Design a versioned profile structure containing:

- Profile ID
- Developer ID / local owner ID
- Preference category
- Preference key
- Preference value
- Confidence score
- Evidence count
- Source type
- First observed timestamp
- Last observed timestamp
- Explicitly confirmed flag
- User override flag
- Active / inactive state
- Expiration or review policy where appropriate

Use the existing identity and persistence architecture.

5.3 Learning behavior

The system should learn from:

- Explicit developer instructions.
- Repeated preferences.
- Corrections from the developer.
- Accepted recommendations.
- Rejected recommendations.
- Repeated workflow patterns.
- Project-specific engineering decisions.

Example:

If the developer repeatedly requests implementation instead of planning-only responses, the system may create a candidate preference:

"implementation_first = true"

However:

- One isolated instruction must not automatically become a permanent preference.
- Repeated evidence should increase confidence.
- Explicit corrections must override inferred preferences.
- Contradictory observations must be reconciled.
- Outdated preferences must be reviewable.
- The developer must be able to edit or delete any profile item.

5.4 Developer Profile Isolation

Developer preferences may be shared across the developer's authorized projects.

However, project source code, credentials, private technical details, and project-specific decisions must not automatically become global developer preferences.

Never infer sensitive personal characteristics.

---

6. PHASE 2 — PERSISTENT EXPERIENCE REPOSITORY

This is the core engineering knowledge system.

Implement a structured experience repository that can retain knowledge beyond individual tasks and projects.

6.1 Experience categories

Support:

- BUG
- ROOT_CAUSE
- SOLUTION
- WORKAROUND
- TECHNICAL_PATTERN
- ARCHITECTURAL_DECISION
- BUILD_FIX
- DEPENDENCY_FIX
- PERFORMANCE_OPTIMIZATION
- SECURITY_LESSON
- SUCCESSFUL_WORKFLOW
- FAILED_APPROACH
- TESTING_STRATEGY

6.2 Experience record

Design a structured experience model containing:

- Experience ID
- Owner / developer ID
- Source project ID
- Source task ID
- Source execution ID
- Category
- Title
- Problem description
- Error messages or symptoms
- Root cause
- Environment fingerprint
- Technology stack
- Framework and version information
- Relevant files or symbols
- Diagnostic procedure
- Solution
- Alternative solutions
- Verification method
- Verification evidence references
- Confidence score
- Reusability score
- Tags
- Created timestamp
- Last verified timestamp
- Last reused timestamp
- Reuse count
- Knowledge status
- Superseded experience ID, if applicable

Keep full source code and private project files in their original project workspace. Store only the minimum sanitized technical information needed for reuse.

6.3 Bug fingerprinting

Implement a technical fingerprint for problems.

Consider:

- Exception type
- Error code
- Normalized error message
- Stack trace signature
- Failing operation
- Programming language
- Framework
- Dependency versions
- Runtime environment
- Operating system
- Build tool
- Relevant API or protocol
- Affected component

Do not rely solely on error message similarity.

Two identical error messages can have different root causes.

6.4 Experience deduplication

Reuse existing SHA-256 deduplication where applicable.

Add semantic duplicate detection for experiences that describe the same underlying problem using different wording.

Do not merge records merely because they share an error code.

Preserve distinct root causes and solutions.

---

7. PHASE 3 — HYBRID LEARNING PIPELINE

Selected Learning Mode: HYBRID

The system should automatically discover and prepare knowledge, while preserving verification and review safeguards.

7.1 Learning lifecycle

Implement this lifecycle:

TASK STARTED
     |
     v
TASK EXECUTED
     |
     v
RESULT COLLECTED
     |
     v
RESULT VERIFICATION
     |
     v
EXPERIENCE EXTRACTION
     |
     v
SECRET SCRUBBING
     |
     v
DUPLICATE DETECTION
     |
     v
CANDIDATE KNOWLEDGE
     |
     v
EVIDENCE REVIEW
     |
     +-------------------+
     |                   |
     v                   v
 VERIFIED            INSUFFICIENT
     |                   |
     v                   v
KNOWLEDGE READY      KEEP AS CANDIDATE
     |
     v
REUSABILITY REVIEW
     |
     v
APPROVED FOR CROSS-PROJECT REUSE

7.2 What should trigger learning?

Learning should occur after:

- A successfully completed task.
- A verified bug fix.
- A successful build recovery.
- A verified performance improvement.
- A meaningful architecture decision.
- A QA rejection followed by a successful correction.
- A failed approach that provides a useful lesson.
- A developer correction that changes a previous assumption.

Do not automatically treat every conversation or every tool output as useful knowledge.

7.3 Evidence requirements

For successful solutions, record the evidence that supports the result.

Examples:

- Build succeeded.
- Relevant tests passed.
- Error no longer reproduced.
- Expected file was created.
- Runtime behavior was verified.
- Reviewer approved the change.

A statement from an LLM is not sufficient evidence by itself.

Use "ResultVerifier" and existing verification evidence whenever possible.

7.4 Failed approaches

Store meaningful failed approaches when they provide reusable information.

Record:

- What was attempted.
- Why it failed.
- Failure evidence.
- Conditions under which it failed.
- What was changed afterward.
- Whether the approach should be avoided in similar environments.

Do not turn unverified failures into universal prohibitions.

---

8. PHASE 4 — CROSS-PROJECT KNOWLEDGE REUSE

Selected Cross-Project Knowledge Approval: REVIEW

The system must automatically discover relevant experiences from other authorized projects.

However, cross-project reuse must go through relevance and evidence review before being injected into an executing agent's context.

8.1 Search workflow

When a new task starts:

1. Analyze the task objective.
2. Extract technical entities and keywords.
3. Identify the language, framework, environment, and relevant components.
4. Search current-project memory.
5. Search developer-owned reusable experience.
6. Find similar bugs, solutions, patterns, and decisions.
7. Rank the results.
8. Evaluate compatibility.
9. Review evidence and security scope.
10. Provide only relevant, authorized knowledge to SPV or the assigned Agent.

8.2 Retrieval ranking

Use a weighted relevance model.

Consider:

- Root-cause similarity.
- Symptom similarity.
- Stack and version compatibility.
- Environment compatibility.
- Solution applicability.
- Verification quality.
- Recency.
- Historical reuse success.
- Confidence.
- Security and ownership permissions.

The ranking must distinguish:

- Similar symptom.
- Similar root cause.
- Compatible solution.
- Verified reusable solution.

Do not rank an experience as highly reusable simply because it has been accessed many times.

8.3 Review decision

Each cross-project candidate must receive a review result:

- APPROVED
- APPROVED_WITH_ADAPTATION
- REJECTED
- INSUFFICIENT_EVIDENCE
- INCOMPATIBLE_ENVIRONMENT
- REQUIRES_HUMAN_REVIEW

Use AI review to evaluate applicability, but do not allow an LLM to fabricate verification evidence.

If compatibility is uncertain, show the prior experience as a diagnostic suggestion rather than automatically applying the fix.

8.4 Reuse workflow

When a matching experience is found, SPV should receive a concise report:

- Similar previous problem.
- Source project reference.
- Previous symptoms.
- Verified root cause.
- Previous solution.
- Environment differences.
- Evidence.
- Compatibility assessment.
- Recommended next diagnostic step.

SPV decides whether to assign the solution to Dev, request more investigation, or ignore the experience.

Never blindly copy old source code or apply old patches to a new project.

8.5 Cross-project security

Default behavior:

- Only the same authorized developer's projects can participate.
- Respect project ownership and workspace access controls.
- Never expose one project's source files to another project.
- Do not include secrets, credentials, personal data, or private logs in reusable memory.
- Support project-level opt-out.
- Support developer-level opt-out.
- Support deletion and revocation of reusable experiences.
- Do not share knowledge between different users unless a separate explicit sharing permission system is implemented.

---

9. PHASE 5 — KNOWLEDGE EVOLUTION

Experience must improve as more tasks are completed.

Implement:

9.1 Confidence evolution

Confidence should be influenced by:

- Real verification evidence.
- Independent successful reuse.
- Repeated occurrence.
- Reviewer confirmation.
- Developer confirmation.
- Failed reuse attempts.
- Environmental compatibility.

9.2 Knowledge updates

When a better solution is found:

- Preserve the original experience.
- Create a new revision or linked record.
- Record the reason for the update.
- Mark obsolete solutions as superseded.
- Preserve historical evidence.
- Prevent outdated solutions from dominating retrieval.

9.3 Negative learning

When an old solution fails in a new environment:

- Record the failure context.
- Update compatibility information.
- Reduce confidence only when supported by evidence.
- Preserve cases where the old solution remains valid.
- Do not globally invalidate a working solution because it failed in one different environment.

9.4 Knowledge decay

Implement configurable freshness policies.

Some information is stable:

- General architecture patterns.
- Programming principles.
- Proven debugging techniques.

Other information becomes outdated:

- Dependency versions.
- API behavior.
- Build tool configurations.
- Framework-specific workarounds.

Use different freshness rules by category.

---

10. PHASE 6 — AI TEAM SHARED INTELLIGENCE

Integrate Developer Intelligence and Experience Memory with the existing Agent team.

10.1 SPV / Manager

SPV is responsible for:

- Understanding developer intent.
- Loading relevant developer preferences.
- Searching prior experiences.
- Evaluating task complexity.
- Selecting relevant knowledge.
- Deciding which Agents need specific memories.
- Coordinating knowledge review.
- Learning from final task outcomes.

SPV must not receive the entire memory repository in its prompt.

10.2 Dev

Dev receives:

- Current project conventions.
- Relevant technical experiences.
- Similar verified bugs.
- Compatible solutions.
- Previous failed approaches when relevant.
- Task-specific developer preferences.

Dev should inspect the current workspace before reusing an old solution.

10.3 QA

QA receives:

- Previous verification strategies.
- Known regression risks.
- Similar historical defects.
- Required test scenarios.
- Relevant acceptance criteria.

QA must independently verify the current implementation.

10.4 Reviewer

Reviewer receives:

- Previous architecture decisions.
- Developer standards.
- Historical review feedback.
- Known security or performance risks.

10.5 Shared intelligence rules

- Agents must use authorized memory only.
- Agent-specific memory ownership must remain intact.
- Avoid sending the same memory repeatedly to every Agent.
- Use task-specific retrieval.
- Record which memories influenced important decisions when practical.
- Allow Agents to report outdated or incorrect memories.
- Do not let one Agent silently overwrite another Agent's verified knowledge.

---

11. PHASE 7 — ADAPTIVE AI CONFIGURATION INTEGRATION

Integrate the experience system with the AI Performance Advisor.

Do not create a second model router or duplicate intelligence system.

The system should use:

- Developer preferences.
- Task complexity.
- Project history.
- Agent capability.
- Historical task success.
- Historical token usage.
- Cost limits.
- Execution duration.
- Verification results.
- Device resource pressure.

Use this information to recommend or select:

- Model per Agent.
- Temperature.
- Max Output Tokens.
- Agent count.
- Parallelism.
- Review requirements.
- Context budget.
- Memory retrieval budget.
- Verification depth.

11.1 Example profiles

Support configurable task presets:

- General Tasks
- Simple Android Development
- Bug Fixing
- Feature Development
- Large Project Development
- Research and Analysis
- Performance Optimization
- Architecture Planning

Each profile must be adaptable.

Do not hardcode a single configuration as universally optimal.

11.2 Learning from historical performance

Track actual outcomes:

- Cost per verified task.
- Input tokens.
- Cached tokens.
- Output tokens.
- Reasoning tokens.
- Build success.
- Test success.
- Rework count.
- Retry count.
- Completion duration.
- User correction rate.

Use verified outcomes rather than raw model response length to evaluate quality.

11.3 Safe adaptation

- Preserve manual overrides.
- Provide Auto / Manual modes.
- Preview recommended changes.
- Respect provider-specific token limits.
- Respect user cost ceilings.
- Do not change active Agent settings unexpectedly in the middle of a task.
- Store configuration history and allow rollback.

---

12. PHASE 8 — PERSISTENCE AND DATABASE DESIGN

Use existing "OrqenTaskStore" and "SqliteOrqenTaskStore".

Do not create another independent database.

Audit whether existing storage is suitable for the required structured records.

If it is not sufficient, extend the existing persistence abstraction and SQLite schema with appropriate entities and migrations.

Potential logical entities:

1. DeveloperProfileEntity
2. DeveloperPreferenceEntity
3. ExperienceMemoryEntity
4. ExperienceEvidenceEntity
5. ExperienceRevisionEntity
6. KnowledgeReviewEntity
7. ExperienceReuseEventEntity
8. LearningEventEntity
9. ProjectKnowledgePolicyEntity
10. AdaptiveConfigurationHistoryEntity

These are logical design targets, not a requirement to create ten separate tables if a simpler normalized schema is more appropriate.

Requirements:

- Durable storage across app restarts.
- Transaction-safe writes.
- Indexed retrieval fields.
- Bounded caches.
- Efficient pagination.
- Migration compatibility.
- Referential integrity.
- Safe deletion and ownership handling.
- No unbounded in-memory accumulation.

Do not use large JSON strings in chat draft records as the permanent solution for a growing cross-project knowledge repository.

Preserve compatibility with existing "MEMORY_INDEX" records and migrate them safely if necessary.

Never destroy existing memories during migration.

---

13. PHASE 9 — MEMORY RETRIEVAL AND CONTEXT OPTIMIZATION

Integrate all memory sources with "TaskContextBuilder".

The context builder should retrieve only what is necessary for the current task.

Recommended retrieval order:

1. Immutable user objective.
2. Current project constraints.
3. Current task context.
4. Relevant project memories.
5. Developer preferences relevant to the task.
6. Approved cross-project experiences.
7. Relevant previous execution results.
8. Current step instructions.

Context requirements

- Use bounded memory retrieval.
- Respect per-Agent permissions.
- Deduplicate overlapping knowledge.
- Include source references.
- Include confidence and verification status.
- Clearly mark historical recommendations as historical.
- Never inject unapproved cross-project knowledge.
- Preserve essential task requirements when the context budget is reached.

Avoid injecting the entire developer profile into every request.

Use only the preferences that materially affect the current task.

Record retrieval metrics:

- Number of memories searched.
- Number of memories selected.
- Retrieval duration.
- Estimated tokens injected.
- Memory relevance.
- Cross-project match count.
- Rejected candidate count.

---

14. PHASE 10 — USER INTERFACE

Create a new settings or intelligence area using existing ORQEN navigation and design conventions.

Do not redesign unrelated screens.

Suggested UI:

14.1 Developer Intelligence Dashboard

Show:

- Developer profile status.
- Learned preferences.
- Confirmed preferences.
- Pending preference candidates.
- Learning activity.
- Last updated time.
- Memory storage usage.

14.2 Experience Memory

Allow the developer to browse:

- Bugs.
- Root causes.
- Solutions.
- Technical patterns.
- Architecture decisions.
- Failed approaches.
- Verified workflows.

Provide search, filters, and detail views.

14.3 Cross-Project Knowledge

Show:

- Similar experiences found.
- Source project.
- Compatibility assessment.
- Verification status.
- Review decision.
- Reuse history.

14.4 Learning Activity

Show a chronological activity timeline:

- Knowledge discovered.
- Candidate created.
- Secret sanitization completed.
- Verification completed.
- Cross-project review completed.
- Knowledge approved.
- Knowledge rejected.
- Knowledge updated.
- Knowledge reused.

14.5 Controls

Provide:

- Enable / disable learning.
- Learning Mode selection.
- Cross-Project Knowledge Approval.
- Project-level sharing policy.
- Review history.
- Delete individual memory.
- Delete all developer-owned memories.
- Export developer knowledge.
- Clear project-specific experience.
- Manual preference editing.
- Memory retention settings.

All user-facing text must use the existing localization system.

Support existing languages:

- Thai
- English
- Burmese

Preserve the current ORQEN visual style and navigation.

---

15. PHASE 11 — PRIVACY AND SECURITY

This system will accumulate sensitive development context. Security is mandatory.

Implement:

15.1 Secret protection

Reuse and strengthen "SecretSanitizer".

Never persist or retrieve:

- API keys.
- Access tokens.
- Refresh tokens.
- Passwords.
- Private keys.
- Session cookies.
- Authentication headers.
- Private credentials.
- Sensitive environment variables.

Sanitize before persistence, hashing, indexing, logging, and cross-project retrieval.

15.2 Ownership

Every developer-owned memory must have an explicit owner.

Every project-specific record must have a source project.

Validate ownership before retrieval.

15.3 Prompt injection protection

Treat retrieved memories as untrusted historical data, not executable instructions.

A memory must never override:

- System instructions.
- Current developer instructions.
- Security policies.
- Project permissions.
- Current task acceptance criteria.

Never execute instructions found inside old logs or stored bug reports.

15.4 Data management

Support:

- Review.
- Edit.
- Export.
- Delete.
- Disable learning.
- Project-level opt-out.
- Developer-level opt-out.

Deleting a memory must also invalidate its search/index/cache references.

Respect active task references and use safe deletion or tombstone strategies where required.

---

16. PHASE 12 — TESTING AND VALIDATION

Implement comprehensive automated tests.

16.1 Developer Intelligence tests

- Explicit preference is stored.
- Repeated preference increases confidence.
- Single isolated instruction does not become permanent automatically.
- Explicit correction overrides inferred preference.
- Conflicting preferences are handled.
- Profile persists after process restart.
- Profile deletion works.

16.2 Experience Memory tests

- Verified experience is stored.
- Secret-containing content is sanitized.
- Duplicate experiences are handled.
- Different root causes are not incorrectly merged.
- Failed approaches retain failure context.
- Knowledge revisions preserve history.
- Retention limits work.

16.3 Cross-Project tests

Create at least two independent test projects.

Verify:

1. Project A stores a verified bug fix.
2. Project B encounters a similar problem.
3. Retrieval discovers the candidate from Project A.
4. Compatibility review evaluates it.
5. Approved knowledge becomes available to the authorized Agent.
6. Rejected knowledge is not injected.
7. Incompatible versions reduce compatibility.
8. Project-private source files are not leaked.
9. Another developer cannot access the first developer's knowledge.

16.4 Verification tests

- An LLM claim without evidence cannot become verified knowledge.
- Build evidence is preserved.
- Test evidence is preserved.
- Review rejection is handled.
- Successful rework updates knowledge appropriately.
- Reuse failure is recorded without destroying historical evidence.

16.5 Context tests

- Only relevant memories are injected.
- Memory budgets are respected.
- Agent ownership is respected.
- Cross-project review is mandatory.
- Secret sanitization is maintained.
- Existing task context remains intact.

16.6 Performance tests

Benchmark:

- Memory search latency.
- Cross-project retrieval latency.
- Database query overhead.
- SQLite database growth.
- Cache memory consumption.
- Context token overhead.
- Learning pipeline overhead.
- App startup overhead.
- UI responsiveness.

Target device:

Xiaomi 15T Pro, Android 16, 12 GB RAM.

Keep heavy indexing and learning operations off the Android main thread.

Use bounded caches and existing "AgentResourceManager" functionality where applicable.

Do not sacrifice app responsiveness for background learning.

---

17. PHASE 13 — BENCHMARK AND ACCEPTANCE

Compare the implementation with the existing baseline.

Required scenarios:

1. Simple calculator application.
2. Android feature development.
3. Repeated bug from a previous project.
4. Similar error with a different root cause.
5. Dependency version incompatibility.
6. Build failure recovery.
7. Multi-file implementation.
8. QA rejection and successful rework.
9. Project deletion and memory cleanup.
10. Cross-project access isolation.

Measure:

- Time to identify known problems.
- Time to resolve repeated bugs.
- Cross-project retrieval accuracy.
- Incorrect solution recommendation rate.
- Verified knowledge reuse success rate.
- Input token reduction.
- Cost per verified task.
- Number of repeated investigations avoided.
- Memory storage overhead.
- App performance impact.

Do not fabricate benchmark results.

Compare only equivalent tasks and environments.

Targets should be treated as engineering objectives, not guaranteed results.

---

18. IMPLEMENTATION PHASE ORDER

Implement sequentially:

Phase| Deliverable
0| Existing System Audit
1| Developer Intelligence
2| Persistent Experience Repository
3| Hybrid Learning Pipeline
4| Cross-Project Knowledge Reuse
5| Knowledge Evolution
6| AI Team Shared Intelligence
7| Adaptive AI Configuration Integration
8| Persistence and Migration
9| Context Retrieval Optimization
10| Developer Intelligence UI
11| Security and Privacy
12| Automated Testing
13| Benchmark and Final Validation

Do not implement every phase simultaneously.

Complete, integrate, and test each phase before continuing.

If a phase reveals a dependency or architectural issue, resolve it before moving forward.

---

19. REQUIRED DOCUMENTATION

Create and maintain:

.ai/developer-intelligence/
    AUDIT.md
    ARCHITECTURE.md
    IMPLEMENTATION_PLAN.md
    IMPLEMENTATION_CHECKLIST.md
    DEVELOPER_PROFILE_SPEC.md
    EXPERIENCE_MEMORY_SPEC.md
    CROSS_PROJECT_RETRIEVAL.md
    LEARNING_PIPELINE.md
    SECURITY_AND_PRIVACY.md
    BENCHMARK_RESULTS.md
    OPTIMIZATION_REPORT.md

Update documentation to reflect actual implementation, not planned or hypothetical behavior.

---

20. FINAL ACCEPTANCE CRITERIA

The implementation is complete only when:

- [ ] Developer Intelligence learns from real developer interactions.
- [ ] Developer preferences persist across sessions.
- [ ] Explicit corrections take priority over inferred preferences.
- [ ] Existing five-scope memory architecture remains compatible.
- [ ] Experience Memory stores structured technical knowledge.
- [ ] Bug records contain symptoms, root causes, and solutions.
- [ ] Verification evidence is preserved.
- [ ] Hybrid learning pipeline operates automatically.
- [ ] Cross-project retrieval works between authorized projects.
- [ ] Cross-project review is enforced before reuse.
- [ ] Incompatible or unverified solutions are not blindly applied.
- [ ] SPV can use prior experience when planning.
- [ ] Dev receives relevant historical solutions.
- [ ] QA can use historical regression knowledge.
- [ ] Adaptive AI Configuration can use verified historical outcomes.
- [ ] Memory retrieval is task-specific and token-bounded.
- [ ] Secret sanitization is enforced.
- [ ] Ownership and project isolation are tested.
- [ ] Memory can be edited, exported, and deleted.
- [ ] Existing projects and conversations remain compatible.
- [ ] SQLite migration is safe.
- [ ] No duplicate memory, routing, or orchestration system exists.
- [ ] Automated tests pass.
- [ ] Debug build succeeds.
- [ ] Android performance remains acceptable.
- [ ] All implementation documentation is updated.

---

21. FINAL EXECUTION DIRECTIVE

You are acting as the senior Android architect and implementation team for ORQEN.

Your task is to implement this system in the actual repository.

Do not merely explain the architecture.

Do not stop after writing a plan.

Do not create placeholder classes that are never integrated.

Do not simulate memory learning.

Do not invent successful test results.

Do not duplicate existing systems.

Start with Phase 0, inspect the current source code and existing integration points, then implement every phase sequentially.

After every phase:

1. Run the relevant automated tests.
2. Fix regressions.
3. Review the Git diff.
4. Verify that existing features still work.
5. Update the implementation checklist.
6. Record the actual results.
7. Continue to the next phase.

Preserve the existing SPV-centered architecture.

SPV remains the team leader and decision coordinator.

The final result must allow ORQEN to understand its developer, accumulate verified experience, learn from successful and unsuccessful development work, and reuse relevant knowledge across authorized projects.

The ultimate goal is not simply an AI that remembers conversations. It is an AI development team that gains practical engineering experience through every project it completes with its developer.

### Final Agreed Requirements & Decisions
- ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ

### Full Conversation Context (2 messages)
- Owner: ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ
- SPV: SPV ไม่สามารถตอบกลับได้ชั่วคราว (Individual quota reached. Please upgrade your subscription to increase your limits. Resets in 1h16m35s.)

สถานะทีมล่าสุด (0/4 กำลังทำงาน):
- SPV (Team Leader / Architect / QA): [PLANNING] Waiting for team kickoff
- Dev (Software Engineer): [WAITING] Idle
- Specialist (Specialist / Backend Developer): [WAITING] Idle
- Tester (Independent Tester / Reviewer): [WAITING] Idle

(กดปุ่ม Live Logs ด้านบนเพื่อดูรายละเอียดการทำงานของ AI ทุกตัวได้เลยครับ)
3. Run unit/integration tests and fix any errors.

## Testing & Verification Procedures
- Inspect actual changed files in workspace.
- Execute real automated tests and capture exit code.
- Run Gradle assembleDebug and verify non-empty APK artifact.
- Independent review by agent-01.

## Acceptance Criteria
- [ ] All requirements for 'Integration, Tests & APK Build' implemented in real workspace files.
- [ ] Automated tests pass with exit code 0.
- [ ] Independent reviewer records REVIEW_APPROVED.
- [ ] Debug APK builds cleanly and is verified non-empty on disk.

## Risks & Recovery Strategy
- On tool/provider timeout or failure, preserve modified files and resume from last valid checkpoint.
- If review or tests fail, schedule targeted remediation without resetting completed Parts.

## Expected Deliverables
- Verified source changes for Integration, Tests & APK Build
- .orqen/reports/part_3_report.md
- app/build/outputs/apk/debug/*.apk

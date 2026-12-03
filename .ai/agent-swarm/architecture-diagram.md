# ORQEN Architecture & Autonomous Loop Diagrams

## System Architecture

```mermaid
flowchart TB
    UI["ORQEN Jetpack Compose UI (Solo + AI Team + Manager 4-Tab + 3D AI Universe)"]
    Orch["AutonomousSupervisorEngine (Unified Orchestration, Parallel Batch, Heartbeat Sweep)"]
    Plan["MultiPartPlanManager & DynamicTeamPlanCompiler"]
    Mem["HierarchicalMemoryManager (5-Scope Persistent Memory: PROJECT, AGENT, TASK, EXECUTION, DECISION)"]
    Comm["AgentCommunicationManager & TeamEventBus"]
    Run["RuntimeStepExecutionAdapter & TeamAgentRunner (PRoot CLI + API Providers + LocalWorkspaceWebServer)"]
    MV["Instant Model-Switch Verification: ModelSwitchVerification (pure logic) + StructuredErrorClassifier (HTTP 402/zero-credit/Daily Pass → QUOTA_EXHAUSTED) + TeamAgentRunner.verifyAndResume (IO probe → immediate resume + timer reset) + notifyAgentModelVerifiedAndReady (supervisor wake) — verified by ModelSwitchInstantResumeTest on GitHub Actions (runs 46981784358 head b3504bf, 46985889711 head 59b7563, 46987134005 head 916c8bb, 46990741475 head e453323, 46993857354 head 2d36d8a, all success; see §0a & §0d of test-results.md)"]
    Sec["McpAuthorizationEngine, AgentPermissionGuard, SecretSanitizer, FileLockManager"]
    DB["OrqenTaskStore (SQLite WAL Durable Persistence + Checkpoints + Idempotency)"]

    UI <--> Orch
    Orch <--> Plan
    Orch <--> Mem
    Orch <--> Comm
    Orch <--> Run
    Run <--> Sec
    MV -.-> Run
    MV -.-> Orch
    Orch <--> DB
    Mem <--> DB
    Comm <--> DB
```

## Autonomous Execution & Self-Recovery Loop

```mermaid
flowchart LR
    A["1. Receive Task"] --> B["2. Analyze & Multi-Part Plan"]
    B --> C["3. Retrieve Relevant Memory"]
    C --> D["4. Assign Agents (Parallel / Sequential)"]
    D --> E["5. Execute with FileLocks & Watchdog"]
    E --> F["6. Collect & Distill Execution Memory"]
    F --> G["7. Independent Review & Tests"]
    G -->|Pass| H["8. Verify Deliverables & Build APK / Local Web"]
    G -->|Reject / Error| I["9. Manager Analysis & Self-Recovery Sweep"]
    I -->|Within Retry Budget| D
    I -->|Budget Exhausted| J["Blocked with Clear Reason"]
    H --> K["10. Complete & Persist Learnings"]
```

---

## Verification Note — Part 1 Core Logic & Domain Models (step-91722170 / step-004bbc2e)

Part 1 core logic & domain models are verified green: `ChatCopyFormatter.kt` +
`ChatCopyFormatterTest.kt` (13 passing JUnit tests) and the labelled-verdict review parser
`ReviewProtocol.kt` + `ReviewProtocolTest.kt` (33 passing JUnit tests). See §0g of
`.ai/agent-swarm/test-results.md` and `.ai/agent-swarm/evidence/step-004bbc2e-reviewprotocol-junit.log`.
The prior rejection was strictly a verdict-line formatting issue; no code or test failures.

### Verdict

REVIEW_APPROVED

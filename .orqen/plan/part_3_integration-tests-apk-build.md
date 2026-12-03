# Part 3: Integration, Tests & APK Build

- **Part ID:** `part-3`
- **Plan ID:** `plan-87b531ff` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** part-1, part-2

## Objective & Scope
Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** คือผมอยากจะบอกว่าตอนนี้บน https://github.com/EnJirad/Orqen-Harness.git

คือล่าสุดเพราะฉะนั้นน่ะคุณช่วยอัพเดท project ในเครื่องให้เป็นล่าสุดตามบน GitHub ด้วย ให้ทำการอัพเดทก่อนแล้วค่อยทำการปรับแก้ไขใหม่ก็คือให้อัพเดทก่อนแล้วค่อยแล้วเช็คใหม่ทั้งหมดแล้วก็อันไหนที่มันยังไม่มีแล้วค่อยทำอันนั้นพอ

Implement and verify 'Integration, Tests & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** คือผมอยากจะบอกว่าตอนนี้บน https://github.com/EnJirad/Orqen-Harness.git

คือล่าสุดเพราะฉะนั้นน่ะคุณช่วยอัพเดท project ในเครื่องให้เป็นล่าสุดตามบน GitHub ด้วย ให้ทำการอัพเดทก่อนแล้วค่อยทำการปรับแก้ไขใหม่ก็คือให้อัพเดทก่อนแล้วค่อยแล้วเช็คใหม่ทั้งหมดแล้วก็อันไหนที่มันยังไม่มีแล้วค่อยทำอันนั้นพอ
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
**Primary Objective:** คือผมอยากจะบอกว่าตอนนี้บน https://github.com/EnJirad/Orqen-Harness.git

คือล่าสุดเพราะฉะนั้นน่ะคุณช่วยอัพเดท project ในเครื่องให้เป็นล่าสุดตามบน GitHub ด้วย ให้ทำการอัพเดทก่อนแล้วค่อยทำการปรับแก้ไขใหม่ก็คือให้อัพเดทก่อนแล้วค่อยแล้วเช็คใหม่ทั้งหมดแล้วก็อันไหนที่มันยังไม่มีแล้วค่อยทำอันนั้นพอ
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

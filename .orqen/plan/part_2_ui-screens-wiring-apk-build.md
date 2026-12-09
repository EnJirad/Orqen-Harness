# Part 2: UI Screens, Wiring & APK Build

- **Part ID:** `part-2`
- **Plan ID:** `plan-39d4e630` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** None

## Objective & Scope
Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** 1. Fix root cause 1 จุด — ให้ report/step ส่ง testCommand + exitCode จริงกลับไป (หรือให้ planner ใส่คำสั่ง ./gradlew testOnlineDebugUnitTest ลง spec ตั้งแต่แรก) → หยุดวงวนได้ทันที ไม่ต้องเขียนรายงานเพิ่มแม้บรรทัดเดียว
2. ยอมรับหลักฐานสำเร็จรูปได้ — ถ้า reviewer verdict = REVIEW_APPROVED และ CI run เขียว + artifact digest ตรง ให้ถือว่า testsPASSED โดยไม่ต้องวิ่งใหม่ (มีข้อมูลนี้อยู่ใน part_2_verify_round3.md แล้ว)
3. บังคับ "หลักฐานชี้ขาด 1 บรรทัด" — ledger/log เก็บแค่ step | verdict | HEAD | runId | exitCode | artifactSha ไม่ต้องมีคำอธิบายยาว ผลคือรายงานจะสั้นลงมากและ dedupe ง่าย
4. ตัด ledger ที่โตไม่จำกัด — 5,513 บรรทัดควร roll-up เป็นราย part + เก็บของเก่าไว้นอก repo
5. เพิ่ม .orqen/artifacts/ และ plan/history/ ลง .gitignore ก่อน push รอบหน้า


ขอให้แก้ 5 ข้อนี้ก่อนเท่านั้น งานด่วนที่สุด

Implement and verify 'UI Screens, Wiring & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, apk/, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/evidence/step-004bbc2e-reviewprotocol-junit.log, .ai/agent-swarm/evidence/step-91722170-chatcopyformatter-junit.log, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md

## Requirements
- Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** 1. Fix root cause 1 จุด — ให้ report/step ส่ง testCommand + exitCode จริงกลับไป (หรือให้ planner ใส่คำสั่ง ./gradlew testOnlineDebugUnitTest ลง spec ตั้งแต่แรก) → หยุดวงวนได้ทันที ไม่ต้องเขียนรายงานเพิ่มแม้บรรทัดเดียว
2. ยอมรับหลักฐานสำเร็จรูปได้ — ถ้า reviewer verdict = REVIEW_APPROVED และ CI run เขียว + artifact digest ตรง ให้ถือว่า testsPASSED โดยไม่ต้องวิ่งใหม่ (มีข้อมูลนี้อยู่ใน part_2_verify_round3.md แล้ว)
3. บังคับ "หลักฐานชี้ขาด 1 บรรทัด" — ledger/log เก็บแค่ step | verdict | HEAD | runId | exitCode | artifactSha ไม่ต้องมีคำอธิบายยาว ผลคือรายงานจะสั้นลงมากและ dedupe ง่าย
4. ตัด ledger ที่โตไม่จำกัด — 5,513 บรรทัดควร roll-up เป็นราย part + เก็บของเก่าไว้นอก repo
5. เพิ่ม .orqen/artifacts/ และ plan/history/ ลง .gitignore ก่อน push รอบหน้า


ขอให้แก้ 5 ข้อนี้ก่อนเท่านั้น งานด่วนที่สุด
- Preserve existing working functionality and follow project architecture.

## Architecture & Implementation Approach
Collaborate in parallel with other coding agents on disjoint files/modules, inspect workspace interfaces, and implement cleanly.

## Relevant Files & Modules
- `.ai/agent-swarm/architecture.md`
- `.ai/agent-swarm/evidence/step-004bbc2e-reviewprotocol-junit.log`
- `.ai/agent-swarm/gap-analysis.md`
- `.ai/agent-swarm/implementation-plan.md`
- `.ai/agent-swarm/progress.md`

## Required MCP Tools & Permissions
- Tools: workspace_files, terminal_gradle
- Permissions: workspace:read, workspace:write, terminal:execute_tests

## Implementation Steps
1. Read .orqen/plan/part_2_ui-screens-wiring-apk-build.md and inspect relevant project files.
2. Implement changes cleanly for: Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** 1. Fix root cause 1 จุด — ให้ report/step ส่ง testCommand + exitCode จริงกลับไป (หรือให้ planner ใส่คำสั่ง ./gradlew testOnlineDebugUnitTest ลง spec ตั้งแต่แรก) → หยุดวงวนได้ทันที ไม่ต้องเขียนรายงานเพิ่มแม้บรรทัดเดียว
2. ยอมรับหลักฐานสำเร็จรูปได้ — ถ้า reviewer verdict = REVIEW_APPROVED และ CI run เขียว + artifact digest ตรง ให้ถือว่า testsPASSED โดยไม่ต้องวิ่งใหม่ (มีข้อมูลนี้อยู่ใน part_2_verify_round3.md แล้ว)
3. บังคับ "หลักฐานชี้ขาด 1 บรรทัด" — ledger/log เก็บแค่ step | verdict | HEAD | runId | exitCode | artifactSha ไม่ต้องมีคำอธิบายยาว ผลคือรายงานจะสั้นลงมากและ dedupe ง่าย
4. ตัด ledger ที่โตไม่จำกัด — 5,513 บรรทัดควร roll-up เป็นราย part + เก็บของเก่าไว้นอก repo
5. เพิ่ม .orqen/artifacts/ และ plan/history/ ลง .gitignore ก่อน push รอบหน้า


ขอให้แก้ 5 ข้อนี้ก่อนเท่านั้น งานด่วนที่สุด
3. Run unit/integration tests and fix any errors.

## Testing & Verification Procedures
- Inspect actual changed files in workspace.
- Execute real automated tests and capture exit code.
- Run Gradle assembleDebug and verify non-empty APK artifact.
- Independent review by agent-01.

## Acceptance Criteria
- [ ] All requirements for 'UI Screens, Wiring & APK Build' implemented in real workspace files.
- [ ] Automated tests pass with exit code 0.
- [ ] Independent reviewer records REVIEW_APPROVED.
- [ ] Debug APK builds cleanly and is verified non-empty on disk.

## Risks & Recovery Strategy
- On tool/provider timeout or failure, preserve modified files and resume from last valid checkpoint.
- If review or tests fail, schedule targeted remediation without resetting completed Parts.

## Expected Deliverables
- Verified source changes for UI Screens, Wiring & APK Build
- .orqen/reports/part_2_report.md
- app/build/outputs/apk/debug/*.apk

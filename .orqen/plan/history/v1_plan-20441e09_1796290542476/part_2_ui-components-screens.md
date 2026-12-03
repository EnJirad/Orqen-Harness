# Part 2: UI Components & Screens

- **Part ID:** `part-2`
- **Plan ID:** `plan-20441e09` (v1)
- **Assigned Agent:** `agent-03`
- **Dependencies:** None

## Objective & Scope
Implement clean Jetpack Compose / Android UI screens, theme, and interactive components (disjoint from core engine files) for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
En เริ่มต่อจากโค้ดที่มีอยู่เลยครับ ไม่ต้องทำใหม่ ตัวเลข `0/6` คือสถานะในแผนงาน ไม่ใช่ว่ายังไม่มีโค้ด: ผมตรวจ Git แล้วพบทั้งแกนทดสอบโมเดลซ้ำและกู้คืนงาน (`728f1e7`), UI สำหรับ re-test และแสดงสถานะกู้คืน (`6cf773f`) รวมถึงแพตช์แอนิเมชัน `TALKING` ของ AI Office งานที่ยังต้องเก็บคือ diff ใน `MainViewModel.kt`, `TaskCompletionSummaryUi.kt` และ `PocketDevApp.kt` ส่วนผล CI เดิมยังใช้ยืนยันการแก้ไขชุดนี้ไม่ได้ครับ

**แผนที่ส่งต่อให้ Dev**

1. **Core และการกู้คืนงาน** — ใช้ `ModelRecoveryProbeEngine` เป็นแกนทดสอบโมเดลซ้ำเมื่อเกิดข้อผิดพลาด เมื่อทดสอบผ่านให้ทำงานต่อจาก checkpoint เดิมโดยไม่สร้างงานซ้ำ ส่วนกรณีโควต้ายังหมดหรือสตรีมค้าง ต้องไม่วนลองไม่จบ ไม่ปลุกงานที่ปิดแล้ว และไม่รายงานว่ากู้คืนสำเร็จก่อนมีผลยืนยัน
2. **UI และงานเชื่อมต่อ** — ใช้ state เดียวจาก ViewModel ให้ปุ่ม re-test, `ModelVerificationBanner` และ Group Chat แสดงผลตรงกันผ่าน `ModelHealthUiResolver` โดยขึ้นสีเขียวเมื่อกู้คืนสำเร็จจริง ตรวจ diff ค้างแยกตามหน้าที่ ได้แก่ การเชื่อมคิวงาน สรุปผล และการส่งมอบ APK หลัง push พร้อมเช็กว่าแอนิเมชัน Office และรายละเอียดแชตที่ผู้ใช้เปิดไว้ไม่ถูกรบกวนระหว่างสตรีม งานไฟล์และเครือข่ายต้องไม่บล็อก Main thread
3. **เกณฑ์รับงาน** — เพิ่ม regression tests สำหรับกู้คืนสำเร็จ/ไม่สำเร็จ การ resume โดยไม่ซ้ำ และสถานะ UI จากนั้นรัน `:app:testOnlineDebugUnitTest` และ `:app:assembleOnlineDebug` บนโค้ดชุดเดียวกับที่จะส่งมอบ ตรวจ exit code, log และไฟล์ APK จริง แล้วทดสอบ flow หลักบน emulator หรือเครื่องจริง หากยังไม่ได้ทดสอบบนอุปกรณ์ ผมจะแยกสถานะไว้ชัดเจน

Dev ได้รับมอบหมายงาน Core แล้ว และ Specialist รับส่วน UI ครับ แผนนี้ให้ Dev เริ่มจากตรวจและเก็บ diff ค้างทันที ส่วนผมจะรีวิวและรัน QA ซ้ำอย่างอิสระก่อนปิดงาน โดยยืนยันจากผลทดสอบและ APK ของ revision ที่ส่งมอบ ไม่ใช่จากสถานะในแผนหรือ CI รอบเก่าครับ

Implement and verify 'UI Components & Screens' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Implement clean Jetpack Compose / Android UI screens, theme, and interactive components (disjoint from core engine files) for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
En เริ่มต่อจากโค้ดที่มีอยู่เลยครับ ไม่ต้องทำใหม่ ตัวเลข `0/6` คือสถานะในแผนงาน ไม่ใช่ว่ายังไม่มีโค้ด: ผมตรวจ Git แล้วพบทั้งแกนทดสอบโมเดลซ้ำและกู้คืนงาน (`728f1e7`), UI สำหรับ re-test และแสดงสถานะกู้คืน (`6cf773f`) รวมถึงแพตช์แอนิเมชัน `TALKING` ของ AI Office งานที่ยังต้องเก็บคือ diff ใน `MainViewModel.kt`, `TaskCompletionSummaryUi.kt` และ `PocketDevApp.kt` ส่วนผล CI เดิมยังใช้ยืนยันการแก้ไขชุดนี้ไม่ได้ครับ

**แผนที่ส่งต่อให้ Dev**

1. **Core และการกู้คืนงาน** — ใช้ `ModelRecoveryProbeEngine` เป็นแกนทดสอบโมเดลซ้ำเมื่อเกิดข้อผิดพลาด เมื่อทดสอบผ่านให้ทำงานต่อจาก checkpoint เดิมโดยไม่สร้างงานซ้ำ ส่วนกรณีโควต้ายังหมดหรือสตรีมค้าง ต้องไม่วนลองไม่จบ ไม่ปลุกงานที่ปิดแล้ว และไม่รายงานว่ากู้คืนสำเร็จก่อนมีผลยืนยัน
2. **UI และงานเชื่อมต่อ** — ใช้ state เดียวจาก ViewModel ให้ปุ่ม re-test, `ModelVerificationBanner` และ Group Chat แสดงผลตรงกันผ่าน `ModelHealthUiResolver` โดยขึ้นสีเขียวเมื่อกู้คืนสำเร็จจริง ตรวจ diff ค้างแยกตามหน้าที่ ได้แก่ การเชื่อมคิวงาน สรุปผล และการส่งมอบ APK หลัง push พร้อมเช็กว่าแอนิเมชัน Office และรายละเอียดแชตที่ผู้ใช้เปิดไว้ไม่ถูกรบกวนระหว่างสตรีม งานไฟล์และเครือข่ายต้องไม่บล็อก Main thread
3. **เกณฑ์รับงาน** — เพิ่ม regression tests สำหรับกู้คืนสำเร็จ/ไม่สำเร็จ การ resume โดยไม่ซ้ำ และสถานะ UI จากนั้นรัน `:app:testOnlineDebugUnitTest` และ `:app:assembleOnlineDebug` บนโค้ดชุดเดียวกับที่จะส่งมอบ ตรวจ exit code, log และไฟล์ APK จริง แล้วทดสอบ flow หลักบน emulator หรือเครื่องจริง หากยังไม่ได้ทดสอบบนอุปกรณ์ ผมจะแยกสถานะไว้ชัดเจน

Dev ได้รับมอบหมายงาน Core แล้ว และ Specialist รับส่วน UI ครับ แผนนี้ให้ Dev เริ่มจากตรวจและเก็บ diff ค้างทันที ส่วนผมจะรีวิวและรัน QA ซ้ำอย่างอิสระก่อนปิดงาน โดยยืนยันจากผลทดสอบและ APK ของ revision ที่ส่งมอบ ไม่ใช่จากสถานะในแผนหรือ CI รอบเก่าครับ
- Preserve existing working functionality and follow project architecture.

## Architecture & Implementation Approach
Collaborate in parallel with other coding agents on disjoint files/modules, inspect workspace interfaces, and implement cleanly.

## Relevant Files & Modules
- `.ai/agent-swarm/architecture.md`
- `.ai/agent-swarm/handoff.md`
- `.ai/agent-swarm/progress.md`

## Required MCP Tools & Permissions
- Tools: workspace_files, terminal_gradle
- Permissions: workspace:read, workspace:write, terminal:execute_tests

## Implementation Steps
1. Read .orqen/plan/part_2_ui-components-screens.md and inspect relevant project files.
2. Implement changes cleanly for: Implement clean Jetpack Compose / Android UI screens, theme, and interactive components (disjoint from core engine files) for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
En เริ่มต่อจากโค้ดที่มีอยู่เลยครับ ไม่ต้องทำใหม่ ตัวเลข `0/6` คือสถานะในแผนงาน ไม่ใช่ว่ายังไม่มีโค้ด: ผมตรวจ Git แล้วพบทั้งแกนทดสอบโมเดลซ้ำและกู้คืนงาน (`728f1e7`), UI สำหรับ re-test และแสดงสถานะกู้คืน (`6cf773f`) รวมถึงแพตช์แอนิเมชัน `TALKING` ของ AI Office งานที่ยังต้องเก็บคือ diff ใน `MainViewModel.kt`, `TaskCompletionSummaryUi.kt` และ `PocketDevApp.kt` ส่วนผล CI เดิมยังใช้ยืนยันการแก้ไขชุดนี้ไม่ได้ครับ

**แผนที่ส่งต่อให้ Dev**

1. **Core และการกู้คืนงาน** — ใช้ `ModelRecoveryProbeEngine` เป็นแกนทดสอบโมเดลซ้ำเมื่อเกิดข้อผิดพลาด เมื่อทดสอบผ่านให้ทำงานต่อจาก checkpoint เดิมโดยไม่สร้างงานซ้ำ ส่วนกรณีโควต้ายังหมดหรือสตรีมค้าง ต้องไม่วนลองไม่จบ ไม่ปลุกงานที่ปิดแล้ว และไม่รายงานว่ากู้คืนสำเร็จก่อนมีผลยืนยัน
2. **UI และงานเชื่อมต่อ** — ใช้ state เดียวจาก ViewModel ให้ปุ่ม re-test, `ModelVerificationBanner` และ Group Chat แสดงผลตรงกันผ่าน `ModelHealthUiResolver` โดยขึ้นสีเขียวเมื่อกู้คืนสำเร็จจริง ตรวจ diff ค้างแยกตามหน้าที่ ได้แก่ การเชื่อมคิวงาน สรุปผล และการส่งมอบ APK หลัง push พร้อมเช็กว่าแอนิเมชัน Office และรายละเอียดแชตที่ผู้ใช้เปิดไว้ไม่ถูกรบกวนระหว่างสตรีม งานไฟล์และเครือข่ายต้องไม่บล็อก Main thread
3. **เกณฑ์รับงาน** — เพิ่ม regression tests สำหรับกู้คืนสำเร็จ/ไม่สำเร็จ การ resume โดยไม่ซ้ำ และสถานะ UI จากนั้นรัน `:app:testOnlineDebugUnitTest` และ `:app:assembleOnlineDebug` บนโค้ดชุดเดียวกับที่จะส่งมอบ ตรวจ exit code, log และไฟล์ APK จริง แล้วทดสอบ flow หลักบน emulator หรือเครื่องจริง หากยังไม่ได้ทดสอบบนอุปกรณ์ ผมจะแยกสถานะไว้ชัดเจน

Dev ได้รับมอบหมายงาน Core แล้ว และ Specialist รับส่วน UI ครับ แผนนี้ให้ Dev เริ่มจากตรวจและเก็บ diff ค้างทันที ส่วนผมจะรีวิวและรัน QA ซ้ำอย่างอิสระก่อนปิดงาน โดยยืนยันจากผลทดสอบและ APK ของ revision ที่ส่งมอบ ไม่ใช่จากสถานะในแผนหรือ CI รอบเก่าครับ
3. Run unit/integration tests and fix any errors.

## Testing & Verification Procedures
- Inspect actual changed files in workspace.
- Execute real automated tests and capture exit code.
- Independent review by agent-01.

## Acceptance Criteria
- [ ] All requirements for 'UI Components & Screens' implemented in real workspace files.
- [ ] Automated tests pass with exit code 0.
- [ ] Independent reviewer records REVIEW_APPROVED.

## Risks & Recovery Strategy
- On tool/provider timeout or failure, preserve modified files and resume from last valid checkpoint.
- If review or tests fail, schedule targeted remediation without resetting completed Parts.

## Expected Deliverables
- Verified source changes for UI Components & Screens
- .orqen/reports/part_2_report.md

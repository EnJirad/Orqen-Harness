# Part 3: Integration, Tests & APK Build

- **Part ID:** `part-3`
- **Plan ID:** `plan-377b91ee` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** part-1, part-2

## Objective & Scope
Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้ว
**Owner Execution Instruction:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้ว

### Full Conversation Context (3 messages)
- Owner: เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้วโมเดลใช้ได้ ก็ ทำงานต่อเลย ไม่ต้องรอ ช่วยแก้ตรงนี้ด้วย เพราะบางที โมเดล เกิดขัดข้อง แล้ว แอพเราไม่ ต่อให้อัตโนมัติ มันทำให้ต้องรอโมเดล มันเสียเวลา และช่วย ทำให้ เวลาเราเทสแล้วใช้งานได้แล้วให้เปลี่ยนสถานะ ปัญหาและอื่นให้มันขึ้นเขียวด้วยว่าต่อโมเดลสำเร็จหรืออะไรก็ตามไม่ใช่ค้าง แบบเดิมไว้ มันจะงง แยกไม่ออกว่าโมเดลหลับมาทำงานยัง สถานะแจ้งว่ายังติดปัญหา แต่ในแชท 
- SPV: วางแผนงานเสร็จแล้ว (6 ขั้นตอน):
• #1 Part 1: Core Logic & Domain Models → Dev
• #2 Part 1 Review & QA: Core Logic & Domain Models → SPV
• #3 Part 2: UI Components & Screens → Specialist
• #4 Part 2 Review & QA: UI Components & Screens → SPV
• #5 Part 3: Integration, Tests & APK Build → SPV
• #6 Part 3 Review & QA: Integration, Tests & APK Build → Specialist
- SPV: รับทราบครับ En! ผมรับคำสั่งใหม่แล้วและกำลังอัปเดตแผนงานส่งต่อให้ Dev ดำเนินการต่อทันที

Implement and verify 'Integration, Tests & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้ว
**Owner Execution Instruction:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้ว

### Full Conversation Context (3 messages)
- Owner: เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้วโมเดลใช้ได้ ก็ ทำงานต่อเลย ไม่ต้องรอ ช่วยแก้ตรงนี้ด้วย เพราะบางที โมเดล เกิดขัดข้อง แล้ว แอพเราไม่ ต่อให้อัตโนมัติ มันทำให้ต้องรอโมเดล มันเสียเวลา และช่วย ทำให้ เวลาเราเทสแล้วใช้งานได้แล้วให้เปลี่ยนสถานะ ปัญหาและอื่นให้มันขึ้นเขียวด้วยว่าต่อโมเดลสำเร็จหรืออะไรก็ตามไม่ใช่ค้าง แบบเดิมไว้ มันจะงง แยกไม่ออกว่าโมเดลหลับมาทำงานยัง สถานะแจ้งว่ายังติดปัญหา แต่ในแชท 
- SPV: วางแผนงานเสร็จแล้ว (6 ขั้นตอน):
• #1 Part 1: Core Logic & Domain Models → Dev
• #2 Part 1 Review & QA: Core Logic & Domain Models → SPV
• #3 Part 2: UI Components & Screens → Specialist
• #4 Part 2 Review & QA: UI Components & Screens → SPV
• #5 Part 3: Integration, Tests & APK Build → SPV
• #6 Part 3 Review & QA: Integration, Tests & APK Build → Specialist
- SPV: รับทราบครับ En! ผมรับคำสั่งใหม่แล้วและกำลังอัปเดตแผนงานส่งต่อให้ Dev ดำเนินการต่อทันที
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
**Primary Objective:** เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้ว
**Owner Execution Instruction:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้ว

### Full Conversation Context (3 messages)
- Owner: เพิ่มระบบ เทส model ถ้าเกิด มันเกิดข้อผิดพลาดหรึ model มีปัญหา ให้ทำการเทสทดสอบ โมเดล ตัวนั้นๆ อีกครั้ง ว่าใช้งานได้มั้ยหรือเป็นปัญหาที่ ระบบเราไม่ต่อ โมเดลให้ ถ้าเทสแล้วใช้ได้ก็ใช้งานปกติเลย เอามาทำงานต่อได้ทัน ทีไม่ต้องรอเวลา ถ้าทดสอบแล้วโมเดลใช้ได้ ก็ ทำงานต่อเลย ไม่ต้องรอ ช่วยแก้ตรงนี้ด้วย เพราะบางที โมเดล เกิดขัดข้อง แล้ว แอพเราไม่ ต่อให้อัตโนมัติ มันทำให้ต้องรอโมเดล มันเสียเวลา และช่วย ทำให้ เวลาเราเทสแล้วใช้งานได้แล้วให้เปลี่ยนสถานะ ปัญหาและอื่นให้มันขึ้นเขียวด้วยว่าต่อโมเดลสำเร็จหรืออะไรก็ตามไม่ใช่ค้าง แบบเดิมไว้ มันจะงง แยกไม่ออกว่าโมเดลหลับมาทำงานยัง สถานะแจ้งว่ายังติดปัญหา แต่ในแชท 
- SPV: วางแผนงานเสร็จแล้ว (6 ขั้นตอน):
• #1 Part 1: Core Logic & Domain Models → Dev
• #2 Part 1 Review & QA: Core Logic & Domain Models → SPV
• #3 Part 2: UI Components & Screens → Specialist
• #4 Part 2 Review & QA: UI Components & Screens → SPV
• #5 Part 3: Integration, Tests & APK Build → SPV
• #6 Part 3 Review & QA: Integration, Tests & APK Build → Specialist
- SPV: รับทราบครับ En! ผมรับคำสั่งใหม่แล้วและกำลังอัปเดตแผนงานส่งต่อให้ Dev ดำเนินการต่อทันที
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

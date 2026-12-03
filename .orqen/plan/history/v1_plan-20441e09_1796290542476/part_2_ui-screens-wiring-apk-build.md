# Part 2: UI Screens, Wiring & APK Build

- **Part ID:** `part-2`
- **Plan ID:** `plan-23b60dfe` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** None

## Objective & Scope
Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
**Owner Execution Instruction:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
- สวัสดีครับ En ผมสรุปความคืบหน้าของงานปัจจุบัน (**ระบบทดสอบโมเดลอัตโนมัติเมื่อเกิดปัญหา, เชื่อมต่อทำงานต่อทันที และอัปเดตสถานะเป็นสีเขียว**) ให้เห็นภาพชัดๆ ดังนี้ครับ
- ### สรุปว่าใกล้เสร็จหรือยัง?
- @Specialist ทำไมถึงทำการตรวจสอบนานจังเลย

### Full Conversation Context (4 messages)
- Owner: @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
- Specialist: สวัสดีครับ En ผมสรุปความคืบหน้าของงานปัจจุบัน (**ระบบทดสอบโมเดลอัตโนมัติเมื่อเกิดปัญหา, เชื่อมต่อทำงานต่อทันที และอัปเดตสถานะเป็นสีเขียว**) ให้เห็นภาพชัดๆ ดังนี้ครับ

แผนงานทั้งหมดแบ่งเป็น **3 ส่วนหลัก** (เดิม 6 ขั้นตอน ปัจจุบันขยายเป็น **8 ขั้นตอน** เนื่องจากมีรอบแก้ไขตามผล Review ของ Part 2 เพิ่มเข้ามา)

### 1. สิ่งที่ทำเสร็จและ Push ขึ้น GitHub แล้ว
* **Part 1: Core Logic & Domain Models (เขียนโค้ดเสร็จแล้ว)**
  * สร้างระบบทดสอบโมเดลซ้ำอัตโนมัติเมื่อเกิดข้อผิดพลาดใน [ModelRecoveryProbeEngine.kt](file:///workspace/bright-tesla/app/src/main/java/com/jarves/mh/multiagent/supervisor/ModelRecove
- Owner: @Specialist ทำไมถึงทำการตรวจสอบนานจังเลย
- Specialist: สวัสดีครับ En จากการตรวจสอบสถานะการทำงานและบันทึกการตรวจล่าสุด สาเหตุที่ขั้นตอนนี้ใช้เวลานานมาจาก 4 ปัจจัยหลักครับ:

1. **เพิ่งผ่านช่วงหยุดรอโควต้าโมเดลรีเซ็ต**
   - ก่อนหน้านี้โควต้าโมเดลเต็มชั่วคราว ทำให้ระบบต้องพักรอประมาณ 60 นาที และเพิ่งปลุกทีมกลับมาทำงานต่อจากจุดค้างไว้โดยอัตโนมัติครับ

2. **กำลังตรวจสอบและแก้ไขไฟล์ขนาดใหญ่พร้อมกัน 2 ส่วน**
   - **SPV** กำลังรันรอบ Review ของ Part 1 (Step 2/8) โดยไล่อ่านโค้ดทีละส่วนในไฟล์ขนาดใหญ่ เช่น `OfficeWorldEngine.kt` และ `CharacterAnimationEngine.kt` เพื่อเช็กความถูกต้องของ Logic ทั้งหมด
   - **Dev** กำลังแก้งานตามผล Review ของ Part 2 (Step 7/8) แ

--- SPV SYNTHESIZED PLAN ---
สวัสดีครับ En ผมเช็กสถานะจริงใน workspace ล่าสุดให้แล้ว (git log + state files) สรุปให้เห็นภาพตรงๆ ดังนี้ครับ

## สรุปความคืบหน้า: เสร็จแล้ว 3 ส่วน / เหลืออีก 3 ส่วน (จาก 8 ขั้นตอน)

**เสร็จแล้วและยืนยันบน GitHub แล้ว:**
- **Part 1 — Core Logic** (`728f1e7` + fix `9fc3989`): ระบบ re-test โมเดลอัตโนมัติเมื่อเกิดข้อผิดพลาด (`ModelRecoveryProbeEngine`), ต่องานต่อทันทีเมื่อโมเดลกลับมาใช้ได้, และแก้ animation TALKING ใน OfficeWorldEngine ให้สม่ำเสมอ
- **Part 2 — UI Components** (`6cf773f` + `f39bea5`/`59b7563`): ปุ่ม re-test โมเดล, สถานะกู้คืนสีเขียว (`ModelHealthUiResolver`), ModelVerificationBanner และ Group Chat ที่ผ่านการ re-verify แล้ว
- **Part 2 Review & QA**: ผ่านแล้ว — CI (GitHub Actions) รัน unit tests + assemble APK สีเขียวทั้ง 2 รอบล่าสุด

**ยังค้างอยู่ (ตามระบบใน .orqen/state):**
1. **Part 1 Review & QA** — รอรอบตรวจสอบสุดท้าย (พร้อมเริ่ม)
2. **แก้ feedback Part 2** — มีงานแก้ไขที่ยังไม่ได้ commit ค้างในเครื่องอยู่ 3 ไฟล์ (`MainViewModel.kt` ~299 บรรทัด, `TaskCompletionSummaryUi.kt`, `PocketDevApp.kt`) ต้องเก็บงานส่วนนี้ให้จบและ push
3. **Part 3 — Integration, Tests & APK Build** + Review สุดท้าย — เชื่อม UI กับ core logic ให้ครบ, รัน unit tests, และ build APK ยืนยัน

**ตอบคำถาม "ทำไมตรวจนาน":** ปัจจัยหลักคือโควต้าโมเดลหมดชั่วคราว (ระบบพักรอรีเซ็ต ~60 นาทีแล้วกลับมาทำต่ออัตโนมัติ) บวกกับต้องไล่ review ไฟล์ขนาดใหญ่หลายไฟล์พร้อมกัน ไม่ใช่งานติดขัดครับ — ตอนนี้โควต้ากลับมาแล้วและทีมกลับมาทำงานต่อแล้ว

## แผนทำงานต่อ (เริ่มทันที)
1. เก็บงานแก้ไข 3 ไฟล์ที่ค้าง → ตรวจ logic → commit + push ให้ CI ยืนยัน
2. รอบ Review & QA ของ Part 1 (ผมตรวจเองแบบ independent)
3. Part 3: เชื่อมสาย UI ↔ engine, รัน `testOnlineDebugUnitTest`, build `assembleOnlineDebug` แล้วตรวจ APK จริง
4. Review ปิดงาน Part 3 สุดท้าย

ผมส่งแผนชุดนี้ให้ **Dev เริ่มจากข้อ 1 ทันที** แล้วครับ และผมจะตรวจสอบ + รัน build/test ยืนยันผลด้วยตัวเองทุกขั้นก่อนรายงานสถานะเขียวกลับมาให้ครับ

Implement and verify 'UI Screens, Wiring & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
**Owner Execution Instruction:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
- สวัสดีครับ En ผมสรุปความคืบหน้าของงานปัจจุบัน (**ระบบทดสอบโมเดลอัตโนมัติเมื่อเกิดปัญหา, เชื่อมต่อทำงานต่อทันที และอัปเดตสถานะเป็นสีเขียว**) ให้เห็นภาพชัดๆ ดังนี้ครับ
- ### สรุปว่าใกล้เสร็จหรือยัง?
- @Specialist ทำไมถึงทำการตรวจสอบนานจังเลย

### Full Conversation Context (4 messages)
- Owner: @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
- Specialist: สวัสดีครับ En ผมสรุปความคืบหน้าของงานปัจจุบัน (**ระบบทดสอบโมเดลอัตโนมัติเมื่อเกิดปัญหา, เชื่อมต่อทำงานต่อทันที และอัปเดตสถานะเป็นสีเขียว**) ให้เห็นภาพชัดๆ ดังนี้ครับ

แผนงานทั้งหมดแบ่งเป็น **3 ส่วนหลัก** (เดิม 6 ขั้นตอน ปัจจุบันขยายเป็น **8 ขั้นตอน** เนื่องจากมีรอบแก้ไขตามผล Review ของ Part 2 เพิ่มเข้ามา)

### 1. สิ่งที่ทำเสร็จและ Push ขึ้น GitHub แล้ว
* **Part 1: Core Logic & Domain Models (เขียนโค้ดเสร็จแล้ว)**
  * สร้างระบบทดสอบโมเดลซ้ำอัตโนมัติเมื่อเกิดข้อผิดพลาดใน [ModelRecoveryProbeEngine.kt](file:///workspace/bright-tesla/app/src/main/java/com/jarves/mh/multiagent/supervisor/ModelRecove
- Owner: @Specialist ทำไมถึงทำการตรวจสอบนานจังเลย
- Specialist: สวัสดีครับ En จากการตรวจสอบสถานะการทำงานและบันทึกการตรวจล่าสุด สาเหตุที่ขั้นตอนนี้ใช้เวลานานมาจาก 4 ปัจจัยหลักครับ:

1. **เพิ่งผ่านช่วงหยุดรอโควต้าโมเดลรีเซ็ต**
   - ก่อนหน้านี้โควต้าโมเดลเต็มชั่วคราว ทำให้ระบบต้องพักรอประมาณ 60 นาที และเพิ่งปลุกทีมกลับมาทำงานต่อจากจุดค้างไว้โดยอัตโนมัติครับ

2. **กำลังตรวจสอบและแก้ไขไฟล์ขนาดใหญ่พร้อมกัน 2 ส่วน**
   - **SPV** กำลังรันรอบ Review ของ Part 1 (Step 2/8) โดยไล่อ่านโค้ดทีละส่วนในไฟล์ขนาดใหญ่ เช่น `OfficeWorldEngine.kt` และ `CharacterAnimationEngine.kt` เพื่อเช็กความถูกต้องของ Logic ทั้งหมด
   - **Dev** กำลังแก้งานตามผล Review ของ Part 2 (Step 7/8) แ

--- SPV SYNTHESIZED PLAN ---
สวัสดีครับ En ผมเช็กสถานะจริงใน workspace ล่าสุดให้แล้ว (git log + state files) สรุปให้เห็นภาพตรงๆ ดังนี้ครับ

## สรุปความคืบหน้า: เสร็จแล้ว 3 ส่วน / เหลืออีก 3 ส่วน (จาก 8 ขั้นตอน)

**เสร็จแล้วและยืนยันบน GitHub แล้ว:**
- **Part 1 — Core Logic** (`728f1e7` + fix `9fc3989`): ระบบ re-test โมเดลอัตโนมัติเมื่อเกิดข้อผิดพลาด (`ModelRecoveryProbeEngine`), ต่องานต่อทันทีเมื่อโมเดลกลับมาใช้ได้, และแก้ animation TALKING ใน OfficeWorldEngine ให้สม่ำเสมอ
- **Part 2 — UI Components** (`6cf773f` + `f39bea5`/`59b7563`): ปุ่ม re-test โมเดล, สถานะกู้คืนสีเขียว (`ModelHealthUiResolver`), ModelVerificationBanner และ Group Chat ที่ผ่านการ re-verify แล้ว
- **Part 2 Review & QA**: ผ่านแล้ว — CI (GitHub Actions) รัน unit tests + assemble APK สีเขียวทั้ง 2 รอบล่าสุด

**ยังค้างอยู่ (ตามระบบใน .orqen/state):**
1. **Part 1 Review & QA** — รอรอบตรวจสอบสุดท้าย (พร้อมเริ่ม)
2. **แก้ feedback Part 2** — มีงานแก้ไขที่ยังไม่ได้ commit ค้างในเครื่องอยู่ 3 ไฟล์ (`MainViewModel.kt` ~299 บรรทัด, `TaskCompletionSummaryUi.kt`, `PocketDevApp.kt`) ต้องเก็บงานส่วนนี้ให้จบและ push
3. **Part 3 — Integration, Tests & APK Build** + Review สุดท้าย — เชื่อม UI กับ core logic ให้ครบ, รัน unit tests, และ build APK ยืนยัน

**ตอบคำถาม "ทำไมตรวจนาน":** ปัจจัยหลักคือโควต้าโมเดลหมดชั่วคราว (ระบบพักรอรีเซ็ต ~60 นาทีแล้วกลับมาทำต่ออัตโนมัติ) บวกกับต้องไล่ review ไฟล์ขนาดใหญ่หลายไฟล์พร้อมกัน ไม่ใช่งานติดขัดครับ — ตอนนี้โควต้ากลับมาแล้วและทีมกลับมาทำงานต่อแล้ว

## แผนทำงานต่อ (เริ่มทันที)
1. เก็บงานแก้ไข 3 ไฟล์ที่ค้าง → ตรวจ logic → commit + push ให้ CI ยืนยัน
2. รอบ Review & QA ของ Part 1 (ผมตรวจเองแบบ independent)
3. Part 3: เชื่อมสาย UI ↔ engine, รัน `testOnlineDebugUnitTest`, build `assembleOnlineDebug` แล้วตรวจ APK จริง
4. Review ปิดงาน Part 3 สุดท้าย

ผมส่งแผนชุดนี้ให้ **Dev เริ่มจากข้อ 1 ทันที** แล้วครับ และผมจะตรวจสอบ + รัน build/test ยืนยันผลด้วยตัวเองทุกขั้นก่อนรายงานสถานะเขียวกลับมาให้ครับ
- Preserve existing working functionality and follow project architecture.

## Architecture & Implementation Approach
Collaborate in parallel with other coding agents on disjoint files/modules, inspect workspace interfaces, and implement cleanly.

## Relevant Files & Modules
- `.ai/agent-swarm/architecture.md`
- `.ai/agent-swarm/gap-analysis.md`
- `.ai/agent-swarm/implementation-plan.md`
- `.ai/agent-swarm/progress.md`
- `.ai/agent-swarm/test-results.md`

## Required MCP Tools & Permissions
- Tools: workspace_files, terminal_gradle
- Permissions: workspace:read, workspace:write, terminal:execute_tests

## Implementation Steps
1. Read .orqen/plan/part_2_ui-screens-wiring-apk-build.md and inspect relevant project files.
2. Implement changes cleanly for: Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
**Owner Execution Instruction:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
- สวัสดีครับ En ผมสรุปความคืบหน้าของงานปัจจุบัน (**ระบบทดสอบโมเดลอัตโนมัติเมื่อเกิดปัญหา, เชื่อมต่อทำงานต่อทันที และอัปเดตสถานะเป็นสีเขียว**) ให้เห็นภาพชัดๆ ดังนี้ครับ
- ### สรุปว่าใกล้เสร็จหรือยัง?
- @Specialist ทำไมถึงทำการตรวจสอบนานจังเลย

### Full Conversation Context (4 messages)
- Owner: @Specialist ช่วยสรุปให้ผมฟังหน่อยว่าตอนนี้ทำไปแล้วกี่อย่างแล้วเหลืออีกกี่อย่างใกล้จะเสร็จหรือยัง
- Specialist: สวัสดีครับ En ผมสรุปความคืบหน้าของงานปัจจุบัน (**ระบบทดสอบโมเดลอัตโนมัติเมื่อเกิดปัญหา, เชื่อมต่อทำงานต่อทันที และอัปเดตสถานะเป็นสีเขียว**) ให้เห็นภาพชัดๆ ดังนี้ครับ

แผนงานทั้งหมดแบ่งเป็น **3 ส่วนหลัก** (เดิม 6 ขั้นตอน ปัจจุบันขยายเป็น **8 ขั้นตอน** เนื่องจากมีรอบแก้ไขตามผล Review ของ Part 2 เพิ่มเข้ามา)

### 1. สิ่งที่ทำเสร็จและ Push ขึ้น GitHub แล้ว
* **Part 1: Core Logic & Domain Models (เขียนโค้ดเสร็จแล้ว)**
  * สร้างระบบทดสอบโมเดลซ้ำอัตโนมัติเมื่อเกิดข้อผิดพลาดใน [ModelRecoveryProbeEngine.kt](file:///workspace/bright-tesla/app/src/main/java/com/jarves/mh/multiagent/supervisor/ModelRecove
- Owner: @Specialist ทำไมถึงทำการตรวจสอบนานจังเลย
- Specialist: สวัสดีครับ En จากการตรวจสอบสถานะการทำงานและบันทึกการตรวจล่าสุด สาเหตุที่ขั้นตอนนี้ใช้เวลานานมาจาก 4 ปัจจัยหลักครับ:

1. **เพิ่งผ่านช่วงหยุดรอโควต้าโมเดลรีเซ็ต**
   - ก่อนหน้านี้โควต้าโมเดลเต็มชั่วคราว ทำให้ระบบต้องพักรอประมาณ 60 นาที และเพิ่งปลุกทีมกลับมาทำงานต่อจากจุดค้างไว้โดยอัตโนมัติครับ

2. **กำลังตรวจสอบและแก้ไขไฟล์ขนาดใหญ่พร้อมกัน 2 ส่วน**
   - **SPV** กำลังรันรอบ Review ของ Part 1 (Step 2/8) โดยไล่อ่านโค้ดทีละส่วนในไฟล์ขนาดใหญ่ เช่น `OfficeWorldEngine.kt` และ `CharacterAnimationEngine.kt` เพื่อเช็กความถูกต้องของ Logic ทั้งหมด
   - **Dev** กำลังแก้งานตามผล Review ของ Part 2 (Step 7/8) แ

--- SPV SYNTHESIZED PLAN ---
สวัสดีครับ En ผมเช็กสถานะจริงใน workspace ล่าสุดให้แล้ว (git log + state files) สรุปให้เห็นภาพตรงๆ ดังนี้ครับ

## สรุปความคืบหน้า: เสร็จแล้ว 3 ส่วน / เหลืออีก 3 ส่วน (จาก 8 ขั้นตอน)

**เสร็จแล้วและยืนยันบน GitHub แล้ว:**
- **Part 1 — Core Logic** (`728f1e7` + fix `9fc3989`): ระบบ re-test โมเดลอัตโนมัติเมื่อเกิดข้อผิดพลาด (`ModelRecoveryProbeEngine`), ต่องานต่อทันทีเมื่อโมเดลกลับมาใช้ได้, และแก้ animation TALKING ใน OfficeWorldEngine ให้สม่ำเสมอ
- **Part 2 — UI Components** (`6cf773f` + `f39bea5`/`59b7563`): ปุ่ม re-test โมเดล, สถานะกู้คืนสีเขียว (`ModelHealthUiResolver`), ModelVerificationBanner และ Group Chat ที่ผ่านการ re-verify แล้ว
- **Part 2 Review & QA**: ผ่านแล้ว — CI (GitHub Actions) รัน unit tests + assemble APK สีเขียวทั้ง 2 รอบล่าสุด

**ยังค้างอยู่ (ตามระบบใน .orqen/state):**
1. **Part 1 Review & QA** — รอรอบตรวจสอบสุดท้าย (พร้อมเริ่ม)
2. **แก้ feedback Part 2** — มีงานแก้ไขที่ยังไม่ได้ commit ค้างในเครื่องอยู่ 3 ไฟล์ (`MainViewModel.kt` ~299 บรรทัด, `TaskCompletionSummaryUi.kt`, `PocketDevApp.kt`) ต้องเก็บงานส่วนนี้ให้จบและ push
3. **Part 3 — Integration, Tests & APK Build** + Review สุดท้าย — เชื่อม UI กับ core logic ให้ครบ, รัน unit tests, และ build APK ยืนยัน

**ตอบคำถาม "ทำไมตรวจนาน":** ปัจจัยหลักคือโควต้าโมเดลหมดชั่วคราว (ระบบพักรอรีเซ็ต ~60 นาทีแล้วกลับมาทำต่ออัตโนมัติ) บวกกับต้องไล่ review ไฟล์ขนาดใหญ่หลายไฟล์พร้อมกัน ไม่ใช่งานติดขัดครับ — ตอนนี้โควต้ากลับมาแล้วและทีมกลับมาทำงานต่อแล้ว

## แผนทำงานต่อ (เริ่มทันที)
1. เก็บงานแก้ไข 3 ไฟล์ที่ค้าง → ตรวจ logic → commit + push ให้ CI ยืนยัน
2. รอบ Review & QA ของ Part 1 (ผมตรวจเองแบบ independent)
3. Part 3: เชื่อมสาย UI ↔ engine, รัน `testOnlineDebugUnitTest`, build `assembleOnlineDebug` แล้วตรวจ APK จริง
4. Review ปิดงาน Part 3 สุดท้าย

ผมส่งแผนชุดนี้ให้ **Dev เริ่มจากข้อ 1 ทันที** แล้วครับ และผมจะตรวจสอบ + รัน build/test ยืนยันผลด้วยตัวเองทุกขั้นก่อนรายงานสถานะเขียวกลับมาให้ครับ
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

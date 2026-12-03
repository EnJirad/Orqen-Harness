# ORQEN Master Execution Plan (v1)

- **Plan ID:** `plan-23b60dfe`
- **Task ID:** `T-16D70D1A`
- **Stage:** `PLAN_PERSISTING`
- **Objective:** ## Normalized Task Brief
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
- **Progress:** 0/2 Parts Completed

## Sequential Execution Parts
- [ ] **Part 1: Core Logic, Models & State** (`part-1` · `READY`)
  - Spec: `.orqen/plan/part_1_core-logic-models-state.md` | Report: `.orqen/reports/part_1_report.md`
  - Agent: `agent-02` | Dependencies: `none`
- [ ] **Part 2: UI Screens, Wiring & APK Build** (`part-2` · `READY`)
  - Spec: `.orqen/plan/part_2_ui-screens-wiring-apk-build.md` | Report: `.orqen/reports/part_2_report.md`
  - Agent: `agent-01` | Dependencies: `none`

## Plan Revisions
- v1: Initial SPV multi-part master plan

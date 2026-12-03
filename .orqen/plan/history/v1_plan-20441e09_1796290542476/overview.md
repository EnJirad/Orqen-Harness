# ORQEN Master Execution Plan (v1)

- **Plan ID:** `plan-20441e09`
- **Task ID:** `T-D1F04EDB`
- **Stage:** `PLAN_PERSISTING`
- **Objective:** ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
En เริ่มต่อจากโค้ดที่มีอยู่เลยครับ ไม่ต้องทำใหม่ ตัวเลข `0/6` คือสถานะในแผนงาน ไม่ใช่ว่ายังไม่มีโค้ด: ผมตรวจ Git แล้วพบทั้งแกนทดสอบโมเดลซ้ำและกู้คืนงาน (`728f1e7`), UI สำหรับ re-test และแสดงสถานะกู้คืน (`6cf773f`) รวมถึงแพตช์แอนิเมชัน `TALKING` ของ AI Office งานที่ยังต้องเก็บคือ diff ใน `MainViewModel.kt`, `TaskCompletionSummaryUi.kt` และ `PocketDevApp.kt` ส่วนผล CI เดิมยังใช้ยืนยันการแก้ไขชุดนี้ไม่ได้ครับ

**แผนที่ส่งต่อให้ Dev**

1. **Core และการกู้คืนงาน** — ใช้ `ModelRecoveryProbeEngine` เป็นแกนทดสอบโมเดลซ้ำเมื่อเกิดข้อผิดพลาด เมื่อทดสอบผ่านให้ทำงานต่อจาก checkpoint เดิมโดยไม่สร้างงานซ้ำ ส่วนกรณีโควต้ายังหมดหรือสตรีมค้าง ต้องไม่วนลองไม่จบ ไม่ปลุกงานที่ปิดแล้ว และไม่รายงานว่ากู้คืนสำเร็จก่อนมีผลยืนยัน
2. **UI และงานเชื่อมต่อ** — ใช้ state เดียวจาก ViewModel ให้ปุ่ม re-test, `ModelVerificationBanner` และ Group Chat แสดงผลตรงกันผ่าน `ModelHealthUiResolver` โดยขึ้นสีเขียวเมื่อกู้คืนสำเร็จจริง ตรวจ diff ค้างแยกตามหน้าที่ ได้แก่ การเชื่อมคิวงาน สรุปผล และการส่งมอบ APK หลัง push พร้อมเช็กว่าแอนิเมชัน Office และรายละเอียดแชตที่ผู้ใช้เปิดไว้ไม่ถูกรบกวนระหว่างสตรีม งานไฟล์และเครือข่ายต้องไม่บล็อก Main thread
3. **เกณฑ์รับงาน** — เพิ่ม regression tests สำหรับกู้คืนสำเร็จ/ไม่สำเร็จ การ resume โดยไม่ซ้ำ และสถานะ UI จากนั้นรัน `:app:testOnlineDebugUnitTest` และ `:app:assembleOnlineDebug` บนโค้ดชุดเดียวกับที่จะส่งมอบ ตรวจ exit code, log และไฟล์ APK จริง แล้วทดสอบ flow หลักบน emulator หรือเครื่องจริง หากยังไม่ได้ทดสอบบนอุปกรณ์ ผมจะแยกสถานะไว้ชัดเจน

Dev ได้รับมอบหมายงาน Core แล้ว และ Specialist รับส่วน UI ครับ แผนนี้ให้ Dev เริ่มจากตรวจและเก็บ diff ค้างทันที ส่วนผมจะรีวิวและรัน QA ซ้ำอย่างอิสระก่อนปิดงาน โดยยืนยันจากผลทดสอบและ APK ของ revision ที่ส่งมอบ ไม่ใช่จากสถานะในแผนหรือ CI รอบเก่าครับ
- **Progress:** 0/3 Parts Completed

## Sequential Execution Parts
- [ ] **Part 1: Core Logic & Domain Models** (`part-1` · `READY`)
  - Spec: `.orqen/plan/part_1_core-logic-domain-models.md` | Report: `.orqen/reports/part_1_report.md`
  - Agent: `agent-02` | Dependencies: `none`
- [ ] **Part 2: UI Components & Screens** (`part-2` · `READY`)
  - Spec: `.orqen/plan/part_2_ui-components-screens.md` | Report: `.orqen/reports/part_2_report.md`
  - Agent: `agent-03` | Dependencies: `none`
- [ ] **Part 3: Integration, Tests & APK Build** (`part-3` · `PENDING`)
  - Spec: `.orqen/plan/part_3_integration-tests-apk-build.md` | Report: `.orqen/reports/part_3_report.md`
  - Agent: `agent-01` | Dependencies: `part-1, part-2`

## Plan Revisions
- v1: Initial SPV multi-part master plan

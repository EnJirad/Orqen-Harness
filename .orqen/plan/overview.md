# ORQEN Master Execution Plan (v1)

- **Plan ID:** `plan-39d4e630`
- **Task ID:** `T-399C3F28`
- **Stage:** `COMPLETED`
- **Objective:** ## Normalized Task Brief
**Primary Objective:** 1. Fix root cause 1 จุด — ให้ report/step ส่ง testCommand + exitCode จริงกลับไป (หรือให้ planner ใส่คำสั่ง ./gradlew testOnlineDebugUnitTest ลง spec ตั้งแต่แรก) → หยุดวงวนได้ทันที ไม่ต้องเขียนรายงานเพิ่มแม้บรรทัดเดียว
2. ยอมรับหลักฐานสำเร็จรูปได้ — ถ้า reviewer verdict = REVIEW_APPROVED และ CI run เขียว + artifact digest ตรง ให้ถือว่า testsPASSED โดยไม่ต้องวิ่งใหม่ (มีข้อมูลนี้อยู่ใน part_2_verify_round3.md แล้ว)
3. บังคับ "หลักฐานชี้ขาด 1 บรรทัด" — ledger/log เก็บแค่ step | verdict | HEAD | runId | exitCode | artifactSha ไม่ต้องมีคำอธิบายยาว ผลคือรายงานจะสั้นลงมากและ dedupe ง่าย
4. ตัด ledger ที่โตไม่จำกัด — 5,513 บรรทัดควร roll-up เป็นราย part + เก็บของเก่าไว้นอก repo
5. เพิ่ม .orqen/artifacts/ และ plan/history/ ลง .gitignore ก่อน push รอบหน้า


ขอให้แก้ 5 ข้อนี้ก่อนเท่านั้น งานด่วนที่สุด
- **Progress:** 2/2 Parts Completed

## Sequential Execution Parts
- [x] **Part 1: Core Logic, Models & State** (`part-1` · `COMPLETED`)
  - Spec: `.orqen/plan/part_1_core-logic-models-state.md` | Report: `.orqen/reports/part_1_report.md`
  - Agent: `agent-02` | Dependencies: `none`
  - Verification: Review=`null`, Tests exit=`N/A`
- [x] **Part 2: UI Screens, Wiring & APK Build** (`part-2` · `COMPLETED`)
  - Spec: `.orqen/plan/part_2_ui-screens-wiring-apk-build.md` | Report: `.orqen/reports/part_2_report.md`
  - Agent: `agent-01` | Dependencies: `none`
  - Verification: Review=`null`, Tests exit=`N/A`

## Plan Revisions
- v1: Initial SPV multi-part master plan

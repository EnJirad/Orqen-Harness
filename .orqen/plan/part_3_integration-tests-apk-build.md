# Part 3: Integration, Tests & APK Build

- **Part ID:** `part-3`
- **Plan ID:** `plan-33179c7a` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** part-1, part-2

## Objective & Scope
Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** OK หลังจากที่พวกคุณปรับแก้ทั้งหมดก่อนหน้านี้เสร็จคุณช่วยทำการปรับแก้อีกขั้นตอนสุดท้ายก่อนที่จะทำการ push ขึ้นgit main ให้คุณทำตามขั้นตอนสุดท้ายนี้ก่อน

เน้นย้ำว่าทุกขั้นตอนที่ผ่านมาทุกอย่างที่ฉันต้องการที่ผ่านมาให้มันเสร็จก่อนแล้วค่อยมาขั้นตอนสุดท้าย


ORQEN — FULL SYSTEM PRODUCTION READINESS & RELIABILITY MISSION

MISSION OBJECTIVE

ดำเนินการตรวจสอบ วิเคราะห์ แก้ไข และยกระดับโปรเจกต์ ORQEN-Harness ทั้งระบบให้มีความเสถียร พร้อมใช้งานจริง โดยเน้น Multi-Agent Reliability, Autonomous Recovery, Execution Continuity, Performance, Security และ Production Readiness

นี่คืองาน Implementation + Verification ไม่ใช่งาน Audit อย่างเดียว

คุณได้รับอนุญาตให้ตรวจสอบและแก้ไขโค้ดจริงภายใน Repository นี้ โดยต้องทำงานจนกว่าปัญหาที่ตรวจพบจะได้รับการแก้ไข หรือมีเหตุผลทางเทคนิคที่ชัดเจนว่าไม่สามารถดำเนินการต่อได้

ห้ามหยุดเพียงเพราะสร้างแผนเสร็จ หรือเขียนรายงานเสร็จ

---

PHASE 0 — PROJECT SAFETY & BASELINE

ก่อนเริ่มงาน:

1. Fetch และตรวจสอบ SHA ล่าสุดของ main branch
2. อ่าน ".orqen/" และเอกสารกฎการทำงานของโปรเจกต์ก่อนแก้ไข
3. ตรวจสอบ Git Status และห้ามเขียนทับงานที่ยังไม่ Commit
4. วิเคราะห์ Architecture และ Dependency ปัจจุบัน
5. สร้าง Baseline Report ระบุสถานะก่อนแก้ไข
6. สร้างรายการปัญหาโดยจัดลำดับ P0 / P1 / P2
7. แบ่งงานเป็น Part Files:
   - ".orqen/plan/part_01_baseline.md"
   - ".orqen/plan/part_02_agent_reliability.md"
   - ".orqen/plan/part_03_recovery.md"
   - ".orqen/plan/part_04_persistence.md"
   - ".orqen/plan/part_05_provider_tooling.md"
   - ".orqen/plan/part_06_security.md"
   - ".orqen/plan/part_07_performance.md"
   - ".orqen/plan/part_08_regression.md"

ห้ามสร้าง "plan.md" ไฟล์เดียวเพื่อรวมทุกงาน

PHASE 1 — MULTI-AGENT ENGINE RELIABILITY

ตรวจสอบระบบ Multi-Agent ทั้งหมด โดยเฉพาะ:

- Manager / Supervisor
- Developer Agent
- Reviewer Agent
- Tester / QA Agent
- Parallel Agent Execution
- Task Queue
- Agent Lifecycle
- Agent Communication
- Tool Execution Engine
- Agent State Management

ตรวจสอบปัญหาต่อไปนี้:

1. Agent หยุดทำงานโดยไม่มีเหตุผล
2. Agent ทำงานซ้ำโดยไม่จำเป็น
3. Agent ติด Infinite Loop
4. Agent รายงาน Completed ทั้งที่งานยังไม่เสร็จ
5. Agent สูญเสีย Context ระหว่าง Step
6. Supervisor ทำงานซ้ำแทน Developer
7. Reviewer และ Tester ไม่ได้รับข้อมูลที่จำเป็น
8. Parallel Execution เกิด Race Condition
9. Agent หนึ่งหยุดแล้วทำให้ Agent อื่นหยุดทั้งหมด
10. Task Status ไม่ตรงกับ Execution จริง

ปรับปรุงให้:

- แต่ละ Agent มี Lifecycle ที่ชัดเจน
- ทุก Task มีสถานะที่ตรวจสอบได้
- การเปลี่ยนสถานะต้องมีหลักฐาน
- Agent สามารถทำงานแยกจากกันได้
- ความล้มเหลวของ Agent หนึ่งไม่ทำให้ทั้ง Team ล่ม
- Supervisor ทำหน้าที่บริหารและประสานงาน ไม่ลงมือเขียนโค้ดแทน Developer โดยไม่มีเหตุผล
- รองรับ Agent สูงสุด 4 ตัวตามการตั้งค่าของผู้ใช้

PHASE 2 — AUTONOMOUS RECOVERY SYSTEM

ตรวจสอบและพัฒนาระบบ Recovery ให้สามารถจัดการปัญหาได้จริง

รองรับ:

- Model API Timeout
- Network Disconnect
- Stream Interrupted
- Empty Model Response
- Invalid Tool Call
- Tool Execution Failure
- Agent Crash
- App Process Death
- Task Interrupted
- SQLite Transaction Failure
- Provider Rate Limit
- Token Limit
- Missing Session ID

กำหนด Recovery Strategy:

1. ตรวจจับความผิดปกติ
2. บันทึกสถานะล่าสุด
3. จำแนกประเภทความผิดพลาด
4. เลือกวิธี Recovery ที่เหมาะสม
5. Retry เฉพาะส่วนที่ล้มเหลว
6. Resume จาก Checkpoint
7. ตรวจสอบผลลัพธ์หลัง Recovery
8. รายงานสถานะให้ Manager

ข้อกำหนดสำคัญ:

- ห้าม Retry แบบไม่มีขีดจำกัด
- ห้ามเริ่ม Task ใหม่เมื่อสามารถ Resume Task เดิมได้
- ป้องกัน Duplicate Tool Execution
- รองรับ Idempotency
- ใช้ Exponential Backoff พร้อม Jitter ตามประเภท Error
- มี Recovery Budget และ Circuit Breaker
- ต้องแยก Temporary Failure ออกจาก Permanent Failure
- ต้องไม่รายงาน Completed หากยังไม่มีหลักฐานยืนยัน

PHASE 3 — PERSISTENCE & CONTEXT CONTINUITY

ตรวจสอบระบบ Persistence ทั้งหมด

ต้องมั่นใจว่า:

- Task State ถูกบันทึกอย่างถูกต้อง
- Agent State สามารถกู้คืนได้
- Checkpoint ไม่สูญหาย
- Tool Call History สามารถตรวจสอบย้อนหลังได้
- Agent สามารถทำงานต่อจาก Step ก่อนหน้าได้
- Conversation Context ไม่หายระหว่าง Task
- Manager สามารถสร้าง Context สำหรับ Agent ที่กลับมาทำงานได้
- App Restart ไม่ทำให้ Task ที่กำลังทำงานสูญหาย

ตรวจสอบ SQLite:

- Database Transactions
- WAL Configuration
- Migration
- Foreign Keys
- Data Integrity
- Concurrent Access
- Crash Recovery

ห้ามเปลี่ยน Schema โดยไม่มี Migration และ Backward Compatibility ที่เหมาะสม

ต้องแยก Project Context ออกจากกันอย่างเด็ดขาด

Cross-Project Knowledge สามารถนำความรู้ทั่วไปมาใช้ได้ แต่ห้ามเปิดเผย Source Code, Credentials, Files หรือข้อมูลเฉพาะของ Project อื่น

PHASE 4 — PROVIDER & TOOL EXECUTION RELIABILITY

ตรวจสอบ Provider Adapters ทั้งหมดที่มีอยู่จริงในโปรเจกต์

รวมถึง:

- OpenAI / OpenCode
- Anthropic
- Gemini
- Provider อื่นที่ Repository รองรับ

ตรวจสอบ:

1. Streaming
2. Native Function Calling
3. Tool Schema Compatibility
4. Tool Result Handling
5. Context Continuity
6. Cancellation
7. Timeout
8. Retry
9. Usage Tracking
10. Session Management

OpenCode Session Requirement:

ทุก OpenCode Request ต้องส่ง "x-opencode-session" ตาม Contract ที่กำหนด รวมถึง Background Agent และ Sub-Agent

เพิ่ม Automated Tests เพื่อตรวจสอบทุก Execution Path

ห้ามสร้าง Session ID ใหม่โดยไม่จำเป็นระหว่างการทำงานต่อเนื่องของ Session เดิม

ห้ามแก้ปัญหาด้วยการปิด Session Validation

PHASE 5 — SECURITY & PERMISSION GUARD

ตรวจสอบ:

- AgentPermissionGuard
- Tool Permission
- File Access
- Shell Execution
- Git Operations
- Network Access
- MCP Access
- Secret Management
- Cross-Project Isolation

ข้อกำหนด:

1. ทุก Tool Execution ต้องผ่าน Permission Policy
2. Agent ไม่สามารถเพิ่มสิทธิ์ให้ตัวเอง
3. Manager สามารถมอบหมายสิทธิ์ได้เฉพาะภายในขอบเขตที่ได้รับอนุญาต
4. การกระทำที่มีความเสี่ยงสูงต้องขออนุมัติผู้ใช้
5. ห้ามบันทึก API Keys ลง Logs
6. ห้ามเข้าถึงไฟล์นอก Workspace โดยไม่มีสิทธิ์
7. MCP Server ต้องมีขอบเขตสิทธิ์ชัดเจน

ห้ามลด Security เพื่อแลกกับความเร็ว

PHASE 6 — PERFORMANCE & MEMORY OPTIMIZATION

เป้าหมายคือให้ ORQEN ทำงานได้ลื่นไหลบน Android แม้เปิดใช้งาน AI Team เป็นเวลานาน

ให้ความสำคัญกับโทรศัพท์ระดับ Xiaomi 15T Pro RAM 12 GB แต่ต้องออกแบบให้ใช้ทรัพยากรอย่างมีประสิทธิภาพบนอุปกรณ์ที่สเปกต่ำกว่าด้วย

ตรวจสอบ:

- Memory Leak
- Coroutine Leak
- Unbounded Flow Collection
- Excessive Recomposition
- Main Thread Blocking
- Database Query Performance
- Large Log Accumulation
- Excessive Object Allocation
- Image / File Viewer Memory
- Background Execution
- Agent Streaming Buffer
- WebSocket Lifecycle

ปรับปรุง:

- จำกัด Memory Growth
- ใช้ Pagination กับข้อมูลขนาดใหญ่
- ใช้ Lazy Loading
- จำกัด Log Retention
- ยกเลิก Coroutine ที่ไม่ใช้งาน
- ป้องกัน Duplicate Collectors
- ลด UI Recomposition ที่ไม่จำเป็น
- จำกัด Concurrent Requests ตามทรัพยากร
- ลดการเก็บข้อมูลซ้ำใน RAM

ห้ามใช้การเพิ่ม Memory Limit เป็นวิธีแก้ปัญหาหลัก

ต้องวัดผลก่อนและหลังปรับปรุง

PHASE 7 — AUTOMATED TESTING & REGRESSION

สร้างและปรับปรุง Automated Tests สำหรับทุกระบบสำคัญ

ต้องทดสอบ:

1. Multi-Agent Execution
2. Parallel Execution
3. Agent Failure Isolation
4. Supervisor Recovery
5. Model Disconnect
6. API Timeout
7. Streaming Interruption
8. Tool Calling
9. OpenCode Session Propagation
10. Task Resume
11. SQLite Crash Recovery
12. Permission Enforcement
13. Cross-Project Isolation
14. Memory Growth
15. Repeated Task Execution

สร้าง Fault Injection Tests โดยจำลอง:

- Network Offline
- API 429
- API 500
- Timeout
- Empty Response
- Malformed Tool Call
- Process Interruption
- Database Failure
- Partial Agent Completion

กำหนด Test Evidence ที่ตรวจสอบได้จริง:

- Test Name
- Execution Time
- Expected Result
- Actual Result
- Exit Code
- Failure Details
- Relevant Logs

ห้ามสร้าง Fake Test Results หรือ Mock ผลลัพธ์เพื่อทำให้ Test ผ่าน

ห้ามใช้ Timeout แบบกำหนดเวลาตายตัวเพื่อสรุปว่าการทดสอบทั้งหมดเสร็จแล้ว

ให้ทดสอบตามจำนวน Scenario ที่กำหนด เมื่อ Scenario ครบและมีหลักฐานครบแล้วจึงสรุปผล

สำหรับการทดสอบที่ต้องใช้โทรศัพท์จริง ให้แยกสถานะเป็น DEVICE-VERIFICATION-REQUIRED และห้ามอ้างว่าผ่านแล้ว

PHASE 8 — FINAL PRODUCTION READINESS

หลังแก้ไขทุก Phase:

1. รัน Unit Tests
2. รัน Integration Tests
3. รัน Regression Tests
4. รัน Static Analysis
5. รัน Android Lint
6. ตรวจสอบ Build
7. ตรวจสอบ Migration
8. ตรวจสอบ Git Diff
9. ตรวจสอบ Security Regression
10. ตรวจสอบ GitHub Actions

ใช้ GitHub Actions เป็นระบบ Build หลัก ห้าม Build APK ภายในโทรศัพท์หรือ Environment ของผู้ใช้

ห้ามเปลี่ยน Architecture โดยไม่จำเป็น

ห้ามเพิ่ม Feature ใหม่ที่ไม่เกี่ยวข้องกับภารกิจนี้

ห้ามลบฟังก์ชันเดิมเพียงเพื่อทำให้ Tests ผ่าน

ห้ามปิด Test หรือ Security Check เพื่อให้ CI เป็นสีเขียว

---

TEAM EXECUTION RULES

จัดทีมไม่เกิน 4 Agents:

- Manager: วางแผน แบ่งงาน ประสานงาน และตรวจสอบความคืบหน้า
- Developer: วิเคราะห์และแก้ไขโค้ด
- Reviewer: ตรวจสอบ Architecture, Code Quality และ Security
- Tester: ออกแบบและรัน Tests พร้อมเก็บ Evidence

Manager ต้องไม่เขียนโค้ดแทน Developer เป็นค่าเริ่มต้น

แต่ละ Part ต้องมี:

- Scope
- Assigned Agent
- Dependencies
- Implementation
- Verification
- Completion Evidence

สามารถทำงาน Parallel ได้เมื่อไม่มี Dependency หรือ File Conflict

ทุก Part ต้องได้รับการ Review ก่อนปิดงาน

หากพบปัญหาใหม่ระหว่างดำเนินงาน ให้เพิ่มลงใน Issue Registry และจัดลำดับความสำคัญใหม่

ห้ามสร้างงานซ้ำที่มีอยู่แล้ว

หาก Agent หยุดทำงาน ให้ Manager ตรวจสอบและ Resume จาก Checkpoint แทนการเริ่มงานใหม่ทั้งหมด

---

REPORTING REQUIREMENTS

บันทึกผลลงใน:

".orqen/reports/production-readiness/"

สร้างไฟล์:

- "00_EXECUTIVE_SUMMARY.md"
- "01_ARCHITECTURE_AUDIT.md"
- "02_AGENT_RELIABILITY.md"
- "03_RECOVERY_AUDIT.md"
- "04_PERSISTENCE_AUDIT.md"
- "05_PROVIDER_TOOL_AUDIT.md"
- "06_SECURITY_AUDIT.md"
- "07_PERFORMANCE_AUDIT.md"
- "08_TEST_RESULTS.md"
- "09_REMAINING_ISSUES.md"
- "10_PRODUCTION_READINESS.md"

ทุกข้อสรุปต้องมีหลักฐานอ้างอิงจาก Source Code, Test Results หรือ CI Logs

ใช้สถานะ:

- PASS: ผ่านการทดสอบพร้อมหลักฐาน
- FAIL: พบปัญหา
- FIXED: แก้ไขแล้วและทดสอบยืนยันแล้ว
- UNVERIFIED: ยังไม่มีหลักฐานเพียงพอ
- BLOCKED: มีข้อจำกัดที่ทำให้ดำเนินการต่อไม่ได้
- DEVICE-VERIFICATION-REQUIRED: ต้องทดสอบบนอุปกรณ์จริง

FINAL ACCEPTANCE CRITERIA

ภารกิจจะถือว่าเสร็จสมบูรณ์เมื่อ:

1. Critical Tests ผ่านทั้งหมด
2. ไม่มี P0 ที่ยังไม่ได้แก้ไข
3. Recovery ผ่าน Fault Injection Tests
4. Persistence และ Resume ผ่าน Integration Tests
5. OpenCode Session Propagation ผ่านทุกเส้นทาง
6. Permission Guard ครอบคลุมทุก Tool Execution Path
7. ไม่มี Critical Security Regression
8. Performance มีผลวัดก่อนและหลัง
9. GitHub Actions Build ผ่าน
10. Reviewer ยืนยันผล
11. Manager ตรวจสอบหลักฐานทั้งหมด
12. ปัญหาที่ต้องทดสอบบนอุปกรณ์จริงถูกระบุอย่างตรงไปตรงมา

หากไม่สามารถผ่านทุกข้อได้ ห้ามประกาศว่า Production Ready

ให้รายงานสิ่งที่ผ่าน สิ่งที่ไม่ผ่าน สิ่งที่แก้แล้ว และสิ่งที่ยังต้องดำเนินการอย่างชัดเจน

---

FINAL DIRECTIVE

เริ่มจาก PHASE 0 แล้วดำเนินงานต่อเนื่องตามลำดับ

อย่าหยุดเพียงเพราะวางแผนเสร็จ

อย่ารายงานความสำเร็จจากการแก้โค้ดโดยไม่มีผลทดสอบ

อย่าทำให้ระบบซับซ้อนขึ้นโดยไม่จำเป็น

เป้าหมายไม่ใช่การเพิ่มจำนวน Feature แต่คือการทำให้ ORQEN เป็น AI Development Team ที่ทำงานได้จริง ต่อเนื่อง เชื่อถือได้ กู้คืนตัวเองได้ และใช้ทรัพยากรอย่างมีประสิทธิภาพ

Think Together. Build Anything.

BEGIN EXECUTION.


พอขั้นตอนนี้เสร็จค่อยทำการ push ขึ้น git main

### Final Agreed Requirements & Decisions
- @Dev พวกคุณ push ไปใน git ไหน ขอลิ้งหน่อย
- 1. `40a9238` — `feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests` (ยังไม่ได้ push)
- 3. `d9cc743` — `ci: sync project and build/test with GitHub Actions` (ยังไม่ได้ push)
- `4091670` — `fix(intelligence-ui): use valid ExperienceCategory enum constants in DeveloperIntelligenceViewModelTest`
- 1. `40a9238` feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests
- 3. `d9cc743` ci: sync project and build/test with GitHub Actions
- โอเคถ้างั้นพวกคุณแก้ให้เสร็จก่อนแล้วค่อยทำการ push ทีเดียวเลย
- สรุปสถานะจริงจาก repo ให้ครับคุณ En ผมเช็กของจริงแล้ว และต้องรายงานตรงไปตรงมาว่า **งานยังไม่เสร็จ 100% จึงยังไม่ push ตามที่คุณสั่ง (แก้ให้เสร็จก่อนแล้ว push ทีเดียว)**

### Full Conversation Context (5 messages)
- Owner: @Dev พวกคุณ push ไปใน git ไหน ขอลิ้งหน่อย
- Dev: ครับคุณ En รีโป GitHub ที่โปรเจกต์นี้เชื่อมอยู่คือ:

- **Repository:** https://github.com/EnJirad/Orqen-Harness
- **Branch:** `main`

ผมเช็กสถานะจาก `git` ให้เพิ่มเติมด้วยครับ ตอนนี้ **3 commit ล่าสุดยังอยู่ที่เครื่อง (local) และยังไม่ได้ push ขึ้น GitHub** (`main` นำหน้า `origin/main` อยู่ 3 commits):

1. `40a9238` — `feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests` (ยังไม่ได้ push)
2. `19829bd` — `chore: sync from ORQEN AI Team` (ยังไม่ได้ push)
3. `d9cc743` — `ci: sync project and build/test with GitHub Actions` (ยังไม่ได้ push)

ส่วน commit ล่าสุด
- Specialist: ## ยืนยันจาก git จริงแล้วครับคุณ En

**ลิงก์ repo ที่ผูกไว้**
- `origin` → https://github.com/EnJirad/Orqen-Harness.git (ทั้ง fetch และ push ชี้ที่เดียวกัน)
- branch ที่ใช้งาน: `main`

**Push ไปแล้วหรือยัง — ยังไม่ push**

ผม fetch จาก origin ใหม่แล้ว เทียบกับของจริงบน GitHub:

| รายการ | สถานะ |
|---|---|
| `main` บนเครื่อง | `40a9238` |
| `origin/main` บน GitHub | `4091670` |
| สถานะ | `ahead 3` — นำหน้า 3 commits |

3 commits ที่ยังอยู่แต่ในเครื่อง:
1. `40a9238` feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests
2. `19829bd` chore: sync from ORQEN AI 
- Owner: โอเคถ้างั้นพวกคุณแก้ให้เสร็จก่อนแล้วค่อยทำการ push ทีเดียวเลย
- SPV: สรุปสถานะจริงจาก repo ให้ครับคุณ En ผมเช็กของจริงแล้ว และต้องรายงานตรงไปตรงมาว่า **งานยังไม่เสร็จ 100% จึงยังไม่ push ตามที่คุณสั่ง (แก้ให้เสร็จก่อนแล้ว push ทีเดียว)**

## สิ่งที่เช็กได้จริงตอนนี้

**1. Git ล่าสุด**
- `main` นำหน้า `origin/main` อยู่ 3 commits: `40a9238`, `19829bd`, `d9cc743`
- Commit ล่าสุด `40a9238` คืองาน **AI Office core simulation engine + domain models + unit tests** (งานชุดก่อน) — ชุดนี้เสร็จและ commit แล้ว
- ไฟล์ที่ยังแก้ค้าง (uncommitted) มีแค่ไฟล์สถานะภายใน: `verification-ledger.tsv` และ `.orqen_chat.json` — ไม่ใช่โค้ดแอป

**2. งานใหม่ (Workspace Sync Repair — Local

Implement and verify 'Integration, Tests & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: ANDROID_KOTLIN_GRADLE | Build system: GRADLE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** OK หลังจากที่พวกคุณปรับแก้ทั้งหมดก่อนหน้านี้เสร็จคุณช่วยทำการปรับแก้อีกขั้นตอนสุดท้ายก่อนที่จะทำการ push ขึ้นgit main ให้คุณทำตามขั้นตอนสุดท้ายนี้ก่อน

เน้นย้ำว่าทุกขั้นตอนที่ผ่านมาทุกอย่างที่ฉันต้องการที่ผ่านมาให้มันเสร็จก่อนแล้วค่อยมาขั้นตอนสุดท้าย


ORQEN — FULL SYSTEM PRODUCTION READINESS & RELIABILITY MISSION

MISSION OBJECTIVE

ดำเนินการตรวจสอบ วิเคราะห์ แก้ไข และยกระดับโปรเจกต์ ORQEN-Harness ทั้งระบบให้มีความเสถียร พร้อมใช้งานจริง โดยเน้น Multi-Agent Reliability, Autonomous Recovery, Execution Continuity, Performance, Security และ Production Readiness

นี่คืองาน Implementation + Verification ไม่ใช่งาน Audit อย่างเดียว

คุณได้รับอนุญาตให้ตรวจสอบและแก้ไขโค้ดจริงภายใน Repository นี้ โดยต้องทำงานจนกว่าปัญหาที่ตรวจพบจะได้รับการแก้ไข หรือมีเหตุผลทางเทคนิคที่ชัดเจนว่าไม่สามารถดำเนินการต่อได้

ห้ามหยุดเพียงเพราะสร้างแผนเสร็จ หรือเขียนรายงานเสร็จ

---

PHASE 0 — PROJECT SAFETY & BASELINE

ก่อนเริ่มงาน:

1. Fetch และตรวจสอบ SHA ล่าสุดของ main branch
2. อ่าน ".orqen/" และเอกสารกฎการทำงานของโปรเจกต์ก่อนแก้ไข
3. ตรวจสอบ Git Status และห้ามเขียนทับงานที่ยังไม่ Commit
4. วิเคราะห์ Architecture และ Dependency ปัจจุบัน
5. สร้าง Baseline Report ระบุสถานะก่อนแก้ไข
6. สร้างรายการปัญหาโดยจัดลำดับ P0 / P1 / P2
7. แบ่งงานเป็น Part Files:
   - ".orqen/plan/part_01_baseline.md"
   - ".orqen/plan/part_02_agent_reliability.md"
   - ".orqen/plan/part_03_recovery.md"
   - ".orqen/plan/part_04_persistence.md"
   - ".orqen/plan/part_05_provider_tooling.md"
   - ".orqen/plan/part_06_security.md"
   - ".orqen/plan/part_07_performance.md"
   - ".orqen/plan/part_08_regression.md"

ห้ามสร้าง "plan.md" ไฟล์เดียวเพื่อรวมทุกงาน

PHASE 1 — MULTI-AGENT ENGINE RELIABILITY

ตรวจสอบระบบ Multi-Agent ทั้งหมด โดยเฉพาะ:

- Manager / Supervisor
- Developer Agent
- Reviewer Agent
- Tester / QA Agent
- Parallel Agent Execution
- Task Queue
- Agent Lifecycle
- Agent Communication
- Tool Execution Engine
- Agent State Management

ตรวจสอบปัญหาต่อไปนี้:

1. Agent หยุดทำงานโดยไม่มีเหตุผล
2. Agent ทำงานซ้ำโดยไม่จำเป็น
3. Agent ติด Infinite Loop
4. Agent รายงาน Completed ทั้งที่งานยังไม่เสร็จ
5. Agent สูญเสีย Context ระหว่าง Step
6. Supervisor ทำงานซ้ำแทน Developer
7. Reviewer และ Tester ไม่ได้รับข้อมูลที่จำเป็น
8. Parallel Execution เกิด Race Condition
9. Agent หนึ่งหยุดแล้วทำให้ Agent อื่นหยุดทั้งหมด
10. Task Status ไม่ตรงกับ Execution จริง

ปรับปรุงให้:

- แต่ละ Agent มี Lifecycle ที่ชัดเจน
- ทุก Task มีสถานะที่ตรวจสอบได้
- การเปลี่ยนสถานะต้องมีหลักฐาน
- Agent สามารถทำงานแยกจากกันได้
- ความล้มเหลวของ Agent หนึ่งไม่ทำให้ทั้ง Team ล่ม
- Supervisor ทำหน้าที่บริหารและประสานงาน ไม่ลงมือเขียนโค้ดแทน Developer โดยไม่มีเหตุผล
- รองรับ Agent สูงสุด 4 ตัวตามการตั้งค่าของผู้ใช้

PHASE 2 — AUTONOMOUS RECOVERY SYSTEM

ตรวจสอบและพัฒนาระบบ Recovery ให้สามารถจัดการปัญหาได้จริง

รองรับ:

- Model API Timeout
- Network Disconnect
- Stream Interrupted
- Empty Model Response
- Invalid Tool Call
- Tool Execution Failure
- Agent Crash
- App Process Death
- Task Interrupted
- SQLite Transaction Failure
- Provider Rate Limit
- Token Limit
- Missing Session ID

กำหนด Recovery Strategy:

1. ตรวจจับความผิดปกติ
2. บันทึกสถานะล่าสุด
3. จำแนกประเภทความผิดพลาด
4. เลือกวิธี Recovery ที่เหมาะสม
5. Retry เฉพาะส่วนที่ล้มเหลว
6. Resume จาก Checkpoint
7. ตรวจสอบผลลัพธ์หลัง Recovery
8. รายงานสถานะให้ Manager

ข้อกำหนดสำคัญ:

- ห้าม Retry แบบไม่มีขีดจำกัด
- ห้ามเริ่ม Task ใหม่เมื่อสามารถ Resume Task เดิมได้
- ป้องกัน Duplicate Tool Execution
- รองรับ Idempotency
- ใช้ Exponential Backoff พร้อม Jitter ตามประเภท Error
- มี Recovery Budget และ Circuit Breaker
- ต้องแยก Temporary Failure ออกจาก Permanent Failure
- ต้องไม่รายงาน Completed หากยังไม่มีหลักฐานยืนยัน

PHASE 3 — PERSISTENCE & CONTEXT CONTINUITY

ตรวจสอบระบบ Persistence ทั้งหมด

ต้องมั่นใจว่า:

- Task State ถูกบันทึกอย่างถูกต้อง
- Agent State สามารถกู้คืนได้
- Checkpoint ไม่สูญหาย
- Tool Call History สามารถตรวจสอบย้อนหลังได้
- Agent สามารถทำงานต่อจาก Step ก่อนหน้าได้
- Conversation Context ไม่หายระหว่าง Task
- Manager สามารถสร้าง Context สำหรับ Agent ที่กลับมาทำงานได้
- App Restart ไม่ทำให้ Task ที่กำลังทำงานสูญหาย

ตรวจสอบ SQLite:

- Database Transactions
- WAL Configuration
- Migration
- Foreign Keys
- Data Integrity
- Concurrent Access
- Crash Recovery

ห้ามเปลี่ยน Schema โดยไม่มี Migration และ Backward Compatibility ที่เหมาะสม

ต้องแยก Project Context ออกจากกันอย่างเด็ดขาด

Cross-Project Knowledge สามารถนำความรู้ทั่วไปมาใช้ได้ แต่ห้ามเปิดเผย Source Code, Credentials, Files หรือข้อมูลเฉพาะของ Project อื่น

PHASE 4 — PROVIDER & TOOL EXECUTION RELIABILITY

ตรวจสอบ Provider Adapters ทั้งหมดที่มีอยู่จริงในโปรเจกต์

รวมถึง:

- OpenAI / OpenCode
- Anthropic
- Gemini
- Provider อื่นที่ Repository รองรับ

ตรวจสอบ:

1. Streaming
2. Native Function Calling
3. Tool Schema Compatibility
4. Tool Result Handling
5. Context Continuity
6. Cancellation
7. Timeout
8. Retry
9. Usage Tracking
10. Session Management

OpenCode Session Requirement:

ทุก OpenCode Request ต้องส่ง "x-opencode-session" ตาม Contract ที่กำหนด รวมถึง Background Agent และ Sub-Agent

เพิ่ม Automated Tests เพื่อตรวจสอบทุก Execution Path

ห้ามสร้าง Session ID ใหม่โดยไม่จำเป็นระหว่างการทำงานต่อเนื่องของ Session เดิม

ห้ามแก้ปัญหาด้วยการปิด Session Validation

PHASE 5 — SECURITY & PERMISSION GUARD

ตรวจสอบ:

- AgentPermissionGuard
- Tool Permission
- File Access
- Shell Execution
- Git Operations
- Network Access
- MCP Access
- Secret Management
- Cross-Project Isolation

ข้อกำหนด:

1. ทุก Tool Execution ต้องผ่าน Permission Policy
2. Agent ไม่สามารถเพิ่มสิทธิ์ให้ตัวเอง
3. Manager สามารถมอบหมายสิทธิ์ได้เฉพาะภายในขอบเขตที่ได้รับอนุญาต
4. การกระทำที่มีความเสี่ยงสูงต้องขออนุมัติผู้ใช้
5. ห้ามบันทึก API Keys ลง Logs
6. ห้ามเข้าถึงไฟล์นอก Workspace โดยไม่มีสิทธิ์
7. MCP Server ต้องมีขอบเขตสิทธิ์ชัดเจน

ห้ามลด Security เพื่อแลกกับความเร็ว

PHASE 6 — PERFORMANCE & MEMORY OPTIMIZATION

เป้าหมายคือให้ ORQEN ทำงานได้ลื่นไหลบน Android แม้เปิดใช้งาน AI Team เป็นเวลานาน

ให้ความสำคัญกับโทรศัพท์ระดับ Xiaomi 15T Pro RAM 12 GB แต่ต้องออกแบบให้ใช้ทรัพยากรอย่างมีประสิทธิภาพบนอุปกรณ์ที่สเปกต่ำกว่าด้วย

ตรวจสอบ:

- Memory Leak
- Coroutine Leak
- Unbounded Flow Collection
- Excessive Recomposition
- Main Thread Blocking
- Database Query Performance
- Large Log Accumulation
- Excessive Object Allocation
- Image / File Viewer Memory
- Background Execution
- Agent Streaming Buffer
- WebSocket Lifecycle

ปรับปรุง:

- จำกัด Memory Growth
- ใช้ Pagination กับข้อมูลขนาดใหญ่
- ใช้ Lazy Loading
- จำกัด Log Retention
- ยกเลิก Coroutine ที่ไม่ใช้งาน
- ป้องกัน Duplicate Collectors
- ลด UI Recomposition ที่ไม่จำเป็น
- จำกัด Concurrent Requests ตามทรัพยากร
- ลดการเก็บข้อมูลซ้ำใน RAM

ห้ามใช้การเพิ่ม Memory Limit เป็นวิธีแก้ปัญหาหลัก

ต้องวัดผลก่อนและหลังปรับปรุง

PHASE 7 — AUTOMATED TESTING & REGRESSION

สร้างและปรับปรุง Automated Tests สำหรับทุกระบบสำคัญ

ต้องทดสอบ:

1. Multi-Agent Execution
2. Parallel Execution
3. Agent Failure Isolation
4. Supervisor Recovery
5. Model Disconnect
6. API Timeout
7. Streaming Interruption
8. Tool Calling
9. OpenCode Session Propagation
10. Task Resume
11. SQLite Crash Recovery
12. Permission Enforcement
13. Cross-Project Isolation
14. Memory Growth
15. Repeated Task Execution

สร้าง Fault Injection Tests โดยจำลอง:

- Network Offline
- API 429
- API 500
- Timeout
- Empty Response
- Malformed Tool Call
- Process Interruption
- Database Failure
- Partial Agent Completion

กำหนด Test Evidence ที่ตรวจสอบได้จริง:

- Test Name
- Execution Time
- Expected Result
- Actual Result
- Exit Code
- Failure Details
- Relevant Logs

ห้ามสร้าง Fake Test Results หรือ Mock ผลลัพธ์เพื่อทำให้ Test ผ่าน

ห้ามใช้ Timeout แบบกำหนดเวลาตายตัวเพื่อสรุปว่าการทดสอบทั้งหมดเสร็จแล้ว

ให้ทดสอบตามจำนวน Scenario ที่กำหนด เมื่อ Scenario ครบและมีหลักฐานครบแล้วจึงสรุปผล

สำหรับการทดสอบที่ต้องใช้โทรศัพท์จริง ให้แยกสถานะเป็น DEVICE-VERIFICATION-REQUIRED และห้ามอ้างว่าผ่านแล้ว

PHASE 8 — FINAL PRODUCTION READINESS

หลังแก้ไขทุก Phase:

1. รัน Unit Tests
2. รัน Integration Tests
3. รัน Regression Tests
4. รัน Static Analysis
5. รัน Android Lint
6. ตรวจสอบ Build
7. ตรวจสอบ Migration
8. ตรวจสอบ Git Diff
9. ตรวจสอบ Security Regression
10. ตรวจสอบ GitHub Actions

ใช้ GitHub Actions เป็นระบบ Build หลัก ห้าม Build APK ภายในโทรศัพท์หรือ Environment ของผู้ใช้

ห้ามเปลี่ยน Architecture โดยไม่จำเป็น

ห้ามเพิ่ม Feature ใหม่ที่ไม่เกี่ยวข้องกับภารกิจนี้

ห้ามลบฟังก์ชันเดิมเพียงเพื่อทำให้ Tests ผ่าน

ห้ามปิด Test หรือ Security Check เพื่อให้ CI เป็นสีเขียว

---

TEAM EXECUTION RULES

จัดทีมไม่เกิน 4 Agents:

- Manager: วางแผน แบ่งงาน ประสานงาน และตรวจสอบความคืบหน้า
- Developer: วิเคราะห์และแก้ไขโค้ด
- Reviewer: ตรวจสอบ Architecture, Code Quality และ Security
- Tester: ออกแบบและรัน Tests พร้อมเก็บ Evidence

Manager ต้องไม่เขียนโค้ดแทน Developer เป็นค่าเริ่มต้น

แต่ละ Part ต้องมี:

- Scope
- Assigned Agent
- Dependencies
- Implementation
- Verification
- Completion Evidence

สามารถทำงาน Parallel ได้เมื่อไม่มี Dependency หรือ File Conflict

ทุก Part ต้องได้รับการ Review ก่อนปิดงาน

หากพบปัญหาใหม่ระหว่างดำเนินงาน ให้เพิ่มลงใน Issue Registry และจัดลำดับความสำคัญใหม่

ห้ามสร้างงานซ้ำที่มีอยู่แล้ว

หาก Agent หยุดทำงาน ให้ Manager ตรวจสอบและ Resume จาก Checkpoint แทนการเริ่มงานใหม่ทั้งหมด

---

REPORTING REQUIREMENTS

บันทึกผลลงใน:

".orqen/reports/production-readiness/"

สร้างไฟล์:

- "00_EXECUTIVE_SUMMARY.md"
- "01_ARCHITECTURE_AUDIT.md"
- "02_AGENT_RELIABILITY.md"
- "03_RECOVERY_AUDIT.md"
- "04_PERSISTENCE_AUDIT.md"
- "05_PROVIDER_TOOL_AUDIT.md"
- "06_SECURITY_AUDIT.md"
- "07_PERFORMANCE_AUDIT.md"
- "08_TEST_RESULTS.md"
- "09_REMAINING_ISSUES.md"
- "10_PRODUCTION_READINESS.md"

ทุกข้อสรุปต้องมีหลักฐานอ้างอิงจาก Source Code, Test Results หรือ CI Logs

ใช้สถานะ:

- PASS: ผ่านการทดสอบพร้อมหลักฐาน
- FAIL: พบปัญหา
- FIXED: แก้ไขแล้วและทดสอบยืนยันแล้ว
- UNVERIFIED: ยังไม่มีหลักฐานเพียงพอ
- BLOCKED: มีข้อจำกัดที่ทำให้ดำเนินการต่อไม่ได้
- DEVICE-VERIFICATION-REQUIRED: ต้องทดสอบบนอุปกรณ์จริง

FINAL ACCEPTANCE CRITERIA

ภารกิจจะถือว่าเสร็จสมบูรณ์เมื่อ:

1. Critical Tests ผ่านทั้งหมด
2. ไม่มี P0 ที่ยังไม่ได้แก้ไข
3. Recovery ผ่าน Fault Injection Tests
4. Persistence และ Resume ผ่าน Integration Tests
5. OpenCode Session Propagation ผ่านทุกเส้นทาง
6. Permission Guard ครอบคลุมทุก Tool Execution Path
7. ไม่มี Critical Security Regression
8. Performance มีผลวัดก่อนและหลัง
9. GitHub Actions Build ผ่าน
10. Reviewer ยืนยันผล
11. Manager ตรวจสอบหลักฐานทั้งหมด
12. ปัญหาที่ต้องทดสอบบนอุปกรณ์จริงถูกระบุอย่างตรงไปตรงมา

หากไม่สามารถผ่านทุกข้อได้ ห้ามประกาศว่า Production Ready

ให้รายงานสิ่งที่ผ่าน สิ่งที่ไม่ผ่าน สิ่งที่แก้แล้ว และสิ่งที่ยังต้องดำเนินการอย่างชัดเจน

---

FINAL DIRECTIVE

เริ่มจาก PHASE 0 แล้วดำเนินงานต่อเนื่องตามลำดับ

อย่าหยุดเพียงเพราะวางแผนเสร็จ

อย่ารายงานความสำเร็จจากการแก้โค้ดโดยไม่มีผลทดสอบ

อย่าทำให้ระบบซับซ้อนขึ้นโดยไม่จำเป็น

เป้าหมายไม่ใช่การเพิ่มจำนวน Feature แต่คือการทำให้ ORQEN เป็น AI Development Team ที่ทำงานได้จริง ต่อเนื่อง เชื่อถือได้ กู้คืนตัวเองได้ และใช้ทรัพยากรอย่างมีประสิทธิภาพ

Think Together. Build Anything.

BEGIN EXECUTION.


พอขั้นตอนนี้เสร็จค่อยทำการ push ขึ้น git main

### Final Agreed Requirements & Decisions
- @Dev พวกคุณ push ไปใน git ไหน ขอลิ้งหน่อย
- 1. `40a9238` — `feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests` (ยังไม่ได้ push)
- 3. `d9cc743` — `ci: sync project and build/test with GitHub Actions` (ยังไม่ได้ push)
- `4091670` — `fix(intelligence-ui): use valid ExperienceCategory enum constants in DeveloperIntelligenceViewModelTest`
- 1. `40a9238` feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests
- 3. `d9cc743` ci: sync project and build/test with GitHub Actions
- โอเคถ้างั้นพวกคุณแก้ให้เสร็จก่อนแล้วค่อยทำการ push ทีเดียวเลย
- สรุปสถานะจริงจาก repo ให้ครับคุณ En ผมเช็กของจริงแล้ว และต้องรายงานตรงไปตรงมาว่า **งานยังไม่เสร็จ 100% จึงยังไม่ push ตามที่คุณสั่ง (แก้ให้เสร็จก่อนแล้ว push ทีเดียว)**

### Full Conversation Context (5 messages)
- Owner: @Dev พวกคุณ push ไปใน git ไหน ขอลิ้งหน่อย
- Dev: ครับคุณ En รีโป GitHub ที่โปรเจกต์นี้เชื่อมอยู่คือ:

- **Repository:** https://github.com/EnJirad/Orqen-Harness
- **Branch:** `main`

ผมเช็กสถานะจาก `git` ให้เพิ่มเติมด้วยครับ ตอนนี้ **3 commit ล่าสุดยังอยู่ที่เครื่อง (local) และยังไม่ได้ push ขึ้น GitHub** (`main` นำหน้า `origin/main` อยู่ 3 commits):

1. `40a9238` — `feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests` (ยังไม่ได้ push)
2. `19829bd` — `chore: sync from ORQEN AI Team` (ยังไม่ได้ push)
3. `d9cc743` — `ci: sync project and build/test with GitHub Actions` (ยังไม่ได้ push)

ส่วน commit ล่าสุด
- Specialist: ## ยืนยันจาก git จริงแล้วครับคุณ En

**ลิงก์ repo ที่ผูกไว้**
- `origin` → https://github.com/EnJirad/Orqen-Harness.git (ทั้ง fetch และ push ชี้ที่เดียวกัน)
- branch ที่ใช้งาน: `main`

**Push ไปแล้วหรือยัง — ยังไม่ push**

ผม fetch จาก origin ใหม่แล้ว เทียบกับของจริงบน GitHub:

| รายการ | สถานะ |
|---|---|
| `main` บนเครื่อง | `40a9238` |
| `origin/main` บน GitHub | `4091670` |
| สถานะ | `ahead 3` — นำหน้า 3 commits |

3 commits ที่ยังอยู่แต่ในเครื่อง:
1. `40a9238` feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests
2. `19829bd` chore: sync from ORQEN AI 
- Owner: โอเคถ้างั้นพวกคุณแก้ให้เสร็จก่อนแล้วค่อยทำการ push ทีเดียวเลย
- SPV: สรุปสถานะจริงจาก repo ให้ครับคุณ En ผมเช็กของจริงแล้ว และต้องรายงานตรงไปตรงมาว่า **งานยังไม่เสร็จ 100% จึงยังไม่ push ตามที่คุณสั่ง (แก้ให้เสร็จก่อนแล้ว push ทีเดียว)**

## สิ่งที่เช็กได้จริงตอนนี้

**1. Git ล่าสุด**
- `main` นำหน้า `origin/main` อยู่ 3 commits: `40a9238`, `19829bd`, `d9cc743`
- Commit ล่าสุด `40a9238` คืองาน **AI Office core simulation engine + domain models + unit tests** (งานชุดก่อน) — ชุดนี้เสร็จและ commit แล้ว
- ไฟล์ที่ยังแก้ค้าง (uncommitted) มีแค่ไฟล์สถานะภายใน: `verification-ledger.tsv` และ `.orqen_chat.json` — ไม่ใช่โค้ดแอป

**2. งานใหม่ (Workspace Sync Repair — Local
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
**Primary Objective:** OK หลังจากที่พวกคุณปรับแก้ทั้งหมดก่อนหน้านี้เสร็จคุณช่วยทำการปรับแก้อีกขั้นตอนสุดท้ายก่อนที่จะทำการ push ขึ้นgit main ให้คุณทำตามขั้นตอนสุดท้ายนี้ก่อน

เน้นย้ำว่าทุกขั้นตอนที่ผ่านมาทุกอย่างที่ฉันต้องการที่ผ่านมาให้มันเสร็จก่อนแล้วค่อยมาขั้นตอนสุดท้าย


ORQEN — FULL SYSTEM PRODUCTION READINESS & RELIABILITY MISSION

MISSION OBJECTIVE

ดำเนินการตรวจสอบ วิเคราะห์ แก้ไข และยกระดับโปรเจกต์ ORQEN-Harness ทั้งระบบให้มีความเสถียร พร้อมใช้งานจริง โดยเน้น Multi-Agent Reliability, Autonomous Recovery, Execution Continuity, Performance, Security และ Production Readiness

นี่คืองาน Implementation + Verification ไม่ใช่งาน Audit อย่างเดียว

คุณได้รับอนุญาตให้ตรวจสอบและแก้ไขโค้ดจริงภายใน Repository นี้ โดยต้องทำงานจนกว่าปัญหาที่ตรวจพบจะได้รับการแก้ไข หรือมีเหตุผลทางเทคนิคที่ชัดเจนว่าไม่สามารถดำเนินการต่อได้

ห้ามหยุดเพียงเพราะสร้างแผนเสร็จ หรือเขียนรายงานเสร็จ

---

PHASE 0 — PROJECT SAFETY & BASELINE

ก่อนเริ่มงาน:

1. Fetch และตรวจสอบ SHA ล่าสุดของ main branch
2. อ่าน ".orqen/" และเอกสารกฎการทำงานของโปรเจกต์ก่อนแก้ไข
3. ตรวจสอบ Git Status และห้ามเขียนทับงานที่ยังไม่ Commit
4. วิเคราะห์ Architecture และ Dependency ปัจจุบัน
5. สร้าง Baseline Report ระบุสถานะก่อนแก้ไข
6. สร้างรายการปัญหาโดยจัดลำดับ P0 / P1 / P2
7. แบ่งงานเป็น Part Files:
   - ".orqen/plan/part_01_baseline.md"
   - ".orqen/plan/part_02_agent_reliability.md"
   - ".orqen/plan/part_03_recovery.md"
   - ".orqen/plan/part_04_persistence.md"
   - ".orqen/plan/part_05_provider_tooling.md"
   - ".orqen/plan/part_06_security.md"
   - ".orqen/plan/part_07_performance.md"
   - ".orqen/plan/part_08_regression.md"

ห้ามสร้าง "plan.md" ไฟล์เดียวเพื่อรวมทุกงาน

PHASE 1 — MULTI-AGENT ENGINE RELIABILITY

ตรวจสอบระบบ Multi-Agent ทั้งหมด โดยเฉพาะ:

- Manager / Supervisor
- Developer Agent
- Reviewer Agent
- Tester / QA Agent
- Parallel Agent Execution
- Task Queue
- Agent Lifecycle
- Agent Communication
- Tool Execution Engine
- Agent State Management

ตรวจสอบปัญหาต่อไปนี้:

1. Agent หยุดทำงานโดยไม่มีเหตุผล
2. Agent ทำงานซ้ำโดยไม่จำเป็น
3. Agent ติด Infinite Loop
4. Agent รายงาน Completed ทั้งที่งานยังไม่เสร็จ
5. Agent สูญเสีย Context ระหว่าง Step
6. Supervisor ทำงานซ้ำแทน Developer
7. Reviewer และ Tester ไม่ได้รับข้อมูลที่จำเป็น
8. Parallel Execution เกิด Race Condition
9. Agent หนึ่งหยุดแล้วทำให้ Agent อื่นหยุดทั้งหมด
10. Task Status ไม่ตรงกับ Execution จริง

ปรับปรุงให้:

- แต่ละ Agent มี Lifecycle ที่ชัดเจน
- ทุก Task มีสถานะที่ตรวจสอบได้
- การเปลี่ยนสถานะต้องมีหลักฐาน
- Agent สามารถทำงานแยกจากกันได้
- ความล้มเหลวของ Agent หนึ่งไม่ทำให้ทั้ง Team ล่ม
- Supervisor ทำหน้าที่บริหารและประสานงาน ไม่ลงมือเขียนโค้ดแทน Developer โดยไม่มีเหตุผล
- รองรับ Agent สูงสุด 4 ตัวตามการตั้งค่าของผู้ใช้

PHASE 2 — AUTONOMOUS RECOVERY SYSTEM

ตรวจสอบและพัฒนาระบบ Recovery ให้สามารถจัดการปัญหาได้จริง

รองรับ:

- Model API Timeout
- Network Disconnect
- Stream Interrupted
- Empty Model Response
- Invalid Tool Call
- Tool Execution Failure
- Agent Crash
- App Process Death
- Task Interrupted
- SQLite Transaction Failure
- Provider Rate Limit
- Token Limit
- Missing Session ID

กำหนด Recovery Strategy:

1. ตรวจจับความผิดปกติ
2. บันทึกสถานะล่าสุด
3. จำแนกประเภทความผิดพลาด
4. เลือกวิธี Recovery ที่เหมาะสม
5. Retry เฉพาะส่วนที่ล้มเหลว
6. Resume จาก Checkpoint
7. ตรวจสอบผลลัพธ์หลัง Recovery
8. รายงานสถานะให้ Manager

ข้อกำหนดสำคัญ:

- ห้าม Retry แบบไม่มีขีดจำกัด
- ห้ามเริ่ม Task ใหม่เมื่อสามารถ Resume Task เดิมได้
- ป้องกัน Duplicate Tool Execution
- รองรับ Idempotency
- ใช้ Exponential Backoff พร้อม Jitter ตามประเภท Error
- มี Recovery Budget และ Circuit Breaker
- ต้องแยก Temporary Failure ออกจาก Permanent Failure
- ต้องไม่รายงาน Completed หากยังไม่มีหลักฐานยืนยัน

PHASE 3 — PERSISTENCE & CONTEXT CONTINUITY

ตรวจสอบระบบ Persistence ทั้งหมด

ต้องมั่นใจว่า:

- Task State ถูกบันทึกอย่างถูกต้อง
- Agent State สามารถกู้คืนได้
- Checkpoint ไม่สูญหาย
- Tool Call History สามารถตรวจสอบย้อนหลังได้
- Agent สามารถทำงานต่อจาก Step ก่อนหน้าได้
- Conversation Context ไม่หายระหว่าง Task
- Manager สามารถสร้าง Context สำหรับ Agent ที่กลับมาทำงานได้
- App Restart ไม่ทำให้ Task ที่กำลังทำงานสูญหาย

ตรวจสอบ SQLite:

- Database Transactions
- WAL Configuration
- Migration
- Foreign Keys
- Data Integrity
- Concurrent Access
- Crash Recovery

ห้ามเปลี่ยน Schema โดยไม่มี Migration และ Backward Compatibility ที่เหมาะสม

ต้องแยก Project Context ออกจากกันอย่างเด็ดขาด

Cross-Project Knowledge สามารถนำความรู้ทั่วไปมาใช้ได้ แต่ห้ามเปิดเผย Source Code, Credentials, Files หรือข้อมูลเฉพาะของ Project อื่น

PHASE 4 — PROVIDER & TOOL EXECUTION RELIABILITY

ตรวจสอบ Provider Adapters ทั้งหมดที่มีอยู่จริงในโปรเจกต์

รวมถึง:

- OpenAI / OpenCode
- Anthropic
- Gemini
- Provider อื่นที่ Repository รองรับ

ตรวจสอบ:

1. Streaming
2. Native Function Calling
3. Tool Schema Compatibility
4. Tool Result Handling
5. Context Continuity
6. Cancellation
7. Timeout
8. Retry
9. Usage Tracking
10. Session Management

OpenCode Session Requirement:

ทุก OpenCode Request ต้องส่ง "x-opencode-session" ตาม Contract ที่กำหนด รวมถึง Background Agent และ Sub-Agent

เพิ่ม Automated Tests เพื่อตรวจสอบทุก Execution Path

ห้ามสร้าง Session ID ใหม่โดยไม่จำเป็นระหว่างการทำงานต่อเนื่องของ Session เดิม

ห้ามแก้ปัญหาด้วยการปิด Session Validation

PHASE 5 — SECURITY & PERMISSION GUARD

ตรวจสอบ:

- AgentPermissionGuard
- Tool Permission
- File Access
- Shell Execution
- Git Operations
- Network Access
- MCP Access
- Secret Management
- Cross-Project Isolation

ข้อกำหนด:

1. ทุก Tool Execution ต้องผ่าน Permission Policy
2. Agent ไม่สามารถเพิ่มสิทธิ์ให้ตัวเอง
3. Manager สามารถมอบหมายสิทธิ์ได้เฉพาะภายในขอบเขตที่ได้รับอนุญาต
4. การกระทำที่มีความเสี่ยงสูงต้องขออนุมัติผู้ใช้
5. ห้ามบันทึก API Keys ลง Logs
6. ห้ามเข้าถึงไฟล์นอก Workspace โดยไม่มีสิทธิ์
7. MCP Server ต้องมีขอบเขตสิทธิ์ชัดเจน

ห้ามลด Security เพื่อแลกกับความเร็ว

PHASE 6 — PERFORMANCE & MEMORY OPTIMIZATION

เป้าหมายคือให้ ORQEN ทำงานได้ลื่นไหลบน Android แม้เปิดใช้งาน AI Team เป็นเวลานาน

ให้ความสำคัญกับโทรศัพท์ระดับ Xiaomi 15T Pro RAM 12 GB แต่ต้องออกแบบให้ใช้ทรัพยากรอย่างมีประสิทธิภาพบนอุปกรณ์ที่สเปกต่ำกว่าด้วย

ตรวจสอบ:

- Memory Leak
- Coroutine Leak
- Unbounded Flow Collection
- Excessive Recomposition
- Main Thread Blocking
- Database Query Performance
- Large Log Accumulation
- Excessive Object Allocation
- Image / File Viewer Memory
- Background Execution
- Agent Streaming Buffer
- WebSocket Lifecycle

ปรับปรุง:

- จำกัด Memory Growth
- ใช้ Pagination กับข้อมูลขนาดใหญ่
- ใช้ Lazy Loading
- จำกัด Log Retention
- ยกเลิก Coroutine ที่ไม่ใช้งาน
- ป้องกัน Duplicate Collectors
- ลด UI Recomposition ที่ไม่จำเป็น
- จำกัด Concurrent Requests ตามทรัพยากร
- ลดการเก็บข้อมูลซ้ำใน RAM

ห้ามใช้การเพิ่ม Memory Limit เป็นวิธีแก้ปัญหาหลัก

ต้องวัดผลก่อนและหลังปรับปรุง

PHASE 7 — AUTOMATED TESTING & REGRESSION

สร้างและปรับปรุง Automated Tests สำหรับทุกระบบสำคัญ

ต้องทดสอบ:

1. Multi-Agent Execution
2. Parallel Execution
3. Agent Failure Isolation
4. Supervisor Recovery
5. Model Disconnect
6. API Timeout
7. Streaming Interruption
8. Tool Calling
9. OpenCode Session Propagation
10. Task Resume
11. SQLite Crash Recovery
12. Permission Enforcement
13. Cross-Project Isolation
14. Memory Growth
15. Repeated Task Execution

สร้าง Fault Injection Tests โดยจำลอง:

- Network Offline
- API 429
- API 500
- Timeout
- Empty Response
- Malformed Tool Call
- Process Interruption
- Database Failure
- Partial Agent Completion

กำหนด Test Evidence ที่ตรวจสอบได้จริง:

- Test Name
- Execution Time
- Expected Result
- Actual Result
- Exit Code
- Failure Details
- Relevant Logs

ห้ามสร้าง Fake Test Results หรือ Mock ผลลัพธ์เพื่อทำให้ Test ผ่าน

ห้ามใช้ Timeout แบบกำหนดเวลาตายตัวเพื่อสรุปว่าการทดสอบทั้งหมดเสร็จแล้ว

ให้ทดสอบตามจำนวน Scenario ที่กำหนด เมื่อ Scenario ครบและมีหลักฐานครบแล้วจึงสรุปผล

สำหรับการทดสอบที่ต้องใช้โทรศัพท์จริง ให้แยกสถานะเป็น DEVICE-VERIFICATION-REQUIRED และห้ามอ้างว่าผ่านแล้ว

PHASE 8 — FINAL PRODUCTION READINESS

หลังแก้ไขทุก Phase:

1. รัน Unit Tests
2. รัน Integration Tests
3. รัน Regression Tests
4. รัน Static Analysis
5. รัน Android Lint
6. ตรวจสอบ Build
7. ตรวจสอบ Migration
8. ตรวจสอบ Git Diff
9. ตรวจสอบ Security Regression
10. ตรวจสอบ GitHub Actions

ใช้ GitHub Actions เป็นระบบ Build หลัก ห้าม Build APK ภายในโทรศัพท์หรือ Environment ของผู้ใช้

ห้ามเปลี่ยน Architecture โดยไม่จำเป็น

ห้ามเพิ่ม Feature ใหม่ที่ไม่เกี่ยวข้องกับภารกิจนี้

ห้ามลบฟังก์ชันเดิมเพียงเพื่อทำให้ Tests ผ่าน

ห้ามปิด Test หรือ Security Check เพื่อให้ CI เป็นสีเขียว

---

TEAM EXECUTION RULES

จัดทีมไม่เกิน 4 Agents:

- Manager: วางแผน แบ่งงาน ประสานงาน และตรวจสอบความคืบหน้า
- Developer: วิเคราะห์และแก้ไขโค้ด
- Reviewer: ตรวจสอบ Architecture, Code Quality และ Security
- Tester: ออกแบบและรัน Tests พร้อมเก็บ Evidence

Manager ต้องไม่เขียนโค้ดแทน Developer เป็นค่าเริ่มต้น

แต่ละ Part ต้องมี:

- Scope
- Assigned Agent
- Dependencies
- Implementation
- Verification
- Completion Evidence

สามารถทำงาน Parallel ได้เมื่อไม่มี Dependency หรือ File Conflict

ทุก Part ต้องได้รับการ Review ก่อนปิดงาน

หากพบปัญหาใหม่ระหว่างดำเนินงาน ให้เพิ่มลงใน Issue Registry และจัดลำดับความสำคัญใหม่

ห้ามสร้างงานซ้ำที่มีอยู่แล้ว

หาก Agent หยุดทำงาน ให้ Manager ตรวจสอบและ Resume จาก Checkpoint แทนการเริ่มงานใหม่ทั้งหมด

---

REPORTING REQUIREMENTS

บันทึกผลลงใน:

".orqen/reports/production-readiness/"

สร้างไฟล์:

- "00_EXECUTIVE_SUMMARY.md"
- "01_ARCHITECTURE_AUDIT.md"
- "02_AGENT_RELIABILITY.md"
- "03_RECOVERY_AUDIT.md"
- "04_PERSISTENCE_AUDIT.md"
- "05_PROVIDER_TOOL_AUDIT.md"
- "06_SECURITY_AUDIT.md"
- "07_PERFORMANCE_AUDIT.md"
- "08_TEST_RESULTS.md"
- "09_REMAINING_ISSUES.md"
- "10_PRODUCTION_READINESS.md"

ทุกข้อสรุปต้องมีหลักฐานอ้างอิงจาก Source Code, Test Results หรือ CI Logs

ใช้สถานะ:

- PASS: ผ่านการทดสอบพร้อมหลักฐาน
- FAIL: พบปัญหา
- FIXED: แก้ไขแล้วและทดสอบยืนยันแล้ว
- UNVERIFIED: ยังไม่มีหลักฐานเพียงพอ
- BLOCKED: มีข้อจำกัดที่ทำให้ดำเนินการต่อไม่ได้
- DEVICE-VERIFICATION-REQUIRED: ต้องทดสอบบนอุปกรณ์จริง

FINAL ACCEPTANCE CRITERIA

ภารกิจจะถือว่าเสร็จสมบูรณ์เมื่อ:

1. Critical Tests ผ่านทั้งหมด
2. ไม่มี P0 ที่ยังไม่ได้แก้ไข
3. Recovery ผ่าน Fault Injection Tests
4. Persistence และ Resume ผ่าน Integration Tests
5. OpenCode Session Propagation ผ่านทุกเส้นทาง
6. Permission Guard ครอบคลุมทุก Tool Execution Path
7. ไม่มี Critical Security Regression
8. Performance มีผลวัดก่อนและหลัง
9. GitHub Actions Build ผ่าน
10. Reviewer ยืนยันผล
11. Manager ตรวจสอบหลักฐานทั้งหมด
12. ปัญหาที่ต้องทดสอบบนอุปกรณ์จริงถูกระบุอย่างตรงไปตรงมา

หากไม่สามารถผ่านทุกข้อได้ ห้ามประกาศว่า Production Ready

ให้รายงานสิ่งที่ผ่าน สิ่งที่ไม่ผ่าน สิ่งที่แก้แล้ว และสิ่งที่ยังต้องดำเนินการอย่างชัดเจน

---

FINAL DIRECTIVE

เริ่มจาก PHASE 0 แล้วดำเนินงานต่อเนื่องตามลำดับ

อย่าหยุดเพียงเพราะวางแผนเสร็จ

อย่ารายงานความสำเร็จจากการแก้โค้ดโดยไม่มีผลทดสอบ

อย่าทำให้ระบบซับซ้อนขึ้นโดยไม่จำเป็น

เป้าหมายไม่ใช่การเพิ่มจำนวน Feature แต่คือการทำให้ ORQEN เป็น AI Development Team ที่ทำงานได้จริง ต่อเนื่อง เชื่อถือได้ กู้คืนตัวเองได้ และใช้ทรัพยากรอย่างมีประสิทธิภาพ

Think Together. Build Anything.

BEGIN EXECUTION.


พอขั้นตอนนี้เสร็จค่อยทำการ push ขึ้น git main

### Final Agreed Requirements & Decisions
- @Dev พวกคุณ push ไปใน git ไหน ขอลิ้งหน่อย
- 1. `40a9238` — `feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests` (ยังไม่ได้ push)
- 3. `d9cc743` — `ci: sync project and build/test with GitHub Actions` (ยังไม่ได้ push)
- `4091670` — `fix(intelligence-ui): use valid ExperienceCategory enum constants in DeveloperIntelligenceViewModelTest`
- 1. `40a9238` feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests
- 3. `d9cc743` ci: sync project and build/test with GitHub Actions
- โอเคถ้างั้นพวกคุณแก้ให้เสร็จก่อนแล้วค่อยทำการ push ทีเดียวเลย
- สรุปสถานะจริงจาก repo ให้ครับคุณ En ผมเช็กของจริงแล้ว และต้องรายงานตรงไปตรงมาว่า **งานยังไม่เสร็จ 100% จึงยังไม่ push ตามที่คุณสั่ง (แก้ให้เสร็จก่อนแล้ว push ทีเดียว)**

### Full Conversation Context (5 messages)
- Owner: @Dev พวกคุณ push ไปใน git ไหน ขอลิ้งหน่อย
- Dev: ครับคุณ En รีโป GitHub ที่โปรเจกต์นี้เชื่อมอยู่คือ:

- **Repository:** https://github.com/EnJirad/Orqen-Harness
- **Branch:** `main`

ผมเช็กสถานะจาก `git` ให้เพิ่มเติมด้วยครับ ตอนนี้ **3 commit ล่าสุดยังอยู่ที่เครื่อง (local) และยังไม่ได้ push ขึ้น GitHub** (`main` นำหน้า `origin/main` อยู่ 3 commits):

1. `40a9238` — `feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests` (ยังไม่ได้ push)
2. `19829bd` — `chore: sync from ORQEN AI Team` (ยังไม่ได้ push)
3. `d9cc743` — `ci: sync project and build/test with GitHub Actions` (ยังไม่ได้ push)

ส่วน commit ล่าสุด
- Specialist: ## ยืนยันจาก git จริงแล้วครับคุณ En

**ลิงก์ repo ที่ผูกไว้**
- `origin` → https://github.com/EnJirad/Orqen-Harness.git (ทั้ง fetch และ push ชี้ที่เดียวกัน)
- branch ที่ใช้งาน: `main`

**Push ไปแล้วหรือยัง — ยังไม่ push**

ผม fetch จาก origin ใหม่แล้ว เทียบกับของจริงบน GitHub:

| รายการ | สถานะ |
|---|---|
| `main` บนเครื่อง | `40a9238` |
| `origin/main` บน GitHub | `4091670` |
| สถานะ | `ahead 3` — นำหน้า 3 commits |

3 commits ที่ยังอยู่แต่ในเครื่อง:
1. `40a9238` feat(ai-office): implement AI Office core simulation engine, domain models, and unit tests
2. `19829bd` chore: sync from ORQEN AI 
- Owner: โอเคถ้างั้นพวกคุณแก้ให้เสร็จก่อนแล้วค่อยทำการ push ทีเดียวเลย
- SPV: สรุปสถานะจริงจาก repo ให้ครับคุณ En ผมเช็กของจริงแล้ว และต้องรายงานตรงไปตรงมาว่า **งานยังไม่เสร็จ 100% จึงยังไม่ push ตามที่คุณสั่ง (แก้ให้เสร็จก่อนแล้ว push ทีเดียว)**

## สิ่งที่เช็กได้จริงตอนนี้

**1. Git ล่าสุด**
- `main` นำหน้า `origin/main` อยู่ 3 commits: `40a9238`, `19829bd`, `d9cc743`
- Commit ล่าสุด `40a9238` คืองาน **AI Office core simulation engine + domain models + unit tests** (งานชุดก่อน) — ชุดนี้เสร็จและ commit แล้ว
- ไฟล์ที่ยังแก้ค้าง (uncommitted) มีแค่ไฟล์สถานะภายใน: `verification-ledger.tsv` และ `.orqen_chat.json` — ไม่ใช่โค้ดแอป

**2. งานใหม่ (Workspace Sync Repair — Local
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

# Part 3: Integration, Tests & APK Build

- **Part ID:** `part-3`
- **Plan ID:** `plan-5f72dbfe` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** part-1, part-2

## Objective & Scope
Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** เพิ่มอีกระบบให้ทำการหลังจากทำงานเสร็จให้ทำการรอ ก็คือหลังจาก push ขึ้นgit เพื่อ บิ้ว apk 
ให้ทำการรอบบิ้วให้เสร็จ แล้วโหลด apk มาไว้ในเครื่องเรา แล้วเอามาแสดงให้เรากดติดตั้ง หรือโหลด

และอีกเรื่องให้ใช้ พื้นที่ทำงาน ในเครื่องเราเป็น หลัก ในโปรเจคเราอ่ะ 
ไม่ควรใช้

ต้องการให้แก้ให้แบบแสดงสถานะให้มันถูกต้องอ่ะก็คือโฟลเดอร์ที่อยู่ด้านบนสุดอ่ะถ้าไฟล์ในนั้นถูกแก้ใช่ไหมให้โฟลเดอร์ที่อยู่ด้านบนสุดแสดงสถานะเป็นถูกแก้ล่าสุดอะไรแบบนี้
และแก้ปัญหาหนึ่งก็คือเวลาเราทำงานกดเข้ามาใน project แล้วมันจะเริ่มทำงานต่อจากเดิมแต่ฉันอยากรู้ว่าทั้งๆที่ฉันทำงานสำเร็จไปแล้วก็คือ AI ทำงานสำเร็จไปแล้วแต่พอกลับมามันก็บอกว่ามีงานค้างแล้วมันก็เริ่มทำต่อให้เราคือเราสามารถทำยังไงได้บ้างให้มันแบบที่จะแก้ปัญหาเรื่องนี้ได้แล้วก็ช่วยปรับปรุงส่งแชทกับปุ่มอัพโหลดไฟล์หรือรูปแทนที่จะเป็นกรอบวงกลมให้มันกลายเป็นกรอบสี่เหลี่ยมขอบม้วนๆ

และช่วยเพิ่มขั้นตอนก็คือหลังจากที่ทำงานครบเสร็จทั้งหมดหลังจากที่แจ้งงานเสร็จสมบูรณ์แล้วให้ทำการสรุปว่าทำอะไรไปบ้างเป็นหัวข้อว่ามีอะไรบ้างที่ทำในแต่ละหัวข้อสรุปให้เราทั้งหมดที่ทำให้ด้วยแล้วก็ช่วยปรับพวกกรอบที่มันเป็นกรอบไอคอนน่ะที่มันเป็นวงกลมให้มันออกเป็นสี่เหลี่ยมขอบมนๆให้หมดเลยเพราะฉันชอบแบบนั้นคือทุกอันเลยปรับเป็นสี่เหลี่ยมขอบมนๆให้หมด

### Final Agreed Requirements & Decisions
- แล้วไฟล์ที่แก้ไปทั้งหมดอยู่ที่ไหน ขอที่อยู่ แบบนี้ด้วย โฟลเดอร์/โฟลเดอร์/ไฟล์
- แล้วทำไมไม่มีไฟล์ใน โฟลเดอร์ โปรเจคที่เราสามารถเข้าถึงได้จาก แถบ ไฟล์ มีการอัพเดทอะไรเลย
- `.ai/agent-swarm/implementation-plan.md`
- ## สรุป
- หากต้องการให้ผมเปิดไฟล์โค้ดที่แก้ให้ดูเนื้อหาจริง (เช่น การแก้ parse 402/quota) หรือต้องการให้สรุป diff ของ 2 ไฟล์นั้น บอกได้เลยครับ En

### Full Conversation Context (2 messages)
- Owner: แล้วไฟล์ที่แก้ไปทั้งหมดอยู่ที่ไหน ขอที่อยู่ แบบนี้ด้วย โฟลเดอร์/โฟลเดอร์/ไฟล์

แล้วทำไมไม่มีไฟล์ใน โฟลเดอร์ โปรเจคที่เราสามารถเข้าถึงได้จาก แถบ ไฟล์ มีการอัพเดทอะไรเลย
- SPV: รายงานครับ En — ผมตรวจสอบจาก git log และไฟล์จริงใน workspace แล้ว นี่คือคำตอบตรง ๆ ตามที่ถาม

## 1. ไฟล์ที่แก้ไขทั้งหมดอยู่ที่ไหน (ที่อยู่แบบ โฟลเดอร์/โฟลเดอร์/ไฟล์)

ไฟล์โค้ดจริงที่ถูกแก้ไขในงานชุดล่าสุด (commit `2d36d8a` ถึง `1563da7`) มี 2 ไฟล์:

**ไฟล์โค้ดหลัก (source code):**
- `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`
- `app/src/test/java/com/jarves/mh/multiagent/engine/ReviewProtocolTest.kt`

**ไฟล์เอกสาร/รายงานที่อัปเดตตาม (5 ไฟล์):**
- `.ai/agent-swarm/benchmark.md`
- `.ai/agent-swarm/implementation-plan.md`
- `.ai/agent-swarm/known-issues.md`
- `.ai/agent-

--- SPV SYNTHESIZED PLAN ---
รายงานครับ En — ตรวจสอบ workspace จริงแล้ว สรุปสถานะ + แผนงานชุดนี้ให้ชัด ๆ เลย

## 1. สถานะปัจจุบันของ workspace

**เสร็จแล้วจากงานก่อนหน้า (ตรวจสอบผ่าน CI จริง):**
- งาน T-FF2EDD49 (แก้ model switch / 402 quota) ปิดสมบูรณ์ที่ commit `1563da7` — CI run 46999916916 ผ่านทั้ง test + build
- ไฟล์โค้ดที่เกี่ยว: `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`, `engine/AutonomousSupervisorEngine.kt` (และ test คู่กัน)

**ที่ยังค้าง (สิ่งที่ En รายงานมาและยังไม่ได้แก้):**
- งาน T-98968750 ค้าง 0/6 ขั้นตอน — นี่คืองานชุดใหม่ที่ En เพิ่งส่งมา ผมจะรีเซ็ตแผนใหม่ตามด้านล่างนี้ ไม่ทำต่อจากแผนเก่าที่ล้าสมัยแล้ว
- ปัญหา "กลับเข้าโปรเจกต์แล้วบอกว่ามีงานค้างทั้งที่ทำเสร็จแล้ว" — สาเหตุคือ state file `.orqen/state/execution.json` ไม่ถูก mark ว่า done แบบถาวร ต้องแก้ที่ recovery logic

## 2. แผนงานชุดนี้ (รีจัดใหม่ให้ชัด)

**เป้าหมาย A — ระบบรอ build แล้วดาวน์โหลด APK มาติดตั้ง:**
- หลัง push → ให้ระบบ poll สถานะ GitHub Actions run (`android-build` workflow มี artifact ชื่อ `orqen-online-debug-apk` อยู่แล้ว ผมเช็คแล้ว)
- เมื่อ build สำเร็จ → ดาวน์โหลด APK มาเก็บในพื้นที่แอปของเรา (`filesDir/downloads/`) ผ่าน Dispatchers.IO ไม่ block Main thread
- แสดงการ์ดแจ้งในแชท: ไอคอน vector + สถานะ (รอ build / กำลังโหลด / พร้อมติดตั้ง) + ปุ่ม "ติดตั้ง" (ผ่าน FileProvider — ต้องลงทะเบียน path ใน `res/xml/` และ manifest ให้ครบ)
- ไฟล์ที่เกี่ยว: `engine/`, ไฟล์ใหม่ `ApkDeliveryManager.kt`, UI การ์ดใน `CentralGroupChatScreen.kt`, `AndroidManifest.xml`, `res/xml/`

**เป้าหมาย B — ใช้พื้นที่ทำงานในเครื่องเป็นหลัก:**
- ทุกไฟล์โปรเจกต์/สถานะ/ผลงาน ให้เก็บและอ่านจาก local workspace ของเครื่อง En เป็น source of truth เท่านั้น ไม่พึ่ง remote workspace เป็นหลัก

**เป้าหมาย C — สถานะโฟลเดอร์ถูกแก้ล่าสุด:**
- โฟลเดอร์บนสุดในแถบไฟล์ ต้องแสดงสถานะ "แก้ล่าสุด" จากไฟล์ลูกที่ถูกแก้ล่าสุดจริง (recursive timestamp) — แก้ที่ตัว file-tree state ใน UI

**เป้าหมาย D — แก้ปัญหา "งานค้างทั้งที่เสร็จแล้ว":**
- เมื่อ task ทำเสร็จ 100% ให้ commit สถานะ done ลง state file แบบถาวรทันที และตอนกลับเข้ามา recovery ต้องเช็คสถานะสุดท้ายก่อน — ถ้า done แล้วห้ามรีสตาร์ทงานซ้ำ ต้องแสดงสรุปงานเดิมแทน

**เป้าหมาย E — หลังงานเสร็จ ให้สรุปเป็นหัวข้อ:**
- เมื่อแจ้งงานเสร็จสมบูรณ์ ให้สรุปอัตโนมัติเป็นหัวข้อว่าทำอะไรไปบ้าง + รายการไฟล์ที่แก้แบบ `โฟลเดอร์/โฟลเดอร์/ไฟล์` ครบทุกไฟล์

**เป้าหมาย F — UI ปรับกรอบทั้งหมดเป็นสี่เหลี่ยมขอบมน:**
- กรอบไอคอนวงกลมทุกตำแหน่ง (แชท, ปุ่มอัปโหลดไฟล์/รูป, สถานะ, แถบไฟล์) เปลี่ยนเป

Implement and verify 'Integration, Tests & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** เพิ่มอีกระบบให้ทำการหลังจากทำงานเสร็จให้ทำการรอ ก็คือหลังจาก push ขึ้นgit เพื่อ บิ้ว apk 
ให้ทำการรอบบิ้วให้เสร็จ แล้วโหลด apk มาไว้ในเครื่องเรา แล้วเอามาแสดงให้เรากดติดตั้ง หรือโหลด

และอีกเรื่องให้ใช้ พื้นที่ทำงาน ในเครื่องเราเป็น หลัก ในโปรเจคเราอ่ะ 
ไม่ควรใช้

ต้องการให้แก้ให้แบบแสดงสถานะให้มันถูกต้องอ่ะก็คือโฟลเดอร์ที่อยู่ด้านบนสุดอ่ะถ้าไฟล์ในนั้นถูกแก้ใช่ไหมให้โฟลเดอร์ที่อยู่ด้านบนสุดแสดงสถานะเป็นถูกแก้ล่าสุดอะไรแบบนี้
และแก้ปัญหาหนึ่งก็คือเวลาเราทำงานกดเข้ามาใน project แล้วมันจะเริ่มทำงานต่อจากเดิมแต่ฉันอยากรู้ว่าทั้งๆที่ฉันทำงานสำเร็จไปแล้วก็คือ AI ทำงานสำเร็จไปแล้วแต่พอกลับมามันก็บอกว่ามีงานค้างแล้วมันก็เริ่มทำต่อให้เราคือเราสามารถทำยังไงได้บ้างให้มันแบบที่จะแก้ปัญหาเรื่องนี้ได้แล้วก็ช่วยปรับปรุงส่งแชทกับปุ่มอัพโหลดไฟล์หรือรูปแทนที่จะเป็นกรอบวงกลมให้มันกลายเป็นกรอบสี่เหลี่ยมขอบม้วนๆ

และช่วยเพิ่มขั้นตอนก็คือหลังจากที่ทำงานครบเสร็จทั้งหมดหลังจากที่แจ้งงานเสร็จสมบูรณ์แล้วให้ทำการสรุปว่าทำอะไรไปบ้างเป็นหัวข้อว่ามีอะไรบ้างที่ทำในแต่ละหัวข้อสรุปให้เราทั้งหมดที่ทำให้ด้วยแล้วก็ช่วยปรับพวกกรอบที่มันเป็นกรอบไอคอนน่ะที่มันเป็นวงกลมให้มันออกเป็นสี่เหลี่ยมขอบมนๆให้หมดเลยเพราะฉันชอบแบบนั้นคือทุกอันเลยปรับเป็นสี่เหลี่ยมขอบมนๆให้หมด

### Final Agreed Requirements & Decisions
- แล้วไฟล์ที่แก้ไปทั้งหมดอยู่ที่ไหน ขอที่อยู่ แบบนี้ด้วย โฟลเดอร์/โฟลเดอร์/ไฟล์
- แล้วทำไมไม่มีไฟล์ใน โฟลเดอร์ โปรเจคที่เราสามารถเข้าถึงได้จาก แถบ ไฟล์ มีการอัพเดทอะไรเลย
- `.ai/agent-swarm/implementation-plan.md`
- ## สรุป
- หากต้องการให้ผมเปิดไฟล์โค้ดที่แก้ให้ดูเนื้อหาจริง (เช่น การแก้ parse 402/quota) หรือต้องการให้สรุป diff ของ 2 ไฟล์นั้น บอกได้เลยครับ En

### Full Conversation Context (2 messages)
- Owner: แล้วไฟล์ที่แก้ไปทั้งหมดอยู่ที่ไหน ขอที่อยู่ แบบนี้ด้วย โฟลเดอร์/โฟลเดอร์/ไฟล์

แล้วทำไมไม่มีไฟล์ใน โฟลเดอร์ โปรเจคที่เราสามารถเข้าถึงได้จาก แถบ ไฟล์ มีการอัพเดทอะไรเลย
- SPV: รายงานครับ En — ผมตรวจสอบจาก git log และไฟล์จริงใน workspace แล้ว นี่คือคำตอบตรง ๆ ตามที่ถาม

## 1. ไฟล์ที่แก้ไขทั้งหมดอยู่ที่ไหน (ที่อยู่แบบ โฟลเดอร์/โฟลเดอร์/ไฟล์)

ไฟล์โค้ดจริงที่ถูกแก้ไขในงานชุดล่าสุด (commit `2d36d8a` ถึง `1563da7`) มี 2 ไฟล์:

**ไฟล์โค้ดหลัก (source code):**
- `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`
- `app/src/test/java/com/jarves/mh/multiagent/engine/ReviewProtocolTest.kt`

**ไฟล์เอกสาร/รายงานที่อัปเดตตาม (5 ไฟล์):**
- `.ai/agent-swarm/benchmark.md`
- `.ai/agent-swarm/implementation-plan.md`
- `.ai/agent-swarm/known-issues.md`
- `.ai/agent-

--- SPV SYNTHESIZED PLAN ---
รายงานครับ En — ตรวจสอบ workspace จริงแล้ว สรุปสถานะ + แผนงานชุดนี้ให้ชัด ๆ เลย

## 1. สถานะปัจจุบันของ workspace

**เสร็จแล้วจากงานก่อนหน้า (ตรวจสอบผ่าน CI จริง):**
- งาน T-FF2EDD49 (แก้ model switch / 402 quota) ปิดสมบูรณ์ที่ commit `1563da7` — CI run 46999916916 ผ่านทั้ง test + build
- ไฟล์โค้ดที่เกี่ยว: `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`, `engine/AutonomousSupervisorEngine.kt` (และ test คู่กัน)

**ที่ยังค้าง (สิ่งที่ En รายงานมาและยังไม่ได้แก้):**
- งาน T-98968750 ค้าง 0/6 ขั้นตอน — นี่คืองานชุดใหม่ที่ En เพิ่งส่งมา ผมจะรีเซ็ตแผนใหม่ตามด้านล่างนี้ ไม่ทำต่อจากแผนเก่าที่ล้าสมัยแล้ว
- ปัญหา "กลับเข้าโปรเจกต์แล้วบอกว่ามีงานค้างทั้งที่ทำเสร็จแล้ว" — สาเหตุคือ state file `.orqen/state/execution.json` ไม่ถูก mark ว่า done แบบถาวร ต้องแก้ที่ recovery logic

## 2. แผนงานชุดนี้ (รีจัดใหม่ให้ชัด)

**เป้าหมาย A — ระบบรอ build แล้วดาวน์โหลด APK มาติดตั้ง:**
- หลัง push → ให้ระบบ poll สถานะ GitHub Actions run (`android-build` workflow มี artifact ชื่อ `orqen-online-debug-apk` อยู่แล้ว ผมเช็คแล้ว)
- เมื่อ build สำเร็จ → ดาวน์โหลด APK มาเก็บในพื้นที่แอปของเรา (`filesDir/downloads/`) ผ่าน Dispatchers.IO ไม่ block Main thread
- แสดงการ์ดแจ้งในแชท: ไอคอน vector + สถานะ (รอ build / กำลังโหลด / พร้อมติดตั้ง) + ปุ่ม "ติดตั้ง" (ผ่าน FileProvider — ต้องลงทะเบียน path ใน `res/xml/` และ manifest ให้ครบ)
- ไฟล์ที่เกี่ยว: `engine/`, ไฟล์ใหม่ `ApkDeliveryManager.kt`, UI การ์ดใน `CentralGroupChatScreen.kt`, `AndroidManifest.xml`, `res/xml/`

**เป้าหมาย B — ใช้พื้นที่ทำงานในเครื่องเป็นหลัก:**
- ทุกไฟล์โปรเจกต์/สถานะ/ผลงาน ให้เก็บและอ่านจาก local workspace ของเครื่อง En เป็น source of truth เท่านั้น ไม่พึ่ง remote workspace เป็นหลัก

**เป้าหมาย C — สถานะโฟลเดอร์ถูกแก้ล่าสุด:**
- โฟลเดอร์บนสุดในแถบไฟล์ ต้องแสดงสถานะ "แก้ล่าสุด" จากไฟล์ลูกที่ถูกแก้ล่าสุดจริง (recursive timestamp) — แก้ที่ตัว file-tree state ใน UI

**เป้าหมาย D — แก้ปัญหา "งานค้างทั้งที่เสร็จแล้ว":**
- เมื่อ task ทำเสร็จ 100% ให้ commit สถานะ done ลง state file แบบถาวรทันที และตอนกลับเข้ามา recovery ต้องเช็คสถานะสุดท้ายก่อน — ถ้า done แล้วห้ามรีสตาร์ทงานซ้ำ ต้องแสดงสรุปงานเดิมแทน

**เป้าหมาย E — หลังงานเสร็จ ให้สรุปเป็นหัวข้อ:**
- เมื่อแจ้งงานเสร็จสมบูรณ์ ให้สรุปอัตโนมัติเป็นหัวข้อว่าทำอะไรไปบ้าง + รายการไฟล์ที่แก้แบบ `โฟลเดอร์/โฟลเดอร์/ไฟล์` ครบทุกไฟล์

**เป้าหมาย F — UI ปรับกรอบทั้งหมดเป็นสี่เหลี่ยมขอบมน:**
- กรอบไอคอนวงกลมทุกตำแหน่ง (แชท, ปุ่มอัปโหลดไฟล์/รูป, สถานะ, แถบไฟล์) เปลี่ยนเป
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
**Primary Objective:** เพิ่มอีกระบบให้ทำการหลังจากทำงานเสร็จให้ทำการรอ ก็คือหลังจาก push ขึ้นgit เพื่อ บิ้ว apk 
ให้ทำการรอบบิ้วให้เสร็จ แล้วโหลด apk มาไว้ในเครื่องเรา แล้วเอามาแสดงให้เรากดติดตั้ง หรือโหลด

และอีกเรื่องให้ใช้ พื้นที่ทำงาน ในเครื่องเราเป็น หลัก ในโปรเจคเราอ่ะ 
ไม่ควรใช้

ต้องการให้แก้ให้แบบแสดงสถานะให้มันถูกต้องอ่ะก็คือโฟลเดอร์ที่อยู่ด้านบนสุดอ่ะถ้าไฟล์ในนั้นถูกแก้ใช่ไหมให้โฟลเดอร์ที่อยู่ด้านบนสุดแสดงสถานะเป็นถูกแก้ล่าสุดอะไรแบบนี้
และแก้ปัญหาหนึ่งก็คือเวลาเราทำงานกดเข้ามาใน project แล้วมันจะเริ่มทำงานต่อจากเดิมแต่ฉันอยากรู้ว่าทั้งๆที่ฉันทำงานสำเร็จไปแล้วก็คือ AI ทำงานสำเร็จไปแล้วแต่พอกลับมามันก็บอกว่ามีงานค้างแล้วมันก็เริ่มทำต่อให้เราคือเราสามารถทำยังไงได้บ้างให้มันแบบที่จะแก้ปัญหาเรื่องนี้ได้แล้วก็ช่วยปรับปรุงส่งแชทกับปุ่มอัพโหลดไฟล์หรือรูปแทนที่จะเป็นกรอบวงกลมให้มันกลายเป็นกรอบสี่เหลี่ยมขอบม้วนๆ

และช่วยเพิ่มขั้นตอนก็คือหลังจากที่ทำงานครบเสร็จทั้งหมดหลังจากที่แจ้งงานเสร็จสมบูรณ์แล้วให้ทำการสรุปว่าทำอะไรไปบ้างเป็นหัวข้อว่ามีอะไรบ้างที่ทำในแต่ละหัวข้อสรุปให้เราทั้งหมดที่ทำให้ด้วยแล้วก็ช่วยปรับพวกกรอบที่มันเป็นกรอบไอคอนน่ะที่มันเป็นวงกลมให้มันออกเป็นสี่เหลี่ยมขอบมนๆให้หมดเลยเพราะฉันชอบแบบนั้นคือทุกอันเลยปรับเป็นสี่เหลี่ยมขอบมนๆให้หมด

### Final Agreed Requirements & Decisions
- แล้วไฟล์ที่แก้ไปทั้งหมดอยู่ที่ไหน ขอที่อยู่ แบบนี้ด้วย โฟลเดอร์/โฟลเดอร์/ไฟล์
- แล้วทำไมไม่มีไฟล์ใน โฟลเดอร์ โปรเจคที่เราสามารถเข้าถึงได้จาก แถบ ไฟล์ มีการอัพเดทอะไรเลย
- `.ai/agent-swarm/implementation-plan.md`
- ## สรุป
- หากต้องการให้ผมเปิดไฟล์โค้ดที่แก้ให้ดูเนื้อหาจริง (เช่น การแก้ parse 402/quota) หรือต้องการให้สรุป diff ของ 2 ไฟล์นั้น บอกได้เลยครับ En

### Full Conversation Context (2 messages)
- Owner: แล้วไฟล์ที่แก้ไปทั้งหมดอยู่ที่ไหน ขอที่อยู่ แบบนี้ด้วย โฟลเดอร์/โฟลเดอร์/ไฟล์

แล้วทำไมไม่มีไฟล์ใน โฟลเดอร์ โปรเจคที่เราสามารถเข้าถึงได้จาก แถบ ไฟล์ มีการอัพเดทอะไรเลย
- SPV: รายงานครับ En — ผมตรวจสอบจาก git log และไฟล์จริงใน workspace แล้ว นี่คือคำตอบตรง ๆ ตามที่ถาม

## 1. ไฟล์ที่แก้ไขทั้งหมดอยู่ที่ไหน (ที่อยู่แบบ โฟลเดอร์/โฟลเดอร์/ไฟล์)

ไฟล์โค้ดจริงที่ถูกแก้ไขในงานชุดล่าสุด (commit `2d36d8a` ถึง `1563da7`) มี 2 ไฟล์:

**ไฟล์โค้ดหลัก (source code):**
- `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`
- `app/src/test/java/com/jarves/mh/multiagent/engine/ReviewProtocolTest.kt`

**ไฟล์เอกสาร/รายงานที่อัปเดตตาม (5 ไฟล์):**
- `.ai/agent-swarm/benchmark.md`
- `.ai/agent-swarm/implementation-plan.md`
- `.ai/agent-swarm/known-issues.md`
- `.ai/agent-

--- SPV SYNTHESIZED PLAN ---
รายงานครับ En — ตรวจสอบ workspace จริงแล้ว สรุปสถานะ + แผนงานชุดนี้ให้ชัด ๆ เลย

## 1. สถานะปัจจุบันของ workspace

**เสร็จแล้วจากงานก่อนหน้า (ตรวจสอบผ่าน CI จริง):**
- งาน T-FF2EDD49 (แก้ model switch / 402 quota) ปิดสมบูรณ์ที่ commit `1563da7` — CI run 46999916916 ผ่านทั้ง test + build
- ไฟล์โค้ดที่เกี่ยว: `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`, `engine/AutonomousSupervisorEngine.kt` (และ test คู่กัน)

**ที่ยังค้าง (สิ่งที่ En รายงานมาและยังไม่ได้แก้):**
- งาน T-98968750 ค้าง 0/6 ขั้นตอน — นี่คืองานชุดใหม่ที่ En เพิ่งส่งมา ผมจะรีเซ็ตแผนใหม่ตามด้านล่างนี้ ไม่ทำต่อจากแผนเก่าที่ล้าสมัยแล้ว
- ปัญหา "กลับเข้าโปรเจกต์แล้วบอกว่ามีงานค้างทั้งที่ทำเสร็จแล้ว" — สาเหตุคือ state file `.orqen/state/execution.json` ไม่ถูก mark ว่า done แบบถาวร ต้องแก้ที่ recovery logic

## 2. แผนงานชุดนี้ (รีจัดใหม่ให้ชัด)

**เป้าหมาย A — ระบบรอ build แล้วดาวน์โหลด APK มาติดตั้ง:**
- หลัง push → ให้ระบบ poll สถานะ GitHub Actions run (`android-build` workflow มี artifact ชื่อ `orqen-online-debug-apk` อยู่แล้ว ผมเช็คแล้ว)
- เมื่อ build สำเร็จ → ดาวน์โหลด APK มาเก็บในพื้นที่แอปของเรา (`filesDir/downloads/`) ผ่าน Dispatchers.IO ไม่ block Main thread
- แสดงการ์ดแจ้งในแชท: ไอคอน vector + สถานะ (รอ build / กำลังโหลด / พร้อมติดตั้ง) + ปุ่ม "ติดตั้ง" (ผ่าน FileProvider — ต้องลงทะเบียน path ใน `res/xml/` และ manifest ให้ครบ)
- ไฟล์ที่เกี่ยว: `engine/`, ไฟล์ใหม่ `ApkDeliveryManager.kt`, UI การ์ดใน `CentralGroupChatScreen.kt`, `AndroidManifest.xml`, `res/xml/`

**เป้าหมาย B — ใช้พื้นที่ทำงานในเครื่องเป็นหลัก:**
- ทุกไฟล์โปรเจกต์/สถานะ/ผลงาน ให้เก็บและอ่านจาก local workspace ของเครื่อง En เป็น source of truth เท่านั้น ไม่พึ่ง remote workspace เป็นหลัก

**เป้าหมาย C — สถานะโฟลเดอร์ถูกแก้ล่าสุด:**
- โฟลเดอร์บนสุดในแถบไฟล์ ต้องแสดงสถานะ "แก้ล่าสุด" จากไฟล์ลูกที่ถูกแก้ล่าสุดจริง (recursive timestamp) — แก้ที่ตัว file-tree state ใน UI

**เป้าหมาย D — แก้ปัญหา "งานค้างทั้งที่เสร็จแล้ว":**
- เมื่อ task ทำเสร็จ 100% ให้ commit สถานะ done ลง state file แบบถาวรทันที และตอนกลับเข้ามา recovery ต้องเช็คสถานะสุดท้ายก่อน — ถ้า done แล้วห้ามรีสตาร์ทงานซ้ำ ต้องแสดงสรุปงานเดิมแทน

**เป้าหมาย E — หลังงานเสร็จ ให้สรุปเป็นหัวข้อ:**
- เมื่อแจ้งงานเสร็จสมบูรณ์ ให้สรุปอัตโนมัติเป็นหัวข้อว่าทำอะไรไปบ้าง + รายการไฟล์ที่แก้แบบ `โฟลเดอร์/โฟลเดอร์/ไฟล์` ครบทุกไฟล์

**เป้าหมาย F — UI ปรับกรอบทั้งหมดเป็นสี่เหลี่ยมขอบมน:**
- กรอบไอคอนวงกลมทุกตำแหน่ง (แชท, ปุ่มอัปโหลดไฟล์/รูป, สถานะ, แถบไฟล์) เปลี่ยนเป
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

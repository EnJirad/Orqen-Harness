# Part 1: Core Logic, Models & State

- **Part ID:** `part-1`
- **Plan ID:** `plan-b275b22b` (v1)
- **Assigned Agent:** `agent-02`
- **Dependencies:** None

## Objective & Scope
Build clean core domain models, calculation/business logic, and ViewModel/state classes in dedicated non-UI files for: ก็คือเราเจอปัญหาอยู่อย่างนึงก็คือเหมือนแบบข้อมูลมันเยอะเกินหรือว่าอะไรไม่รู้อ่ะพอเรากดเข้ามาในแอปใช่ไหมคือมันไม่ลื่นน่ะเข้าใจไหมคือมันไม่ลื่นพอเรากดเข้ามาใน app ปุ๊บสิ่งที่เกิดขึ้นก็คือ เรากดเข้าโปรเจคหรือว่าเรากดอะไรก็ตามอย่างเช่นผมกดเข้า project อันนี้เน้นเลยผมกดเข้า project ปุ๊บใช่ไหมผมกดไปโปรเจคที่ 1 ปุ๊บมันค้างเลยพอมันค้างปุ๊บมันก็เด้งออกเลยก็คือมันค้างไปแป๊บนึงแล้วมันเด้งออกแล้วมันขึ้นว่า app ไม่ตอบสนองแล้วก็ผมก็เลยเข้าใหม่อีกรอบนึงรอแป๊บนึงผมก็กดเข้าไปอีกโปรเจคนึงที่ข้อมูลมันไม่เยอะแล้วมันก็ขึ้นว่ากำลังโหลดข้อความเก่าใช่ไหมพอมันขึ้นโหลดข้อความเก่าและทีเนี้ยมันก็ค้างมันขึ้นหมุนๆแล้วก็ค้างพอมันค้างสักแป๊บนึงมันก็เด้งออกแล้วมันบอกแอ๊บไม่ตอบสนองเหมือนเดิมแล้วพอทีนี้ผมก็กลับเข้ามาใหม่เปิดแอปเข้ามาใหม่พอผมกดเข้าไปที่ project project เดิมที่แบบเป็นโปรเจคที่แบบมีข้อความอยู่แล้วอ่ะมันก็ค้างแล้วก็เด้งมันก็ค้างแล้วก็เด้งแบบนี้อยู่หลายรอบมากแล้วสักพักนึงผมก็กดใหม่แล้วเข้าได้แล้วมันก็ปกติอะไรแบบนี้คือผมอยากรู้ว่ามันเกิดจากอะไรแล้วเราจะแก้ยังไงช่วยวางแผนแล้วแก้ให้ผมหน่อยคือผมต้องการให้ app มันลื่นที่สุดอ่ะแบบลื่นมากอ่ะคือแบบไม่มีแหล่งไม่มีค้างไม่มีกระตุกอ่ะคือเราสามารถทำได้ไหมถ้าทำได้ก็ช่วยแก้ให้ผมด้วย

Implement and verify 'Core Logic, Models & State' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: GENERAL_WORKSPACE | Build system: NONE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, apk/, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties
Sample source files (120 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/evidence/step-004bbc2e-reviewprotocol-junit.log, .ai/agent-swarm/evidence/step-91722170-chatcopyformatter-junit.log, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md

## Requirements
- Build clean core domain models, calculation/business logic, and ViewModel/state classes in dedicated non-UI files for: ก็คือเราเจอปัญหาอยู่อย่างนึงก็คือเหมือนแบบข้อมูลมันเยอะเกินหรือว่าอะไรไม่รู้อ่ะพอเรากดเข้ามาในแอปใช่ไหมคือมันไม่ลื่นน่ะเข้าใจไหมคือมันไม่ลื่นพอเรากดเข้ามาใน app ปุ๊บสิ่งที่เกิดขึ้นก็คือ เรากดเข้าโปรเจคหรือว่าเรากดอะไรก็ตามอย่างเช่นผมกดเข้า project อันนี้เน้นเลยผมกดเข้า project ปุ๊บใช่ไหมผมกดไปโปรเจคที่ 1 ปุ๊บมันค้างเลยพอมันค้างปุ๊บมันก็เด้งออกเลยก็คือมันค้างไปแป๊บนึงแล้วมันเด้งออกแล้วมันขึ้นว่า app ไม่ตอบสนองแล้วก็ผมก็เลยเข้าใหม่อีกรอบนึงรอแป๊บนึงผมก็กดเข้าไปอีกโปรเจคนึงที่ข้อมูลมันไม่เยอะแล้วมันก็ขึ้นว่ากำลังโหลดข้อความเก่าใช่ไหมพอมันขึ้นโหลดข้อความเก่าและทีเนี้ยมันก็ค้างมันขึ้นหมุนๆแล้วก็ค้างพอมันค้างสักแป๊บนึงมันก็เด้งออกแล้วมันบอกแอ๊บไม่ตอบสนองเหมือนเดิมแล้วพอทีนี้ผมก็กลับเข้ามาใหม่เปิดแอปเข้ามาใหม่พอผมกดเข้าไปที่ project project เดิมที่แบบเป็นโปรเจคที่แบบมีข้อความอยู่แล้วอ่ะมันก็ค้างแล้วก็เด้งมันก็ค้างแล้วก็เด้งแบบนี้อยู่หลายรอบมากแล้วสักพักนึงผมก็กดใหม่แล้วเข้าได้แล้วมันก็ปกติอะไรแบบนี้คือผมอยากรู้ว่ามันเกิดจากอะไรแล้วเราจะแก้ยังไงช่วยวางแผนแล้วแก้ให้ผมหน่อยคือผมต้องการให้ app มันลื่นที่สุดอ่ะแบบลื่นมากอ่ะคือแบบไม่มีแหล่งไม่มีค้างไม่มีกระตุกอ่ะคือเราสามารถทำได้ไหมถ้าทำได้ก็ช่วยแก้ให้ผมด้วย
- Preserve existing working functionality and follow project architecture.

## Architecture & Implementation Approach
Inspect existing project structure (GENERAL_WORKSPACE), establish core data/domain contracts, and ensure clean modularity.

## Relevant Files & Modules
- `.ai/agent-swarm/architecture-diagram.md`
- `.ai/agent-swarm/benchmark.md`
- `.ai/agent-swarm/evidence/step-91722170-chatcopyformatter-junit.log`
- `.ai/agent-swarm/handoff.md`
- `.ai/agent-swarm/known-issues.md`

## Required MCP Tools & Permissions
- Tools: workspace_files, terminal_gradle
- Permissions: workspace:read, workspace:write, terminal:execute_tests

## Implementation Steps
1. Read .orqen/plan/part_1_core-logic-models-state.md and inspect relevant project files.
2. Implement changes cleanly for: Build clean core domain models, calculation/business logic, and ViewModel/state classes in dedicated non-UI files for: ก็คือเราเจอปัญหาอยู่อย่างนึงก็คือเหมือนแบบข้อมูลมันเยอะเกินหรือว่าอะไรไม่รู้อ่ะพอเรากดเข้ามาในแอปใช่ไหมคือมันไม่ลื่นน่ะเข้าใจไหมคือมันไม่ลื่นพอเรากดเข้ามาใน app ปุ๊บสิ่งที่เกิดขึ้นก็คือ เรากดเข้าโปรเจคหรือว่าเรากดอะไรก็ตามอย่างเช่นผมกดเข้า project อันนี้เน้นเลยผมกดเข้า project ปุ๊บใช่ไหมผมกดไปโปรเจคที่ 1 ปุ๊บมันค้างเลยพอมันค้างปุ๊บมันก็เด้งออกเลยก็คือมันค้างไปแป๊บนึงแล้วมันเด้งออกแล้วมันขึ้นว่า app ไม่ตอบสนองแล้วก็ผมก็เลยเข้าใหม่อีกรอบนึงรอแป๊บนึงผมก็กดเข้าไปอีกโปรเจคนึงที่ข้อมูลมันไม่เยอะแล้วมันก็ขึ้นว่ากำลังโหลดข้อความเก่าใช่ไหมพอมันขึ้นโหลดข้อความเก่าและทีเนี้ยมันก็ค้างมันขึ้นหมุนๆแล้วก็ค้างพอมันค้างสักแป๊บนึงมันก็เด้งออกแล้วมันบอกแอ๊บไม่ตอบสนองเหมือนเดิมแล้วพอทีนี้ผมก็กลับเข้ามาใหม่เปิดแอปเข้ามาใหม่พอผมกดเข้าไปที่ project project เดิมที่แบบเป็นโปรเจคที่แบบมีข้อความอยู่แล้วอ่ะมันก็ค้างแล้วก็เด้งมันก็ค้างแล้วก็เด้งแบบนี้อยู่หลายรอบมากแล้วสักพักนึงผมก็กดใหม่แล้วเข้าได้แล้วมันก็ปกติอะไรแบบนี้คือผมอยากรู้ว่ามันเกิดจากอะไรแล้วเราจะแก้ยังไงช่วยวางแผนแล้วแก้ให้ผมหน่อยคือผมต้องการให้ app มันลื่นที่สุดอ่ะแบบลื่นมากอ่ะคือแบบไม่มีแหล่งไม่มีค้างไม่มีกระตุกอ่ะคือเราสามารถทำได้ไหมถ้าทำได้ก็ช่วยแก้ให้ผมด้วย
3. Run unit/integration tests and fix any errors.

## Testing & Verification Procedures
- Inspect actual changed files in workspace.
- Execute real automated tests and capture exit code.
- Independent review by agent-01.

## Acceptance Criteria
- [ ] All requirements for 'Core Logic, Models & State' implemented in real workspace files.
- [ ] Automated tests pass with exit code 0.
- [ ] Independent reviewer records REVIEW_APPROVED.

## Risks & Recovery Strategy
- On tool/provider timeout or failure, preserve modified files and resume from last valid checkpoint.
- If review or tests fail, schedule targeted remediation without resetting completed Parts.

## Expected Deliverables
- Verified source changes for Core Logic, Models & State
- .orqen/reports/part_1_report.md

# Part 3: Integration, Tests & APK Build

- **Part ID:** `part-3`
- **Plan ID:** `plan-d13ade93` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** part-1, part-2

## Objective & Scope
Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** สั่งงานเพิ่มหน่อย ช่วยทำระบบนี้ให้ด้วย


ORQEN — AI UNIVERSE: AI OFFICE

Master Implementation Specification & AI Developer Execution Command

Project: ORQEN Harness
Feature: AI Universe — AI Office
Implementation Type: Full Feature Integration
Priority: High
Reference Design: User-provided isometric pixel-art office image
Primary Platform: Android
Architecture: Existing ORQEN Architecture + Isometric Pixel-Art Simulation

---

1. OBJECTIVE

Develop a new AI Office experience inside the existing AI Universe section of ORQEN.

AI Universe must contain two independent views:

1. AI Galaxy — Existing AI star visualization system.
2. AI Office — New interactive virtual office where real AI Agents have their own workspaces, characters, activities, rooms, and interactions.

The objective is to transform AI Office into a living simulation of the actual ORQEN Agent ecosystem.

This must NOT be a decorative animation or a static dashboard.

Every meaningful character activity, work status, agent interaction, and task-related event must be connected to the actual ORQEN Agent Runtime.

2. CRITICAL VISUAL DESIGN REQUIREMENTS

Use the user-provided reference image as the primary visual design reference.

The visual direction must follow:

Isometric Pixel-Art Office Simulation

Mandatory characteristics:

- 2D pixel-art characters.
- Isometric office environment.
- Pixel-art desks, computers, chairs, bookshelves, furniture, and decorations.
- Warm lighting and detailed environmental elements.
- Natural shadows and depth.
- Cozy, professional, visually appealing office atmosphere.
- Multiple rooms and workspaces.
- Characters must have expressive pixel-art animations.

STRICTLY PROHIBITED:

- Realistic 3D human characters.
- 3D humanoid character models.
- Cartoon-style 3D characters.
- Generic corporate dashboards replacing the simulation.
- Unnecessary futuristic holographic effects.
- Replacing the reference design with an unrelated visual style.

Characters must remain 2D Pixel Art sprites in both viewing modes.

3. TWO CAMERA MODES

Implement two switchable viewing modes.

3.1 2D MODE

Provide a fixed isometric camera.

Features:

- Fixed isometric viewing angle.
- Smooth zoom in/out.
- Pan across the office.
- Touch interaction.
- Character selection.
- Character tracking.
- Room navigation.
- Optimized rendering for Android.

The 2D mode should provide a clear overview of the entire office.

3.2 3D MODE

Provide an interactive 3D camera while preserving the 2D pixel-art visual style.

Features:

- Rotate camera around the office.
- Orbit around selected characters.
- Zoom in/out.
- Pan camera.
- Change camera angle.
- Focus on individual AI Agents.
- Smooth camera transitions.
- Touch and gesture controls.

IMPORTANT:

3D mode does NOT mean converting characters into 3D models.

Characters must remain 2D sprites.

Use an appropriate 3D environment with pixel-art textures and 2D sprite characters, including directional sprite variations or billboard techniques where appropriate.

Maintain correct character orientation and depth ordering.

3.3 VIEW SWITCHING

Provide an accessible camera mode selector:

- 2D
- 3D

Switching modes must preserve:

- Current office.
- Character positions.
- Agent states.
- Selected character.
- Current workspace.
- Simulation state.

Camera transitions should be smooth.

4. AI OFFICE ENVIRONMENT

Build a modular office environment.

Initial rooms should include:

1. Executive Office
   
   - Owner's private office.
   - Main executive desk.
   - Visitor area.
   - AI reporting location.

2. Developer Room
   
   - Developer workstations.
   - Computer desks.
   - Coding-related activities.

3. Planning Room
   
   - Architecture and planning workspace.
   - Planning boards.
   - Documentation environment.

4. QA Room
   
   - Testing workstations.
   - Quality assurance environment.

5. Research Room
   
   - Research desks.
   - Information analysis environment.

6. Meeting Room
   
   - Meeting table.
   - Multiple character seating positions.
   - AI-to-AI meeting interactions.

7. Collaboration Area
   
   - Shared working environment.
   - Collaborative workspaces.

Rooms must be modular and expandable.

Do not force every Agent into a predefined room. Workspace allocation must be configurable.

5. DYNAMIC AGENT WORKSPACES

Implement a dynamic workspace management system.

The number of office desks must correspond to actual registered AI Agents.

Requirements:

- One registered Agent receives one assigned workspace.
- Adding a new Agent automatically creates or allocates another desk.
- Removing an Agent releases its workspace.
- Existing Agent workspace assignments should remain stable.
- Workspace allocation must support different Agent roles.
- Support multiple Agent teams.
- Avoid duplicate desks.
- Avoid duplicate Agent identities.
- Support future workspace expansion.

Every workspace must be associated with a real Agent ID.

Do not generate fake Agents to populate the office.

6. LIVING AI CHARACTER SYSTEM

Implement a 2D Pixel-Art Character Engine.

Each Agent must have:

- Unique identity.
- Display name.
- Agent role.
- Character appearance.
- Assigned desk.
- Current room.
- Current activity.
- Current task.
- Current status.
- Animation state.
- Interaction state.

Required animation states:

- Idle.
- Walking.
- Sitting.
- Working.
- Typing.
- Reading.
- Thinking.
- Talking.
- Meeting.
- Reporting.
- Waiting.
- Celebrating.
- Resting.

Implement directional walking animations:

- North.
- South.
- East.
- West.
- Diagonal directions where available.

Use sprite sheets and animation state management.

Animations must correspond to actual simulation events.

For example:

When an Agent is actively executing a coding task, the character should sit at its assigned desk and perform a working animation.

When the Agent is waiting for another Agent, the character should display an appropriate waiting behavior.

Do not randomly assign meaningful activities that contradict actual Agent states.

Decorative idle animations are allowed.

7. REAL AGENT STATE SYNCHRONIZATION

This is one of the most important requirements.

Connect AI Office to the existing ORQEN Agent Runtime.

Inspect the existing implementation before creating any new integration layer.

Use the existing:

- Agent Registry.
- Agent IDs.
- Task Manager.
- Execution Status.
- Agent Communication.
- Event System.
- Team Management.
- Persistent State.
- WebSocket or existing real-time event transport.

Do not create a second independent Agent management system.

Define a clean simulation state model.

Example:

Agent:

- agentId
- name
- role
- status
- currentTask
- currentRoom
- assignedDesk
- activity
- animationState
- interactionTarget

Possible statuses:

- Idle
- Planning
- Executing
- Waiting
- Reviewing
- Communicating
- Completed
- Failed
- Paused

The visual simulation must subscribe to actual runtime state changes.

If runtime data is unavailable, show an appropriate disconnected or unknown state rather than inventing activity.

8. AI-TO-AI INTERACTION SYSTEM

Implement actual Agent-to-Agent interactions.

Example workflow:

1. Developer Agent encounters a problem.
2. Developer requests assistance from Architect Agent.
3. ORQEN Agent Communication receives the request.
4. The simulation receives the corresponding interaction event.
5. Developer character walks toward Architect's workspace.
6. Both characters perform conversation animations.
7. Real communication takes place through the existing Agent Communication system.
8. Conversation status is reflected in the simulation.
9. Characters return to their assigned activities.

Additional scenarios:

- Agents collaborating on a task.
- Agents discussing architecture.
- Agents reviewing another Agent's work.
- Agents attending meetings.
- Agents requesting assistance.
- Agents reporting task completion.

IMPORTANT:

Visual character interactions must never replace actual Agent communication.

Do not fabricate conversations or pretend that two Agents communicated when no real communication event occurred.

9. EXECUTIVE OFFICE INTERACTION

The owner must have a dedicated Executive Office.

When an Agent needs to report important information:

1. Agent receives an actual report or notification event.
2. Agent requests a visit to the Executive Office.
3. Character walks toward the office.
4. Character performs an appropriate reporting animation.
5. The UI displays the actual report.
6. The owner can interact with the Agent.

Support:

- Task completion reports.
- Error notifications.
- Approval requests.
- Important decisions.
- Questions.
- Agent assistance requests.

The owner must also be able to select any character and open its Agent detail or conversation interface.

10. CHARACTER PATHFINDING AND BEHAVIOR

Implement a reliable navigation system.

Requirements:

- A* pathfinding or an appropriate navigation solution.
- Walkable and non-walkable areas.
- Furniture collision avoidance.
- Desk and room navigation.
- Character-to-character interaction targets.
- Destination reservation.
- Path recalculation.
- Prevention of character overlap.
- Smooth movement.
- Appropriate directional animations.

Characters must navigate around furniture and other obstacles.

Avoid characters walking through walls, desks, or other objects.

Support interruption and destination changes when new Agent events occur.

11. INTERACTIVE CHARACTER DETAILS

When the user taps a character, open an Agent detail panel.

Display:

- Agent name.
- Role.
- Current status.
- Current task.
- Current room.
- Current activity.
- Task progress when actual progress data is available.
- Current communication.
- Recent events.

Available actions:

- Open conversation.
- View task details.
- View Agent profile.
- Focus camera.
- Follow character.
- Return to assigned workspace.

Do not display fabricated task progress or financial information.

12. TECHNICAL ARCHITECTURE

First inspect the existing ORQEN Android architecture and determine the most appropriate integration strategy.

Evaluate the suitability of:

- Godot Engine.
- Native Android rendering.
- Existing application rendering technology.

Godot is a preferred candidate for the Isometric Pixel-Art simulation, but must not be integrated blindly.

Evaluate Android embedding, application size, memory consumption, rendering performance, lifecycle management, and communication with the existing application.

Choose the architecture that provides the best balance of:

- Visual quality.
- Performance.
- Maintainability.
- Android compatibility.
- Integration complexity.
- Development cost.

Suggested logical modules:

1. OfficeWorldEngine
2. OfficeRoomManager
3. AgentWorkspaceManager
4. AgentCharacterManager
5. CharacterAnimationEngine
6. CharacterNavigationEngine
7. OfficeCameraController
8. AgentStateSynchronizer
9. AgentInteractionManager
10. OfficeEventManager
11. OfficePersistenceManager
12. OfficeUIController

Keep the simulation engine independent from the actual Agent execution engine.

Use event-driven synchronization.

Avoid unnecessary polling and duplicate state storage.

13. PERFORMANCE AND ANDROID OPTIMIZATION

ORQEN must remain responsive while multiple Agents are working.

Performance requirements:

- Efficient sprite rendering.
- Sprite batching where supported.
- Texture atlas optimization.
- Object pooling.
- Efficient pathfinding.
- Event-driven updates.
- Avoid unnecessary rendering.
- Pause or reduce simulation updates when the application is backgrounded.
- Avoid memory leaks.
- Avoid excessive object creation.
- Avoid unnecessary database queries.
- Avoid blocking the main UI thread.
- Preserve Android lifecycle behavior.

Implement adaptive simulation quality.

When many Agents exist, reduce unnecessary animation and background updates without losing important Agent events.

The office visualization must not interfere with actual AI task execution.

14. PERSISTENCE AND STATE RECOVERY

Persist appropriate office configuration:

- Room layout.
- Workspace assignments.
- Agent visual configurations.
- Furniture placement.
- User camera preferences.
- Last selected viewing mode.
- Last selected room.

Do not persist temporary visual states as authoritative Agent states.

Actual Agent execution state must remain owned by the existing ORQEN Runtime.

When reopening AI Office, restore the environment and synchronize it with the latest Agent Runtime state.

15. IMPLEMENTATION PHASES

Execute the implementation in the following phases.

PHASE 0 — REPOSITORY AUDIT AND ARCHITECTURE PLANNING

Before modifying anything:

1. Fetch the latest main branch SHA.
2. Inspect the current repository state.
3. Preserve all uncommitted user changes.
4. Read all applicable project instructions and .ai documentation.
5. Inspect the existing AI Universe implementation.
6. Inspect the current AI Galaxy implementation.
7. Identify Agent Registry and Agent Runtime integration points.
8. Inspect the Android rendering architecture.
9. Evaluate Godot integration and alternative approaches.
10. Identify potential conflicts and implementation risks.

Deliver:

- Architecture audit.
- Current implementation map.
- Proposed architecture.
- File modification plan.
- Dependency plan.
- Performance considerations.
- Testing strategy.

Do not modify existing functionality during the audit.

PHASE 1 — AI UNIVERSE NAVIGATION AND OFFICE FOUNDATION

Implement:

- AI Universe two-tab navigation.
- Preserve existing AI Galaxy.
- Create AI Office entry point.
- Implement the office environment.
- Implement camera mode switching.
- Implement 2D and 3D camera behavior.
- Establish the simulation architecture.

PHASE 2 — OFFICE WORLD AND CHARACTER ENGINE

Implement:

- Office rooms.
- Furniture.
- Workstations.
- Pixel-art characters.
- Sprite animation.
- Character movement.
- Pathfinding.
- Collision detection.
- Character selection.
- Camera tracking.

PHASE 3 — REAL AGENT INTEGRATION

Implement:

- Agent Registry integration.
- Dynamic workspace allocation.
- Agent status synchronization.
- Task activity synchronization.
- Agent-to-Agent interactions.
- Meeting simulation.
- Executive Office reporting.
- Real-time event handling.

PHASE 4 — UI, OPTIMIZATION AND FINAL VALIDATION

Implement:

- Agent detail panels.
- Interaction UI.
- Camera controls.
- Responsive Android layouts.
- Memory optimization.
- Rendering optimization.
- Lifecycle handling.
- Error handling.
- Persistence.
- Automated tests.
- Integration tests.
- Final regression tests.

16. STRICT DEVELOPMENT RULES

- Do not break AI Galaxy.
- Do not replace existing Agent Runtime.
- Do not duplicate Agent Registry.
- Do not create fake Agents.
- Do not fabricate task progress.
- Do not fabricate Agent conversations.
- Do not introduce unnecessary dependencies.
- Do not perform unrelated refactoring.
- Do not remove existing features.
- Do not replace actual data with mock data.
- Do not leave incomplete placeholder implementations.
- Follow existing project conventions.
- Keep changes modular and maintainable.
- Preserve authentication, authorization, and existing application security.
- Do not silently swallow errors.
- Do not claim that a feature works without verifying it.

If a dependency or architectural decision introduces substantial risk, document it and evaluate alternatives before proceeding.

17. TESTING AND ACCEPTANCE CRITERIA

The implementation is considered complete only when:

1. AI Universe displays AI Galaxy and AI Office.
2. Existing AI Galaxy works without regression.
3. AI Office renders in the requested Isometric Pixel-Art style.
4. Characters remain 2D sprites in both modes.
5. 2D mode provides fixed isometric viewing.
6. 3D mode supports interactive camera rotation.
7. Both modes support zooming.
8. Camera switching preserves simulation state.
9. Actual Agents receive individual workspaces.
10. Adding an Agent creates or allocates another workspace.
11. Removing an Agent releases its workspace.
12. Character activities reflect actual Agent states.
13. Characters can navigate between rooms.
14. Characters can visit other Agents.
15. Agent communication is connected to the real communication system.
16. Agents can report to the Executive Office.
17. Character selection opens real Agent information.
18. Office state can be restored.
19. Android lifecycle behavior is stable.
20. No major memory, CPU, or UI responsiveness regression is introduced.

Provide test evidence for each applicable criterion.

18. FINAL DELIVERY REPORT

At completion, provide:

- Architecture implemented.
- Technologies selected and why.
- Files created.
- Files modified.
- Existing systems reused.
- Agent Runtime integration details.
- Implemented functionality.
- Performance improvements.
- Tests executed and results.
- Remaining limitations.
- Known issues.
- Suggested future improvements.

Maintain project documentation and update relevant .ai documentation according to existing project conventions.

---

FINAL EXECUTION DIRECTIVE

You are the lead Android engineer, software architect, simulation engineer, and QA engineer responsible for this implementation.

Your responsibility is to deliver a fully integrated AI Office experience within the existing ORQEN application.

Do not treat this as a visual mockup task.

Treat this as a real product feature connected to the actual ORQEN AI Agent ecosystem.

Work systematically through the implementation phases.

Prioritize correctness, architectural consistency, real Agent integration, visual fidelity, Android performance, and long-term maintainability.

Do not stop after writing a plan. After the architecture audit and implementation plan are established, proceed with implementation phase by phase.

Validate each phase before continuing.

Preserve all existing project functionality and user changes.

The final result must feel like a living AI company where every Agent has its own workspace, can perform real work, communicate with other Agents, move throughout the office, and interact with the owner.

Build the ORQEN AI Office.

Implement and verify 'Integration, Tests & APK Build' within project 'Orqen-Harness'.

## Background & Existing Project Analysis
Detected stack: ANDROID_KOTLIN_GRADLE | Build system: GRADLE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ARCHITECTURE.md, CHANGELOG.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, ci/, dist/, docs/, gradle.properties, gradle/
Sample source files (107 total): .ai/agent-swarm/architecture-diagram.md, .ai/agent-swarm/architecture.md, .ai/agent-swarm/benchmark.md, .ai/agent-swarm/gap-analysis.md, .ai/agent-swarm/handoff.md, .ai/agent-swarm/implementation-plan.md, .ai/agent-swarm/known-issues.md, .ai/agent-swarm/progress.md, .ai/agent-swarm/research.md, .ai/agent-swarm/test-results.md, .ai/developer-intelligence/ARCHITECTURE.md, .ai/developer-intelligence/AUDIT.md, .ai/developer-intelligence/IMPLEMENTATION_CHECKLIST.md, .ai/developer-intelligence/IMPLEMENTATION_PLAN.md, .ai/orqen-upgrade/handoff.md

## Requirements
- Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: ## Normalized Task Brief
**Primary Objective:** สั่งงานเพิ่มหน่อย ช่วยทำระบบนี้ให้ด้วย


ORQEN — AI UNIVERSE: AI OFFICE

Master Implementation Specification & AI Developer Execution Command

Project: ORQEN Harness
Feature: AI Universe — AI Office
Implementation Type: Full Feature Integration
Priority: High
Reference Design: User-provided isometric pixel-art office image
Primary Platform: Android
Architecture: Existing ORQEN Architecture + Isometric Pixel-Art Simulation

---

1. OBJECTIVE

Develop a new AI Office experience inside the existing AI Universe section of ORQEN.

AI Universe must contain two independent views:

1. AI Galaxy — Existing AI star visualization system.
2. AI Office — New interactive virtual office where real AI Agents have their own workspaces, characters, activities, rooms, and interactions.

The objective is to transform AI Office into a living simulation of the actual ORQEN Agent ecosystem.

This must NOT be a decorative animation or a static dashboard.

Every meaningful character activity, work status, agent interaction, and task-related event must be connected to the actual ORQEN Agent Runtime.

2. CRITICAL VISUAL DESIGN REQUIREMENTS

Use the user-provided reference image as the primary visual design reference.

The visual direction must follow:

Isometric Pixel-Art Office Simulation

Mandatory characteristics:

- 2D pixel-art characters.
- Isometric office environment.
- Pixel-art desks, computers, chairs, bookshelves, furniture, and decorations.
- Warm lighting and detailed environmental elements.
- Natural shadows and depth.
- Cozy, professional, visually appealing office atmosphere.
- Multiple rooms and workspaces.
- Characters must have expressive pixel-art animations.

STRICTLY PROHIBITED:

- Realistic 3D human characters.
- 3D humanoid character models.
- Cartoon-style 3D characters.
- Generic corporate dashboards replacing the simulation.
- Unnecessary futuristic holographic effects.
- Replacing the reference design with an unrelated visual style.

Characters must remain 2D Pixel Art sprites in both viewing modes.

3. TWO CAMERA MODES

Implement two switchable viewing modes.

3.1 2D MODE

Provide a fixed isometric camera.

Features:

- Fixed isometric viewing angle.
- Smooth zoom in/out.
- Pan across the office.
- Touch interaction.
- Character selection.
- Character tracking.
- Room navigation.
- Optimized rendering for Android.

The 2D mode should provide a clear overview of the entire office.

3.2 3D MODE

Provide an interactive 3D camera while preserving the 2D pixel-art visual style.

Features:

- Rotate camera around the office.
- Orbit around selected characters.
- Zoom in/out.
- Pan camera.
- Change camera angle.
- Focus on individual AI Agents.
- Smooth camera transitions.
- Touch and gesture controls.

IMPORTANT:

3D mode does NOT mean converting characters into 3D models.

Characters must remain 2D sprites.

Use an appropriate 3D environment with pixel-art textures and 2D sprite characters, including directional sprite variations or billboard techniques where appropriate.

Maintain correct character orientation and depth ordering.

3.3 VIEW SWITCHING

Provide an accessible camera mode selector:

- 2D
- 3D

Switching modes must preserve:

- Current office.
- Character positions.
- Agent states.
- Selected character.
- Current workspace.
- Simulation state.

Camera transitions should be smooth.

4. AI OFFICE ENVIRONMENT

Build a modular office environment.

Initial rooms should include:

1. Executive Office
   
   - Owner's private office.
   - Main executive desk.
   - Visitor area.
   - AI reporting location.

2. Developer Room
   
   - Developer workstations.
   - Computer desks.
   - Coding-related activities.

3. Planning Room
   
   - Architecture and planning workspace.
   - Planning boards.
   - Documentation environment.

4. QA Room
   
   - Testing workstations.
   - Quality assurance environment.

5. Research Room
   
   - Research desks.
   - Information analysis environment.

6. Meeting Room
   
   - Meeting table.
   - Multiple character seating positions.
   - AI-to-AI meeting interactions.

7. Collaboration Area
   
   - Shared working environment.
   - Collaborative workspaces.

Rooms must be modular and expandable.

Do not force every Agent into a predefined room. Workspace allocation must be configurable.

5. DYNAMIC AGENT WORKSPACES

Implement a dynamic workspace management system.

The number of office desks must correspond to actual registered AI Agents.

Requirements:

- One registered Agent receives one assigned workspace.
- Adding a new Agent automatically creates or allocates another desk.
- Removing an Agent releases its workspace.
- Existing Agent workspace assignments should remain stable.
- Workspace allocation must support different Agent roles.
- Support multiple Agent teams.
- Avoid duplicate desks.
- Avoid duplicate Agent identities.
- Support future workspace expansion.

Every workspace must be associated with a real Agent ID.

Do not generate fake Agents to populate the office.

6. LIVING AI CHARACTER SYSTEM

Implement a 2D Pixel-Art Character Engine.

Each Agent must have:

- Unique identity.
- Display name.
- Agent role.
- Character appearance.
- Assigned desk.
- Current room.
- Current activity.
- Current task.
- Current status.
- Animation state.
- Interaction state.

Required animation states:

- Idle.
- Walking.
- Sitting.
- Working.
- Typing.
- Reading.
- Thinking.
- Talking.
- Meeting.
- Reporting.
- Waiting.
- Celebrating.
- Resting.

Implement directional walking animations:

- North.
- South.
- East.
- West.
- Diagonal directions where available.

Use sprite sheets and animation state management.

Animations must correspond to actual simulation events.

For example:

When an Agent is actively executing a coding task, the character should sit at its assigned desk and perform a working animation.

When the Agent is waiting for another Agent, the character should display an appropriate waiting behavior.

Do not randomly assign meaningful activities that contradict actual Agent states.

Decorative idle animations are allowed.

7. REAL AGENT STATE SYNCHRONIZATION

This is one of the most important requirements.

Connect AI Office to the existing ORQEN Agent Runtime.

Inspect the existing implementation before creating any new integration layer.

Use the existing:

- Agent Registry.
- Agent IDs.
- Task Manager.
- Execution Status.
- Agent Communication.
- Event System.
- Team Management.
- Persistent State.
- WebSocket or existing real-time event transport.

Do not create a second independent Agent management system.

Define a clean simulation state model.

Example:

Agent:

- agentId
- name
- role
- status
- currentTask
- currentRoom
- assignedDesk
- activity
- animationState
- interactionTarget

Possible statuses:

- Idle
- Planning
- Executing
- Waiting
- Reviewing
- Communicating
- Completed
- Failed
- Paused

The visual simulation must subscribe to actual runtime state changes.

If runtime data is unavailable, show an appropriate disconnected or unknown state rather than inventing activity.

8. AI-TO-AI INTERACTION SYSTEM

Implement actual Agent-to-Agent interactions.

Example workflow:

1. Developer Agent encounters a problem.
2. Developer requests assistance from Architect Agent.
3. ORQEN Agent Communication receives the request.
4. The simulation receives the corresponding interaction event.
5. Developer character walks toward Architect's workspace.
6. Both characters perform conversation animations.
7. Real communication takes place through the existing Agent Communication system.
8. Conversation status is reflected in the simulation.
9. Characters return to their assigned activities.

Additional scenarios:

- Agents collaborating on a task.
- Agents discussing architecture.
- Agents reviewing another Agent's work.
- Agents attending meetings.
- Agents requesting assistance.
- Agents reporting task completion.

IMPORTANT:

Visual character interactions must never replace actual Agent communication.

Do not fabricate conversations or pretend that two Agents communicated when no real communication event occurred.

9. EXECUTIVE OFFICE INTERACTION

The owner must have a dedicated Executive Office.

When an Agent needs to report important information:

1. Agent receives an actual report or notification event.
2. Agent requests a visit to the Executive Office.
3. Character walks toward the office.
4. Character performs an appropriate reporting animation.
5. The UI displays the actual report.
6. The owner can interact with the Agent.

Support:

- Task completion reports.
- Error notifications.
- Approval requests.
- Important decisions.
- Questions.
- Agent assistance requests.

The owner must also be able to select any character and open its Agent detail or conversation interface.

10. CHARACTER PATHFINDING AND BEHAVIOR

Implement a reliable navigation system.

Requirements:

- A* pathfinding or an appropriate navigation solution.
- Walkable and non-walkable areas.
- Furniture collision avoidance.
- Desk and room navigation.
- Character-to-character interaction targets.
- Destination reservation.
- Path recalculation.
- Prevention of character overlap.
- Smooth movement.
- Appropriate directional animations.

Characters must navigate around furniture and other obstacles.

Avoid characters walking through walls, desks, or other objects.

Support interruption and destination changes when new Agent events occur.

11. INTERACTIVE CHARACTER DETAILS

When the user taps a character, open an Agent detail panel.

Display:

- Agent name.
- Role.
- Current status.
- Current task.
- Current room.
- Current activity.
- Task progress when actual progress data is available.
- Current communication.
- Recent events.

Available actions:

- Open conversation.
- View task details.
- View Agent profile.
- Focus camera.
- Follow character.
- Return to assigned workspace.

Do not display fabricated task progress or financial information.

12. TECHNICAL ARCHITECTURE

First inspect the existing ORQEN Android architecture and determine the most appropriate integration strategy.

Evaluate the suitability of:

- Godot Engine.
- Native Android rendering.
- Existing application rendering technology.

Godot is a preferred candidate for the Isometric Pixel-Art simulation, but must not be integrated blindly.

Evaluate Android embedding, application size, memory consumption, rendering performance, lifecycle management, and communication with the existing application.

Choose the architecture that provides the best balance of:

- Visual quality.
- Performance.
- Maintainability.
- Android compatibility.
- Integration complexity.
- Development cost.

Suggested logical modules:

1. OfficeWorldEngine
2. OfficeRoomManager
3. AgentWorkspaceManager
4. AgentCharacterManager
5. CharacterAnimationEngine
6. CharacterNavigationEngine
7. OfficeCameraController
8. AgentStateSynchronizer
9. AgentInteractionManager
10. OfficeEventManager
11. OfficePersistenceManager
12. OfficeUIController

Keep the simulation engine independent from the actual Agent execution engine.

Use event-driven synchronization.

Avoid unnecessary polling and duplicate state storage.

13. PERFORMANCE AND ANDROID OPTIMIZATION

ORQEN must remain responsive while multiple Agents are working.

Performance requirements:

- Efficient sprite rendering.
- Sprite batching where supported.
- Texture atlas optimization.
- Object pooling.
- Efficient pathfinding.
- Event-driven updates.
- Avoid unnecessary rendering.
- Pause or reduce simulation updates when the application is backgrounded.
- Avoid memory leaks.
- Avoid excessive object creation.
- Avoid unnecessary database queries.
- Avoid blocking the main UI thread.
- Preserve Android lifecycle behavior.

Implement adaptive simulation quality.

When many Agents exist, reduce unnecessary animation and background updates without losing important Agent events.

The office visualization must not interfere with actual AI task execution.

14. PERSISTENCE AND STATE RECOVERY

Persist appropriate office configuration:

- Room layout.
- Workspace assignments.
- Agent visual configurations.
- Furniture placement.
- User camera preferences.
- Last selected viewing mode.
- Last selected room.

Do not persist temporary visual states as authoritative Agent states.

Actual Agent execution state must remain owned by the existing ORQEN Runtime.

When reopening AI Office, restore the environment and synchronize it with the latest Agent Runtime state.

15. IMPLEMENTATION PHASES

Execute the implementation in the following phases.

PHASE 0 — REPOSITORY AUDIT AND ARCHITECTURE PLANNING

Before modifying anything:

1. Fetch the latest main branch SHA.
2. Inspect the current repository state.
3. Preserve all uncommitted user changes.
4. Read all applicable project instructions and .ai documentation.
5. Inspect the existing AI Universe implementation.
6. Inspect the current AI Galaxy implementation.
7. Identify Agent Registry and Agent Runtime integration points.
8. Inspect the Android rendering architecture.
9. Evaluate Godot integration and alternative approaches.
10. Identify potential conflicts and implementation risks.

Deliver:

- Architecture audit.
- Current implementation map.
- Proposed architecture.
- File modification plan.
- Dependency plan.
- Performance considerations.
- Testing strategy.

Do not modify existing functionality during the audit.

PHASE 1 — AI UNIVERSE NAVIGATION AND OFFICE FOUNDATION

Implement:

- AI Universe two-tab navigation.
- Preserve existing AI Galaxy.
- Create AI Office entry point.
- Implement the office environment.
- Implement camera mode switching.
- Implement 2D and 3D camera behavior.
- Establish the simulation architecture.

PHASE 2 — OFFICE WORLD AND CHARACTER ENGINE

Implement:

- Office rooms.
- Furniture.
- Workstations.
- Pixel-art characters.
- Sprite animation.
- Character movement.
- Pathfinding.
- Collision detection.
- Character selection.
- Camera tracking.

PHASE 3 — REAL AGENT INTEGRATION

Implement:

- Agent Registry integration.
- Dynamic workspace allocation.
- Agent status synchronization.
- Task activity synchronization.
- Agent-to-Agent interactions.
- Meeting simulation.
- Executive Office reporting.
- Real-time event handling.

PHASE 4 — UI, OPTIMIZATION AND FINAL VALIDATION

Implement:

- Agent detail panels.
- Interaction UI.
- Camera controls.
- Responsive Android layouts.
- Memory optimization.
- Rendering optimization.
- Lifecycle handling.
- Error handling.
- Persistence.
- Automated tests.
- Integration tests.
- Final regression tests.

16. STRICT DEVELOPMENT RULES

- Do not break AI Galaxy.
- Do not replace existing Agent Runtime.
- Do not duplicate Agent Registry.
- Do not create fake Agents.
- Do not fabricate task progress.
- Do not fabricate Agent conversations.
- Do not introduce unnecessary dependencies.
- Do not perform unrelated refactoring.
- Do not remove existing features.
- Do not replace actual data with mock data.
- Do not leave incomplete placeholder implementations.
- Follow existing project conventions.
- Keep changes modular and maintainable.
- Preserve authentication, authorization, and existing application security.
- Do not silently swallow errors.
- Do not claim that a feature works without verifying it.

If a dependency or architectural decision introduces substantial risk, document it and evaluate alternatives before proceeding.

17. TESTING AND ACCEPTANCE CRITERIA

The implementation is considered complete only when:

1. AI Universe displays AI Galaxy and AI Office.
2. Existing AI Galaxy works without regression.
3. AI Office renders in the requested Isometric Pixel-Art style.
4. Characters remain 2D sprites in both modes.
5. 2D mode provides fixed isometric viewing.
6. 3D mode supports interactive camera rotation.
7. Both modes support zooming.
8. Camera switching preserves simulation state.
9. Actual Agents receive individual workspaces.
10. Adding an Agent creates or allocates another workspace.
11. Removing an Agent releases its workspace.
12. Character activities reflect actual Agent states.
13. Characters can navigate between rooms.
14. Characters can visit other Agents.
15. Agent communication is connected to the real communication system.
16. Agents can report to the Executive Office.
17. Character selection opens real Agent information.
18. Office state can be restored.
19. Android lifecycle behavior is stable.
20. No major memory, CPU, or UI responsiveness regression is introduced.

Provide test evidence for each applicable criterion.

18. FINAL DELIVERY REPORT

At completion, provide:

- Architecture implemented.
- Technologies selected and why.
- Files created.
- Files modified.
- Existing systems reused.
- Agent Runtime integration details.
- Implemented functionality.
- Performance improvements.
- Tests executed and results.
- Remaining limitations.
- Known issues.
- Suggested future improvements.

Maintain project documentation and update relevant .ai documentation according to existing project conventions.

---

FINAL EXECUTION DIRECTIVE

You are the lead Android engineer, software architect, simulation engineer, and QA engineer responsible for this implementation.

Your responsibility is to deliver a fully integrated AI Office experience within the existing ORQEN application.

Do not treat this as a visual mockup task.

Treat this as a real product feature connected to the actual ORQEN AI Agent ecosystem.

Work systematically through the implementation phases.

Prioritize correctness, architectural consistency, real Agent integration, visual fidelity, Android performance, and long-term maintainability.

Do not stop after writing a plan. After the architecture audit and implementation plan are established, proceed with implementation phase by phase.

Validate each phase before continuing.

Preserve all existing project functionality and user changes.

The final result must feel like a living AI company where every Agent has its own workspace, can perform real work, communicate with other Agents, move throughout the office, and interact with the owner.

Build the ORQEN AI Office.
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
**Primary Objective:** สั่งงานเพิ่มหน่อย ช่วยทำระบบนี้ให้ด้วย


ORQEN — AI UNIVERSE: AI OFFICE

Master Implementation Specification & AI Developer Execution Command

Project: ORQEN Harness
Feature: AI Universe — AI Office
Implementation Type: Full Feature Integration
Priority: High
Reference Design: User-provided isometric pixel-art office image
Primary Platform: Android
Architecture: Existing ORQEN Architecture + Isometric Pixel-Art Simulation

---

1. OBJECTIVE

Develop a new AI Office experience inside the existing AI Universe section of ORQEN.

AI Universe must contain two independent views:

1. AI Galaxy — Existing AI star visualization system.
2. AI Office — New interactive virtual office where real AI Agents have their own workspaces, characters, activities, rooms, and interactions.

The objective is to transform AI Office into a living simulation of the actual ORQEN Agent ecosystem.

This must NOT be a decorative animation or a static dashboard.

Every meaningful character activity, work status, agent interaction, and task-related event must be connected to the actual ORQEN Agent Runtime.

2. CRITICAL VISUAL DESIGN REQUIREMENTS

Use the user-provided reference image as the primary visual design reference.

The visual direction must follow:

Isometric Pixel-Art Office Simulation

Mandatory characteristics:

- 2D pixel-art characters.
- Isometric office environment.
- Pixel-art desks, computers, chairs, bookshelves, furniture, and decorations.
- Warm lighting and detailed environmental elements.
- Natural shadows and depth.
- Cozy, professional, visually appealing office atmosphere.
- Multiple rooms and workspaces.
- Characters must have expressive pixel-art animations.

STRICTLY PROHIBITED:

- Realistic 3D human characters.
- 3D humanoid character models.
- Cartoon-style 3D characters.
- Generic corporate dashboards replacing the simulation.
- Unnecessary futuristic holographic effects.
- Replacing the reference design with an unrelated visual style.

Characters must remain 2D Pixel Art sprites in both viewing modes.

3. TWO CAMERA MODES

Implement two switchable viewing modes.

3.1 2D MODE

Provide a fixed isometric camera.

Features:

- Fixed isometric viewing angle.
- Smooth zoom in/out.
- Pan across the office.
- Touch interaction.
- Character selection.
- Character tracking.
- Room navigation.
- Optimized rendering for Android.

The 2D mode should provide a clear overview of the entire office.

3.2 3D MODE

Provide an interactive 3D camera while preserving the 2D pixel-art visual style.

Features:

- Rotate camera around the office.
- Orbit around selected characters.
- Zoom in/out.
- Pan camera.
- Change camera angle.
- Focus on individual AI Agents.
- Smooth camera transitions.
- Touch and gesture controls.

IMPORTANT:

3D mode does NOT mean converting characters into 3D models.

Characters must remain 2D sprites.

Use an appropriate 3D environment with pixel-art textures and 2D sprite characters, including directional sprite variations or billboard techniques where appropriate.

Maintain correct character orientation and depth ordering.

3.3 VIEW SWITCHING

Provide an accessible camera mode selector:

- 2D
- 3D

Switching modes must preserve:

- Current office.
- Character positions.
- Agent states.
- Selected character.
- Current workspace.
- Simulation state.

Camera transitions should be smooth.

4. AI OFFICE ENVIRONMENT

Build a modular office environment.

Initial rooms should include:

1. Executive Office
   
   - Owner's private office.
   - Main executive desk.
   - Visitor area.
   - AI reporting location.

2. Developer Room
   
   - Developer workstations.
   - Computer desks.
   - Coding-related activities.

3. Planning Room
   
   - Architecture and planning workspace.
   - Planning boards.
   - Documentation environment.

4. QA Room
   
   - Testing workstations.
   - Quality assurance environment.

5. Research Room
   
   - Research desks.
   - Information analysis environment.

6. Meeting Room
   
   - Meeting table.
   - Multiple character seating positions.
   - AI-to-AI meeting interactions.

7. Collaboration Area
   
   - Shared working environment.
   - Collaborative workspaces.

Rooms must be modular and expandable.

Do not force every Agent into a predefined room. Workspace allocation must be configurable.

5. DYNAMIC AGENT WORKSPACES

Implement a dynamic workspace management system.

The number of office desks must correspond to actual registered AI Agents.

Requirements:

- One registered Agent receives one assigned workspace.
- Adding a new Agent automatically creates or allocates another desk.
- Removing an Agent releases its workspace.
- Existing Agent workspace assignments should remain stable.
- Workspace allocation must support different Agent roles.
- Support multiple Agent teams.
- Avoid duplicate desks.
- Avoid duplicate Agent identities.
- Support future workspace expansion.

Every workspace must be associated with a real Agent ID.

Do not generate fake Agents to populate the office.

6. LIVING AI CHARACTER SYSTEM

Implement a 2D Pixel-Art Character Engine.

Each Agent must have:

- Unique identity.
- Display name.
- Agent role.
- Character appearance.
- Assigned desk.
- Current room.
- Current activity.
- Current task.
- Current status.
- Animation state.
- Interaction state.

Required animation states:

- Idle.
- Walking.
- Sitting.
- Working.
- Typing.
- Reading.
- Thinking.
- Talking.
- Meeting.
- Reporting.
- Waiting.
- Celebrating.
- Resting.

Implement directional walking animations:

- North.
- South.
- East.
- West.
- Diagonal directions where available.

Use sprite sheets and animation state management.

Animations must correspond to actual simulation events.

For example:

When an Agent is actively executing a coding task, the character should sit at its assigned desk and perform a working animation.

When the Agent is waiting for another Agent, the character should display an appropriate waiting behavior.

Do not randomly assign meaningful activities that contradict actual Agent states.

Decorative idle animations are allowed.

7. REAL AGENT STATE SYNCHRONIZATION

This is one of the most important requirements.

Connect AI Office to the existing ORQEN Agent Runtime.

Inspect the existing implementation before creating any new integration layer.

Use the existing:

- Agent Registry.
- Agent IDs.
- Task Manager.
- Execution Status.
- Agent Communication.
- Event System.
- Team Management.
- Persistent State.
- WebSocket or existing real-time event transport.

Do not create a second independent Agent management system.

Define a clean simulation state model.

Example:

Agent:

- agentId
- name
- role
- status
- currentTask
- currentRoom
- assignedDesk
- activity
- animationState
- interactionTarget

Possible statuses:

- Idle
- Planning
- Executing
- Waiting
- Reviewing
- Communicating
- Completed
- Failed
- Paused

The visual simulation must subscribe to actual runtime state changes.

If runtime data is unavailable, show an appropriate disconnected or unknown state rather than inventing activity.

8. AI-TO-AI INTERACTION SYSTEM

Implement actual Agent-to-Agent interactions.

Example workflow:

1. Developer Agent encounters a problem.
2. Developer requests assistance from Architect Agent.
3. ORQEN Agent Communication receives the request.
4. The simulation receives the corresponding interaction event.
5. Developer character walks toward Architect's workspace.
6. Both characters perform conversation animations.
7. Real communication takes place through the existing Agent Communication system.
8. Conversation status is reflected in the simulation.
9. Characters return to their assigned activities.

Additional scenarios:

- Agents collaborating on a task.
- Agents discussing architecture.
- Agents reviewing another Agent's work.
- Agents attending meetings.
- Agents requesting assistance.
- Agents reporting task completion.

IMPORTANT:

Visual character interactions must never replace actual Agent communication.

Do not fabricate conversations or pretend that two Agents communicated when no real communication event occurred.

9. EXECUTIVE OFFICE INTERACTION

The owner must have a dedicated Executive Office.

When an Agent needs to report important information:

1. Agent receives an actual report or notification event.
2. Agent requests a visit to the Executive Office.
3. Character walks toward the office.
4. Character performs an appropriate reporting animation.
5. The UI displays the actual report.
6. The owner can interact with the Agent.

Support:

- Task completion reports.
- Error notifications.
- Approval requests.
- Important decisions.
- Questions.
- Agent assistance requests.

The owner must also be able to select any character and open its Agent detail or conversation interface.

10. CHARACTER PATHFINDING AND BEHAVIOR

Implement a reliable navigation system.

Requirements:

- A* pathfinding or an appropriate navigation solution.
- Walkable and non-walkable areas.
- Furniture collision avoidance.
- Desk and room navigation.
- Character-to-character interaction targets.
- Destination reservation.
- Path recalculation.
- Prevention of character overlap.
- Smooth movement.
- Appropriate directional animations.

Characters must navigate around furniture and other obstacles.

Avoid characters walking through walls, desks, or other objects.

Support interruption and destination changes when new Agent events occur.

11. INTERACTIVE CHARACTER DETAILS

When the user taps a character, open an Agent detail panel.

Display:

- Agent name.
- Role.
- Current status.
- Current task.
- Current room.
- Current activity.
- Task progress when actual progress data is available.
- Current communication.
- Recent events.

Available actions:

- Open conversation.
- View task details.
- View Agent profile.
- Focus camera.
- Follow character.
- Return to assigned workspace.

Do not display fabricated task progress or financial information.

12. TECHNICAL ARCHITECTURE

First inspect the existing ORQEN Android architecture and determine the most appropriate integration strategy.

Evaluate the suitability of:

- Godot Engine.
- Native Android rendering.
- Existing application rendering technology.

Godot is a preferred candidate for the Isometric Pixel-Art simulation, but must not be integrated blindly.

Evaluate Android embedding, application size, memory consumption, rendering performance, lifecycle management, and communication with the existing application.

Choose the architecture that provides the best balance of:

- Visual quality.
- Performance.
- Maintainability.
- Android compatibility.
- Integration complexity.
- Development cost.

Suggested logical modules:

1. OfficeWorldEngine
2. OfficeRoomManager
3. AgentWorkspaceManager
4. AgentCharacterManager
5. CharacterAnimationEngine
6. CharacterNavigationEngine
7. OfficeCameraController
8. AgentStateSynchronizer
9. AgentInteractionManager
10. OfficeEventManager
11. OfficePersistenceManager
12. OfficeUIController

Keep the simulation engine independent from the actual Agent execution engine.

Use event-driven synchronization.

Avoid unnecessary polling and duplicate state storage.

13. PERFORMANCE AND ANDROID OPTIMIZATION

ORQEN must remain responsive while multiple Agents are working.

Performance requirements:

- Efficient sprite rendering.
- Sprite batching where supported.
- Texture atlas optimization.
- Object pooling.
- Efficient pathfinding.
- Event-driven updates.
- Avoid unnecessary rendering.
- Pause or reduce simulation updates when the application is backgrounded.
- Avoid memory leaks.
- Avoid excessive object creation.
- Avoid unnecessary database queries.
- Avoid blocking the main UI thread.
- Preserve Android lifecycle behavior.

Implement adaptive simulation quality.

When many Agents exist, reduce unnecessary animation and background updates without losing important Agent events.

The office visualization must not interfere with actual AI task execution.

14. PERSISTENCE AND STATE RECOVERY

Persist appropriate office configuration:

- Room layout.
- Workspace assignments.
- Agent visual configurations.
- Furniture placement.
- User camera preferences.
- Last selected viewing mode.
- Last selected room.

Do not persist temporary visual states as authoritative Agent states.

Actual Agent execution state must remain owned by the existing ORQEN Runtime.

When reopening AI Office, restore the environment and synchronize it with the latest Agent Runtime state.

15. IMPLEMENTATION PHASES

Execute the implementation in the following phases.

PHASE 0 — REPOSITORY AUDIT AND ARCHITECTURE PLANNING

Before modifying anything:

1. Fetch the latest main branch SHA.
2. Inspect the current repository state.
3. Preserve all uncommitted user changes.
4. Read all applicable project instructions and .ai documentation.
5. Inspect the existing AI Universe implementation.
6. Inspect the current AI Galaxy implementation.
7. Identify Agent Registry and Agent Runtime integration points.
8. Inspect the Android rendering architecture.
9. Evaluate Godot integration and alternative approaches.
10. Identify potential conflicts and implementation risks.

Deliver:

- Architecture audit.
- Current implementation map.
- Proposed architecture.
- File modification plan.
- Dependency plan.
- Performance considerations.
- Testing strategy.

Do not modify existing functionality during the audit.

PHASE 1 — AI UNIVERSE NAVIGATION AND OFFICE FOUNDATION

Implement:

- AI Universe two-tab navigation.
- Preserve existing AI Galaxy.
- Create AI Office entry point.
- Implement the office environment.
- Implement camera mode switching.
- Implement 2D and 3D camera behavior.
- Establish the simulation architecture.

PHASE 2 — OFFICE WORLD AND CHARACTER ENGINE

Implement:

- Office rooms.
- Furniture.
- Workstations.
- Pixel-art characters.
- Sprite animation.
- Character movement.
- Pathfinding.
- Collision detection.
- Character selection.
- Camera tracking.

PHASE 3 — REAL AGENT INTEGRATION

Implement:

- Agent Registry integration.
- Dynamic workspace allocation.
- Agent status synchronization.
- Task activity synchronization.
- Agent-to-Agent interactions.
- Meeting simulation.
- Executive Office reporting.
- Real-time event handling.

PHASE 4 — UI, OPTIMIZATION AND FINAL VALIDATION

Implement:

- Agent detail panels.
- Interaction UI.
- Camera controls.
- Responsive Android layouts.
- Memory optimization.
- Rendering optimization.
- Lifecycle handling.
- Error handling.
- Persistence.
- Automated tests.
- Integration tests.
- Final regression tests.

16. STRICT DEVELOPMENT RULES

- Do not break AI Galaxy.
- Do not replace existing Agent Runtime.
- Do not duplicate Agent Registry.
- Do not create fake Agents.
- Do not fabricate task progress.
- Do not fabricate Agent conversations.
- Do not introduce unnecessary dependencies.
- Do not perform unrelated refactoring.
- Do not remove existing features.
- Do not replace actual data with mock data.
- Do not leave incomplete placeholder implementations.
- Follow existing project conventions.
- Keep changes modular and maintainable.
- Preserve authentication, authorization, and existing application security.
- Do not silently swallow errors.
- Do not claim that a feature works without verifying it.

If a dependency or architectural decision introduces substantial risk, document it and evaluate alternatives before proceeding.

17. TESTING AND ACCEPTANCE CRITERIA

The implementation is considered complete only when:

1. AI Universe displays AI Galaxy and AI Office.
2. Existing AI Galaxy works without regression.
3. AI Office renders in the requested Isometric Pixel-Art style.
4. Characters remain 2D sprites in both modes.
5. 2D mode provides fixed isometric viewing.
6. 3D mode supports interactive camera rotation.
7. Both modes support zooming.
8. Camera switching preserves simulation state.
9. Actual Agents receive individual workspaces.
10. Adding an Agent creates or allocates another workspace.
11. Removing an Agent releases its workspace.
12. Character activities reflect actual Agent states.
13. Characters can navigate between rooms.
14. Characters can visit other Agents.
15. Agent communication is connected to the real communication system.
16. Agents can report to the Executive Office.
17. Character selection opens real Agent information.
18. Office state can be restored.
19. Android lifecycle behavior is stable.
20. No major memory, CPU, or UI responsiveness regression is introduced.

Provide test evidence for each applicable criterion.

18. FINAL DELIVERY REPORT

At completion, provide:

- Architecture implemented.
- Technologies selected and why.
- Files created.
- Files modified.
- Existing systems reused.
- Agent Runtime integration details.
- Implemented functionality.
- Performance improvements.
- Tests executed and results.
- Remaining limitations.
- Known issues.
- Suggested future improvements.

Maintain project documentation and update relevant .ai documentation according to existing project conventions.

---

FINAL EXECUTION DIRECTIVE

You are the lead Android engineer, software architect, simulation engineer, and QA engineer responsible for this implementation.

Your responsibility is to deliver a fully integrated AI Office experience within the existing ORQEN application.

Do not treat this as a visual mockup task.

Treat this as a real product feature connected to the actual ORQEN AI Agent ecosystem.

Work systematically through the implementation phases.

Prioritize correctness, architectural consistency, real Agent integration, visual fidelity, Android performance, and long-term maintainability.

Do not stop after writing a plan. After the architecture audit and implementation plan are established, proceed with implementation phase by phase.

Validate each phase before continuing.

Preserve all existing project functionality and user changes.

The final result must feel like a living AI company where every Agent has its own workspace, can perform real work, communicate with other Agents, move throughout the office, and interact with the owner.

Build the ORQEN AI Office.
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

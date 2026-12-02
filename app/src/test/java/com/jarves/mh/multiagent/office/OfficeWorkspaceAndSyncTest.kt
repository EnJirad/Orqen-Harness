package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.events.TeamCollaborationEvent
import com.jarves.mh.multiagent.events.TeamEventType
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentActivityState
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.EventPriority
import com.jarves.mh.multiagent.model.PrioritizedCollaborationEvent
import com.jarves.mh.multiagent.tasks.TaskStatus
import com.jarves.mh.multiagent.tasks.TeamTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficeWorkspaceAndSyncTest {

    private fun makeAgent(
        slot: AgentSlot,
        name: String,
        roleType: AgentRoleType,
        isWorking: Boolean = false,
        activity: ActivityType = ActivityType.WAITING,
        lifecycle: AgentLifecycleState = AgentLifecycleState.IDLE,
        currentTask: String = "",
    ): AgentState = AgentState(
        config = AgentConfig(
            slot = slot,
            name = name,
            role = AgentRole(
                type = roleType,
                systemInstructions = "Test",
                responsibilities = listOf("Build"),
            ),
        ),
        activityState = AgentActivityState(
            activity = activity,
            currentTask = currentTask,
            lastAction = activity.name,
        ),
        lifecycleState = lifecycle,
        isWorking = isWorking,
    )

    @Test
    fun zeroRegisteredAgentsProducesZeroWorkspacesAndZeroFakeCharacters() {
        val engine = OfficeWorldEngine()
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = emptyList()))

        val snap = engine.snapshot.value
        assertTrue(snap.workspaces.isEmpty())
        assertTrue(snap.characters.isEmpty())
    }

    @Test
    fun dynamicWorkspaceAllocationIsStableAndReleasesOnAgentRemoval() {
        val engine = OfficeWorldEngine()
        val dev = makeAgent(AgentSlot.AGENT_2, "Dev Bot", AgentRoleType.SOFTWARE_ENGINEER, isWorking = true, activity = ActivityType.WRITING_CODE)
        val qa = makeAgent(AgentSlot.AGENT_4, "QA Bot", AgentRoleType.TESTER)

        // 1. Register 2 real agents -> 2 unique desks
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(dev, qa), nowMs = 1000L))
        val snap1 = engine.snapshot.value
        assertEquals(2, snap1.workspaces.size)
        assertEquals(2, snap1.characters.size)
        val devDeskId = snap1.workspaces.first { it.agentId == "agent-02" }.deskId
        val qaDeskId = snap1.workspaces.first { it.agentId == "agent-04" }.deskId
        assertEquals(OfficeRoomManager.ROOM_DEVELOPER, snap1.workspaces.first { it.agentId == "agent-02" }.roomId)
        assertEquals(OfficeRoomManager.ROOM_QA, snap1.workspaces.first { it.agentId == "agent-04" }.roomId)

        // 2. Add a 3rd agent -> existing desks remain stable, 3rd desk allocated
        val lead = makeAgent(AgentSlot.AGENT_1, "Architect", AgentRoleType.TEAM_LEADER)
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(lead, dev, qa), nowMs = 2000L))
        val snap2 = engine.snapshot.value
        assertEquals(3, snap2.workspaces.size)
        assertEquals(devDeskId, snap2.workspaces.first { it.agentId == "agent-02" }.deskId)
        assertEquals(qaDeskId, snap2.workspaces.first { it.agentId == "agent-04" }.deskId)

        // 3. Remove QA agent -> QA desk released, Dev & Architect remain
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(lead, dev), nowMs = 3000L))
        val snap3 = engine.snapshot.value
        assertEquals(2, snap3.workspaces.size)
        assertNull(snap3.workspaces.firstOrNull { it.agentId == "agent-04" })
        assertNull(snap3.characters.firstOrNull { it.agentId == "agent-04" })
    }

    @Test
    fun runtimeSyncMapsRealProgressAndExplicitDisconnectedState() {
        val engine = OfficeWorldEngine()
        val dev = makeAgent(
            slot = AgentSlot.AGENT_2,
            name = "Coder",
            roleType = AgentRoleType.SOFTWARE_ENGINEER,
            isWorking = true,
            activity = ActivityType.WRITING_CODE,
            lifecycle = AgentLifecycleState.EXECUTING,
            currentTask = "Implement A* pathfinding",
        )

        // No tasks -> taskProgress must be null (never fabricated)
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(dev), tasks = emptyList(), nowMs = 1000L))
        val charNoTasks = engine.snapshot.value.characters.single()
        assertEquals(OfficeAgentStatus.EXECUTING, charNoTasks.status)
        assertEquals(CharacterAnimationState.TYPING, charNoTasks.animationState)
        assertNull("Progress must be null when no real task data exists", charNoTasks.taskProgress)

        // With 2 real tasks (1 completed, 1 in progress) -> progress = 0.5f
        val tasks = listOf(
            TeamTask(id = "t1", title = "Models", description = "", assignedSlot = AgentSlot.AGENT_2, status = TaskStatus.COMPLETED),
            TeamTask(id = "t2", title = "Nav", description = "", assignedSlot = AgentSlot.AGENT_2, status = TaskStatus.IN_PROGRESS),
        )
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(dev), tasks = tasks, nowMs = 2000L))
        assertEquals(0.5f, engine.snapshot.value.characters.single().taskProgress!!, 0.001f)

        // Runtime disconnected -> explicit DISCONNECTED status
        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(agents = listOf(dev), isRuntimeConnected = false, nowMs = 3000L),
        )
        val disconnected = engine.snapshot.value.characters.single()
        assertEquals(OfficeAgentStatus.DISCONNECTED, disconnected.status)
        assertEquals(false, disconnected.isRuntimeConnected)
    }

    @Test
    fun realCollaborationEventTriggersAgentToAgentWalkAndConversationAndReturn() {
        val engine = OfficeWorldEngine()
        val lead = makeAgent(AgentSlot.AGENT_1, "Architect", AgentRoleType.TEAM_LEADER)
        val dev = makeAgent(AgentSlot.AGENT_2, "Developer", AgentRoleType.SOFTWARE_ENGINEER, isWorking = true, activity = ActivityType.WRITING_CODE)

        val collabEvent = PrioritizedCollaborationEvent(
            event = TeamCollaborationEvent(
                type = TeamEventType.REVIEW_REQUESTED,
                senderSlot = AgentSlot.AGENT_2,
                targetSlot = AgentSlot.AGENT_1,
                taskId = "task-99",
                message = "Please review pathfinding engine",
                timestamp = 5000L,
            ),
            priority = EventPriority.HIGH,
        )

        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(
                agents = listOf(lead, dev),
                collaborationEvents = listOf(collabEvent),
                nowMs = 5100L,
            ),
        )

        val snapStart = engine.snapshot.value
        assertEquals(1, snapStart.activeInteractions.size)
        assertEquals(OfficeInteractionType.CODE_REVIEW, snapStart.activeInteractions.first().type)
        val devCharStart = snapStart.characters.first { it.agentId == "agent-02" }
        assertTrue(devCharStart.currentPath.isNotEmpty() || devCharStart.animationState == CharacterAnimationState.TALKING)

        // Advance simulation enough to walk to Architect, converse, and return to desk
        repeat(180) { engine.tick(100L) }
        val snapEnd = engine.snapshot.value
        assertTrue("Interaction should complete after conversation & return", snapEnd.activeInteractions.isEmpty())
    }

    @Test
    fun taskCompletionEventTriggersExecutiveOfficeReportAndAcknowledgement() {
        val engine = OfficeWorldEngine()
        val dev = makeAgent(AgentSlot.AGENT_2, "Developer", AgentRoleType.SOFTWARE_ENGINEER)

        val completionEvent = PrioritizedCollaborationEvent(
            event = TeamCollaborationEvent(
                type = TeamEventType.TASK_COMPLETED,
                senderSlot = AgentSlot.AGENT_2,
                targetSlot = null,
                taskId = "task-42",
                message = "Completed AI Office Core Engine",
                timestamp = 10_000L,
            ),
            priority = EventPriority.HIGH,
        )

        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(
                agents = listOf(dev),
                collaborationEvents = listOf(completionEvent),
                nowMs = 10_100L,
            ),
        )

        val reports = engine.snapshot.value.executiveReports
        assertEquals(1, reports.size)
        val report = reports.first()
        assertEquals(ExecutiveReportType.TASK_COMPLETION, report.type)
        assertEquals(false, report.isAcknowledged)
        assertNotNull(engine.snapshot.value.activeInteractions.firstOrNull { it.roomId == OfficeRoomManager.ROOM_EXECUTIVE })

        assertTrue(engine.acknowledgeExecutiveReport(report.id))
        assertTrue(engine.snapshot.value.executiveReports.first().isAcknowledged)
    }
}

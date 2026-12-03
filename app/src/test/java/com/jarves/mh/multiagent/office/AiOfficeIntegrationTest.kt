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
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * End-to-end integration tests for AI Office engine + persistence + AI Universe hub view switching.
 */
class AiOfficeIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun reassignAgentRoomImmediatelyUpdatesSnapshotRoutesCharacterAndPersistsAcrossRestart() {
        val configFile = File(tempFolder.root, ".orqen/ai_office_config.json")
        val persistence = OfficePersistenceManager(configFile)
        val engine = OfficeWorldEngine(persistenceManager = persistence)

        val dev = makeAgent(
            slot = AgentSlot.AGENT_2,
            name = "Dev Agent",
            roleType = AgentRoleType.SOFTWARE_ENGINEER,
            isWorking = true,
            activity = ActivityType.WRITING_CODE,
            lifecycle = AgentLifecycleState.EXECUTING,
            currentTask = "Build AI Office",
        )
        engine.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(dev), nowMs = 1000L))

        val initialChar = engine.snapshot.value.characters.single()
        val initialDeskId = initialChar.assignedDeskId
        assertNotNull(initialDeskId)
        assertEquals(OfficeRoomManager.ROOM_DEVELOPER, initialChar.currentRoomId)

        // Reassign Developer to Research Room via engine API
        assertTrue(engine.reassignAgentRoom(initialChar.agentId, OfficeRoomManager.ROOM_RESEARCH))
        val afterReassign = engine.snapshot.value.characters.single()
        assertNotEquals("Assigned desk ID must update immediately", initialDeskId, afterReassign.assignedDeskId)
        assertEquals(
            OfficeRoomManager.ROOM_RESEARCH,
            engine.snapshot.value.workspaces.single().roomId,
        )

        // Tick until character walks to the new desk in Research Room
        repeat(400) { engine.tick(50L) }
        val arrivedChar = engine.snapshot.value.characters.single()
        assertEquals(OfficeRoomManager.ROOM_RESEARCH, arrivedChar.currentRoomId)
        assertTrue(arrivedChar.currentPath.isEmpty())

        // Persist and restart engine: preferred room assignment must be restored
        engine.persistCurrentConfig(UniverseViewMode.OFFICE)
        val restarted = OfficeWorldEngine(persistenceManager = persistence)
        restarted.synchronizeWithRuntime(OfficeRuntimeInput(agents = listOf(dev), nowMs = 5000L))
        assertEquals(
            OfficeRoomManager.ROOM_RESEARCH,
            restarted.snapshot.value.workspaces.single().roomId,
        )
        assertEquals(
            OfficeRoomManager.ROOM_RESEARCH,
            restarted.snapshot.value.characters.single().currentRoomId,
        )
    }

    @Test
    fun switchingFromOfficeToGalaxyPreservesGalaxyViewModeUnderConcurrentPersistence() {
        val configFile = File(tempFolder.root, ".orqen/ai_office_config.json")
        val persistence = OfficePersistenceManager(configFile)
        val engine = OfficeWorldEngine(persistenceManager = persistence)
        engine.switchCameraMode(OfficeCameraMode.INTERACTIVE_3D)
        engine.selectRoom(OfficeRoomManager.ROOM_QA, focusCamera = true)
        engine.persistCurrentConfig(UniverseViewMode.OFFICE)

        // Simulate AiUniverseHubScreen switching selectedViewMode -> GALAXY right before AiOfficeScreen.onDispose
        var selectedViewMode = UniverseViewMode.OFFICE
        selectedViewMode = UniverseViewMode.GALAXY

        val executor = Executors.newFixedThreadPool(2)
        try {
            val hubSave = Callable {
                val current = persistence.load()
                persistence.save(current.copy(lastViewMode = selectedViewMode))
            }
            val officeDisposeSave = Callable {
                // Uses currentViewModeProvider() == selectedViewMode (GALAXY), never clobbers back to OFFICE
                engine.persistCurrentConfig(selectedViewMode)
            }
            executor.invokeAll(listOf(hubSave, officeDisposeSave)).forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }

        val reloaded = persistence.load()
        assertEquals(UniverseViewMode.GALAXY, reloaded.lastViewMode)
        assertEquals(OfficeCameraMode.INTERACTIVE_3D, reloaded.lastCameraMode)
        assertEquals(OfficeRoomManager.ROOM_QA, reloaded.lastSelectedRoomId)
    }

    @Test
    fun endToEndInteractionLifecycleAndExecutiveReportAcknowledgment() {
        val engine = OfficeWorldEngine()
        val architect = makeAgent(
            slot = AgentSlot.AGENT_1,
            name = "Architect",
            roleType = AgentRoleType.TEAM_LEADER,
            isWorking = true,
            activity = ActivityType.PLANNING,
            lifecycle = AgentLifecycleState.EXECUTING,
        )
        val dev = makeAgent(
            slot = AgentSlot.AGENT_2,
            name = "Developer",
            roleType = AgentRoleType.SOFTWARE_ENGINEER,
            isWorking = true,
            activity = ActivityType.WRITING_CODE,
            lifecycle = AgentLifecycleState.EXECUTING,
        )

        val helpEvent = PrioritizedCollaborationEvent(
            event = TeamCollaborationEvent(
                type = TeamEventType.REVIEW_REQUESTED,
                senderSlot = AgentSlot.AGENT_2,
                targetSlot = AgentSlot.AGENT_1,
                taskId = "task-nav-1",
                message = "Need architecture review on navigation grid",
                timestamp = 2000L,
            ),
            priority = EventPriority.HIGH,
        )
        val reportEvent = PrioritizedCollaborationEvent(
            event = TeamCollaborationEvent(
                type = TeamEventType.TASK_COMPLETED,
                senderSlot = AgentSlot.AGENT_1,
                targetSlot = null,
                taskId = "task-office-3",
                message = "AI Office integration verified",
                timestamp = 2100L,
            ),
            priority = EventPriority.HIGH,
        )

        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(
                agents = listOf(architect, dev),
                collaborationEvents = listOf(helpEvent, reportEvent),
                ownerName = "En",
                nowMs = 2200L,
            ),
        )

        val snap1 = engine.snapshot.value
        assertTrue("Real AI-to-AI interaction must start", snap1.activeInteractions.isNotEmpty())
        assertTrue("Real Executive Office report must be recorded", snap1.executiveReports.isNotEmpty())
        val report = snap1.executiveReports.first()
        assertFalse(report.isAcknowledged)

        // Acknowledge report
        assertTrue(engine.acknowledgeExecutiveReport(report.id))
        assertTrue(engine.snapshot.value.executiveReports.first { it.id == report.id }.isAcknowledged)

        // Advance simulation through walking -> conversation -> returning to desk -> completed
        repeat(600) { engine.tick(50L) }
        val snapEnd = engine.snapshot.value
        assertTrue("Completed interactions should clear from active list", snapEnd.activeInteractions.isEmpty())
        assertTrue(
            "Interaction completion event must be recorded",
            snapEnd.recentEvents.any { it.type == OfficeEventType.INTERACTION_COMPLETED },
        )
    }

    @Test
    fun `conversation target holds position and talks instead of wandering off`() {
        val engine = OfficeWorldEngine()
        val dev = makeAgent(AgentSlot.AGENT_2, "Dev", AgentRoleType.SOFTWARE_ENGINEER)
        val qa = makeAgent(AgentSlot.AGENT_4, "QA", AgentRoleType.TESTER)
        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(agents = listOf(dev, qa), ownerName = "En", nowMs = 1_000L),
        )

        assertTrue(
            engine.triggerAgentConversation(
                initiatorAgentId = AgentSlot.AGENT_2.id,
                targetAgentId = AgentSlot.AGENT_4.id,
                message = "Reviewing ApkDeliveryManager",
                type = OfficeInteractionType.CODE_REVIEW,
            ),
        )

        var conversationTicks = 0
        repeat(400) {
            engine.tick(50L)
            val snap = engine.snapshot.value
            val live = snap.activeInteractions
                .firstOrNull { it.phase == OfficeInteractionPhase.IN_CONVERSATION } ?: return@repeat
            conversationTicks += 1
            val qaChar = snap.characters.first { it.agentId == AgentSlot.AGENT_4.id }
            assertEquals(
                "A conversation target must answer, not walk away mid-conversation",
                CharacterAnimationState.TALKING,
                qaChar.animationState,
            )
            assertTrue(
                "A conversation target must not be routed anywhere while the conversation is live",
                qaChar.currentPath.isEmpty(),
            )
        }
        assertTrue("The live conversation must actually happen", conversationTicks > 0)
    }
}

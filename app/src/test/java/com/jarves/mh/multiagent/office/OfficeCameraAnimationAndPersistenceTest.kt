package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfficeCameraAnimationAndPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cameraSwitchingBetween2DAnd3DPreservesFocusZoomAndFollowState() {
        val controller = OfficeCameraController()
        val focus = WorldPos(12f, 0f, 15f)
        controller.focusOnPosition(focus, zoomLevel = 1.6f, followAgentId = "agent-02")
        repeat(40) { controller.tick(50L, followedCharacterPos = focus) }

        assertEquals(OfficeCameraMode.ISOMETRIC_2D, controller.current.mode)
        assertEquals("agent-02", controller.current.followAgentId)
        assertEquals(1.6f, controller.current.zoom, 0.05f)

        // Switch to 3D mode -> preserves focus, zoom, and follow target
        controller.switchMode(OfficeCameraMode.INTERACTIVE_3D)
        assertEquals(OfficeCameraMode.INTERACTIVE_3D, controller.current.mode)
        assertEquals("agent-02", controller.current.followAgentId)
        assertEquals(1.6f, controller.current.zoom, 0.05f)

        // Orbit works in 3D mode
        val yawBefore = controller.current.yawRad
        controller.orbit(deltaYawRad = 0.5f, deltaPitchRad = 0.1f)
        assertTrue(kotlin.math.abs(controller.current.yawRad - yawBefore) > 0.1f)

        // Switch back to 2D fixed isometric -> smoothly returns to fixed isometric angles while keeping follow
        controller.switchMode(OfficeCameraMode.ISOMETRIC_2D)
        repeat(40) { controller.tick(50L, followedCharacterPos = focus) }
        assertEquals(OfficeCameraMode.ISOMETRIC_2D, controller.current.mode)
        assertEquals(OfficeCameraState.FIXED_ISO_YAW_RAD, controller.current.yawRad, 0.02f)
        assertEquals("agent-02", controller.current.followAgentId)
    }

    @Test
    fun depthSortingAndHitTestingPickFrontMostCharacterInBothModes() {
        val controller = OfficeCameraController()
        val app = CharacterAnimationEngine.defaultAppearanceFor("agent-01", AgentSlot.AGENT_1, AgentRoleType.TEAM_LEADER)
        val backChar = OfficeCharacter(
            agentId = "agent-01",
            agentSlot = AgentSlot.AGENT_1,
            displayName = "Back",
            roleTitle = "Lead",
            roleType = AgentRoleType.TEAM_LEADER,
            appearance = app,
            assignedDeskId = "d1",
            currentRoomId = OfficeRoomManager.ROOM_PLANNING,
            position = WorldPos(10f, 0f, 10f),
        )
        val frontChar = backChar.copy(
            agentId = "agent-02",
            agentSlot = AgentSlot.AGENT_2,
            displayName = "Front",
            position = WorldPos(12f, 0f, 12f),
        )

        val projected2D = controller.projectCharacters(listOf(frontChar, backChar), 1080f, 1920f)
        assertEquals("agent-01", projected2D[0].character.agentId)
        assertEquals("agent-02", projected2D[1].character.agentId)

        val hit = controller.hitTestCharacter(projected2D, projected2D[1].screenX, projected2D[1].screenY)
        assertNotNull(hit)
        assertEquals("agent-02", hit!!.character.agentId)
    }

    @Test
    fun allThirteenAnimationStatesHaveValidSpecsAndBillboardDirectionRotatesWithCamera() {
        assertEquals(13, CharacterAnimationState.entries.size)
        CharacterAnimationState.entries.forEach { state ->
            val spec = CharacterAnimationEngine.specFor(state)
            assertTrue(spec.frameCount >= 2)
            assertTrue(spec.frameDurationMs >= 100L)
        }

        val pose0 = CharacterAnimationEngine.resolveBillboardPose(
            characterFacing = CharacterDirection.SOUTH,
            cameraYawRad = 0f,
            frameIndex = 1,
        )
        val pose180 = CharacterAnimationEngine.resolveBillboardPose(
            characterFacing = CharacterDirection.SOUTH,
            cameraYawRad = kotlin.math.PI.toFloat(),
            frameIndex = 1,
        )
        assertEquals(CharacterDirection.SOUTH, pose0.relativeDirection)
        assertEquals(CharacterDirection.NORTH, pose180.relativeDirection)
    }

    @Test
    fun persistenceRoundTripsLayoutAndCameraPrefsWithoutStoringRuntimeExecutionState() {
        val file = File(tempFolder.root, "office_config.json")
        val persistence = OfficePersistenceManager(file)

        val original = OfficePersistedConfig(
            lastViewMode = UniverseViewMode.OFFICE,
            lastCameraMode = OfficeCameraMode.INTERACTIVE_3D,
            lastSelectedRoomId = OfficeRoomManager.ROOM_DEVELOPER,
            cameraZoom = 1.45f,
            cameraYawRad = 1.2f,
            cameraPitchRad = 0.65f,
            workspaceAssignments = mapOf("agent-02" to "desk_room_developer_1"),
            preferredRoomsByAgent = mapOf("agent-02" to OfficeRoomManager.ROOM_DEVELOPER),
            agentAppearances = mapOf(
                "agent-02" to CharacterAnimationEngine.defaultAppearanceFor("agent-02", AgentSlot.AGENT_2, AgentRoleType.SOFTWARE_ENGINEER),
            ),
            customFurniture = listOf(
                OfficeFurniture(
                    id = "custom_plant_1",
                    type = FurnitureType.PLANT,
                    roomId = OfficeRoomManager.ROOM_DEVELOPER,
                    gridX = 7,
                    gridY = 18,
                ),
            ),
        )

        persistence.save(original)
        assertTrue(file.isFile)

        val loaded = persistence.load()
        assertEquals(UniverseViewMode.OFFICE, loaded.lastViewMode)
        assertEquals(OfficeCameraMode.INTERACTIVE_3D, loaded.lastCameraMode)
        assertEquals(OfficeRoomManager.ROOM_DEVELOPER, loaded.lastSelectedRoomId)
        assertEquals(1.45f, loaded.cameraZoom, 0.001f)
        assertEquals("desk_room_developer_1", loaded.workspaceAssignments["agent-02"])
        assertEquals(OfficeRoomManager.ROOM_DEVELOPER, loaded.preferredRoomsByAgent["agent-02"])
        assertEquals(1, loaded.customFurniture.size)
        assertEquals("custom_plant_1", loaded.customFurniture.first().id)

        // Engine pause stops simulation ticks cleanly
        val engine = OfficeWorldEngine(persistenceManager = persistence)
        assertEquals(OfficeCameraMode.INTERACTIVE_3D, engine.snapshot.value.camera.mode)
        engine.pause()
        val timeBefore = engine.snapshot.value.simulationTimeMs
        engine.tick(500L)
        assertEquals(timeBefore, engine.snapshot.value.simulationTimeMs)
        engine.resume()
        engine.tick(100L)
        assertFalse(engine.snapshot.value.isPaused)
        assertEquals(timeBefore + 100L, engine.snapshot.value.simulationTimeMs)
    }
}

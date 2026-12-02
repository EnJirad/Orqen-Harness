package com.jarves.mh.multiagent.ui.office

import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentActivityState
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.office.CharacterAnimationState
import com.jarves.mh.multiagent.office.ExecutiveReportType
import com.jarves.mh.multiagent.office.FurnitureType
import com.jarves.mh.multiagent.office.OfficeAgentStatus
import com.jarves.mh.multiagent.office.OfficeCameraMode
import com.jarves.mh.multiagent.office.OfficePersistenceManager
import com.jarves.mh.multiagent.office.OfficePersistedConfig
import com.jarves.mh.multiagent.office.OfficeRoomManager
import com.jarves.mh.multiagent.office.OfficeRoomType
import com.jarves.mh.multiagent.office.OfficeRuntimeInput
import com.jarves.mh.multiagent.office.OfficeWorldEngine
import com.jarves.mh.multiagent.office.UniverseViewMode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AiOfficeUiStateAndPaletteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun allRoomTypesStatusesAnimationsAndReportsHaveDistinctValidVisualMetadata() {
        OfficeRoomType.entries.forEach { roomType ->
            val style = OfficePixelArtPalette.roomStyleFor(roomType)
            assertTrue(style.floorPrimary != style.wallTop)
            assertTrue(style.accent.alpha > 0.9f)
        }

        OfficeAgentStatus.entries.forEach { status ->
            val label = OfficePixelArtPalette.statusLabel(status)
            assertTrue(label.isNotBlank())
            assertFalse("UI label must not contain emojis: $label", containsEmoji(label))
            OfficePixelArtPalette.statusIcon(status)
            assertTrue(OfficePixelArtPalette.statusColor(status).alpha > 0.9f)
        }

        CharacterAnimationState.entries.forEach { anim ->
            val label = OfficePixelArtPalette.animationLabel(anim)
            assertTrue(label.isNotBlank())
            assertFalse("Animation label must not contain emojis: $label", containsEmoji(label))
        }

        ExecutiveReportType.entries.forEach { reportType ->
            val label = OfficePixelArtPalette.reportTypeLabel(reportType)
            assertTrue(label.isNotBlank())
            assertFalse("Report label must not contain emojis: $label", containsEmoji(label))
            OfficePixelArtPalette.reportTypeIcon(reportType)
            assertTrue(OfficePixelArtPalette.reportTypeBadgeColor(reportType).alpha > 0.9f)
        }

        FurnitureType.entries.forEach { furniture ->
            assertTrue(OfficePixelArtPalette.furnitureLabel(furniture).isNotBlank())
        }
    }

    @Test
    fun renderQueueSortsFurnitureOwnerAndCharactersBackToFrontIn2DAnd3D() {
        val engine = OfficeWorldEngine()
        val dev = AgentState(
            config = AgentConfig(
                slot = AgentSlot.AGENT_2,
                name = "Dev Agent",
                role = AgentRole(
                    type = AgentRoleType.SOFTWARE_ENGINEER,
                    systemInstructions = "Build",
                    responsibilities = listOf("Code"),
                ),
            ),
            activityState = AgentActivityState(
                activity = ActivityType.WRITING_CODE,
                currentTask = "Implement Office Canvas",
            ),
            lifecycleState = AgentLifecycleState.EXECUTING,
            isWorking = true,
        )
        val qa = AgentState(
            config = AgentConfig(
                slot = AgentSlot.AGENT_4,
                name = "QA Agent",
                role = AgentRole(
                    type = AgentRoleType.TESTER,
                    systemInstructions = "Test",
                    responsibilities = listOf("Verify"),
                ),
            ),
            activityState = AgentActivityState(activity = ActivityType.WAITING),
            lifecycleState = AgentLifecycleState.IDLE,
            isWorking = false,
        )

        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(
                agents = listOf(dev, qa),
                ownerName = "En",
                nowMs = 1000L,
            ),
        )

        listOf(OfficeCameraMode.ISOMETRIC_2D, OfficeCameraMode.INTERACTIVE_3D).forEach { mode ->
            engine.switchCameraMode(mode)
            repeat(30) { engine.cameraController.tick(50L) }

            val snap = engine.snapshot.value
            val camState = engine.cameraController.current
            val projectedChars = engine.cameraController.projectCharacters(
                characters = snap.characters,
                viewportWidth = 1080f,
                viewportHeight = 1920f,
                state = camState,
            )
            val queue = buildOfficeRenderQueue(
                snapshot = snap,
                cameraController = engine.cameraController,
                cameraState = camState,
                ownerCoord = engine.roomManager.executiveOwnerCoord(),
                viewportWidth = 1080f,
                viewportHeight = 1920f,
                projectedCharacters = projectedChars,
            )

            assertTrue(queue.isNotEmpty())
            assertFalse(
                "Area rugs should render on floor pass, not standing render queue",
                queue.any { it is OfficeRenderItem.FurnitureItem && it.furniture.type == FurnitureType.AREA_RUG },
            )
            assertTrue(
                "Owner sprite should be present in render queue",
                queue.any { it is OfficeRenderItem.OwnerSpriteItem && it.ownerName == "En" },
            )
            assertEquals(
                2,
                queue.count { it is OfficeRenderItem.CharacterSpriteItem },
            )

            val devWorkspace = snap.workspaces.first { it.agentId == "agent-02" }
            val qaWorkspace = snap.workspaces.first { it.agentId == "agent-04" }
            val devDeskItem = queue.filterIsInstance<OfficeRenderItem.FurnitureItem>()
                .first { it.furniture.id == "furn_desk_${devWorkspace.deskId}" }
            val qaDeskItem = queue.filterIsInstance<OfficeRenderItem.FurnitureItem>()
                .first { it.furniture.id == "furn_desk_${qaWorkspace.deskId}" }
            assertTrue("Working dev desk should show active glowing monitor", devDeskItem.isActiveWorkstation)
            assertFalse("Idle QA desk should show dim monitor", qaDeskItem.isActiveWorkstation)

            // Verify monotonic Painter's algorithm depth ordering
            for (i in 1 until queue.size) {
                assertTrue(
                    "Render queue out of depth order at index $i for mode $mode",
                    queue[i - 1].depthKey <= queue[i].depthKey + 0.0001f,
                )
            }
        }
    }

    @Test
    fun viewModePersistencePreservesExistingOfficeConfig() {
        val file = File(tempFolder.root, "ai_office_config.json")
        val persistence = OfficePersistenceManager(file)
        val initial = OfficePersistedConfig(
            lastViewMode = UniverseViewMode.GALAXY,
            lastCameraMode = OfficeCameraMode.INTERACTIVE_3D,
            lastSelectedRoomId = OfficeRoomManager.ROOM_DEVELOPER,
            cameraZoom = 1.55f,
            workspaceAssignments = mapOf("agent-02" to "desk_room_developer_1"),
            preferredRoomsByAgent = mapOf("agent-02" to OfficeRoomManager.ROOM_DEVELOPER),
        )
        persistence.save(initial)

        // Simulate AiUniverseHubScreen switching to AI Office while preserving existing fields
        val loadedBeforeSwitch = persistence.load()
        persistence.save(loadedBeforeSwitch.copy(lastViewMode = UniverseViewMode.OFFICE))

        val reloaded = persistence.load()
        assertEquals(UniverseViewMode.OFFICE, reloaded.lastViewMode)
        assertEquals(OfficeCameraMode.INTERACTIVE_3D, reloaded.lastCameraMode)
        assertEquals(OfficeRoomManager.ROOM_DEVELOPER, reloaded.lastSelectedRoomId)
        assertEquals(1.55f, reloaded.cameraZoom, 0.001f)
        assertEquals("desk_room_developer_1", reloaded.workspaceAssignments["agent-02"])
    }

    private fun containsEmoji(text: String): Boolean {
        return text.codePoints().anyMatch { cp ->
            (cp in 0x1F300..0x1FAFF) || (cp in 0x2600..0x27BF)
        }
    }
}

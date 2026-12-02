package com.jarves.mh.multiagent.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficeNavigationAndRoomTest {

    @Test
    fun defaultOfficeContainsAllSevenRequiredRooms() {
        val roomManager = OfficeRoomManager()
        val types = roomManager.getRooms().map { it.type }.toSet()

        assertEquals(7, types.size)
        assertTrue(OfficeRoomType.EXECUTIVE_OFFICE in types)
        assertTrue(OfficeRoomType.DEVELOPER_ROOM in types)
        assertTrue(OfficeRoomType.PLANNING_ROOM in types)
        assertTrue(OfficeRoomType.QA_ROOM in types)
        assertTrue(OfficeRoomType.RESEARCH_ROOM in types)
        assertTrue(OfficeRoomType.MEETING_ROOM in types)
        assertTrue(OfficeRoomType.COLLABORATION_AREA in types)
    }

    @Test
    fun pathfindingNavigatesBetweenDeveloperRoomAndExecutiveOfficeWithoutHittingObstacles() {
        val roomManager = OfficeRoomManager()
        val nav = CharacterNavigationEngine(roomManager)

        val start = GridCoord(4, 15) // Inside Developer Room
        val goal = roomManager.executiveVisitorCoord() // Inside Executive Office (5, 5)
        val path = nav.findPath(start, goal, agentId = "agent-02")

        assertTrue("Path should be non-empty", path.isNotEmpty())
        assertEquals("Path must end at executive visitor tile", goal, path.last())
        assertTrue(
            "Every tile in path must be walkable (no walls or blocking furniture)",
            path.all { roomManager.isWalkable(it) },
        )
    }

    @Test
    fun pathfindingAvoidsAddedFurnitureObstacleAndPreventsCornerCutting() {
        val roomManager = OfficeRoomManager()
        val nav = CharacterNavigationEngine(roomManager)

        // Place a blocking bookshelf in the corridor
        val obstacle = OfficeFurniture(
            id = "test_barrier",
            type = FurnitureType.BOOKSHELF,
            roomId = OfficeRoomManager.ROOM_DEVELOPER,
            gridX = 10,
            gridY = 9,
            widthTiles = 1,
            heightTiles = 2,
        )
        assertTrue(roomManager.addFurniture(obstacle))
        assertFalse(roomManager.isWalkable(GridCoord(10, 9)))
        assertFalse(roomManager.isWalkable(GridCoord(10, 10)))

        val start = GridCoord(8, 9)
        val goal = GridCoord(12, 9)
        val path = nav.findPath(start, goal, agentId = "agent-02")

        assertTrue(path.isNotEmpty())
        assertEquals(goal, path.last())
        assertFalse(GridCoord(10, 9) in path)
        assertFalse(GridCoord(10, 10) in path)

        // Verify no diagonal step cuts across a blocked corner
        var prev = start
        for (step in path) {
            val dx = step.x - prev.x
            val dy = step.y - prev.y
            if (dx != 0 && dy != 0) {
                assertTrue(roomManager.isWalkable(GridCoord(prev.x + dx, prev.y)))
                assertTrue(roomManager.isWalkable(GridCoord(prev.x, prev.y + dy)))
            }
            prev = step
        }
    }

    @Test
    fun destinationReservationPreventsAgentOverlap() {
        val roomManager = OfficeRoomManager()
        val nav = CharacterNavigationEngine(roomManager)
        val target = GridCoord(12, 9)

        val res1 = nav.reserveDestination("agent-01", target)
        val res2 = nav.reserveDestination("agent-02", target)

        assertEquals(target, res1)
        assertNotNull(res2)
        assertNotEquals("Second agent must receive a distinct adjacent tile", res1, res2)
        assertTrue(roomManager.isWalkable(res2!!))
    }

    @Test
    fun modularRoomExpansionResizesGridAndCarvesWalkableSpace() {
        val roomManager = OfficeRoomManager()
        val newRoom = OfficeRoom(
            id = "room_ai_lab",
            type = OfficeRoomType.RESEARCH_ROOM,
            name = "AI Expansion Lab",
            bounds = GridRect(minX = 28, minY = 8, width = 6, height = 5),
            floorTile = OfficeTileType.CARPET,
            doorwayCoords = listOf(GridCoord(27, 10)),
            maxWorkstations = 2,
        )

        assertTrue(roomManager.addRoom(newRoom))
        assertTrue(roomManager.gridWidth >= 35)
        assertNotNull(roomManager.getRoom("room_ai_lab"))
        assertTrue(roomManager.isWalkable(GridCoord(30, 10)))
    }
}

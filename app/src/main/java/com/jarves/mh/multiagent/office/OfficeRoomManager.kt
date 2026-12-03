package com.jarves.mh.multiagent.office

/**
 * Modular floorplan, room registry, furniture placement, and collision grid manager.
 *
 * Default layout (28 x 22 tiles):
 *   Top row (y: 1..8):
 *     - Executive Office (x: 1..8, y: 1..7)
 *     - Planning Room    (x: 9..17, y: 1..7)
 *     - Research Room    (x: 18..26, y: 1..7)
 *   Central Corridor (y: 8..11, x: 1..26)
 *   Bottom row (y: 12..20):
 *     - Developer Room      (x: 1..9, y: 12..20)
 *     - QA Room             (x: 10..17, y: 12..20)
 *     - Meeting Room        (x: 18..26, y: 12..16)
 *     - Collaboration Area  (x: 18..26, y: 17..20)
 */
class OfficeRoomManager(
    initialWidth: Int = DEFAULT_GRID_WIDTH,
    initialHeight: Int = DEFAULT_GRID_HEIGHT,
) {
    var gridWidth: Int = initialWidth
        private set
    var gridHeight: Int = initialHeight
        private set

    private val roomsById = LinkedHashMap<String, OfficeRoom>()
    private val furnitureById = LinkedHashMap<String, OfficeFurniture>()
    private var tiles: Array<Array<OfficeTileType>> = createEmptyGrid(gridWidth, gridHeight)
    private var blockedTiles: Set<GridCoord> = emptySet()

    init {
        buildDefaultOfficeLayout()
    }

    fun getRooms(): List<OfficeRoom> = roomsById.values.toList()

    fun getRoom(roomId: String): OfficeRoom? = roomsById[roomId]

    fun getRoomByType(type: OfficeRoomType): OfficeRoom? =
        roomsById.values.firstOrNull { it.type == type }

    fun getFurniture(): List<OfficeFurniture> = furnitureById.values.toList()

    fun getFurnitureInRoom(roomId: String): List<OfficeFurniture> =
        furnitureById.values.filter { it.roomId == roomId }

    fun tileAt(coord: GridCoord): OfficeTileType {
        if (coord.x !in 0 until gridWidth || coord.y !in 0 until gridHeight) {
            return OfficeTileType.VOID
        }
        return tiles[coord.y][coord.x]
    }

    fun isWalkable(coord: GridCoord): Boolean {
        val tile = tileAt(coord)
        if (!tile.walkableByDefault) return false
        return coord !in blockedTiles
    }

    fun roomAt(coord: GridCoord): OfficeRoom? =
        roomsById.values.firstOrNull { it.bounds.contains(coord) }

    fun roomAt(pos: WorldPos): OfficeRoom? = roomAt(pos.toGridCoord())

    /**
     * Standing position in the Executive Office where an AI Agent reports to the Owner.
     */
    fun executiveVisitorCoord(): GridCoord = GridCoord(5, 5)

    /**
     * Owner's executive chair/standing coordinate inside Executive Office (walkable seat behind desk).
     */
    fun executiveOwnerCoord(): GridCoord = GridCoord(4, 2)

    /**
     * Finds a walkable tile immediately adjacent to [center] so an agent initiating conversation
     * can walk right up and stand next to the target agent wherever they currently are.
     */
    fun findAdjacentWalkableTile(center: GridCoord): GridCoord? {
        val offsets = listOf(
            GridCoord(0, 1),
            GridCoord(1, 0),
            GridCoord(-1, 0),
            GridCoord(0, -1),
            GridCoord(1, 1),
            GridCoord(-1, 1),
            GridCoord(1, -1),
            GridCoord(-1, -1),
        )
        for (off in offsets) {
            val candidate = GridCoord(center.x + off.x, center.y + off.y)
            if (isWalkable(candidate)) return candidate
        }
        return if (isWalkable(center)) center else null
    }

    /**
     * Walkable points of interest around the office for autonomous idle AI life behaviors
     * (coffee station, lounge sofa, bookshelf, whiteboard, corridor stroll).
     */
    fun idleActivitySpots(): List<Pair<AutonomousIdleActivity, GridCoord>> {
        val candidates = listOf(
            AutonomousIdleActivity.GETTING_COFFEE to GridCoord(2, 19),
            AutonomousIdleActivity.LOUNGING to GridCoord(24, 18),
            AutonomousIdleActivity.BROWSING_BOOKS to GridCoord(19, 2),
            AutonomousIdleActivity.VISITING_WHITEBOARD to GridCoord(12, 2),
            AutonomousIdleActivity.STROLLING_CORRIDOR to GridCoord(10, 9),
            AutonomousIdleActivity.STROLLING_CORRIDOR to GridCoord(18, 10),
        )
        return candidates.filter { (_, coord) -> isWalkable(coord) }
    }

    /**
     * Available seating/standing slots around the Meeting Room table.
     */
    fun meetingRoomSlots(): List<GridCoord> = listOf(
        GridCoord(20, 13),
        GridCoord(22, 13),
        GridCoord(24, 13),
        GridCoord(20, 15),
        GridCoord(22, 15),
        GridCoord(24, 15),
    )

    /**
     * Modular expansion: add a new room (expanding the grid bounds if needed).
     */
    fun addRoom(room: OfficeRoom): Boolean {
        if (roomsById.containsKey(room.id)) return false
        val requiredW = maxOf(gridWidth, room.bounds.maxX + 1)
        val requiredH = maxOf(gridHeight, room.bounds.maxY + 1)
        if (requiredW > gridWidth || requiredH > gridHeight) {
            resizeGrid(requiredW, requiredH)
        }
        roomsById[room.id] = room
        carveRoom(room)
        rebuildBlockedCache()
        return true
    }

    /**
     * Add furniture if within bounds and not colliding with walls/void.
     */
    fun addFurniture(item: OfficeFurniture): Boolean {
        if (furnitureById.containsKey(item.id)) return false
        val tilesToOccupy = item.occupiedTiles()
        if (tilesToOccupy.any { tileAt(it) == OfficeTileType.VOID || tileAt(it) == OfficeTileType.WALL }) {
            return false
        }
        furnitureById[item.id] = item
        rebuildBlockedCache()
        return true
    }

    fun removeFurniture(furnitureId: String): Boolean {
        val removed = furnitureById.remove(furnitureId) != null
        if (removed) rebuildBlockedCache()
        return removed
    }

    /**
     * Find a walkable desk anchor (deskCoord, seatCoord, approachCoord) inside a room
     * that does not collide with existing furniture or occupied desks.
     */
    fun findAvailableDeskSlot(
        roomId: String,
        occupiedDeskCoords: Set<GridCoord>,
    ): Triple<GridCoord, GridCoord, GridCoord>? {
        val room = roomsById[roomId] ?: return null
        val candidates = candidateDeskSlotsForRoom(room)
        return candidates.firstOrNull { (desk, seat, approach) ->
            desk !in occupiedDeskCoords &&
                isTileFreeForDesk(desk) &&
                isWalkable(seat) &&
                isWalkable(approach)
        }
    }

    private fun isTileFreeForDesk(coord: GridCoord): Boolean {
        val tile = tileAt(coord)
        if (!tile.walkableByDefault) return false
        return coord !in blockedTiles
    }

    private fun candidateDeskSlotsForRoom(room: OfficeRoom): List<Triple<GridCoord, GridCoord, GridCoord>> {
        val result = mutableListOf<Triple<GridCoord, GridCoord, GridCoord>>()
        // Leave 1-tile perimeter inside room walls for clean navigation
        val startX = room.bounds.minX + 1
        val endX = room.bounds.maxX - 2
        val startY = room.bounds.minY + 1
        val endY = room.bounds.maxY - 3
        var y = startY
        while (y <= endY) {
            var x = startX
            while (x <= endX) {
                val desk = GridCoord(x, y)
                val seat = GridCoord(x, y + 1)
                val approach = GridCoord(x, (y + 2).coerceAtMost(room.bounds.maxY - 1))
                result += Triple(desk, seat, approach)
                x += 2
            }
            y += 3
        }
        return result
    }

    private fun buildDefaultOfficeLayout() {
        roomsById.clear()
        furnitureById.clear()
        tiles = createEmptyGrid(gridWidth, gridHeight)

        // Carve main central corridor (y = 8..11, x = 1..26)
        for (y in 8..11) {
            for (x in 1 until gridWidth - 1) {
                tiles[y][x] = OfficeTileType.WOOD_FLOOR
            }
        }

        val defaultRooms = listOf(
            OfficeRoom(
                id = ROOM_EXECUTIVE,
                type = OfficeRoomType.EXECUTIVE_OFFICE,
                name = "Executive Office",
                bounds = GridRect(minX = 1, minY = 1, width = 7, height = 7),
                floorTile = OfficeTileType.EXEC_CARPET,
                doorwayCoords = listOf(GridCoord(4, 7), GridCoord(5, 7)),
                maxWorkstations = 1,
            ),
            OfficeRoom(
                id = ROOM_PLANNING,
                type = OfficeRoomType.PLANNING_ROOM,
                name = "Planning Room",
                bounds = GridRect(minX = 9, minY = 1, width = 8, height = 7),
                floorTile = OfficeTileType.CARPET,
                doorwayCoords = listOf(GridCoord(12, 7), GridCoord(13, 7)),
                maxWorkstations = 4,
            ),
            OfficeRoom(
                id = ROOM_RESEARCH,
                type = OfficeRoomType.RESEARCH_ROOM,
                name = "Research Room",
                bounds = GridRect(minX = 18, minY = 1, width = 9, height = 7),
                floorTile = OfficeTileType.CARPET,
                doorwayCoords = listOf(GridCoord(21, 7), GridCoord(22, 7)),
                maxWorkstations = 4,
            ),
            OfficeRoom(
                id = ROOM_DEVELOPER,
                type = OfficeRoomType.DEVELOPER_ROOM,
                name = "Developer Room",
                bounds = GridRect(minX = 1, minY = 12, width = 8, height = 9),
                floorTile = OfficeTileType.WOOD_FLOOR,
                doorwayCoords = listOf(GridCoord(4, 12), GridCoord(5, 12)),
                maxWorkstations = 6,
            ),
            OfficeRoom(
                id = ROOM_QA,
                type = OfficeRoomType.QA_ROOM,
                name = "QA Room",
                bounds = GridRect(minX = 10, minY = 12, width = 7, height = 9),
                floorTile = OfficeTileType.TILE_FLOOR,
                doorwayCoords = listOf(GridCoord(13, 12), GridCoord(14, 12)),
                maxWorkstations = 4,
            ),
            OfficeRoom(
                id = ROOM_MEETING,
                type = OfficeRoomType.MEETING_ROOM,
                name = "Meeting Room",
                bounds = GridRect(minX = 18, minY = 12, width = 9, height = 5),
                floorTile = OfficeTileType.CARPET,
                doorwayCoords = listOf(GridCoord(21, 12), GridCoord(22, 12)),
                maxWorkstations = 0,
            ),
            OfficeRoom(
                id = ROOM_COLLABORATION,
                type = OfficeRoomType.COLLABORATION_AREA,
                name = "Collaboration Area",
                bounds = GridRect(minX = 18, minY = 17, width = 9, height = 4),
                floorTile = OfficeTileType.WOOD_FLOOR,
                doorwayCoords = listOf(GridCoord(18, 18), GridCoord(18, 19)),
                maxWorkstations = 4,
            ),
        )

        defaultRooms.forEach { room ->
            roomsById[room.id] = room
            carveRoom(room)
        }

        // Open connecting passage between QA Room and Collaboration Area
        tiles[18][17] = OfficeTileType.DOORWAY
        tiles[19][17] = OfficeTileType.DOORWAY

        // Add cozy pixel-art office furniture (warm, detailed, non-blocking where walkable)
        val initialFurniture = listOf(
            // Executive Office
            OfficeFurniture("furn_exec_desk", FurnitureType.EXECUTIVE_DESK, ROOM_EXECUTIVE, 3, 3, 3, 1, CharacterDirection.SOUTH, "Owner Desk"),
            OfficeFurniture("furn_exec_chair", FurnitureType.OFFICE_CHAIR, ROOM_EXECUTIVE, 4, 2, 1, 1, CharacterDirection.SOUTH),
            OfficeFurniture("furn_exec_bookshelf", FurnitureType.BOOKSHELF, ROOM_EXECUTIVE, 1, 1, 2, 1, CharacterDirection.SOUTH),
            OfficeFurniture("furn_exec_plant", FurnitureType.PLANT, ROOM_EXECUTIVE, 7, 1, 1, 1),
            OfficeFurniture("furn_exec_rug", FurnitureType.AREA_RUG, ROOM_EXECUTIVE, 3, 4, 3, 2),
            // Planning Room
            OfficeFurniture("furn_plan_board", FurnitureType.WHITEBOARD, ROOM_PLANNING, 11, 1, 3, 1, CharacterDirection.SOUTH, "Architecture Board"),
            OfficeFurniture("furn_plan_plant", FurnitureType.PLANT, ROOM_PLANNING, 16, 1, 1, 1),
            // Research Room
            OfficeFurniture("furn_res_shelf", FurnitureType.BOOKSHELF, ROOM_RESEARCH, 19, 1, 2, 1, CharacterDirection.SOUTH),
            OfficeFurniture("furn_res_server", FurnitureType.SERVER_RACK, ROOM_RESEARCH, 25, 1, 1, 1, CharacterDirection.SOUTH),
            // Developer Room
            OfficeFurniture("furn_dev_coffee", FurnitureType.COFFEE_STATION, ROOM_DEVELOPER, 1, 19, 1, 1, CharacterDirection.EAST),
            OfficeFurniture("furn_dev_plant", FurnitureType.PLANT, ROOM_DEVELOPER, 8, 19, 1, 1),
            // QA Room
            OfficeFurniture("furn_qa_board", FurnitureType.WHITEBOARD, ROOM_QA, 11, 19, 2, 1, CharacterDirection.NORTH, "Test Matrix"),
            OfficeFurniture("furn_qa_lamp", FurnitureType.FLOOR_LAMP, ROOM_QA, 16, 19, 1, 1),
            // Meeting Room
            OfficeFurniture("furn_meet_table", FurnitureType.MEETING_TABLE, ROOM_MEETING, 20, 14, 5, 1, CharacterDirection.SOUTH, "Conference Table"),
            OfficeFurniture("furn_meet_plant", FurnitureType.PLANT, ROOM_MEETING, 26, 12, 1, 1),
            // Collaboration Area
            OfficeFurniture("furn_collab_sofa", FurnitureType.LOUNGE_SOFA, ROOM_COLLABORATION, 24, 19, 2, 1, CharacterDirection.NORTH),
            OfficeFurniture("furn_collab_rug", FurnitureType.AREA_RUG, ROOM_COLLABORATION, 20, 18, 3, 2),
            // Corridor decor
            OfficeFurniture("furn_hall_plant_w", FurnitureType.PLANT, ROOM_EXECUTIVE, 1, 9, 1, 1),
            OfficeFurniture("furn_hall_plant_e", FurnitureType.PLANT, ROOM_RESEARCH, 26, 9, 1, 1),
        )
        initialFurniture.forEach { furnitureById[it.id] = it }
        rebuildBlockedCache()
    }

    private fun carveRoom(room: OfficeRoom) {
        for (y in room.bounds.minY until room.bounds.maxY) {
            for (x in room.bounds.minX until room.bounds.maxX) {
                tiles[y][x] = room.floorTile
            }
        }
        room.doorwayCoords.forEach { door ->
            if (door.x in 0 until gridWidth && door.y in 0 until gridHeight) {
                tiles[door.y][door.x] = OfficeTileType.DOORWAY
            }
        }
    }

    private fun resizeGrid(newWidth: Int, newHeight: Int) {
        val next = createEmptyGrid(newWidth, newHeight)
        for (y in 0 until gridHeight) {
            for (x in 0 until gridWidth) {
                next[y][x] = tiles[y][x]
            }
        }
        gridWidth = newWidth
        gridHeight = newHeight
        tiles = next
    }

    private fun rebuildBlockedCache() {
        val blocked = HashSet<GridCoord>()
        furnitureById.values.forEach { item ->
            if (item.type.blocksMovement) {
                blocked.addAll(item.occupiedTiles())
            }
        }
        blockedTiles = blocked
    }

    private fun createEmptyGrid(width: Int, height: Int): Array<Array<OfficeTileType>> =
        Array(height) { Array(width) { OfficeTileType.WALL } }

    companion object {
        const val DEFAULT_GRID_WIDTH = 28
        const val DEFAULT_GRID_HEIGHT = 22

        const val ROOM_EXECUTIVE = "room_executive"
        const val ROOM_DEVELOPER = "room_developer"
        const val ROOM_PLANNING = "room_planning"
        const val ROOM_QA = "room_qa"
        const val ROOM_RESEARCH = "room_research"
        const val ROOM_MEETING = "room_meeting"
        const val ROOM_COLLABORATION = "room_collaboration"
    }
}

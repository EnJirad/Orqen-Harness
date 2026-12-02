package com.jarves.mh.multiagent.office

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A* Navigation, Destination Reservation, Collision Avoidance, and Smooth Movement Engine.
 *
 * Guarantees:
 * - Characters navigate around walls, desks, and blocking furniture.
 * - Diagonal moves prevent corner-cutting across wall/furniture edges.
 * - Destination tile reservation prevents characters from overlapping on the same tile.
 * - Supports dynamic path recalculation and immediate interruption when new runtime events occur.
 */
class CharacterNavigationEngine(
    private val roomManager: OfficeRoomManager,
) {
    // agentId -> reserved destination tile
    private val reservedDestinations = LinkedHashMap<String, GridCoord>()

    /**
     * Reserve a walkable tile for an agent, falling back to the nearest unreserved walkable tile
     * if another agent already holds that exact tile.
     */
    fun reserveDestination(agentId: String, desired: GridCoord): GridCoord? {
        val resolved = findNearestAvailableTile(desired, excludeAgentId = agentId) ?: return null
        reservedDestinations[agentId] = resolved
        return resolved
    }

    fun releaseReservation(agentId: String) {
        reservedDestinations.remove(agentId)
    }

    fun getReservedDestination(agentId: String): GridCoord? = reservedDestinations[agentId]

    fun isReservedByOther(coord: GridCoord, agentId: String): Boolean =
        reservedDestinations.any { (otherId, reserved) -> otherId != agentId && reserved == coord }

    /**
     * Breadth-first outward search for the nearest walkable tile not reserved by another agent.
     */
    fun findNearestAvailableTile(
        origin: GridCoord,
        excludeAgentId: String,
        maxRadius: Int = 8,
    ): GridCoord? {
        if (roomManager.isWalkable(origin) && !isReservedByOther(origin, excludeAgentId)) {
            return origin
        }
        val visited = HashSet<GridCoord>()
        val queue = ArrayDeque<Pair<GridCoord, Int>>()
        queue.add(origin to 0)
        visited.add(origin)

        val dirs = listOf(
            0 to 1, 1 to 0, 0 to -1, -1 to 0,
            1 to 1, 1 to -1, -1 to 1, -1 to -1,
        )
        while (queue.isNotEmpty()) {
            val (curr, dist) = queue.removeFirst()
            if (dist > 0 && roomManager.isWalkable(curr) && !isReservedByOther(curr, excludeAgentId)) {
                return curr
            }
            if (dist >= maxRadius) continue
            for ((dx, dy) in dirs) {
                val next = GridCoord(curr.x + dx, curr.y + dy)
                if (next.x in 0 until roomManager.gridWidth &&
                    next.y in 0 until roomManager.gridHeight &&
                    visited.add(next)
                ) {
                    queue.add(next to (dist + 1))
                }
            }
        }
        return null
    }

    /**
     * Compute an obstacle-avoiding A* path from [start] to [goal].
     * Returns an ordered list of grid coordinates excluding [start] and ending at [goal],
     * or emptyList() if unreachable or already at [goal].
     */
    fun findPath(
        start: GridCoord,
        goal: GridCoord,
        agentId: String? = null,
        maxExpandedNodes: Int = DEFAULT_MAX_NODES,
    ): List<GridCoord> {
        if (start == goal) return emptyList()
        val effectiveGoal = if (roomManager.isWalkable(goal)) {
            goal
        } else {
            findNearestAvailableTile(goal, excludeAgentId = agentId ?: "", maxRadius = 4) ?: return emptyList()
        }
        if (start == effectiveGoal) return emptyList()

        data class Node(
            val coord: GridCoord,
            val g: Double,
            val f: Double,
        ) : Comparable<Node> {
            override fun compareTo(other: Node): Int = f.compareTo(other.f)
        }

        val open = PriorityQueue<Node>()
        val cameFrom = HashMap<GridCoord, GridCoord>()
        val gScore = HashMap<GridCoord, Double>()
        val closed = HashSet<GridCoord>()

        gScore[start] = 0.0
        open.add(Node(start, 0.0, heuristic(start, effectiveGoal)))

        var expanded = 0
        while (open.isNotEmpty() && expanded < maxExpandedNodes) {
            val current = open.poll() ?: break
            if (current.coord == effectiveGoal) {
                return reconstructPath(cameFrom, effectiveGoal)
            }
            if (!closed.add(current.coord)) continue
            expanded += 1

            for (dir in CharacterDirection.entries) {
                val nx = current.coord.x + dir.dx
                val ny = current.coord.y + dir.dy
                val neighbor = GridCoord(nx, ny)
                if (neighbor in closed) continue
                if (!roomManager.isWalkable(neighbor)) continue

                // Prevent diagonal corner-cutting through walls or furniture
                if (dir.dx != 0 && dir.dy != 0) {
                    val adj1 = GridCoord(current.coord.x + dir.dx, current.coord.y)
                    val adj2 = GridCoord(current.coord.x, current.coord.y + dir.dy)
                    if (!roomManager.isWalkable(adj1) || !roomManager.isWalkable(adj2)) {
                        continue
                    }
                }

                val stepCost = if (dir.dx != 0 && dir.dy != 0) DIAGONAL_COST else 1.0
                // Small soft penalty for tiles reserved as another agent's final destination
                val reservationPenalty = if (agentId != null && neighbor != effectiveGoal && isReservedByOther(neighbor, agentId)) {
                    0.75
                } else {
                    0.0
                }
                val tentativeG = current.g + stepCost + reservationPenalty
                val prevBest = gScore[neighbor]
                if (prevBest == null || tentativeG < prevBest) {
                    cameFrom[neighbor] = current.coord
                    gScore[neighbor] = tentativeG
                    open.add(Node(neighbor, tentativeG, tentativeG + heuristic(neighbor, effectiveGoal)))
                }
            }
        }
        return emptyList()
    }

    /**
     * Advance a character smoothly along its current path for [deltaMs].
     */
    fun advanceMovement(
        character: OfficeCharacter,
        deltaMs: Long,
        speedTilesPerSec: Float = DEFAULT_WALK_SPEED_TILES_PER_SEC,
    ): MovementStepResult {
        if (character.currentPath.isEmpty() || deltaMs <= 0L) {
            return MovementStepResult(
                position = character.position,
                remainingPath = character.currentPath,
                facing = character.facing,
                isMoving = false,
                arrived = character.currentPath.isEmpty() && character.targetPosition != null,
            )
        }

        var remainingDist = (deltaMs / 1000f) * speedTilesPerSec
        var pos = character.position
        var facing = character.facing
        val path = ArrayDeque(character.currentPath)

        while (remainingDist > 0.0001f && path.isNotEmpty()) {
            val nextTile = path.first()
            // Dynamic obstacle check: if a tile along the path became blocked, recalculate
            if (!roomManager.isWalkable(nextTile)) {
                val goal = path.last()
                val recalculated = findPath(pos.toGridCoord(), goal, character.agentId)
                return MovementStepResult(
                    position = pos,
                    remainingPath = recalculated,
                    facing = facing,
                    isMoving = recalculated.isNotEmpty(),
                    arrived = recalculated.isEmpty(),
                )
            }

            val waypoint = nextTile.toWorldCenter(pos.y)
            val dx = waypoint.x - pos.x
            val dz = waypoint.z - pos.z
            val dist = hypot(dx.toDouble(), dz.toDouble()).toFloat()

            if (dist <= 0.001f) {
                path.removeFirst()
                continue
            }

            facing = CharacterDirection.fromDelta(dx, dz)

            if (remainingDist >= dist) {
                pos = waypoint
                remainingDist -= dist
                path.removeFirst()
            } else {
                val ratio = remainingDist / dist
                pos = WorldPos(
                    x = pos.x + dx * ratio,
                    y = pos.y,
                    z = pos.z + dz * ratio,
                )
                remainingDist = 0f
            }
        }

        val arrived = path.isEmpty()
        return MovementStepResult(
            position = pos,
            remainingPath = path.toList(),
            facing = facing,
            isMoving = !arrived,
            arrived = arrived,
        )
    }

    private fun heuristic(a: GridCoord, b: GridCoord): Double {
        val dx = abs(a.x - b.x).toDouble()
        val dy = abs(a.y - b.y).toDouble()
        // Octile distance heuristic (admissible for 8-way movement)
        return (dx + dy) + (DIAGONAL_COST - 2.0) * minOf(dx, dy)
    }

    private fun reconstructPath(
        cameFrom: Map<GridCoord, GridCoord>,
        goal: GridCoord,
    ): List<GridCoord> {
        val path = ArrayList<GridCoord>()
        var curr: GridCoord? = goal
        while (curr != null && cameFrom.containsKey(curr)) {
            path.add(curr)
            curr = cameFrom[curr]
        }
        path.reverse()
        return path
    }

    companion object {
        private val DIAGONAL_COST = sqrt(2.0)
        const val DEFAULT_WALK_SPEED_TILES_PER_SEC = 3.2f
        const val DEFAULT_MAX_NODES = 1200
    }
}

data class MovementStepResult(
    val position: WorldPos,
    val remainingPath: List<GridCoord>,
    val facing: CharacterDirection,
    val isMoving: Boolean,
    val arrived: Boolean,
)

package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot

/**
 * Dynamic Agent Workspace Manager.
 *
 * Guarantees:
 * - Every workspace is bound to a REAL registered Agent ID (never generates fake agents).
 * - Strictly 1 desk per registered Agent; zero duplicate desks and zero duplicate agent identities.
 * - Existing Agent desk assignments remain stable across sync cycles.
 * - Adding a new Agent automatically allocates a desk and workstation furniture in the office.
 * - Removing an Agent releases its workspace and removes its workstation furniture.
 * - Workspace room allocation is configurable per agent and role-aware by default.
 */
class AgentWorkspaceManager(
    private val roomManager: OfficeRoomManager,
) {
    private val workspacesByAgentId = LinkedHashMap<String, AgentWorkspace>()
    private val preferredRoomByAgentId = LinkedHashMap<String, String>()
    private var deskSequence = 0

    data class SyncResult(
        val allocated: List<AgentWorkspace>,
        val releasedAgentIds: List<String>,
        val activeWorkspaces: List<AgentWorkspace>,
    )

    fun getWorkspaces(): List<AgentWorkspace> = workspacesByAgentId.values.toList()

    fun getWorkspaceForAgent(agentId: String): AgentWorkspace? = workspacesByAgentId[agentId]

    fun getWorkspaceByDeskId(deskId: String): AgentWorkspace? =
        workspacesByAgentId.values.firstOrNull { it.deskId == deskId }

    fun setPreferredRoom(agentId: String, roomId: String) {
        if (roomManager.getRoom(roomId) != null) {
            preferredRoomByAgentId[agentId] = roomId
        }
    }

    fun getPreferredRooms(): Map<String, String> = preferredRoomByAgentId.toMap()

    fun getAssignmentSnapshot(): Map<String, String> =
        workspacesByAgentId.mapValues { it.value.deskId }

    /**
     * Synchronize allocated desks with the exact list of real registered agents.
     * Preserves stable assignments for continuing agents, allocates new desks for newcomers,
     * and releases desks for removed agents.
     */
    fun synchronizeAgents(
        registeredAgents: List<RegisteredAgentDescriptor>,
        persistedPreferredRooms: Map<String, String> = emptyMap(),
    ): SyncResult {
        persistedPreferredRooms.forEach { (agentId, roomId) ->
            if (!preferredRoomByAgentId.containsKey(agentId) && roomManager.getRoom(roomId) != null) {
                preferredRoomByAgentId[agentId] = roomId
            }
        }

        // Deduplicate by real agentId (never allow duplicate identities)
        val uniqueAgents = LinkedHashMap<String, RegisteredAgentDescriptor>()
        registeredAgents.forEach { desc ->
            if (desc.agentId.isNotBlank() && !uniqueAgents.containsKey(desc.agentId)) {
                uniqueAgents[desc.agentId] = desc
            }
        }

        val activeIds = uniqueAgents.keys
        val releasedIds = mutableListOf<String>()
        val existingIds = workspacesByAgentId.keys.toList()
        existingIds.forEach { existingId ->
            if (existingId !in activeIds) {
                releaseWorkspace(existingId)
                releasedIds += existingId
            }
        }

        val allocated = mutableListOf<AgentWorkspace>()
        uniqueAgents.values.forEach { agent ->
            if (!workspacesByAgentId.containsKey(agent.agentId)) {
                val created = allocateWorkspace(agent)
                if (created != null) {
                    allocated += created
                }
            }
        }

        return SyncResult(
            allocated = allocated,
            releasedAgentIds = releasedIds,
            activeWorkspaces = getWorkspaces(),
        )
    }

    /**
     * Relocate an existing agent to a different room (configurable workspace allocation).
     */
    fun reassignAgentToRoom(
        agent: RegisteredAgentDescriptor,
        targetRoomId: String,
    ): AgentWorkspace? {
        if (roomManager.getRoom(targetRoomId) == null) return null
        val previous = workspacesByAgentId[agent.agentId]
        preferredRoomByAgentId[agent.agentId] = targetRoomId
        if (previous != null) {
            releaseWorkspace(agent.agentId)
        }
        val allocated = allocateWorkspace(agent)
        if (allocated == null && previous != null) {
            // Rollback if target room has no free slot
            restoreWorkspace(previous)
            return previous
        }
        return allocated
    }

    fun releaseWorkspace(agentId: String): Boolean {
        val ws = workspacesByAgentId.remove(agentId) ?: return false
        ws.furnitureIds.forEach { roomManager.removeFurniture(it) }
        return true
    }

    private fun restoreWorkspace(ws: AgentWorkspace) {
        workspacesByAgentId[ws.agentId] = ws
        val deskFurniture = OfficeFurniture(
            id = ws.furnitureIds.firstOrNull() ?: "furn_${ws.deskId}",
            type = FurnitureType.WORKSTATION_DESK,
            roomId = ws.roomId,
            gridX = ws.deskCoord.x,
            gridY = ws.deskCoord.y,
            facing = ws.facing,
            label = ws.agentId,
        )
        roomManager.addFurniture(deskFurniture)
        ws.furnitureIds.getOrNull(1)?.let { chairId ->
            roomManager.addFurniture(
                OfficeFurniture(
                    id = chairId,
                    type = FurnitureType.OFFICE_CHAIR,
                    roomId = ws.roomId,
                    gridX = ws.seatCoord.x,
                    gridY = ws.seatCoord.y,
                    facing = ws.facing,
                ),
            )
        }
    }

    private fun allocateWorkspace(agent: RegisteredAgentDescriptor): AgentWorkspace? {
        val candidateRooms = buildRoomPriorityOrder(agent)
        val occupiedDesks = workspacesByAgentId.values.map { it.deskCoord }.toSet()

        for (roomId in candidateRooms) {
            val slot = roomManager.findAvailableDeskSlot(roomId, occupiedDesks)
            if (slot != null) {
                val (deskCoord, seatCoord, approachCoord) = slot
                deskSequence += 1
                val deskId = "desk_${roomId}_$deskSequence"
                val deskFurnId = "furn_desk_$deskId"
                val chairFurnId = "furn_chair_$deskId"

                val deskAdded = roomManager.addFurniture(
                    OfficeFurniture(
                        id = deskFurnId,
                        type = FurnitureType.WORKSTATION_DESK,
                        roomId = roomId,
                        gridX = deskCoord.x,
                        gridY = deskCoord.y,
                        facing = CharacterDirection.SOUTH,
                        label = agent.displayName,
                    ),
                )
                if (!deskAdded) continue

                roomManager.addFurniture(
                    OfficeFurniture(
                        id = chairFurnId,
                        type = FurnitureType.OFFICE_CHAIR,
                        roomId = roomId,
                        gridX = seatCoord.x,
                        gridY = seatCoord.y,
                        facing = CharacterDirection.NORTH,
                    ),
                )

                val workspace = AgentWorkspace(
                    deskId = deskId,
                    roomId = roomId,
                    agentId = agent.agentId,
                    agentSlot = agent.agentSlot,
                    deskCoord = deskCoord,
                    seatCoord = seatCoord,
                    approachCoord = approachCoord,
                    facing = CharacterDirection.NORTH,
                    furnitureIds = listOf(deskFurnId, chairFurnId),
                )
                workspacesByAgentId[agent.agentId] = workspace
                return workspace
            }
        }
        return null
    }

    private fun buildRoomPriorityOrder(agent: RegisteredAgentDescriptor): List<String> {
        val ordered = LinkedHashSet<String>()
        preferredRoomByAgentId[agent.agentId]?.let { ordered.add(it) }
        defaultRoomIdForRole(agent.roleType)?.let { ordered.add(it) }
        // Fallback to any room that allows workstations
        roomManager.getRooms()
            .filter { it.maxWorkstations > 0 && it.type != OfficeRoomType.EXECUTIVE_OFFICE }
            .forEach { ordered.add(it.id) }
        return ordered.toList()
    }

    private fun defaultRoomIdForRole(roleType: AgentRoleType): String? = when (roleType) {
        AgentRoleType.TEAM_LEADER -> OfficeRoomManager.ROOM_PLANNING
        AgentRoleType.SOFTWARE_ENGINEER,
        AgentRoleType.FRONTEND_ENGINEER,
        AgentRoleType.BACKEND_ENGINEER -> OfficeRoomManager.ROOM_DEVELOPER
        AgentRoleType.TESTER,
        AgentRoleType.SECURITY_ENGINEER -> OfficeRoomManager.ROOM_QA
        AgentRoleType.SPECIALIST,
        AgentRoleType.DEVOPS_ENGINEER -> OfficeRoomManager.ROOM_RESEARCH
        AgentRoleType.CUSTOM -> OfficeRoomManager.ROOM_COLLABORATION
    }
}

/**
 * Lightweight descriptor of a real registered ORQEN Agent passed into workspace allocation.
 */
data class RegisteredAgentDescriptor(
    val agentId: String,
    val agentSlot: AgentSlot?,
    val displayName: String,
    val roleType: AgentRoleType,
)

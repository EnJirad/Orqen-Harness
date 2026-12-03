package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot

/**
 * Top-level view selector inside ORQEN AI Universe.
 * AI Galaxy (existing 3D star constellation) and AI Office (isometric pixel-art simulation)
 * remain completely independent views.
 */
enum class UniverseViewMode {
    GALAXY,
    OFFICE,
}

/**
 * Switchable camera modes for AI Office.
 * Both modes render 2D pixel-art character sprites (never 3D humanoid models).
 */
enum class OfficeCameraMode {
    ISOMETRIC_2D,
    INTERACTIVE_3D,
}

/**
 * Modular, expandable office room categories.
 */
enum class OfficeRoomType(val defaultName: String, val accentColorArgb: Long) {
    EXECUTIVE_OFFICE("Executive Office", 0xFFD97706L),
    DEVELOPER_ROOM("Developer Room", 0xFF10B981L),
    PLANNING_ROOM("Planning Room", 0xFF6366F1L),
    QA_ROOM("QA Room", 0xFFA855F7L),
    RESEARCH_ROOM("Research Room", 0xFF0EA5E9L),
    MEETING_ROOM("Meeting Room", 0xFFF59E0BL),
    COLLABORATION_AREA("Collaboration Area", 0xFF14B8A6L),
}

/**
 * Discrete integer tile coordinate on the office floor grid.
 */
data class GridCoord(
    val x: Int,
    val y: Int,
) {
    fun toWorldCenter(elevation: Float = 0f): WorldPos = WorldPos(x + 0.5f, elevation, y + 0.5f)
}

/**
 * Rectangular region on the tile grid (inclusive of min, exclusive of max).
 */
data class GridRect(
    val minX: Int,
    val minY: Int,
    val width: Int,
    val height: Int,
) {
    val maxX: Int get() = minX + width
    val maxY: Int get() = minY + height

    fun contains(coord: GridCoord): Boolean =
        coord.x in minX until maxX && coord.y in minY until maxY

    fun center(): WorldPos = WorldPos(
        x = minX + width * 0.5f,
        y = 0f,
        z = minY + height * 0.5f,
    )
}

/**
 * Continuous 3D world position in tile units (X = east, Y = up, Z = south).
 */
data class WorldPos(
    val x: Float,
    val y: Float = 0f,
    val z: Float,
) {
    fun toGridCoord(): GridCoord = GridCoord(
        x = kotlin.math.floor(x.toDouble()).toInt(),
        y = kotlin.math.floor(z.toDouble()).toInt(),
    )

    fun distanceTo(other: WorldPos): Float {
        val dx = other.x - x
        val dy = other.y - y
        val dz = other.z - z
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun horizontalDistanceTo(other: WorldPos): Float {
        val dx = other.x - x
        val dz = other.z - z
        return kotlin.math.sqrt(dx * dx + dz * dz)
    }
}

enum class OfficeTileType(val walkableByDefault: Boolean) {
    VOID(false),
    WALL(false),
    WOOD_FLOOR(true),
    CARPET(true),
    EXEC_CARPET(true),
    TILE_FLOOR(true),
    DOORWAY(true),
}

enum class FurnitureType(
    val blocksMovement: Boolean,
    val isWorkstation: Boolean = false,
) {
    EXECUTIVE_DESK(blocksMovement = true, isWorkstation = false),
    WORKSTATION_DESK(blocksMovement = true, isWorkstation = true),
    OFFICE_CHAIR(blocksMovement = false),
    MEETING_TABLE(blocksMovement = true),
    WHITEBOARD(blocksMovement = true),
    BOOKSHELF(blocksMovement = true),
    PLANT(blocksMovement = true),
    COFFEE_STATION(blocksMovement = true),
    LOUNGE_SOFA(blocksMovement = true),
    SERVER_RACK(blocksMovement = true),
    FLOOR_LAMP(blocksMovement = false),
    AREA_RUG(blocksMovement = false),
}

data class OfficeFurniture(
    val id: String,
    val type: FurnitureType,
    val roomId: String,
    val gridX: Int,
    val gridY: Int,
    val widthTiles: Int = 1,
    val heightTiles: Int = 1,
    val facing: CharacterDirection = CharacterDirection.SOUTH,
    val label: String = "",
) {
    fun occupiedTiles(): List<GridCoord> = buildList {
        for (dx in 0 until widthTiles) {
            for (dy in 0 until heightTiles) {
                add(GridCoord(gridX + dx, gridY + dy))
            }
        }
    }
}

data class OfficeRoom(
    val id: String,
    val type: OfficeRoomType,
    val name: String = type.defaultName,
    val bounds: GridRect,
    val floorTile: OfficeTileType,
    val doorwayCoords: List<GridCoord> = emptyList(),
    val maxWorkstations: Int = 4,
    val accentColorArgb: Long = type.accentColorArgb,
)

/**
 * 8-way directional facing for 2D pixel-art character sprites.
 */
enum class CharacterDirection(val dx: Int, val dy: Int) {
    NORTH(0, -1),
    NORTH_EAST(1, -1),
    EAST(1, 0),
    SOUTH_EAST(1, 1),
    SOUTH(0, 1),
    SOUTH_WEST(-1, 1),
    WEST(-1, 0),
    NORTH_WEST(-1, -1);

    companion object {
        fun fromDelta(dx: Float, dz: Float): CharacterDirection {
            if (kotlin.math.abs(dx) < 0.001f && kotlin.math.abs(dz) < 0.001f) return SOUTH
            val angleDeg = Math.toDegrees(kotlin.math.atan2(dz.toDouble(), dx.toDouble()))
            val normalized = ((angleDeg + 360.0) % 360.0)
            return when {
                normalized < 22.5 || normalized >= 337.5 -> EAST
                normalized < 67.5 -> SOUTH_EAST
                normalized < 112.5 -> SOUTH
                normalized < 157.5 -> SOUTH_WEST
                normalized < 202.5 -> WEST
                normalized < 247.5 -> NORTH_WEST
                normalized < 292.5 -> NORTH
                else -> NORTH_EAST
            }
        }
    }
}

/**
 * All 13 required expressive pixel-art animation states.
 */
enum class CharacterAnimationState {
    IDLE,
    WALKING,
    SITTING,
    WORKING,
    TYPING,
    READING,
    THINKING,
    TALKING,
    MEETING,
    REPORTING,
    WAITING,
    CELEBRATING,
    RESTING,
}

/**
 * Clean simulation status model synchronized from the real ORQEN Agent Runtime.
 * DISCONNECTED is explicitly shown when runtime data is unavailable.
 */
enum class OfficeAgentStatus {
    IDLE,
    PLANNING,
    EXECUTING,
    WAITING,
    REVIEWING,
    COMMUNICATING,
    COMPLETED,
    FAILED,
    PAUSED,
    DISCONNECTED,
}

/**
 * Deterministic 2D pixel-art appearance profile for an AI Agent sprite.
 */
data class CharacterAppearance(
    val spriteSheetKey: String,
    val skinToneArgb: Long,
    val hairColorArgb: Long,
    val outfitPrimaryArgb: Long,
    val outfitSecondaryArgb: Long,
    val accessoryKey: String = "none",
)

/**
 * Dynamic workspace (desk + seat + standing approach tile) bound to a real Agent ID.
 */
data class AgentWorkspace(
    val deskId: String,
    val roomId: String,
    val agentId: String,
    val agentSlot: AgentSlot?,
    val deskCoord: GridCoord,
    val seatCoord: GridCoord,
    val approachCoord: GridCoord,
    val facing: CharacterDirection = CharacterDirection.NORTH,
    val furnitureIds: List<String> = emptyList(),
)

/**
 * Autonomous lively idle activities that free/unassigned AI agents perform on their own
 * (grabbing coffee, strolling, reading, lounging, brainstorming) until real work arrives.
 */
enum class AutonomousIdleActivity(val defaultThought: String) {
    NONE(""),
    GETTING_COFFEE("แวะไปชงกาแฟเติมพลังสักแก้ว"),
    LOUNGING("พักผ่อนที่มุมโซฟาสักครู่"),
    BROWSING_BOOKS("อ่านเอกสารอ้างอิงที่ชั้นหนังสือ"),
    STROLLING_CORRIDOR("เดินยืดเส้นยืดสายรอบออฟฟิศ"),
    VISITING_WHITEBOARD("กำลังดูบอร์ดสรุปไอเดียใหม่"),
    THINKING_AT_DESK("กำลังคิดวางแผนปรับปรุงระบบ"),
}

/**
 * Full living simulation state of a single real AI Agent character (or Owner avatar) in AI Office.
 */
data class OfficeCharacter(
    val agentId: String,
    val agentSlot: AgentSlot?,
    val displayName: String,
    val roleTitle: String,
    val roleType: AgentRoleType,
    val appearance: CharacterAppearance,
    val assignedDeskId: String?,
    val currentRoomId: String?,
    val position: WorldPos,
    val targetPosition: WorldPos? = null,
    val currentPath: List<GridCoord> = emptyList(),
    val facing: CharacterDirection = CharacterDirection.SOUTH,
    val status: OfficeAgentStatus = OfficeAgentStatus.IDLE,
    val currentTask: String = "",
    val currentActivity: String = "",
    val taskProgress: Float? = null, // null when no real runtime progress exists
    val animationState: CharacterAnimationState = CharacterAnimationState.IDLE,
    val animationFrame: Int = 0,
    val animationElapsedMs: Long = 0L,
    val interactionTargetId: String? = null,
    val activeInteractionId: String? = null,
    val isRuntimeConnected: Boolean = true,
    val isOwnerAvatar: Boolean = false,
    val currentThought: String = "",
    val autonomousActivity: AutonomousIdleActivity = AutonomousIdleActivity.NONE,
)

enum class OfficeInteractionType {
    ASSISTANCE_REQUEST,
    COLLABORATION,
    ARCHITECTURE_DISCUSSION,
    CODE_REVIEW,
    MEETING,
    EXECUTIVE_REPORT,
    APPROVAL_REQUEST,
    ERROR_NOTIFICATION,
}

enum class OfficeInteractionPhase {
    WALKING_TO_TARGET,
    IN_CONVERSATION,
    RETURNING_TO_DESK,
    COMPLETED,
}

/**
 * Real Agent-to-Agent or Agent-to-Owner interaction triggered exclusively by
 * actual ORQEN runtime collaboration/communication events.
 */
data class OfficeInteraction(
    val id: String,
    val type: OfficeInteractionType,
    val initiatorAgentId: String,
    val targetAgentId: String?, // null when reporting to Owner in Executive Office
    val roomId: String,
    val meetingCoord: GridCoord,
    val message: String,
    val phase: OfficeInteractionPhase = OfficeInteractionPhase.WALKING_TO_TARGET,
    val createdAtMs: Long,
    val updatedAtMs: Long = createdAtMs,
)

enum class ExecutiveReportType {
    TASK_COMPLETION,
    ERROR_NOTIFICATION,
    APPROVAL_REQUEST,
    IMPORTANT_DECISION,
    QUESTION,
    ASSISTANCE_REQUEST,
}

/**
 * Actual report/notification delivered by an Agent visiting the Owner's Executive Office.
 */
data class ExecutiveReport(
    val id: String,
    val agentId: String,
    val agentName: String,
    val type: ExecutiveReportType,
    val title: String,
    val summary: String,
    val taskId: String? = null,
    val createdAtMs: Long,
    val isAcknowledged: Boolean = false,
)

enum class OfficeEventType {
    WORKSPACE_ALLOCATED,
    WORKSPACE_RELEASED,
    AGENT_STATUS_CHANGED,
    AGENT_ROOM_CHANGED,
    INTERACTION_STARTED,
    INTERACTION_COMPLETED,
    EXECUTIVE_REPORT_ARRIVED,
    EXECUTIVE_REPORT_ACKNOWLEDGED,
    RUNTIME_DISCONNECTED,
    RUNTIME_RECONNECTED,
}

data class OfficeEvent(
    val id: String,
    val timestampMs: Long,
    val type: OfficeEventType,
    val primaryAgentId: String? = null,
    val secondaryAgentId: String? = null,
    val roomId: String? = null,
    val summary: String,
)

/**
 * Adaptive simulation quality tier for Android performance optimization.
 */
enum class OfficeQualityTier(
    val targetFrameIntervalMs: Long,
    val maxParticles: Int,
    val animateDecorativeIdle: Boolean,
) {
    HIGH(targetFrameIntervalMs = 33L, maxParticles = 32, animateDecorativeIdle = true),
    BALANCED(targetFrameIntervalMs = 50L, maxParticles = 16, animateDecorativeIdle = true),
    LOW_POWER(targetFrameIntervalMs = 100L, maxParticles = 0, animateDecorativeIdle = false),
}

/**
 * Persisted user preferences and office layout customization.
 * Never stores temporary visual/execution states as authoritative Agent state.
 */
data class OfficePersistedConfig(
    val lastViewMode: UniverseViewMode = UniverseViewMode.GALAXY,
    val lastCameraMode: OfficeCameraMode = OfficeCameraMode.ISOMETRIC_2D,
    val lastSelectedRoomId: String? = null,
    val cameraZoom: Float = 1.0f,
    val cameraYawRad: Float = 0.7853982f, // 45 deg isometric default
    val cameraPitchRad: Float = 0.58f,
    val workspaceAssignments: Map<String, String> = emptyMap(), // agentId -> deskId
    val preferredRoomsByAgent: Map<String, String> = emptyMap(), // agentId -> roomId
    val agentAppearances: Map<String, CharacterAppearance> = emptyMap(),
    val customFurniture: List<OfficeFurniture> = emptyList(),
)

/**
 * Immutable snapshot emitted by OfficeWorldEngine for UI rendering.
 */
data class OfficeWorldSnapshot(
    val gridWidth: Int,
    val gridHeight: Int,
    val rooms: List<OfficeRoom>,
    val furniture: List<OfficeFurniture>,
    val workspaces: List<AgentWorkspace>,
    val characters: List<OfficeCharacter>,
    val activeInteractions: List<OfficeInteraction>,
    val executiveReports: List<ExecutiveReport>,
    val recentEvents: List<OfficeEvent>,
    val camera: OfficeCameraState,
    val selectedAgentId: String?,
    val selectedRoomId: String?,
    val qualityTier: OfficeQualityTier,
    val isPaused: Boolean,
    val isRuntimeConnected: Boolean,
    val ownerName: String,
    val simulationTimeMs: Long,
    val ownerCharacter: OfficeCharacter? = null,
) {
    /**
     * Returns all renderable office characters including the Owner avatar when present,
     * while keeping [characters] strictly 1:1 with real registered AI agents.
     */
    fun allRenderableCharacters(): List<OfficeCharacter> =
        if (ownerCharacter != null) characters + ownerCharacter else characters
}

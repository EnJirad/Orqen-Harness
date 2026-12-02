package com.jarves.mh.multiagent.ui.office

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AssignmentTurnedIn
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.jarves.mh.multiagent.office.CharacterAnimationState
import com.jarves.mh.multiagent.office.ExecutiveReportType
import com.jarves.mh.multiagent.office.FurnitureType
import com.jarves.mh.multiagent.office.OfficeAgentStatus
import com.jarves.mh.multiagent.office.OfficeRoomType
import com.jarves.mh.multiagent.office.OfficeTileType

/**
 * Room-specific architectural palette for isometric pixel-art floors, walls, and accents.
 */
data class RoomVisualStyle(
    val floorPrimary: Color,
    val floorSecondary: Color,
    val wallTop: Color,
    val wallLeft: Color,
    val wallRight: Color,
    val accent: Color,
)

/**
 * Cozy, warm Isometric Pixel-Art Office color & icon catalog.
 *
 * Enforces:
 * - Warm wood/amber/slate pixel-art office palette matching the reference isometric style.
 * - Zero emoji characters anywhere in labels or status metadata.
 * - Pure Compose Color + Material Vector icons usable across Canvas and Material 3 overlays.
 */
object OfficePixelArtPalette {

    // Cozy warm studio backdrop
    val BackdropTop = Color(0xFF1A1614)
    val BackdropMid = Color(0xFF231D1A)
    val BackdropBottom = Color(0xFF161210)

    // Pixel outlines, shadows, and warm interior lighting
    val PixelOutline = Color(0xFF241914)
    val CastShadow = Color(0x55120C08)
    val WarmLampGlow = Color(0x44FBBF24)
    val TileSeam = Color(0x2E3A2A20)
    val SelectionHighlight = Color(0xFFF59E0B)
    val HudSurface = Color(0xFF1F1A17)
    val HudSurfaceAlt = Color(0xFF2B231E)
    val HudBorder = Color(0xFF4A3B31)
    val HudTextPrimary = Color(0xFFF5EFEA)
    val HudTextSecondary = Color(0xFFC2B5AB)

    // Base corridor / tile colors
    val CorridorWoodA = Color(0xFF8C6239)
    val CorridorWoodB = Color(0xFF805832)
    val DoorwayWarm = Color(0xFFB08456)
    val BaseWallTop = Color(0xFFD6C7B2)
    val BaseWallLeft = Color(0xFFA8957E)
    val BaseWallRight = Color(0xFF8A7762)
    val WindowGlass = Color(0xFF7DD3FC)
    val WindowGlow = Color(0x38BAE6FD)

    // Furniture wood & fabric tones
    val MahoganyTop = Color(0xFF783F25)
    val MahoganyLeft = Color(0xFF5C2F1B)
    val MahoganyRight = Color(0xFF472213)
    val OakTop = Color(0xFFB88754)
    val OakLeft = Color(0xFF966A3E)
    val OakRight = Color(0xFF78522E)
    val WalnutTop = Color(0xFF855635)
    val WalnutLeft = Color(0xFF6B4327)
    val WalnutRight = Color(0xFF52321C)
    val ChairFabric = Color(0xFF3E4A59)
    val ChairFabricShade = Color(0xFF2B3542)
    val MonitorFrame = Color(0xFF262A30)
    val MonitorScreenActive = Color(0xFF38BDF8)
    val MonitorScreenActiveCode = Color(0xFF6EE7B7)
    val MonitorScreenIdle = Color(0xFF334155)
    val PlantPot = Color(0xFFB85D38)
    val PlantPotShade = Color(0xFF8C4123)
    val FoliageLight = Color(0xFF4ADE80)
    val FoliageMid = Color(0xFF22C55E)
    val FoliageDark = Color(0xFF15803D)
    val SofaTop = Color(0xFF5B6C7D)
    val SofaLeft = Color(0xFF465564)
    val SofaRight = Color(0xFF34414E)
    val SofaCushion = Color(0xFFD97706)
    val ServerDark = Color(0xFF1E293B)
    val ServerSide = Color(0xFF0F172A)

    fun roomStyleFor(type: OfficeRoomType): RoomVisualStyle = when (type) {
        OfficeRoomType.EXECUTIVE_OFFICE -> RoomVisualStyle(
            floorPrimary = Color(0xFF7E4A35),
            floorSecondary = Color(0xFF72412E),
            wallTop = Color(0xFFE0CEB6),
            wallLeft = Color(0xFFB59F85),
            wallRight = Color(0xFF968068),
            accent = Color(type.accentColorArgb),
        )
        OfficeRoomType.DEVELOPER_ROOM -> RoomVisualStyle(
            floorPrimary = Color(0xFF8F6740),
            floorSecondary = Color(0xFF835D38),
            wallTop = Color(0xFFD5C7B4),
            wallLeft = Color(0xFFA69683),
            wallRight = Color(0xFF897967),
            accent = Color(type.accentColorArgb),
        )
        OfficeRoomType.PLANNING_ROOM -> RoomVisualStyle(
            floorPrimary = Color(0xFF5B6475),
            floorSecondary = Color(0xFF515A6A),
            wallTop = Color(0xFFD7CFC5),
            wallLeft = Color(0xFFA99F94),
            wallRight = Color(0xFF8D8378),
            accent = Color(type.accentColorArgb),
        )
        OfficeRoomType.QA_ROOM -> RoomVisualStyle(
            floorPrimary = Color(0xFF7A736A),
            floorSecondary = Color(0xFF6E675E),
            wallTop = Color(0xFFDAD2C6),
            wallLeft = Color(0xFFACA295),
            wallRight = Color(0xFF8E8579),
            accent = Color(type.accentColorArgb),
        )
        OfficeRoomType.RESEARCH_ROOM -> RoomVisualStyle(
            floorPrimary = Color(0xFF586970),
            floorSecondary = Color(0xFF4F5F66),
            wallTop = Color(0xFFD4CDC2),
            wallLeft = Color(0xFFA69D91),
            wallRight = Color(0xFF888074),
            accent = Color(type.accentColorArgb),
        )
        OfficeRoomType.MEETING_ROOM -> RoomVisualStyle(
            floorPrimary = Color(0xFF745B4D),
            floorSecondary = Color(0xFF695144),
            wallTop = Color(0xFFDDD0BE),
            wallLeft = Color(0xFFB0A08D),
            wallRight = Color(0xFF918270),
            accent = Color(type.accentColorArgb),
        )
        OfficeRoomType.COLLABORATION_AREA -> RoomVisualStyle(
            floorPrimary = Color(0xFF966E45),
            floorSecondary = Color(0xFF8A633D),
            wallTop = Color(0xFFD8CAB8),
            wallLeft = Color(0xFFAA9A87),
            wallRight = Color(0xFF8B7C6A),
            accent = Color(type.accentColorArgb),
        )
    }

    fun floorColorFor(
        tileType: OfficeTileType,
        roomType: OfficeRoomType?,
        isCheckerAlt: Boolean,
    ): Color {
        if (tileType == OfficeTileType.DOORWAY) return DoorwayWarm
        val roomStyle = roomType?.let { roomStyleFor(it) }
        if (roomStyle != null) {
            return if (isCheckerAlt) roomStyle.floorSecondary else roomStyle.floorPrimary
        }
        return when (tileType) {
            OfficeTileType.EXEC_CARPET -> if (isCheckerAlt) Color(0xFF72412E) else Color(0xFF7E4A35)
            OfficeTileType.CARPET -> if (isCheckerAlt) Color(0xFF515A6A) else Color(0xFF5B6475)
            OfficeTileType.TILE_FLOOR -> if (isCheckerAlt) Color(0xFF6E675E) else Color(0xFF7A736A)
            OfficeTileType.WOOD_FLOOR -> if (isCheckerAlt) CorridorWoodB else CorridorWoodA
            OfficeTileType.DOORWAY -> DoorwayWarm
            OfficeTileType.WALL -> BaseWallTop
            OfficeTileType.VOID -> BackdropBottom
        }
    }

    fun statusColor(status: OfficeAgentStatus): Color = when (status) {
        OfficeAgentStatus.IDLE -> Color(0xFF94A3B8)
        OfficeAgentStatus.PLANNING -> Color(0xFF818CF8)
        OfficeAgentStatus.EXECUTING -> Color(0xFF34D399)
        OfficeAgentStatus.WAITING -> Color(0xFFFBBF24)
        OfficeAgentStatus.REVIEWING -> Color(0xFFC084FC)
        OfficeAgentStatus.COMMUNICATING -> Color(0xFF38BDF8)
        OfficeAgentStatus.COMPLETED -> Color(0xFF22C55E)
        OfficeAgentStatus.FAILED -> Color(0xFFF87171)
        OfficeAgentStatus.PAUSED -> Color(0xFFD97706)
        OfficeAgentStatus.DISCONNECTED -> Color(0xFF64748B)
    }

    fun statusLabel(status: OfficeAgentStatus): String = when (status) {
        OfficeAgentStatus.IDLE -> "Idle"
        OfficeAgentStatus.PLANNING -> "Planning"
        OfficeAgentStatus.EXECUTING -> "Executing"
        OfficeAgentStatus.WAITING -> "Waiting"
        OfficeAgentStatus.REVIEWING -> "Reviewing"
        OfficeAgentStatus.COMMUNICATING -> "Communicating"
        OfficeAgentStatus.COMPLETED -> "Completed"
        OfficeAgentStatus.FAILED -> "Failed"
        OfficeAgentStatus.PAUSED -> "Paused"
        OfficeAgentStatus.DISCONNECTED -> "Disconnected"
    }

    fun statusIcon(status: OfficeAgentStatus): ImageVector = when (status) {
        OfficeAgentStatus.IDLE -> Icons.Default.Schedule
        OfficeAgentStatus.PLANNING -> Icons.Default.Lightbulb
        OfficeAgentStatus.EXECUTING -> Icons.Default.Build
        OfficeAgentStatus.WAITING -> Icons.Default.HourglassTop
        OfficeAgentStatus.REVIEWING -> Icons.Default.RateReview
        OfficeAgentStatus.COMMUNICATING -> Icons.Default.Forum
        OfficeAgentStatus.COMPLETED -> Icons.Default.CheckCircle
        OfficeAgentStatus.FAILED -> Icons.Default.Error
        OfficeAgentStatus.PAUSED -> Icons.Default.PauseCircle
        OfficeAgentStatus.DISCONNECTED -> Icons.Default.CloudOff
    }

    fun animationLabel(state: CharacterAnimationState): String = when (state) {
        CharacterAnimationState.IDLE -> "Idle"
        CharacterAnimationState.WALKING -> "Walking"
        CharacterAnimationState.SITTING -> "Sitting at Desk"
        CharacterAnimationState.WORKING -> "Working"
        CharacterAnimationState.TYPING -> "Typing Code"
        CharacterAnimationState.READING -> "Reading & Analyzing"
        CharacterAnimationState.THINKING -> "Thinking"
        CharacterAnimationState.TALKING -> "Talking"
        CharacterAnimationState.MEETING -> "In Meeting"
        CharacterAnimationState.REPORTING -> "Reporting to Owner"
        CharacterAnimationState.WAITING -> "Waiting"
        CharacterAnimationState.CELEBRATING -> "Celebrating"
        CharacterAnimationState.RESTING -> "Resting"
    }

    fun reportTypeBadgeColor(type: ExecutiveReportType): Color = when (type) {
        ExecutiveReportType.TASK_COMPLETION -> Color(0xFF22C55E)
        ExecutiveReportType.ERROR_NOTIFICATION -> Color(0xFFF87171)
        ExecutiveReportType.APPROVAL_REQUEST -> Color(0xFFF59E0B)
        ExecutiveReportType.IMPORTANT_DECISION -> Color(0xFF818CF8)
        ExecutiveReportType.QUESTION -> Color(0xFF38BDF8)
        ExecutiveReportType.ASSISTANCE_REQUEST -> Color(0xFFFB923C)
    }

    fun reportTypeLabel(type: ExecutiveReportType): String = when (type) {
        ExecutiveReportType.TASK_COMPLETION -> "Task Completed"
        ExecutiveReportType.ERROR_NOTIFICATION -> "Error Alert"
        ExecutiveReportType.APPROVAL_REQUEST -> "Approval Request"
        ExecutiveReportType.IMPORTANT_DECISION -> "Decision Needed"
        ExecutiveReportType.QUESTION -> "Question"
        ExecutiveReportType.ASSISTANCE_REQUEST -> "Assistance"
    }

    fun reportTypeIcon(type: ExecutiveReportType): ImageVector = when (type) {
        ExecutiveReportType.TASK_COMPLETION -> Icons.Default.AssignmentTurnedIn
        ExecutiveReportType.ERROR_NOTIFICATION -> Icons.Default.Warning
        ExecutiveReportType.APPROVAL_REQUEST -> Icons.Default.VerifiedUser
        ExecutiveReportType.IMPORTANT_DECISION -> Icons.Default.NotificationsActive
        ExecutiveReportType.QUESTION -> Icons.Default.HelpOutline
        ExecutiveReportType.ASSISTANCE_REQUEST -> Icons.Default.Forum
    }

    fun furnitureLabel(type: FurnitureType): String = when (type) {
        FurnitureType.EXECUTIVE_DESK -> "Executive Desk"
        FurnitureType.WORKSTATION_DESK -> "Workstation Desk"
        FurnitureType.OFFICE_CHAIR -> "Office Chair"
        FurnitureType.MEETING_TABLE -> "Meeting Table"
        FurnitureType.WHITEBOARD -> "Planning Board"
        FurnitureType.BOOKSHELF -> "Bookshelf"
        FurnitureType.PLANT -> "Office Plant"
        FurnitureType.COFFEE_STATION -> "Coffee Station"
        FurnitureType.LOUNGE_SOFA -> "Lounge Sofa"
        FurnitureType.SERVER_RACK -> "Server Rack"
        FurnitureType.FLOOR_LAMP -> "Floor Lamp"
        FurnitureType.AREA_RUG -> "Area Rug"
    }
}

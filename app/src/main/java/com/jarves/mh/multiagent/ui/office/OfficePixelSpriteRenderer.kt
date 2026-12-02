package com.jarves.mh.multiagent.ui.office

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarves.mh.multiagent.office.CharacterAnimationState
import com.jarves.mh.multiagent.office.CharacterAppearance
import com.jarves.mh.multiagent.office.FurnitureType
import com.jarves.mh.multiagent.office.GridCoord
import com.jarves.mh.multiagent.office.OfficeAgentStatus
import com.jarves.mh.multiagent.office.OfficeCameraController
import com.jarves.mh.multiagent.office.OfficeCameraState
import com.jarves.mh.multiagent.office.OfficeCharacter
import com.jarves.mh.multiagent.office.OfficeFurniture
import com.jarves.mh.multiagent.office.OfficeQualityTier
import com.jarves.mh.multiagent.office.OfficeRoomManager
import com.jarves.mh.multiagent.office.OfficeTileType
import com.jarves.mh.multiagent.office.OfficeWorldSnapshot
import com.jarves.mh.multiagent.office.ProjectedCharacter
import com.jarves.mh.multiagent.office.ProjectedPoint
import com.jarves.mh.multiagent.office.WorldPos
import kotlin.math.sin

/**
 * Depth-ordered render queue entry for Painter's algorithm rendering across both
 * fixed 2D isometric and interactive 3D orbiting camera modes.
 */
sealed class OfficeRenderItem(val depthKey: Float) {
    data class FurnitureItem(
        val furniture: OfficeFurniture,
        val anchor: ProjectedPoint,
        val isActiveWorkstation: Boolean,
        val depth: Float,
    ) : OfficeRenderItem(depth)

    data class OwnerSpriteItem(
        val ownerName: String,
        val anchor: ProjectedPoint,
        val depth: Float,
    ) : OfficeRenderItem(depth)

    data class CharacterSpriteItem(
        val projected: ProjectedCharacter,
        val depth: Float,
    ) : OfficeRenderItem(depth)
}

/**
 * Builds a back-to-front sorted render queue of furniture, Owner sprite, and AI Agent sprites.
 * Floor-level [FurnitureType.AREA_RUG] items are drawn during the floor pass and excluded here.
 */
fun buildOfficeRenderQueue(
    snapshot: OfficeWorldSnapshot,
    cameraController: OfficeCameraController,
    cameraState: OfficeCameraState,
    ownerCoord: GridCoord,
    viewportWidth: Float,
    viewportHeight: Float,
    projectedCharacters: List<ProjectedCharacter>,
): List<OfficeRenderItem> {
    val activeDeskIds = HashSet<String>()
    val charsById = snapshot.characters.associateBy { it.agentId }
    snapshot.workspaces.forEach { ws ->
        val c = charsById[ws.agentId]
        if (c != null && c.status in ACTIVE_WORKSTATION_STATUSES) {
            activeDeskIds.add("furn_desk_${ws.deskId}")
        }
    }

    val items = ArrayList<OfficeRenderItem>(
        snapshot.furniture.size + projectedCharacters.size + 1,
    )

    snapshot.furniture.forEach { item ->
        if (item.type == FurnitureType.AREA_RUG) return@forEach
        val center = WorldPos(
            x = item.gridX + item.widthTiles * 0.5f,
            y = 0f,
            z = item.gridY + item.heightTiles * 0.5f,
        )
        val anchor = cameraController.projectWorldToScreen(
            world = center,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            state = cameraState,
        )
        items += OfficeRenderItem.FurnitureItem(
            furniture = item,
            anchor = anchor,
            isActiveWorkstation = item.id in activeDeskIds,
            depth = anchor.depthKey,
        )
    }

    val ownerAnchor = cameraController.projectWorldToScreen(
        world = ownerCoord.toWorldCenter(),
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        state = cameraState,
    )
    items += OfficeRenderItem.OwnerSpriteItem(
        ownerName = snapshot.ownerName.ifBlank { "Owner" },
        anchor = ownerAnchor,
        depth = ownerAnchor.depthKey + 0.02f,
    )

    projectedCharacters.forEach { pc ->
        items += OfficeRenderItem.CharacterSpriteItem(
            projected = pc,
            depth = pc.depthKey + 0.05f,
        )
    }

    items.sortBy { it.depthKey }
    return items
}

private val ACTIVE_WORKSTATION_STATUSES = setOf(
    OfficeAgentStatus.PLANNING,
    OfficeAgentStatus.EXECUTING,
    OfficeAgentStatus.REVIEWING,
    OfficeAgentStatus.COMMUNICATING,
)

/**
 * Draws the isometric office floorplan, room carpets, area rugs, and cutaway perimeter walls.
 */
fun DrawScope.drawOfficeFloorAndWalls(
    snapshot: OfficeWorldSnapshot,
    roomManager: OfficeRoomManager,
    cameraController: OfficeCameraController,
    cameraState: OfficeCameraState,
    viewportWidth: Float,
    viewportHeight: Float,
    scratchPath: Path,
) {
    // 1. Floor pass: draw all walkable floor tiles
    for (y in 0 until snapshot.gridHeight) {
        for (x in 0 until snapshot.gridWidth) {
            val coord = GridCoord(x, y)
            val tile = roomManager.tileAt(coord)
            if (!tile.walkableByDefault) continue
            val room = roomManager.roomAt(coord)
            val isAlt = ((x + y) and 1) == 1
            val color = OfficePixelArtPalette.floorColorFor(tile, room?.type, isAlt)
            drawProjectedFloorQuad(
                minX = x.toFloat(),
                minZ = y.toFloat(),
                maxX = (x + 1).toFloat(),
                maxZ = (y + 1).toFloat(),
                elevation = 0f,
                fillColor = color,
                strokeColor = OfficePixelArtPalette.TileSeam,
                cameraController = cameraController,
                cameraState = cameraState,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                scratchPath = scratchPath,
            )
        }
    }

    // 2. Room selection highlight outline
    snapshot.selectedRoomId?.let { selId ->
        val room = snapshot.rooms.firstOrNull { it.id == selId }
        if (room != null) {
            val b = room.bounds
            val style = OfficePixelArtPalette.roomStyleFor(room.type)
            drawProjectedFloorQuad(
                minX = b.minX.toFloat(),
                minZ = b.minY.toFloat(),
                maxX = b.maxX.toFloat(),
                maxZ = b.maxY.toFloat(),
                elevation = 0.02f,
                fillColor = style.accent.copy(alpha = 0.12f),
                strokeColor = style.accent.copy(alpha = 0.85f),
                strokeWidthPx = 2.4f,
                cameraController = cameraController,
                cameraState = cameraState,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                scratchPath = scratchPath,
            )
        }
    }

    // 3. Area rugs sit flush on the floor beneath furniture and characters
    snapshot.furniture.forEach { furn ->
        if (furn.type != FurnitureType.AREA_RUG) return@forEach
        val roomType = snapshot.rooms.firstOrNull { it.id == furn.roomId }?.type
        val accent = roomType?.let { OfficePixelArtPalette.roomStyleFor(it).accent }
            ?: OfficePixelArtPalette.SelectionHighlight
        drawProjectedFloorQuad(
            minX = furn.gridX + 0.08f,
            minZ = furn.gridY + 0.08f,
            maxX = furn.gridX + furn.widthTiles - 0.08f,
            maxZ = furn.gridY + furn.heightTiles - 0.08f,
            elevation = 0.01f,
            fillColor = accent.copy(alpha = 0.28f),
            strokeColor = accent.copy(alpha = 0.72f),
            strokeWidthPx = 1.6f,
            cameraController = cameraController,
            cameraState = cameraState,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            scratchPath = scratchPath,
        )
    }

    // 4. Cutaway isometric walls (back walls taller, front perimeter low so rooms remain visible)
    val wallQueue = ArrayList<Triple<Int, Int, Float>>()
    for (y in 0 until snapshot.gridHeight) {
        for (x in 0 until snapshot.gridWidth) {
            if (roomManager.tileAt(GridCoord(x, y)) != OfficeTileType.WALL) continue
            val touchesWalkable = roomManager.tileAt(GridCoord(x - 1, y)).walkableByDefault ||
                roomManager.tileAt(GridCoord(x + 1, y)).walkableByDefault ||
                roomManager.tileAt(GridCoord(x, y - 1)).walkableByDefault ||
                roomManager.tileAt(GridCoord(x, y + 1)).walkableByDefault
            if (!touchesWalkable) continue

            val isOuterNorthOrWest = y == 0 || x == 0
            val wallHeight = if (isOuterNorthOrWest) 0.92f else 0.42f
            val centerProj = cameraController.projectWorldToScreen(
                WorldPos(x + 0.5f, 0f, y + 0.5f),
                viewportWidth,
                viewportHeight,
                cameraState,
            )
            wallQueue += Triple(x, y, centerProj.depthKey + wallHeight * 0.001f)
        }
    }
    wallQueue.sortBy { it.third }
    wallQueue.forEach { (wx, wy, _) ->
        val isOuterNorthOrWest = wy == 0 || wx == 0
        val wallHeight = if (isOuterNorthOrWest) 0.92f else 0.42f
        val isWindowTile = wy == 0 && (wx % 5 == 2 || wx % 5 == 3)
        drawIsoBox(
            minX = wx.toFloat(),
            minY = 0f,
            minZ = wy.toFloat(),
            maxX = (wx + 1).toFloat(),
            maxY = wallHeight,
            maxZ = (wy + 1).toFloat(),
            topColor = OfficePixelArtPalette.BaseWallTop,
            leftColor = OfficePixelArtPalette.BaseWallLeft,
            rightColor = OfficePixelArtPalette.BaseWallRight,
            cameraController = cameraController,
            cameraState = cameraState,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            scratchPath = scratchPath,
        )
        if (isWindowTile) {
            drawIsoBox(
                minX = wx + 0.15f,
                minY = 0.34f,
                minZ = wy + 0.25f,
                maxX = wx + 0.85f,
                maxY = 0.78f,
                maxZ = wy + 0.98f,
                topColor = OfficePixelArtPalette.WindowGlass,
                leftColor = OfficePixelArtPalette.WindowGlass.copy(alpha = 0.85f),
                rightColor = OfficePixelArtPalette.WindowGlass.copy(alpha = 0.72f),
                cameraController = cameraController,
                cameraState = cameraState,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                scratchPath = scratchPath,
            )
        }
    }
}

/**
 * Draws a depth-sorted isometric pixel-art furniture item.
 */
fun DrawScope.drawPixelFurniture(
    item: OfficeRenderItem.FurnitureItem,
    cameraController: OfficeCameraController,
    cameraState: OfficeCameraState,
    viewportWidth: Float,
    viewportHeight: Float,
    simulationTimeMs: Long,
    qualityTier: OfficeQualityTier,
    scratchPath: Path,
) {
    val f = item.furniture
    val x0 = f.gridX.toFloat()
    val z0 = f.gridY.toFloat()
    val x1 = (f.gridX + f.widthTiles).toFloat()
    val z1 = (f.gridY + f.heightTiles).toFloat()

    when (f.type) {
        FurnitureType.EXECUTIVE_DESK -> {
            drawIsoBox(
                x0 + 0.08f, 0f, z0 + 0.12f,
                x1 - 0.08f, 0.48f, z1 - 0.12f,
                OfficePixelArtPalette.MahoganyTop,
                OfficePixelArtPalette.MahoganyLeft,
                OfficePixelArtPalette.MahoganyRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            // Executive monitor & warm desk lamp
            val midX = (x0 + x1) * 0.5f
            val midZ = (z0 + z1) * 0.5f
            drawIsoBox(
                midX - 0.24f, 0.48f, midZ - 0.12f,
                midX + 0.24f, 0.82f, midZ + 0.06f,
                OfficePixelArtPalette.MonitorFrame,
                OfficePixelArtPalette.MonitorScreenActive,
                OfficePixelArtPalette.MonitorFrame,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            val lampProj = cameraController.projectWorldToScreen(
                WorldPos(x1 - 0.35f, 0.65f, z0 + 0.35f),
                viewportWidth, viewportHeight, cameraState,
            )
            drawWarmGlow(lampProj.screenX, lampProj.screenY, 22f * lampProj.scale, qualityTier)
        }

        FurnitureType.WORKSTATION_DESK -> {
            drawIsoBox(
                x0 + 0.08f, 0f, z0 + 0.1f,
                x1 - 0.08f, 0.44f, z1 - 0.1f,
                OfficePixelArtPalette.OakTop,
                OfficePixelArtPalette.OakLeft,
                OfficePixelArtPalette.OakRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            val screenColor = if (item.isActiveWorkstation) {
                val pulse = ((simulationTimeMs / 450L) % 2L == 0L)
                if (pulse) OfficePixelArtPalette.MonitorScreenActive else OfficePixelArtPalette.MonitorScreenActiveCode
            } else {
                OfficePixelArtPalette.MonitorScreenIdle
            }
            drawIsoBox(
                x0 + 0.22f, 0.44f, z0 + 0.22f,
                x1 - 0.22f, 0.78f, z0 + 0.44f,
                OfficePixelArtPalette.MonitorFrame,
                screenColor,
                OfficePixelArtPalette.MonitorFrame,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            if (item.isActiveWorkstation && qualityTier != OfficeQualityTier.LOW_POWER) {
                drawCircle(
                    color = screenColor.copy(alpha = 0.24f),
                    radius = 14f * item.anchor.scale,
                    center = Offset(item.anchor.screenX, item.anchor.screenY - 12f * item.anchor.scale),
                )
            }
        }

        FurnitureType.OFFICE_CHAIR -> {
            drawIsoBox(
                x0 + 0.24f, 0.12f, z0 + 0.24f,
                x1 - 0.24f, 0.32f, z1 - 0.24f,
                OfficePixelArtPalette.ChairFabric,
                OfficePixelArtPalette.ChairFabricShade,
                OfficePixelArtPalette.ChairFabricShade,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            drawIsoBox(
                x0 + 0.28f, 0.32f, z1 - 0.34f,
                x1 - 0.28f, 0.62f, z1 - 0.20f,
                OfficePixelArtPalette.ChairFabric,
                OfficePixelArtPalette.ChairFabricShade,
                OfficePixelArtPalette.ChairFabricShade,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
        }

        FurnitureType.MEETING_TABLE -> {
            drawIsoBox(
                x0 + 0.1f, 0f, z0 + 0.12f,
                x1 - 0.1f, 0.46f, z1 - 0.12f,
                OfficePixelArtPalette.WalnutTop,
                OfficePixelArtPalette.WalnutLeft,
                OfficePixelArtPalette.WalnutRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
        }

        FurnitureType.WHITEBOARD -> {
            drawIsoBox(
                x0 + 0.08f, 0.1f, z0 + 0.32f,
                x1 - 0.08f, 1.05f, z1 - 0.32f,
                Color(0xFFCBD5E1),
                Color(0xFFF8FAFC),
                Color(0xFF94A3B8),
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            // Pixel sticky notes on board
            val p = cameraController.projectWorldToScreen(
                WorldPos((x0 + x1) * 0.5f, 0.72f, (z0 + z1) * 0.5f),
                viewportWidth, viewportHeight, cameraState,
            )
            val s = (3.2f * p.scale).coerceIn(2f, 7f)
            drawRect(Color(0xFFF59E0B), Offset(p.screenX - s * 2f, p.screenY - s), Size(s * 1.4f, s * 1.4f))
            drawRect(Color(0xFF38BDF8), Offset(p.screenX + s * 0.4f, p.screenY - s * 0.6f), Size(s * 1.4f, s * 1.4f))
        }

        FurnitureType.BOOKSHELF -> {
            drawIsoBox(
                x0 + 0.08f, 0f, z0 + 0.14f,
                x1 - 0.08f, 1.05f, z1 - 0.14f,
                OfficePixelArtPalette.WalnutTop,
                OfficePixelArtPalette.WalnutLeft,
                OfficePixelArtPalette.WalnutRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            val p = cameraController.projectWorldToScreen(
                WorldPos((x0 + x1) * 0.5f, 0.55f, z1 - 0.15f),
                viewportWidth, viewportHeight, cameraState,
            )
            val s = (2.8f * p.scale).coerceIn(1.5f, 6f)
            drawRect(Color(0xFFEF4444), Offset(p.screenX - s * 2.5f, p.screenY), Size(s, s * 2f))
            drawRect(Color(0xFF3B82F6), Offset(p.screenX - s * 1.2f, p.screenY), Size(s, s * 2f))
            drawRect(Color(0xFF10B981), Offset(p.screenX + s * 0.2f, p.screenY), Size(s, s * 2f))
        }

        FurnitureType.PLANT -> {
            drawIsoBox(
                x0 + 0.26f, 0f, z0 + 0.26f,
                x1 - 0.26f, 0.28f, z1 - 0.26f,
                OfficePixelArtPalette.PlantPot,
                OfficePixelArtPalette.PlantPotShade,
                OfficePixelArtPalette.PlantPotShade,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            drawIsoBox(
                x0 + 0.18f, 0.28f, z0 + 0.18f,
                x1 - 0.18f, 0.68f, z1 - 0.18f,
                OfficePixelArtPalette.FoliageLight,
                OfficePixelArtPalette.FoliageMid,
                OfficePixelArtPalette.FoliageDark,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
        }

        FurnitureType.COFFEE_STATION -> {
            drawIsoBox(
                x0 + 0.1f, 0f, z0 + 0.12f,
                x1 - 0.1f, 0.5f, z1 - 0.12f,
                OfficePixelArtPalette.OakTop,
                OfficePixelArtPalette.OakLeft,
                OfficePixelArtPalette.OakRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            drawIsoBox(
                x0 + 0.24f, 0.5f, z0 + 0.24f,
                x1 - 0.24f, 0.84f, z1 - 0.24f,
                Color(0xFF475569),
                Color(0xFF334155),
                Color(0xFF1E293B),
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
        }

        FurnitureType.LOUNGE_SOFA -> {
            drawIsoBox(
                x0 + 0.08f, 0f, z0 + 0.14f,
                x1 - 0.08f, 0.34f, z1 - 0.14f,
                OfficePixelArtPalette.SofaTop,
                OfficePixelArtPalette.SofaLeft,
                OfficePixelArtPalette.SofaRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            drawIsoBox(
                x0 + 0.12f, 0.34f, z1 - 0.32f,
                x1 - 0.12f, 0.68f, z1 - 0.14f,
                OfficePixelArtPalette.SofaCushion,
                OfficePixelArtPalette.SofaLeft,
                OfficePixelArtPalette.SofaRight,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
        }

        FurnitureType.SERVER_RACK -> {
            drawIsoBox(
                x0 + 0.16f, 0f, z0 + 0.16f,
                x1 - 0.16f, 1.08f, z1 - 0.16f,
                Color(0xFF334155),
                OfficePixelArtPalette.ServerDark,
                OfficePixelArtPalette.ServerSide,
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            val ledOn = ((simulationTimeMs / 350L) % 2L == 0L)
            val ledColor = if (ledOn) Color(0xFF22C55E) else Color(0xFFF59E0B)
            val p = cameraController.projectWorldToScreen(
                WorldPos(x0 + 0.5f, 0.72f, z1 - 0.16f),
                viewportWidth, viewportHeight, cameraState,
            )
            val s = (2.5f * p.scale).coerceIn(1.5f, 5f)
            drawRect(ledColor, Offset(p.screenX - s, p.screenY), Size(s, s))
            drawRect(Color(0xFF38BDF8), Offset(p.screenX + s * 0.5f, p.screenY + s * 1.4f), Size(s, s))
        }

        FurnitureType.FLOOR_LAMP -> {
            drawIsoBox(
                x0 + 0.36f, 0f, z0 + 0.36f,
                x1 - 0.36f, 0.85f, z1 - 0.36f,
                Color(0xFFFDE68A),
                Color(0xFF78716C),
                Color(0xFF57534E),
                cameraController, cameraState, viewportWidth, viewportHeight, scratchPath,
            )
            val topProj = cameraController.projectWorldToScreen(
                WorldPos(x0 + 0.5f, 0.85f, z0 + 0.5f),
                viewportWidth, viewportHeight, cameraState,
            )
            drawWarmGlow(topProj.screenX, topProj.screenY, 28f * topProj.scale, qualityTier)
        }

        FurnitureType.AREA_RUG -> Unit
    }
}

/**
 * Draws the Owner's 2D pixel-art sprite seated at the Executive Office desk.
 */
fun DrawScope.drawOwnerPixelSprite(
    anchor: ProjectedPoint,
    simulationTimeMs: Long,
    qualityTier: OfficeQualityTier,
) {
    val bob = if (qualityTier.animateDecorativeIdle) {
        ((simulationTimeMs / 650L) % 2L).toInt()
    } else {
        0
    }
    drawPixelHumanoidSprite(
        screenX = anchor.screenX,
        screenY = anchor.screenY,
        scale = anchor.scale,
        appearance = OWNER_APPEARANCE,
        animationState = CharacterAnimationState.SITTING,
        frameIndex = bob,
        spriteRow = 0,
        flipHorizontal = false,
        isSelected = false,
        statusColor = Color(0xFFD97706),
        qualityTier = qualityTier,
    )
}

/**
 * Draws an AI Agent as a 2D pixel-art sprite (never a 3D model) in both 2D and 3D camera modes.
 */
fun DrawScope.drawPixelArtCharacter(
    projected: ProjectedCharacter,
    isSelected: Boolean,
    simulationTimeMs: Long,
    qualityTier: OfficeQualityTier,
) {
    val c = projected.character
    val statusColor = OfficePixelArtPalette.statusColor(c.status)
    drawPixelHumanoidSprite(
        screenX = projected.screenX,
        screenY = projected.screenY,
        scale = projected.scale,
        appearance = c.appearance,
        animationState = c.animationState,
        frameIndex = projected.billboardPose.frameIndex,
        spriteRow = projected.billboardPose.spriteRow,
        flipHorizontal = projected.billboardPose.flipHorizontal,
        isSelected = isSelected,
        statusColor = statusColor,
        qualityTier = qualityTier,
        simulationTimeMs = simulationTimeMs,
    )
}

/**
 * Renders subtle dashed paths between actively interacting agents / executive reports.
 */
fun DrawScope.drawActiveInteractions(
    snapshot: OfficeWorldSnapshot,
    projectedById: Map<String, ProjectedCharacter>,
    ownerAnchor: ProjectedPoint,
    simulationTimeMs: Long,
) {
    if (snapshot.activeInteractions.isEmpty()) return
    val phase = ((simulationTimeMs % 1000L) / 1000f) * 16f
    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), phase)

    snapshot.activeInteractions.forEach { ix ->
        val from = projectedById[ix.initiatorAgentId] ?: return@forEach
        val toOffset = if (ix.targetAgentId != null) {
            val target = projectedById[ix.targetAgentId] ?: return@forEach
            Offset(target.screenX, target.screenY - 14f * target.scale)
        } else {
            Offset(ownerAnchor.screenX, ownerAnchor.screenY - 14f * ownerAnchor.scale)
        }
        val fromOffset = Offset(from.screenX, from.screenY - 14f * from.scale)
        val lineColor = if (ix.targetAgentId == null) {
            Color(0xFFF59E0B).copy(alpha = 0.78f)
        } else {
            Color(0xFF38BDF8).copy(alpha = 0.78f)
        }
        drawLine(
            color = lineColor,
            start = fromOffset,
            end = toOffset,
            strokeWidth = 2.2f,
            cap = StrokeCap.Round,
            pathEffect = dash,
        )
    }
}

/**
 * Matching 2D pixel-art portrait for the Agent Detail Panel header.
 */
@Composable
fun PixelArtAgentPortrait(
    appearance: CharacterAppearance,
    status: OfficeAgentStatus,
    sizeDp: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val statusColor = OfficePixelArtPalette.statusColor(status)
    Canvas(modifier = modifier.size(sizeDp)) {
        val px = size.width / 12f
        // Warm framed pixel backdrop
        drawRoundRect(
            color = OfficePixelArtPalette.HudSurfaceAlt,
            cornerRadius = CornerRadius(px * 2f, px * 2f),
        )
        drawRoundRect(
            color = statusColor.copy(alpha = 0.75f),
            cornerRadius = CornerRadius(px * 2f, px * 2f),
            style = Stroke(width = 1.6.dp.toPx()),
        )
        // Pixel bust portrait
        val skin = Color(appearance.skinToneArgb)
        val hair = Color(appearance.hairColorArgb)
        val outfit1 = Color(appearance.outfitPrimaryArgb)
        val outfit2 = Color(appearance.outfitSecondaryArgb)
        val outline = OfficePixelArtPalette.PixelOutline

        // Shoulders
        drawRect(outline, Offset(px * 2f, px * 7.8f), Size(px * 8f, px * 3.8f))
        drawRect(outfit1, Offset(px * 2.5f, px * 8.2f), Size(px * 7f, px * 3.4f))
        drawRect(outfit2, Offset(px * 4.8f, px * 8.2f), Size(px * 2.4f, px * 3.0f))

        // Head + hair
        drawRect(outline, Offset(px * 3f, px * 2f), Size(px * 6f, px * 6f))
        drawRect(skin, Offset(px * 3.5f, px * 3f), Size(px * 5f, px * 4.5f))
        drawRect(hair, Offset(px * 3.2f, px * 1.8f), Size(px * 5.6f, px * 2.1f))
        drawRect(hair, Offset(px * 3.2f, px * 3.4f), Size(px * 1f, px * 1.6f))
        drawRect(hair, Offset(px * 7.8f, px * 3.4f), Size(px * 1f, px * 1.6f))

        // Eyes
        drawRect(outline, Offset(px * 4.4f, px * 5.0f), Size(px * 0.9f, px * 1.0f))
        drawRect(outline, Offset(px * 6.7f, px * 5.0f), Size(px * 0.9f, px * 1.0f))

        // Accessory
        drawAccessoryPixels(
            accessoryKey = appearance.accessoryKey,
            originX = px * 3f,
            originY = px * 2f,
            px = px * 0.75f,
            facingBack = false,
        )
    }
}

private fun DrawScope.drawPixelHumanoidSprite(
    screenX: Float,
    screenY: Float,
    scale: Float,
    appearance: CharacterAppearance,
    animationState: CharacterAnimationState,
    frameIndex: Int,
    spriteRow: Int,
    flipHorizontal: Boolean,
    isSelected: Boolean,
    statusColor: Color,
    qualityTier: OfficeQualityTier,
    simulationTimeMs: Long = 0L,
) {
    val px = (2.55f * scale).coerceIn(1.5f, 6.0f)
    val flip = if (flipHorizontal) -1f else 1f
    val facingBack = spriteRow == 2
    val isSide = spriteRow == 1

    // 1. Selection diamond on floor
    if (isSelected) {
        drawOval(
            color = OfficePixelArtPalette.SelectionHighlight.copy(alpha = 0.28f),
            topLeft = Offset(screenX - px * 6f, screenY - px * 2.5f),
            size = Size(px * 12f, px * 5f),
        )
        drawOval(
            color = OfficePixelArtPalette.SelectionHighlight,
            topLeft = Offset(screenX - px * 6f, screenY - px * 2.5f),
            size = Size(px * 12f, px * 5f),
            style = Stroke(width = 1.6f),
        )
    }

    // 2. Ground shadow
    drawOval(
        color = OfficePixelArtPalette.CastShadow,
        topLeft = Offset(screenX - px * 4.2f, screenY - px * 1.6f),
        size = Size(px * 8.4f, px * 3.2f),
    )

    // Animation offsets (pure integer/stepped pixel feel)
    val bobY = when (animationState) {
        CharacterAnimationState.WALKING -> if (frameIndex % 2 == 1) -px * 0.8f else 0f
        CharacterAnimationState.CELEBRATING -> -px * (1.2f + (frameIndex % 3) * 0.7f)
        CharacterAnimationState.TYPING,
        CharacterAnimationState.WORKING -> if (frameIndex % 2 == 0) 0f else -px * 0.35f
        CharacterAnimationState.IDLE -> if (frameIndex % 2 == 1) -px * 0.25f else 0f
        else -> 0f
    }
    val sitOffset = when (animationState) {
        CharacterAnimationState.SITTING,
        CharacterAnimationState.WORKING,
        CharacterAnimationState.TYPING,
        CharacterAnimationState.MEETING,
        CharacterAnimationState.RESTING -> px * 1.5f
        else -> 0f
    }

    val baseY = screenY + bobY + sitOffset
    val outline = OfficePixelArtPalette.PixelOutline
    val skin = Color(appearance.skinToneArgb)
    val hair = Color(appearance.hairColorArgb)
    val outfit1 = Color(appearance.outfitPrimaryArgb)
    val outfit2 = Color(appearance.outfitSecondaryArgb)
    val pants = Color(0xFF1E293B)
    val shoes = Color(0xFF0F172A)

    fun pRect(lx: Float, ly: Float, w: Float, h: Float, color: Color) {
        val rx = if (flip > 0f) screenX + lx * px else screenX - (lx + w) * px
        drawRect(color = color, topLeft = Offset(rx, baseY + ly * px), size = Size(w * px, h * px))
    }

    // 3. Legs & shoes
    val stride = if (animationState == CharacterAnimationState.WALKING) {
        when (frameIndex % 4) {
            0 -> 1.1f
            1 -> 0.2f
            2 -> -1.1f
            else -> -0.2f
        }
    } else {
        0f
    }
    val legHeight = if (sitOffset > 0f) 2.2f else 3.8f
    pRect(-2.4f + stride * 0.45f, -legHeight, 1.9f, legHeight - 0.8f, pants)
    pRect(0.5f - stride * 0.45f, -legHeight, 1.9f, legHeight - 0.8f, pants)
    pRect(-2.5f + stride * 0.55f, -1.0f, 2.1f, 1.0f, shoes)
    pRect(0.4f - stride * 0.55f, -1.0f, 2.1f, 1.0f, shoes)

    // 4. Torso & outfit
    val torsoW = if (isSide) 4.6f else 6.2f
    val torsoX = -torsoW * 0.5f
    val torsoTop = -legHeight - 4.8f
    pRect(torsoX - 0.4f, torsoTop - 0.4f, torsoW + 0.8f, 5.4f, outline)
    pRect(torsoX, torsoTop, torsoW, 4.8f, outfit1)
    if (!facingBack) {
        pRect(-0.8f, torsoTop + 0.3f, 1.6f, 3.8f, outfit2)
    }

    // 5. Expressive Arms per CharacterAnimationState
    val leftArmY: Float
    val rightArmY: Float
    when (animationState) {
        CharacterAnimationState.TYPING,
        CharacterAnimationState.WORKING -> {
            leftArmY = torsoTop + if (frameIndex % 2 == 0) 1.4f else 2.2f
            rightArmY = torsoTop + if (frameIndex % 2 == 0) 2.2f else 1.4f
        }
        CharacterAnimationState.CELEBRATING -> {
            leftArmY = torsoTop - 2.6f
            rightArmY = torsoTop - 2.6f
        }
        CharacterAnimationState.TALKING,
        CharacterAnimationState.REPORTING,
        CharacterAnimationState.MEETING -> {
            leftArmY = torsoTop + 1.4f
            rightArmY = torsoTop + if (frameIndex % 2 == 0) 0.2f else 1.5f
        }
        CharacterAnimationState.THINKING -> {
            leftArmY = torsoTop + 1.6f
            rightArmY = torsoTop - 0.8f
        }
        else -> {
            leftArmY = torsoTop + 1.1f + stride * 0.35f
            rightArmY = torsoTop + 1.1f - stride * 0.35f
        }
    }
    pRect(torsoX - 1.3f, leftArmY, 1.3f, 2.9f, outfit1)
    pRect(torsoX - 1.3f, leftArmY + 2.4f, 1.2f, 0.9f, skin)
    pRect(torsoX + torsoW, rightArmY, 1.3f, 2.9f, outfit1)
    pRect(torsoX + torsoW + 0.1f, rightArmY + 2.4f, 1.2f, 0.9f, skin)

    // Reading / Reporting clipboard prop in hand
    if (animationState == CharacterAnimationState.READING || animationState == CharacterAnimationState.REPORTING) {
        pRect(torsoX + torsoW - 0.5f, rightArmY + 1.2f, 2.0f, 2.4f, Color(0xFFF8FAFC))
    }

    // 6. Head, face, hair & accessory
    val headTop = torsoTop - 5.6f
    val headW = if (isSide) 5.2f else 6.0f
    val headX = -headW * 0.5f
    pRect(headX - 0.4f, headTop - 0.4f, headW + 0.8f, 6.0f, outline)
    pRect(headX, headTop + 0.8f, headW, 4.4f, skin)
    pRect(headX - 0.2f, headTop - 0.2f, headW + 0.4f, 2.1f, hair)
    if (facingBack) {
        pRect(headX, headTop + 1.6f, headW, 2.8f, hair)
    } else {
        pRect(headX, headTop + 1.6f, 0.9f, 1.8f, hair)
        if (!isSide) {
            pRect(headX + headW - 0.9f, headTop + 1.6f, 0.9f, 1.8f, hair)
            pRect(-1.5f, headTop + 3.0f, 0.9f, 1.0f, outline)
            pRect(0.6f, headTop + 3.0f, 0.9f, 1.0f, outline)
        } else {
            pRect(headX + headW - 1.6f, headTop + 3.0f, 0.9f, 1.0f, outline)
        }
    }

    drawAccessoryPixels(
        accessoryKey = appearance.accessoryKey,
        originX = screenX + headX * px,
        originY = baseY + headTop * px,
        px = px,
        facingBack = facingBack,
    )

    // 7. Tiny status badge + pixel activity indicator above head
    val badgeY = baseY + (headTop - 2.6f) * px
    drawCircle(
        color = outline,
        radius = px * 1.15f,
        center = Offset(screenX, badgeY),
    )
    drawCircle(
        color = statusColor,
        radius = px * 0.82f,
        center = Offset(screenX, badgeY),
    )

    drawPixelActivityIndicator(
        screenX = screenX,
        topY = badgeY - px * 2.2f,
        px = px,
        animationState = animationState,
        qualityTier = qualityTier,
        simulationTimeMs = simulationTimeMs,
    )
}

private fun DrawScope.drawAccessoryPixels(
    accessoryKey: String,
    originX: Float,
    originY: Float,
    px: Float,
    facingBack: Boolean,
) {
    when (accessoryKey) {
        "glasses" -> if (!facingBack) {
            drawRect(Color(0xFF93C5FD), Offset(originX + px * 0.9f, originY + px * 2.8f), Size(px * 1.6f, px * 1.1f))
            drawRect(Color(0xFF93C5FD), Offset(originX + px * 3.3f, originY + px * 2.8f), Size(px * 1.6f, px * 1.1f))
            drawRect(Color(0xFF334155), Offset(originX + px * 2.5f, originY + px * 3.1f), Size(px * 0.8f, px * 0.5f))
        }
        "headphones" -> {
            drawRect(Color(0xFF38BDF8), Offset(originX - px * 0.4f, originY + px * 1.4f), Size(px * 1.0f, px * 2.4f))
            drawRect(Color(0xFF38BDF8), Offset(originX + px * 5.2f, originY + px * 1.4f), Size(px * 1.0f, px * 2.4f))
            drawRect(Color(0xFF0284C7), Offset(originX + px * 0.4f, originY - px * 0.5f), Size(px * 5.0f, px * 0.7f))
        }
        "visor" -> if (!facingBack) {
            drawRect(Color(0xFF22D3EE), Offset(originX + px * 0.7f, originY + px * 2.7f), Size(px * 4.4f, px * 1.0f))
        }
        "clipboard" -> Unit
    }
}

private fun DrawScope.drawPixelActivityIndicator(
    screenX: Float,
    topY: Float,
    px: Float,
    animationState: CharacterAnimationState,
    qualityTier: OfficeQualityTier,
    simulationTimeMs: Long,
) {
    when (animationState) {
        CharacterAnimationState.THINKING -> {
            val dotIdx = ((simulationTimeMs / 300L) % 3L).toInt()
            for (i in 0..2) {
                val c = if (i == dotIdx) Color(0xFFFBBF24) else Color(0xFF94A3B8)
                drawRect(c, Offset(screenX + (i - 1) * px * 1.4f - px * 0.4f, topY), Size(px * 0.9f, px * 0.9f))
            }
        }
        CharacterAnimationState.TALKING,
        CharacterAnimationState.MEETING -> {
            drawRoundRect(
                color = Color(0xFFF8FAFC),
                topLeft = Offset(screenX - px * 2.2f, topY - px * 1.2f),
                size = Size(px * 4.4f, px * 2.2f),
                cornerRadius = CornerRadius(px * 0.6f, px * 0.6f),
            )
            drawRect(Color(0xFF38BDF8), Offset(screenX - px * 1.3f, topY - px * 0.3f), Size(px * 2.6f, px * 0.6f))
        }
        CharacterAnimationState.REPORTING -> {
            drawRoundRect(
                color = Color(0xFFF59E0B),
                topLeft = Offset(screenX - px * 1.5f, topY - px * 1.5f),
                size = Size(px * 3.0f, px * 2.6f),
                cornerRadius = CornerRadius(px * 0.5f, px * 0.5f),
            )
            drawRect(Color(0xFF1F1A17), Offset(screenX - px * 0.3f, topY - px * 1.1f), Size(px * 0.6f, px * 1.2f))
            drawRect(Color(0xFF1F1A17), Offset(screenX - px * 0.3f, topY + px * 0.4f), Size(px * 0.6f, px * 0.5f))
        }
        CharacterAnimationState.CELEBRATING -> if (qualityTier.maxParticles > 0) {
            val offset = sin((simulationTimeMs / 180.0)).toFloat() * px
            drawRect(Color(0xFF22C55E), Offset(screenX - px * 2.5f, topY + offset * 0.4f), Size(px * 0.9f, px * 0.9f))
            drawRect(Color(0xFFFBBF24), Offset(screenX + px * 1.6f, topY - offset * 0.4f), Size(px * 0.9f, px * 0.9f))
            drawRect(Color(0xFF38BDF8), Offset(screenX, topY - px * 1.4f), Size(px * 0.9f, px * 0.9f))
        }
        else -> Unit
    }
}

private fun DrawScope.drawWarmGlow(
    cx: Float,
    cy: Float,
    radius: Float,
    qualityTier: OfficeQualityTier,
) {
    if (qualityTier == OfficeQualityTier.LOW_POWER) return
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(OfficePixelArtPalette.WarmLampGlow, Color.Transparent),
            center = Offset(cx, cy),
            radius = radius.coerceAtLeast(8f),
        ),
        radius = radius.coerceAtLeast(8f),
        center = Offset(cx, cy),
    )
}

private fun DrawScope.drawProjectedFloorQuad(
    minX: Float,
    minZ: Float,
    maxX: Float,
    maxZ: Float,
    elevation: Float,
    fillColor: Color,
    strokeColor: Color,
    cameraController: OfficeCameraController,
    cameraState: OfficeCameraState,
    viewportWidth: Float,
    viewportHeight: Float,
    scratchPath: Path,
    strokeWidthPx: Float = 1f,
) {
    val p0 = cameraController.projectWorldToScreen(WorldPos(minX, elevation, minZ), viewportWidth, viewportHeight, cameraState)
    val p1 = cameraController.projectWorldToScreen(WorldPos(maxX, elevation, minZ), viewportWidth, viewportHeight, cameraState)
    val p2 = cameraController.projectWorldToScreen(WorldPos(maxX, elevation, maxZ), viewportWidth, viewportHeight, cameraState)
    val p3 = cameraController.projectWorldToScreen(WorldPos(minX, elevation, maxZ), viewportWidth, viewportHeight, cameraState)

    scratchPath.reset()
    scratchPath.moveTo(p0.screenX, p0.screenY)
    scratchPath.lineTo(p1.screenX, p1.screenY)
    scratchPath.lineTo(p2.screenX, p2.screenY)
    scratchPath.lineTo(p3.screenX, p3.screenY)
    scratchPath.close()

    drawPath(path = scratchPath, color = fillColor)
    drawPath(path = scratchPath, color = strokeColor, style = Stroke(width = strokeWidthPx))
}

private fun DrawScope.drawIsoBox(
    minX: Float,
    minY: Float,
    minZ: Float,
    maxX: Float,
    maxY: Float,
    maxZ: Float,
    topColor: Color,
    leftColor: Color,
    rightColor: Color,
    cameraController: OfficeCameraController,
    cameraState: OfficeCameraState,
    viewportWidth: Float,
    viewportHeight: Float,
    scratchPath: Path,
) {
    // 8 corners of axis-aligned box in world coordinates
    val b00 = cameraController.projectWorldToScreen(WorldPos(minX, minY, minZ), viewportWidth, viewportHeight, cameraState)
    val b10 = cameraController.projectWorldToScreen(WorldPos(maxX, minY, minZ), viewportWidth, viewportHeight, cameraState)
    val b11 = cameraController.projectWorldToScreen(WorldPos(maxX, minY, maxZ), viewportWidth, viewportHeight, cameraState)
    val b01 = cameraController.projectWorldToScreen(WorldPos(minX, minY, maxZ), viewportWidth, viewportHeight, cameraState)

    val t00 = cameraController.projectWorldToScreen(WorldPos(minX, maxY, minZ), viewportWidth, viewportHeight, cameraState)
    val t10 = cameraController.projectWorldToScreen(WorldPos(maxX, maxY, minZ), viewportWidth, viewportHeight, cameraState)
    val t11 = cameraController.projectWorldToScreen(WorldPos(maxX, maxY, maxZ), viewportWidth, viewportHeight, cameraState)
    val t01 = cameraController.projectWorldToScreen(WorldPos(minX, maxY, maxZ), viewportWidth, viewportHeight, cameraState)

    // Pick the 2 visible vertical faces based on depthKey (higher depthKey = closer to camera)
    val faces = listOf(
        Triple((b00.depthKey + b10.depthKey) * 0.5f, listOf(b00, b10, t10, t00), leftColor),
        Triple((b10.depthKey + b11.depthKey) * 0.5f, listOf(b10, b11, t11, t10), rightColor),
        Triple((b11.depthKey + b01.depthKey) * 0.5f, listOf(b01, b11, t11, t01), leftColor),
        Triple((b01.depthKey + b00.depthKey) * 0.5f, listOf(b00, b01, t01, t00), rightColor),
    ).sortedBy { it.first }.takeLast(2)

    faces.forEach { (_, pts, color) ->
        drawQuad(pts[0], pts[1], pts[2], pts[3], color, OfficePixelArtPalette.PixelOutline, scratchPath)
    }
    // Top cap
    drawQuad(t00, t10, t11, t01, topColor, OfficePixelArtPalette.PixelOutline, scratchPath)
}

private fun DrawScope.drawQuad(
    p0: ProjectedPoint,
    p1: ProjectedPoint,
    p2: ProjectedPoint,
    p3: ProjectedPoint,
    fillColor: Color,
    outlineColor: Color,
    scratchPath: Path,
) {
    scratchPath.reset()
    scratchPath.moveTo(p0.screenX, p0.screenY)
    scratchPath.lineTo(p1.screenX, p1.screenY)
    scratchPath.lineTo(p2.screenX, p2.screenY)
    scratchPath.lineTo(p3.screenX, p3.screenY)
    scratchPath.close()
    drawPath(scratchPath, color = fillColor)
    drawPath(scratchPath, color = outlineColor, style = Stroke(width = 1.1f))
}

private val OWNER_APPEARANCE = CharacterAppearance(
    spriteSheetKey = "pixel_owner",
    skinToneArgb = 0xFFF5CBA7L,
    hairColorArgb = 0xFF1F2937L,
    outfitPrimaryArgb = 0xFFB45309L,
    outfitSecondaryArgb = 0xFFFEF3C7L,
    accessoryKey = "glasses",
)

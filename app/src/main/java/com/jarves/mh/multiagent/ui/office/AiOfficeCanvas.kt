package com.jarves.mh.multiagent.ui.office

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.multiagent.office.OfficeCameraMode
import com.jarves.mh.multiagent.office.OfficeWorldEngine
import com.jarves.mh.multiagent.office.OfficeWorldSnapshot
import com.jarves.mh.multiagent.office.WorldPos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Interactive Isometric Pixel-Art Office Canvas.
 *
 * Supports:
 * - Fixed 2D Isometric camera (pan, pinch-to-zoom, tap character/room).
 * - Interactive 3D Orbit camera (drag to rotate/tilt around focus, 2-finger pan & zoom) while
 *   keeping every character rendered as a 2D pixel-art billboarded sprite.
 * - Depth-sorted Painter's algorithm rendering with zero per-frame Path allocations.
 */
@Composable
fun AiOfficeCanvas(
    snapshot: OfficeWorldSnapshot,
    engine: OfficeWorldEngine,
    cameraRenderTick: Int,
    onCameraGestureMutated: () -> Unit,
    onCharacterTapped: (String) -> Unit,
    onRoomTapped: (String) -> Unit,
    onBackgroundTapped: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val scratchPath = remember { Path() }
    val density = LocalDensity.current

    val officeBackdrop = remember {
        Brush.verticalGradient(
            colors = listOf(
                OfficePixelArtPalette.BackdropTop,
                OfficePixelArtPalette.BackdropMid,
                OfficePixelArtPalette.BackdropBottom,
            ),
        )
    }

    // Read live camera state on every simulation or gesture render tick
    val cameraState = remember(snapshot.camera, cameraRenderTick) {
        engine.cameraController.current
    }

    val projectedCharacters = remember(
        snapshot.characters,
        cameraState,
        canvasSize,
    ) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) {
            emptyList()
        } else {
            engine.cameraController.projectCharacters(
                characters = snapshot.characters,
                viewportWidth = canvasSize.width.toFloat(),
                viewportHeight = canvasSize.height.toFloat(),
                state = cameraState,
            )
        }
    }

    val ownerCoord = remember(engine) { engine.roomManager.executiveOwnerCoord() }
    val ownerAnchor = remember(cameraState, canvasSize, ownerCoord) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) {
            null
        } else {
            engine.cameraController.projectWorldToScreen(
                world = ownerCoord.toWorldCenter(),
                viewportWidth = canvasSize.width.toFloat(),
                viewportHeight = canvasSize.height.toFloat(),
                state = cameraState,
            )
        }
    }

    val renderQueue = remember(
        snapshot.furniture,
        snapshot.workspaces,
        snapshot.characters,
        projectedCharacters,
        cameraState,
        canvasSize,
        ownerCoord,
    ) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) {
            emptyList()
        } else {
            buildOfficeRenderQueue(
                snapshot = snapshot,
                cameraController = engine.cameraController,
                cameraState = cameraState,
                ownerCoord = ownerCoord,
                viewportWidth = canvasSize.width.toFloat(),
                viewportHeight = canvasSize.height.toFloat(),
                projectedCharacters = projectedCharacters,
            )
        }
    }

    val projectedById = remember(projectedCharacters) {
        projectedCharacters.associateBy { it.character.agentId }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(officeBackdrop)
            .onSizeChanged { canvasSize = it }
            .pointerInput(cameraState.mode, snapshot.characters, snapshot.rooms) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    var totalDragPx = 0f
                    var wasMultiTouch = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break

                        if (pressedCount >= 2) {
                            wasMultiTouch = true
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f) {
                                engine.cameraController.zoom(zoomChange)
                            }
                            if (panChange != androidx.compose.ui.geometry.Offset.Zero) {
                                engine.cameraController.pan(panChange.x, panChange.y)
                            }
                            onCameraGestureMutated()
                            event.changes.forEach { it.consume() }
                        } else {
                            val change = event.changes.firstOrNull { it.pressed }
                            if (change != null) {
                                val delta = change.position - change.previousPosition
                                val dist = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                                totalDragPx += dist
                                if (dist > 0.5f) {
                                    when (engine.cameraController.current.mode) {
                                        OfficeCameraMode.ISOMETRIC_2D -> {
                                            engine.cameraController.pan(delta.x, delta.y)
                                        }
                                        OfficeCameraMode.INTERACTIVE_3D -> {
                                            engine.cameraController.orbit(
                                                deltaYawRad = -delta.x * 0.008f,
                                                deltaPitchRad = delta.y * 0.006f,
                                            )
                                        }
                                    }
                                    onCameraGestureMutated()
                                    change.consume()
                                }
                            }
                        }
                    }

                    // Single tap hit-testing
                    if (!wasMultiTouch && totalDragPx < 14f && canvasSize.width > 0 && canvasSize.height > 0) {
                        val w = canvasSize.width.toFloat()
                        val h = canvasSize.height.toFloat()
                        val currentChars = engine.cameraController.projectCharacters(
                            characters = snapshot.characters,
                            viewportWidth = w,
                            viewportHeight = h,
                        )
                        val hitChar = engine.cameraController.hitTestCharacter(
                            projectedCharacters = currentChars,
                            tapX = downPos.x,
                            tapY = downPos.y,
                        )
                        if (hitChar != null) {
                            onCharacterTapped(hitChar.character.agentId)
                        } else {
                            // Check if user tapped inside/near a room center
                            val hitRoom = snapshot.rooms.minByOrNull { room ->
                                val rp = engine.cameraController.projectWorldToScreen(
                                    room.bounds.center(),
                                    w,
                                    h,
                                )
                                hypot((downPos.x - rp.screenX).toDouble(), (downPos.y - rp.screenY).toDouble())
                            }
                            val hitDist = hitRoom?.let { room ->
                                val rp = engine.cameraController.projectWorldToScreen(room.bounds.center(), w, h)
                                hypot((downPos.x - rp.screenX).toDouble(), (downPos.y - rp.screenY).toDouble())
                            } ?: Double.MAX_VALUE

                            if (hitRoom != null && hitDist <= 78.0 * engine.cameraController.current.zoom.coerceIn(0.7f, 1.8f)) {
                                onRoomTapped(hitRoom.id)
                            } else {
                                onBackgroundTapped()
                            }
                        }
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas

            drawOfficeFloorAndWalls(
                snapshot = snapshot,
                roomManager = engine.roomManager,
                cameraController = engine.cameraController,
                cameraState = cameraState,
                viewportWidth = size.width,
                viewportHeight = size.height,
                scratchPath = scratchPath,
            )

            renderQueue.forEach { item ->
                when (item) {
                    is OfficeRenderItem.FurnitureItem -> drawPixelFurniture(
                        item = item,
                        cameraController = engine.cameraController,
                        cameraState = cameraState,
                        viewportWidth = size.width,
                        viewportHeight = size.height,
                        simulationTimeMs = snapshot.simulationTimeMs,
                        qualityTier = snapshot.qualityTier,
                        scratchPath = scratchPath,
                    )
                    is OfficeRenderItem.OwnerSpriteItem -> drawOwnerPixelSprite(
                        anchor = item.anchor,
                        simulationTimeMs = snapshot.simulationTimeMs,
                        qualityTier = snapshot.qualityTier,
                    )
                    is OfficeRenderItem.CharacterSpriteItem -> drawPixelArtCharacter(
                        projected = item.projected,
                        isSelected = item.projected.character.agentId == snapshot.selectedAgentId,
                        simulationTimeMs = snapshot.simulationTimeMs,
                        qualityTier = snapshot.qualityTier,
                    )
                }
            }

            if (ownerAnchor != null) {
                drawActiveInteractions(
                    snapshot = snapshot,
                    projectedById = projectedById,
                    ownerAnchor = ownerAnchor,
                    simulationTimeMs = snapshot.simulationTimeMs,
                )
            }
        }

        // Floating room labels (hidden when zoomed far out to avoid clutter)
        if (canvasSize.width > 0 && canvasSize.height > 0 && cameraState.zoom >= 0.65f) {
            val w = canvasSize.width.toFloat()
            val h = canvasSize.height.toFloat()
            val labelHalfWidthPx = with(density) { 48.dp.toPx() }

            snapshot.rooms.forEach { room ->
                val topCenter = WorldPos(
                    x = room.bounds.minX + room.bounds.width * 0.5f,
                    y = 0.05f,
                    z = room.bounds.minY + 0.55f,
                )
                val proj = engine.cameraController.projectWorldToScreen(topCenter, w, h, cameraState)
                if (proj.screenX in -80f..(w + 80f) && proj.screenY in -40f..(h + 40f)) {
                    val isSelectedRoom = room.id == snapshot.selectedRoomId
                    val accent = Color(room.accentColorArgb)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OfficePixelArtPalette.HudSurface.copy(alpha = if (isSelectedRoom) 0.92f else 0.72f),
                        border = BorderStroke(
                            width = if (isSelectedRoom) 1.2.dp else 0.7.dp,
                            color = if (isSelectedRoom) accent else OfficePixelArtPalette.HudBorder.copy(alpha = 0.75f),
                        ),
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    x = (proj.screenX - labelHalfWidthPx).roundToInt(),
                                    y = (proj.screenY - 12f).roundToInt(),
                                )
                            }
                            .clickable { onRoomTapped(room.id) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(accent),
                            )
                            Text(
                                text = room.name,
                                color = OfficePixelArtPalette.HudTextPrimary,
                                fontSize = 9.5.sp,
                                fontWeight = if (isSelectedRoom) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Owner nameplate in Executive Office
            if (ownerAnchor != null && ownerAnchor.screenX in -60f..(w + 60f) && ownerAnchor.screenY in -40f..(h + 40f)) {
                val tagHalfPx = with(density) { 36.dp.toPx() }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.85f),
                    border = BorderStroke(0.8.dp, Color(0xFFD97706).copy(alpha = 0.8f)),
                    modifier = Modifier.offset {
                        IntOffset(
                            x = (ownerAnchor.screenX - tagHalfPx).roundToInt(),
                            y = (ownerAnchor.screenY + 8f * ownerAnchor.scale).roundToInt(),
                        )
                    },
                ) {
                    Text(
                        text = snapshot.ownerName.ifBlank { "Owner" },
                        color = Color(0xFFFDE68A),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            // Character nameplates anchored below each 2D pixel sprite
            val charHalfPx = with(density) { 42.dp.toPx() }
            projectedCharacters.forEach { pc ->
                if (pc.screenX in -60f..(w + 60f) && pc.screenY in -40f..(h + 40f)) {
                    val isSelected = pc.character.agentId == snapshot.selectedAgentId
                    val statusColor = OfficePixelArtPalette.statusColor(pc.character.status)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OfficePixelArtPalette.HudSurface.copy(alpha = if (isSelected) 0.95f else 0.82f),
                        border = BorderStroke(
                            width = if (isSelected) 1.2.dp else 0.75.dp,
                            color = if (isSelected) OfficePixelArtPalette.SelectionHighlight else statusColor.copy(alpha = 0.75f),
                        ),
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    x = (pc.screenX - charHalfPx).roundToInt(),
                                    y = (pc.screenY + 8f * pc.scale).roundToInt(),
                                )
                            }
                            .clickable { onCharacterTapped(pc.character.agentId) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(statusColor),
                            )
                            Text(
                                text = pc.character.displayName,
                                color = OfficePixelArtPalette.HudTextPrimary,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

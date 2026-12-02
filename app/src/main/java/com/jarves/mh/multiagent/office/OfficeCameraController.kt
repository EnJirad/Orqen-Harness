package com.jarves.mh.multiagent.office

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Dual-mode camera state for AI Office:
 * - ISOMETRIC_2D: Fixed 45-degree isometric camera with smooth zoom, pan, room/character focus.
 * - INTERACTIVE_3D: Orbiting 3D perspective camera while rendering 2D pixel-art billboarded sprites.
 */
data class OfficeCameraState(
    val mode: OfficeCameraMode = OfficeCameraMode.ISOMETRIC_2D,
    val yawRad: Float = FIXED_ISO_YAW_RAD,
    val pitchRad: Float = FIXED_ISO_PITCH_RAD,
    val zoom: Float = 1.0f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val focusWorld: WorldPos = WorldPos(14f, 0f, 11f),
    val followAgentId: String? = null,
) {
    fun lerpTowards(target: OfficeCameraState, alpha: Float): OfficeCameraState {
        val t = alpha.coerceIn(0f, 1f)
        return copy(
            mode = target.mode,
            yawRad = yawRad + (target.yawRad - yawRad) * t,
            pitchRad = pitchRad + (target.pitchRad - pitchRad) * t,
            zoom = zoom + (target.zoom - zoom) * t,
            panX = panX + (target.panX - panX) * t,
            panY = panY + (target.panY - panY) * t,
            focusWorld = WorldPos(
                x = focusWorld.x + (target.focusWorld.x - focusWorld.x) * t,
                y = focusWorld.y + (target.focusWorld.y - focusWorld.y) * t,
                z = focusWorld.z + (target.focusWorld.z - focusWorld.z) * t,
            ),
            followAgentId = target.followAgentId,
        )
    }

    companion object {
        const val FIXED_ISO_YAW_RAD = 0.7853982f // 45 degrees
        const val FIXED_ISO_PITCH_RAD = 0.58f    // ~33.2 degrees classic isometric elevation
        const val DEFAULT_3D_PITCH_RAD = 0.52f
        const val MIN_ZOOM = 0.45f
        const val MAX_ZOOM = 2.8f
        const val MIN_3D_PITCH_RAD = 0.24f
        const val MAX_3D_PITCH_RAD = 1.25f
        const val MAX_PAN_PX = 900f
    }
}

/**
 * Projected 2D screen point with depth key for Painter's algorithm sorting.
 */
data class ProjectedPoint(
    val screenX: Float,
    val screenY: Float,
    val depthKey: Float,
    val scale: Float,
)

/**
 * Projected character sprite ready for depth-ordered 2D pixel-art rendering & tap hit-testing.
 */
data class ProjectedCharacter(
    val character: OfficeCharacter,
    val screenX: Float,
    val screenY: Float,
    val depthKey: Float,
    val scale: Float,
    val hitRadiusPx: Float,
    val billboardPose: CharacterAnimationEngine.BillboardSpritePose,
)

/**
 * Pure Kotlin camera controller and projector for both 2D Isometric and 3D Interactive modes.
 */
class OfficeCameraController(
    initialState: OfficeCameraState = OfficeCameraState(),
) {
    var current: OfficeCameraState = initialState
        private set

    private var target: OfficeCameraState? = null

    fun setState(state: OfficeCameraState) {
        current = state
        target = null
    }

    fun isTransitioning(): Boolean = target != null

    /**
     * Switch between 2D Isometric and 3D Interactive mode smoothly while preserving
     * focus world position, zoom, followAgentId, and all simulation state.
     */
    fun switchMode(newMode: OfficeCameraMode): OfficeCameraState {
        if (current.mode == newMode && target == null) return current
        val base = target ?: current
        val next = when (newMode) {
            OfficeCameraMode.ISOMETRIC_2D -> base.copy(
                mode = OfficeCameraMode.ISOMETRIC_2D,
                yawRad = OfficeCameraState.FIXED_ISO_YAW_RAD,
                pitchRad = OfficeCameraState.FIXED_ISO_PITCH_RAD,
            )
            OfficeCameraMode.INTERACTIVE_3D -> base.copy(
                mode = OfficeCameraMode.INTERACTIVE_3D,
                yawRad = base.yawRad,
                pitchRad = base.pitchRad.coerceIn(
                    OfficeCameraState.MIN_3D_PITCH_RAD,
                    OfficeCameraState.MAX_3D_PITCH_RAD,
                ),
            )
        }
        // Immediately reflect mode flag so UI toggle updates cleanly, while angles interpolate smoothly
        current = current.copy(mode = newMode)
        target = next
        return current
    }

    /**
     * Orbit camera (active in 3D mode; ignored in fixed 2D isometric mode).
     */
    fun orbit(deltaYawRad: Float, deltaPitchRad: Float): OfficeCameraState {
        if (current.mode != OfficeCameraMode.INTERACTIVE_3D) return current
        target = null
        current = current.copy(
            yawRad = normalizeAngle(current.yawRad + deltaYawRad),
            pitchRad = (current.pitchRad + deltaPitchRad).coerceIn(
                OfficeCameraState.MIN_3D_PITCH_RAD,
                OfficeCameraState.MAX_3D_PITCH_RAD,
            ),
        )
        return current
    }

    /**
     * Pan camera across the office (works in both 2D and 3D modes; cancels agent follow).
     */
    fun pan(deltaX: Float, deltaY: Float): OfficeCameraState {
        target = null
        current = current.copy(
            panX = (current.panX + deltaX).coerceIn(-OfficeCameraState.MAX_PAN_PX, OfficeCameraState.MAX_PAN_PX),
            panY = (current.panY + deltaY).coerceIn(-OfficeCameraState.MAX_PAN_PX, OfficeCameraState.MAX_PAN_PX),
            followAgentId = null,
        )
        return current
    }

    fun zoom(scaleFactor: Float): OfficeCameraState {
        if (scaleFactor <= 0f) return current
        val nextZoom = (current.zoom * scaleFactor).coerceIn(
            OfficeCameraState.MIN_ZOOM,
            OfficeCameraState.MAX_ZOOM,
        )
        current = current.copy(zoom = nextZoom)
        target = target?.copy(zoom = nextZoom)
        return current
    }

    fun focusOnPosition(worldPos: WorldPos, zoomLevel: Float? = null, followAgentId: String? = null) {
        val base = target ?: current
        target = base.copy(
            focusWorld = worldPos,
            panX = 0f,
            panY = 0f,
            zoom = (zoomLevel ?: base.zoom).coerceIn(OfficeCameraState.MIN_ZOOM, OfficeCameraState.MAX_ZOOM),
            followAgentId = followAgentId,
        )
        current = current.copy(followAgentId = followAgentId)
    }

    fun focusOnRoom(room: OfficeRoom, zoomLevel: Float = 1.35f) {
        focusOnPosition(room.bounds.center(), zoomLevel = zoomLevel, followAgentId = null)
    }

    fun followAgent(agentId: String?, agentPos: WorldPos?) {
        if (agentId == null || agentPos == null) {
            current = current.copy(followAgentId = null)
            target = target?.copy(followAgentId = null)
            return
        }
        focusOnPosition(agentPos, zoomLevel = maxOf(current.zoom, 1.45f), followAgentId = agentId)
    }

    fun reset(officeCenter: WorldPos) {
        target = OfficeCameraState(
            mode = current.mode,
            yawRad = OfficeCameraState.FIXED_ISO_YAW_RAD,
            pitchRad = if (current.mode == OfficeCameraMode.ISOMETRIC_2D) {
                OfficeCameraState.FIXED_ISO_PITCH_RAD
            } else {
                OfficeCameraState.DEFAULT_3D_PITCH_RAD
            },
            zoom = 1.0f,
            panX = 0f,
            panY = 0f,
            focusWorld = officeCenter,
            followAgentId = null,
        )
    }

    /**
     * Advance smooth camera transitions and active character tracking.
     */
    fun tick(deltaMs: Long, followedCharacterPos: WorldPos? = null): OfficeCameraState {
        if (followedCharacterPos != null && current.followAgentId != null) {
            val base = target ?: current
            target = base.copy(focusWorld = followedCharacterPos, panX = 0f, panY = 0f)
        }
        val tgt = target ?: return current
        val alpha = ((deltaMs / 1000f) * 8.5f).coerceIn(0.08f, 0.35f)
        val next = current.lerpTowards(tgt, alpha)
        current = next

        val settled = kotlin.math.abs(next.yawRad - tgt.yawRad) < 0.002f &&
            kotlin.math.abs(next.pitchRad - tgt.pitchRad) < 0.002f &&
            kotlin.math.abs(next.zoom - tgt.zoom) < 0.002f &&
            kotlin.math.abs(next.panX - tgt.panX) < 0.5f &&
            kotlin.math.abs(next.panY - tgt.panY) < 0.5f &&
            next.focusWorld.distanceTo(tgt.focusWorld) < 0.02f

        if (settled) {
            current = tgt
            target = null
        }
        return current
    }

    /**
     * Project a 3D world coordinate onto 2D viewport pixel coordinates.
     * - In ISOMETRIC_2D: true orthographic isometric projection (uniform scale, exact depth = x + z).
     * - In INTERACTIVE_3D: perspective orbit projection around [focusWorld] with yaw/pitch rotation.
     */
    fun projectWorldToScreen(
        world: WorldPos,
        viewportWidth: Float,
        viewportHeight: Float,
        state: OfficeCameraState = current,
    ): ProjectedPoint {
        val w = viewportWidth.coerceAtLeast(1f)
        val h = viewportHeight.coerceAtLeast(1f)
        val rx = world.x - state.focusWorld.x
        val ry = world.y - state.focusWorld.y
        val rz = world.z - state.focusWorld.z

        val tileUnit = (minOf(w, h) / 20f).coerceIn(14f, 48f) * state.zoom

        if (state.mode == OfficeCameraMode.ISOMETRIC_2D) {
            // Classic 2:1 isometric projection
            val isoX = (rx - rz) * tileUnit * 0.866f
            val isoY = (rx + rz) * tileUnit * 0.45f - ry * tileUnit * 0.95f
            val sx = w * 0.5f + state.panX + isoX
            val sy = h * 0.5f + state.panY + isoY
            val depthKey = (world.x + world.z) - world.y * 0.01f
            return ProjectedPoint(
                screenX = sx,
                screenY = sy,
                depthKey = depthKey,
                scale = state.zoom,
            )
        }

        // INTERACTIVE_3D orbit camera
        val cosY = cos(state.yawRad)
        val sinY = sin(state.yawRad)
        val x1 = rx * cosY - rz * sinY
        val z1 = rx * sinY + rz * cosY

        val cosP = cos(state.pitchRad)
        val sinP = sin(state.pitchRad)
        val y2 = ry * cosP - z1 * sinP
        val z2 = ry * sinP + z1 * cosP

        val cameraDistance = 24f
        val denom = (cameraDistance - z2).coerceAtLeast(2.5f)
        val perspectiveScale = (cameraDistance / denom).coerceIn(0.45f, 2.4f)
        val sx = w * 0.5f + state.panX + x1 * tileUnit * perspectiveScale
        val sy = h * 0.5f + state.panY - y2 * tileUnit * perspectiveScale
        return ProjectedPoint(
            screenX = sx,
            screenY = sy,
            depthKey = z2, // Higher z2 is closer to camera -> Painter's algorithm draws low-to-high
            scale = state.zoom * perspectiveScale,
        )
    }

    /**
     * Project and depth-sort all characters (back-to-front Painter's algorithm) with
     * directional billboard poses so 2D sprites orient cleanly in both 2D and 3D modes.
     */
    fun projectCharacters(
        characters: List<OfficeCharacter>,
        viewportWidth: Float,
        viewportHeight: Float,
        state: OfficeCameraState = current,
    ): List<ProjectedCharacter> {
        return characters.map { character ->
            val proj = projectWorldToScreen(character.position, viewportWidth, viewportHeight, state)
            val pose = CharacterAnimationEngine.resolveBillboardPose(
                characterFacing = character.facing,
                cameraYawRad = state.yawRad,
                frameIndex = character.animationFrame,
            )
            val hitRadius = (24f * proj.scale).coerceIn(18f, 56f)
            ProjectedCharacter(
                character = character,
                screenX = proj.screenX,
                screenY = proj.screenY,
                depthKey = proj.depthKey,
                scale = proj.scale,
                hitRadiusPx = hitRadius,
                billboardPose = pose,
            )
        }.sortedBy { it.depthKey }
    }

    /**
     * Tap hit-test against depth-sorted characters (front-most character wins).
     */
    fun hitTestCharacter(
        projectedCharacters: List<ProjectedCharacter>,
        tapX: Float,
        tapY: Float,
        touchSlopPx: Float = 16f,
    ): ProjectedCharacter? {
        return projectedCharacters.asReversed().firstOrNull { pc ->
            hypot((tapX - pc.screenX).toDouble(), (tapY - pc.screenY).toDouble()) <= (pc.hitRadiusPx + touchSlopPx)
        }
    }

    private fun normalizeAngle(rad: Float): Float {
        val twoPi = (2.0 * PI).toFloat()
        var r = rad % twoPi
        if (r < 0f) r += twoPi
        return r
    }
}

package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * 2D Pixel-Art Sprite Sheet & Animation State Engine.
 *
 * Manages:
 * - Frame specifications for all 13 CharacterAnimationState values.
 * - Deterministic mapping from real ORQEN Agent Runtime state -> animation state
 *   (never contradicts actual Agent status; decorative idle animation allowed when idle).
 * - Directional sprite selection for both 2D fixed isometric and 3D billboarded cameras.
 * - Deterministic pixel-art appearance generation per Agent role/slot.
 */
object CharacterAnimationEngine {

    data class AnimationSpec(
        val state: CharacterAnimationState,
        val frameCount: Int,
        val frameDurationMs: Long,
        val loops: Boolean = true,
    )

    data class BillboardSpritePose(
        val relativeDirection: CharacterDirection,
        val spriteRow: Int,
        val flipHorizontal: Boolean,
        val frameIndex: Int,
    )

    private val specs: Map<CharacterAnimationState, AnimationSpec> = mapOf(
        CharacterAnimationState.IDLE to AnimationSpec(CharacterAnimationState.IDLE, frameCount = 4, frameDurationMs = 420L),
        CharacterAnimationState.WALKING to AnimationSpec(CharacterAnimationState.WALKING, frameCount = 6, frameDurationMs = 125L),
        CharacterAnimationState.SITTING to AnimationSpec(CharacterAnimationState.SITTING, frameCount = 2, frameDurationMs = 600L),
        CharacterAnimationState.WORKING to AnimationSpec(CharacterAnimationState.WORKING, frameCount = 4, frameDurationMs = 240L),
        CharacterAnimationState.TYPING to AnimationSpec(CharacterAnimationState.TYPING, frameCount = 4, frameDurationMs = 140L),
        CharacterAnimationState.READING to AnimationSpec(CharacterAnimationState.READING, frameCount = 4, frameDurationMs = 360L),
        CharacterAnimationState.THINKING to AnimationSpec(CharacterAnimationState.THINKING, frameCount = 4, frameDurationMs = 320L),
        CharacterAnimationState.TALKING to AnimationSpec(CharacterAnimationState.TALKING, frameCount = 4, frameDurationMs = 180L),
        CharacterAnimationState.MEETING to AnimationSpec(CharacterAnimationState.MEETING, frameCount = 4, frameDurationMs = 260L),
        CharacterAnimationState.REPORTING to AnimationSpec(CharacterAnimationState.REPORTING, frameCount = 4, frameDurationMs = 210L),
        CharacterAnimationState.WAITING to AnimationSpec(CharacterAnimationState.WAITING, frameCount = 3, frameDurationMs = 480L),
        CharacterAnimationState.CELEBRATING to AnimationSpec(CharacterAnimationState.CELEBRATING, frameCount = 6, frameDurationMs = 150L),
        CharacterAnimationState.RESTING to AnimationSpec(CharacterAnimationState.RESTING, frameCount = 2, frameDurationMs = 700L),
    )

    fun specFor(state: CharacterAnimationState): AnimationSpec =
        specs[state] ?: AnimationSpec(CharacterAnimationState.IDLE, frameCount = 4, frameDurationMs = 420L)

    /**
     * Resolve the accurate animation state strictly from real simulation & runtime signals.
     */
    fun resolveAnimationState(
        status: OfficeAgentStatus,
        activityType: ActivityType?,
        isMoving: Boolean,
        isAtDesk: Boolean,
        activeInteraction: OfficeInteraction?,
    ): CharacterAnimationState {
        if (isMoving) return CharacterAnimationState.WALKING

        if (activeInteraction != null && activeInteraction.phase == OfficeInteractionPhase.IN_CONVERSATION) {
            return when (activeInteraction.type) {
                OfficeInteractionType.MEETING -> CharacterAnimationState.MEETING
                OfficeInteractionType.EXECUTIVE_REPORT,
                OfficeInteractionType.APPROVAL_REQUEST,
                OfficeInteractionType.ERROR_NOTIFICATION -> CharacterAnimationState.REPORTING
                else -> CharacterAnimationState.TALKING
            }
        }

        return when (status) {
            OfficeAgentStatus.DISCONNECTED -> CharacterAnimationState.WAITING
            OfficeAgentStatus.PAUSED -> CharacterAnimationState.RESTING
            OfficeAgentStatus.WAITING -> CharacterAnimationState.WAITING
            OfficeAgentStatus.COMPLETED -> CharacterAnimationState.CELEBRATING
            OfficeAgentStatus.COMMUNICATING -> CharacterAnimationState.TALKING
            OfficeAgentStatus.PLANNING -> CharacterAnimationState.THINKING
            OfficeAgentStatus.REVIEWING -> CharacterAnimationState.READING
            OfficeAgentStatus.FAILED -> CharacterAnimationState.THINKING
            OfficeAgentStatus.EXECUTING -> when (activityType) {
                ActivityType.WRITING_CODE,
                ActivityType.FIXING_BUG,
                ActivityType.COMMITTING,
                ActivityType.PUSHING,
                ActivityType.MERGING -> CharacterAnimationState.TYPING
                ActivityType.READING_FILES,
                ActivityType.ANALYZING,
                ActivityType.REVIEWING -> CharacterAnimationState.READING
                ActivityType.PLANNING -> CharacterAnimationState.THINKING
                else -> if (isAtDesk) CharacterAnimationState.WORKING else CharacterAnimationState.TYPING
            }
            OfficeAgentStatus.IDLE -> if (isAtDesk) CharacterAnimationState.SITTING else CharacterAnimationState.IDLE
        }
    }

    /**
     * Advance animation frame counter for a character, respecting adaptive quality throttling.
     */
    fun advanceAnimation(
        character: OfficeCharacter,
        deltaMs: Long,
        qualityTier: OfficeQualityTier = OfficeQualityTier.HIGH,
    ): Pair<Int, Long> {
        if (deltaMs <= 0L) return character.animationFrame to character.animationElapsedMs
        if (!qualityTier.animateDecorativeIdle &&
            (character.animationState == CharacterAnimationState.IDLE ||
                character.animationState == CharacterAnimationState.SITTING ||
                character.animationState == CharacterAnimationState.RESTING)
        ) {
            return 0 to 0L
        }
        val spec = specFor(character.animationState)
        val totalElapsed = character.animationElapsedMs + deltaMs
        val stepFrames = (totalElapsed / spec.frameDurationMs).toInt()
        if (stepFrames <= 0) {
            return character.animationFrame to totalElapsed
        }
        val remainder = totalElapsed % spec.frameDurationMs
        val nextFrame = if (spec.loops) {
            (character.animationFrame + stepFrames) % spec.frameCount
        } else {
            (character.animationFrame + stepFrames).coerceAtMost(spec.frameCount - 1)
        }
        return nextFrame to remainder
    }

    /**
     * Resolve directional 2D sprite row & horizontal flip for 2D isometric or 3D orbiting cameras.
     * Characters remain 2D pixel-art sprites in BOTH 2D and 3D modes, dynamically selecting the
     * correct directional sprite relative to the camera's current yaw.
     */
    fun resolveBillboardPose(
        characterFacing: CharacterDirection,
        cameraYawRad: Float,
        frameIndex: Int,
    ): BillboardSpritePose {
        val worldAngleRad = atan2(characterFacing.dy.toDouble(), characterFacing.dx.toDouble())
        val relativeAngleRad = worldAngleRad - cameraYawRad.toDouble()
        val normalizedDeg = ((Math.toDegrees(relativeAngleRad) % 360.0) + 360.0) % 360.0
        val sector = ((normalizedDeg / 45.0).roundToInt()) % 8

        val relativeDir = when (sector) {
            0 -> CharacterDirection.EAST
            1 -> CharacterDirection.SOUTH_EAST
            2 -> CharacterDirection.SOUTH
            3 -> CharacterDirection.SOUTH_WEST
            4 -> CharacterDirection.WEST
            5 -> CharacterDirection.NORTH_WEST
            6 -> CharacterDirection.NORTH
            else -> CharacterDirection.NORTH_EAST
        }

        // Standard 4-row pixel-art sprite sheet layout (South=0, East/Side=1, North=2, Diagonal=3)
        // with horizontal flip for west-facing directions.
        val (row, flipX) = when (relativeDir) {
            CharacterDirection.SOUTH -> 0 to false
            CharacterDirection.SOUTH_EAST -> 3 to false
            CharacterDirection.EAST -> 1 to false
            CharacterDirection.NORTH_EAST -> 2 to false
            CharacterDirection.NORTH -> 2 to false
            CharacterDirection.NORTH_WEST -> 2 to true
            CharacterDirection.WEST -> 1 to true
            CharacterDirection.SOUTH_WEST -> 3 to true
        }

        return BillboardSpritePose(
            relativeDirection = relativeDir,
            spriteRow = row,
            flipHorizontal = flipX,
            frameIndex = frameIndex,
        )
    }

    /**
     * Deterministic pixel-art appearance for each real ORQEN Agent based on slot & role.
     */
    fun defaultAppearanceFor(
        agentId: String,
        slot: AgentSlot?,
        roleType: AgentRoleType,
    ): CharacterAppearance {
        val hash = agentId.hashCode().let { if (it == Int.MIN_VALUE) 0 else kotlin.math.abs(it) }
        val skinPalette = listOf(0xFFF5CBA7L, 0xFFE5B887L, 0xFFD49A6AL, 0xFFFAD7A0L)
        val hairPalette = listOf(0xFF2C1E14L, 0xFF4A2E1BL, 0xFF1F2937L, 0xFF6B3E26L)

        val (outfitPrimary, outfitSecondary, accessory) = when (slot) {
            AgentSlot.AGENT_1 -> Triple(0xFFD97706L, 0xFFFEF3C7L, "glasses")
            AgentSlot.AGENT_2 -> Triple(0xFF059669L, 0xFFD1FAE5L, "headphones")
            AgentSlot.AGENT_3 -> Triple(0xFF2563EBL, 0xFFDBEAFEL, "visor")
            AgentSlot.AGENT_4 -> Triple(0xFF7C3AEDL, 0xFFEDE9FEL, "clipboard")
            null -> when (roleType) {
                AgentRoleType.TEAM_LEADER -> Triple(0xFFD97706L, 0xFFFEF3C7L, "glasses")
                AgentRoleType.TESTER, AgentRoleType.SECURITY_ENGINEER -> Triple(0xFF7C3AEDL, 0xFFEDE9FEL, "clipboard")
                AgentRoleType.SPECIALIST, AgentRoleType.DEVOPS_ENGINEER -> Triple(0xFF0284C7L, 0xFFE0F2FEL, "visor")
                else -> Triple(0xFF059669L, 0xFFD1FAE5L, "headphones")
            }
        }

        return CharacterAppearance(
            spriteSheetKey = "pixel_agent_${roleType.name.lowercase()}",
            skinToneArgb = skinPalette[hash % skinPalette.size],
            hairColorArgb = hairPalette[(hash / 3) % hairPalette.size],
            outfitPrimaryArgb = outfitPrimary,
            outfitSecondaryArgb = outfitSecondary,
            accessoryKey = accessory,
        )
    }
}

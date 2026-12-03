package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentRoleType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Top-level AI Office Simulation Engine.
 *
 * Coordinates:
 * - [OfficeRoomManager] (modular rooms, furniture, collision grid)
 * - [AgentWorkspaceManager] (1:1 dynamic agent desk allocation)
 * - [CharacterNavigationEngine] (A* pathfinding, destination reservation, smooth movement)
 * - [CharacterAnimationEngine] (13 pixel-art animation states & directional billboarding)
 * - [OfficeCameraController] (2D fixed isometric + 3D interactive orbit camera)
 * - [AgentStateSynchronizer] (event-driven sync from real ORQEN Agent Runtime)
 * - [OfficePersistenceManager] (optional config persistence)
 *
 * Pure Kotlin, completely decoupled from Jetpack Compose UI and Agent execution runtime.
 */
class OfficeWorldEngine(
    val roomManager: OfficeRoomManager = OfficeRoomManager(),
    val workspaceManager: AgentWorkspaceManager = AgentWorkspaceManager(roomManager),
    val navigationEngine: CharacterNavigationEngine = CharacterNavigationEngine(roomManager),
    val cameraController: OfficeCameraController = OfficeCameraController(),
    val synchronizer: AgentStateSynchronizer = AgentStateSynchronizer(),
    private val persistenceManager: OfficePersistenceManager? = null,
) {
    private val charactersById = LinkedHashMap<String, OfficeCharacter>()
    private val latestActivityByAgentId = HashMap<String, ActivityType>()
    private val interactionsById = LinkedHashMap<String, OfficeInteraction>()
    private val executiveReports = ArrayList<ExecutiveReport>()
    private val recentEvents = ArrayDeque<OfficeEvent>()
    private val customAppearances = HashMap<String, CharacterAppearance>()
    private val customFurnitureIds = HashSet<String>()
    private val lastIdleActionTimeByAgent = HashMap<String, Long>()
    private val idleCycleIndexByAgent = HashMap<String, Int>()

    private var selectedAgentId: String? = null
    private var selectedRoomId: String? = null
    private var isPaused: Boolean = false
    private var isRuntimeConnected: Boolean = true
    private var ownerName: String = "Owner"
    private var ownerCharacter: OfficeCharacter = createDefaultOwnerCharacter("Owner")
    private var enableAutonomousIdleLife: Boolean = true
    private var simulationTimeMs: Long = 0L
    private var eventSeq: Long = 0L
    private var persistedConfig: OfficePersistedConfig = OfficePersistedConfig()

    private val _snapshot = MutableStateFlow(buildSnapshot())
    val snapshot: StateFlow<OfficeWorldSnapshot> = _snapshot.asStateFlow()

    init {
        restorePersistedConfig()
    }

    private fun createDefaultOwnerCharacter(name: String): OfficeCharacter {
        val coord = roomManager.executiveOwnerCoord()
        return OfficeCharacter(
            agentId = OWNER_AVATAR_ID,
            agentSlot = null,
            displayName = name.ifBlank { "Owner" },
            roleTitle = "Owner",
            roleType = AgentRoleType.TEAM_LEADER,
            appearance = CharacterAppearance(
                spriteSheetKey = "owner_executive",
                skinToneArgb = 0xFFF3C6A5L,
                hairColorArgb = 0xFF1F2937L,
                outfitPrimaryArgb = 0xFFD97706L,
                outfitSecondaryArgb = 0xFF0F172AL,
                accessoryKey = "crown_badge",
            ),
            assignedDeskId = "desk_executive_owner",
            currentRoomId = OfficeRoomManager.ROOM_EXECUTIVE,
            position = coord.toWorldCenter(),
            facing = CharacterDirection.SOUTH,
            status = OfficeAgentStatus.IDLE,
            currentTask = "",
            currentActivity = "Managing AI Team",
            taskProgress = null,
            animationState = CharacterAnimationState.SITTING,
            isRuntimeConnected = true,
            isOwnerAvatar = true,
            currentThought = "",
            autonomousActivity = AutonomousIdleActivity.NONE,
        )
    }

    fun setAutonomousIdleLifeEnabled(enabled: Boolean) {
        enableAutonomousIdleLife = enabled
    }

    fun commandOwnerToTile(destination: GridCoord): Boolean {
        val reserved = navigationEngine.reserveDestination(OWNER_AVATAR_ID, destination) ?: return false
        val path = navigationEngine.findPath(ownerCharacter.position.toGridCoord(), reserved, OWNER_AVATAR_ID)
        ownerCharacter = ownerCharacter.copy(
            currentPath = path,
            targetPosition = reserved.toWorldCenter(),
            animationState = if (path.isNotEmpty()) CharacterAnimationState.WALKING else CharacterAnimationState.IDLE,
        )
        emitSnapshot()
        return true
    }

    /**
     * Triggers a live Agent-to-Agent conversation so [initiatorAgentId] walks directly to an
     * adjacent walkable tile beside [targetAgentId]'s current location and both face each other.
     */
    fun triggerAgentConversation(
        initiatorAgentId: String,
        targetAgentId: String,
        message: String,
        type: OfficeInteractionType = OfficeInteractionType.COLLABORATION,
    ): Boolean {
        if (initiatorAgentId == targetAgentId) return false
        val initiator = charactersById[initiatorAgentId] ?: return false
        val target = charactersById[targetAgentId] ?: return false
        val targetCoord = target.position.toGridCoord()
        val standNextCoord = roomManager.findAdjacentWalkableTile(targetCoord)
            ?: workspaceManager.getWorkspaceForAgent(targetAgentId)?.approachCoord
            ?: targetCoord
        val roomId = roomManager.roomAt(standNextCoord)?.id
            ?: target.currentRoomId
            ?: OfficeRoomManager.ROOM_COLLABORATION
        val interaction = OfficeInteraction(
            id = "ix_live_${simulationTimeMs}_${initiatorAgentId}_$targetAgentId",
            type = type,
            initiatorAgentId = initiator.agentId,
            targetAgentId = target.agentId,
            roomId = roomId,
            meetingCoord = standNextCoord,
            message = message.ifBlank { "Discussing with ${target.displayName}" },
            phase = OfficeInteractionPhase.WALKING_TO_TARGET,
            createdAtMs = simulationTimeMs,
            updatedAtMs = simulationTimeMs,
        )
        startInteraction(interaction, simulationTimeMs)
        emitSnapshot()
        return true
    }

    /**
     * Restore layout/camera preferences without restoring temporary visual states as authoritative.
     */
    fun restorePersistedConfig(): OfficePersistedConfig {
        val loaded = persistenceManager?.load() ?: return persistedConfig
        persistedConfig = loaded
        selectedRoomId = loaded.lastSelectedRoomId
        customAppearances.clear()
        customAppearances.putAll(loaded.agentAppearances)

        loaded.customFurniture.forEach { f ->
            if (roomManager.addFurniture(f)) {
                customFurnitureIds.add(f.id)
            }
        }

        val initialCam = OfficeCameraState(
            mode = loaded.lastCameraMode,
            yawRad = if (loaded.lastCameraMode == OfficeCameraMode.ISOMETRIC_2D) {
                OfficeCameraState.FIXED_ISO_YAW_RAD
            } else {
                loaded.cameraYawRad
            },
            pitchRad = if (loaded.lastCameraMode == OfficeCameraMode.ISOMETRIC_2D) {
                OfficeCameraState.FIXED_ISO_PITCH_RAD
            } else {
                loaded.cameraPitchRad
            },
            zoom = loaded.cameraZoom,
            focusWorld = selectedRoomId?.let { roomManager.getRoom(it)?.bounds?.center() }
                ?: WorldPos(roomManager.gridWidth * 0.5f, 0f, roomManager.gridHeight * 0.5f),
        )
        cameraController.setState(initialCam)
        emitSnapshot()
        return loaded
    }

    fun persistCurrentConfig(currentViewMode: UniverseViewMode = persistedConfig.lastViewMode) {
        val pm = persistenceManager ?: return
        val cam = cameraController.current
        val updated = OfficePersistedConfig(
            lastViewMode = currentViewMode,
            lastCameraMode = cam.mode,
            lastSelectedRoomId = selectedRoomId,
            cameraZoom = cam.zoom,
            cameraYawRad = cam.yawRad,
            cameraPitchRad = cam.pitchRad,
            workspaceAssignments = workspaceManager.getAssignmentSnapshot(),
            preferredRoomsByAgent = workspaceManager.getPreferredRooms(),
            agentAppearances = customAppearances.toMap(),
            customFurniture = roomManager.getFurniture().filter { it.id in customFurnitureIds },
        )
        persistedConfig = updated
        pm.save(updated)
    }

    /**
     * Event-driven synchronization with the real ORQEN Agent Runtime.
     */
    fun synchronizeWithRuntime(input: OfficeRuntimeInput) {
        val wasConnected = isRuntimeConnected
        isRuntimeConnected = input.isRuntimeConnected
        if (input.ownerName.isNotBlank()) {
            ownerName = input.ownerName.trim()
            ownerCharacter = ownerCharacter.copy(displayName = ownerName)
        }

        if (wasConnected && !isRuntimeConnected) {
            recordEvent(
                type = OfficeEventType.RUNTIME_DISCONNECTED,
                timestampMs = input.nowMs,
                summary = "ORQEN Agent Runtime connection lost",
            )
        } else if (!wasConnected && isRuntimeConnected) {
            recordEvent(
                type = OfficeEventType.RUNTIME_RECONNECTED,
                timestampMs = input.nowMs,
                summary = "ORQEN Agent Runtime reconnected",
            )
        }

        // 1. Synchronize dynamic workspaces strictly 1:1 with real registered agents
        val descriptors = input.agents.map { agent ->
            RegisteredAgentDescriptor(
                agentId = agent.config.slot.id,
                agentSlot = agent.config.slot,
                displayName = agent.config.name,
                roleType = agent.config.role.type,
            )
        }
        val wsSync = workspaceManager.synchronizeAgents(
            registeredAgents = descriptors,
            persistedPreferredRooms = persistedConfig.preferredRoomsByAgent,
        )

        wsSync.releasedAgentIds.forEach { removedId ->
            charactersById.remove(removedId)
            latestActivityByAgentId.remove(removedId)
            navigationEngine.releaseReservation(removedId)
            if (selectedAgentId == removedId) selectedAgentId = null
            if (cameraController.current.followAgentId == removedId) {
                cameraController.followAgent(null, null)
            }
            recordEvent(
                type = OfficeEventType.WORKSPACE_RELEASED,
                timestampMs = input.nowMs,
                primaryAgentId = removedId,
                summary = "Released workspace for $removedId",
            )
        }

        wsSync.allocated.forEach { ws ->
            recordEvent(
                type = OfficeEventType.WORKSPACE_ALLOCATED,
                timestampMs = input.nowMs,
                primaryAgentId = ws.agentId,
                roomId = ws.roomId,
                summary = "Allocated desk ${ws.deskId} in ${ws.roomId}",
            )
        }

        // 2. Synchronize character runtime state (status, task, activity, real progress)
        val runtimeAgents = synchronizer.mapRuntimeAgents(input)
        val workspacesByAgentId = workspaceManager.getWorkspaces().associateBy { it.agentId }

        runtimeAgents.forEach { rt ->
            latestActivityByAgentId[rt.agentId] = rt.activityType
            val ws = workspacesByAgentId[rt.agentId]
            val existing = charactersById[rt.agentId]
            val roleType = input.agents.first { it.config.slot.id == rt.agentId }.config.role.type

            if (existing == null) {
                val spawnCoord = ws?.seatCoord ?: GridCoord(14, 10)
                navigationEngine.reserveDestination(rt.agentId, spawnCoord)
                val appearance = customAppearances[rt.agentId]
                    ?: CharacterAnimationEngine.defaultAppearanceFor(rt.agentId, rt.agentSlot, roleType)
                val animState = CharacterAnimationEngine.resolveAnimationState(
                    status = rt.status,
                    activityType = rt.activityType,
                    isMoving = false,
                    isAtDesk = ws != null,
                    activeInteraction = null,
                )
                charactersById[rt.agentId] = OfficeCharacter(
                    agentId = rt.agentId,
                    agentSlot = rt.agentSlot,
                    displayName = rt.displayName,
                    roleTitle = rt.roleTitle,
                    roleType = roleType,
                    appearance = appearance,
                    assignedDeskId = ws?.deskId,
                    currentRoomId = ws?.roomId ?: roomManager.roomAt(spawnCoord)?.id,
                    position = spawnCoord.toWorldCenter(),
                    facing = ws?.facing ?: CharacterDirection.NORTH,
                    status = rt.status,
                    currentTask = rt.currentTask,
                    currentActivity = rt.currentActivity,
                    taskProgress = rt.taskProgress,
                    animationState = animState,
                    isRuntimeConnected = rt.isRuntimeConnected,
                )
            } else {
                if (existing.status != rt.status) {
                    recordEvent(
                        type = OfficeEventType.AGENT_STATUS_CHANGED,
                        timestampMs = input.nowMs,
                        primaryAgentId = rt.agentId,
                        roomId = existing.currentRoomId,
                        summary = "${rt.displayName} is now ${rt.status.name}",
                    )
                }
                val activeIx = existing.activeInteractionId?.let { interactionsById[it] }
                val isMoving = existing.currentPath.isNotEmpty()
                val isAtDesk = ws != null && existing.position.toGridCoord() == ws.seatCoord
                val nextAnim = CharacterAnimationEngine.resolveAnimationState(
                    status = rt.status,
                    activityType = rt.activityType,
                    isMoving = isMoving,
                    isAtDesk = isAtDesk,
                    activeInteraction = activeIx,
                )
                val becameBusy = rt.status != OfficeAgentStatus.IDLE && existing.autonomousActivity != AutonomousIdleActivity.NONE
                charactersById[rt.agentId] = existing.copy(
                    displayName = rt.displayName,
                    roleTitle = rt.roleTitle,
                    roleType = roleType,
                    assignedDeskId = ws?.deskId,
                    status = rt.status,
                    currentTask = rt.currentTask,
                    currentActivity = rt.currentActivity,
                    taskProgress = rt.taskProgress,
                    animationState = nextAnim,
                    isRuntimeConnected = rt.isRuntimeConnected,
                    autonomousActivity = if (becameBusy) AutonomousIdleActivity.NONE else existing.autonomousActivity,
                    currentThought = if (becameBusy) "" else existing.currentThought,
                )
                if (becameBusy && ws != null && !isAtDesk && activeIx == null) {
                    commandCharacterToTile(rt.agentId, ws.seatCoord)
                }
            }
        }

        // 3. Extract and start real AI-to-AI interactions & Executive Office reports
        val extracted = synchronizer.extractNewEvents(input, workspacesByAgentId, roomManager)
        extracted.executiveReports.forEach { report ->
            executiveReports.add(0, report)
            if (executiveReports.size > MAX_EXECUTIVE_REPORTS) {
                executiveReports.removeAt(executiveReports.lastIndex)
            }
            recordEvent(
                type = OfficeEventType.EXECUTIVE_REPORT_ARRIVED,
                timestampMs = report.createdAtMs,
                primaryAgentId = report.agentId,
                roomId = OfficeRoomManager.ROOM_EXECUTIVE,
                summary = "${report.agentName}: ${report.title}",
            )
        }

        extracted.interactions.forEach { interaction ->
            startInteraction(interaction, input.nowMs)
        }

        emitSnapshot()
    }

    /**
     * Advance simulation physics, character movement, interaction phases, animation frames, and camera.
     * No-op when paused (e.g. when Android app is backgrounded).
     */
    fun tick(deltaMs: Long) {
        if (isPaused || deltaMs <= 0L) return
        simulationTimeMs += deltaMs
        val quality = computeQualityTier()

        // 1. Advance character movement and animations
        val ids = charactersById.keys.toList()
        for (agentId in ids) {
            val char = charactersById[agentId] ?: continue
            val step = navigationEngine.advanceMovement(char, deltaMs)
            val newRoomId = roomManager.roomAt(step.position)?.id ?: char.currentRoomId
            if (newRoomId != char.currentRoomId && newRoomId != null) {
                recordEvent(
                    type = OfficeEventType.AGENT_ROOM_CHANGED,
                    timestampMs = simulationTimeMs,
                    primaryAgentId = agentId,
                    roomId = newRoomId,
                    summary = "${char.displayName} entered $newRoomId",
                )
            }

            val ws = workspaceManager.getWorkspaceForAgent(agentId)
            val isAtDesk = ws != null && step.position.toGridCoord() == ws.seatCoord
            // Both sides of a live conversation must animate as talking: the initiator via
            // activeInteractionId, and the target agent via the interaction that targets it.
            val activeIx = char.activeInteractionId?.let { interactionsById[it] }
                ?: char.interactionTargetId?.let { initiatorId ->
                    interactionsById.values.firstOrNull {
                        it.initiatorAgentId == initiatorId && it.targetAgentId == agentId
                    }
                }
            val nextAnim = CharacterAnimationEngine.resolveAnimationState(
                status = char.status,
                activityType = latestActivityByAgentId[agentId],
                isMoving = step.isMoving,
                isAtDesk = isAtDesk,
                activeInteraction = activeIx,
            )
            val updatedForAnim = char.copy(
                position = step.position,
                currentPath = step.remainingPath,
                targetPosition = if (step.arrived) null else char.targetPosition,
                facing = if (!step.isMoving && isAtDesk && ws != null) ws.facing else step.facing,
                currentRoomId = newRoomId,
                animationState = nextAnim,
                animationFrame = if (nextAnim != char.animationState) 0 else char.animationFrame,
                animationElapsedMs = if (nextAnim != char.animationState) 0L else char.animationElapsedMs,
            )
            val (nextFrame, nextElapsed) = CharacterAnimationEngine.advanceAnimation(
                character = updatedForAnim,
                deltaMs = deltaMs,
                qualityTier = quality,
            )
            charactersById[agentId] = updatedForAnim.copy(
                animationFrame = nextFrame,
                animationElapsedMs = nextElapsed,
            )
        }

        // 1b. Advance Owner avatar movement and animation
        val ownerStep = navigationEngine.advanceMovement(ownerCharacter, deltaMs)
        val ownerAtExecChair = ownerStep.position.toGridCoord() == roomManager.executiveOwnerCoord()
        val ownerNextAnim = when {
            ownerStep.isMoving -> CharacterAnimationState.WALKING
            ownerAtExecChair -> CharacterAnimationState.SITTING
            else -> CharacterAnimationState.IDLE
        }
        val ownerUpdated = ownerCharacter.copy(
            position = ownerStep.position,
            currentPath = ownerStep.remainingPath,
            targetPosition = if (ownerStep.arrived) null else ownerCharacter.targetPosition,
            facing = if (!ownerStep.isMoving && ownerAtExecChair) CharacterDirection.SOUTH else ownerStep.facing,
            currentRoomId = roomManager.roomAt(ownerStep.position)?.id ?: ownerCharacter.currentRoomId,
            animationState = ownerNextAnim,
            animationFrame = if (ownerNextAnim != ownerCharacter.animationState) 0 else ownerCharacter.animationFrame,
            animationElapsedMs = if (ownerNextAnim != ownerCharacter.animationState) 0L else ownerCharacter.animationElapsedMs,
        )
        val (ownerNextFrame, ownerNextElapsed) = CharacterAnimationEngine.advanceAnimation(
            character = ownerUpdated,
            deltaMs = deltaMs,
            qualityTier = quality,
        )
        ownerCharacter = ownerUpdated.copy(
            animationFrame = ownerNextFrame,
            animationElapsedMs = ownerNextElapsed,
        )

        // 2. Advance active interactions (walking -> in conversation -> returning to desk -> completed)
        advanceInteractions()

        // 2b. Advance autonomous lively idle life (coffee, lounge, bookshelf, corridor stroll)
        if (enableAutonomousIdleLife && isRuntimeConnected && quality.animateDecorativeIdle) {
            advanceAutonomousIdleLife()
        }

        // 3. Advance camera transitions / character following
        val followedPos = cameraController.current.followAgentId?.let { id ->
            if (id == OWNER_AVATAR_ID) ownerCharacter.position else charactersById[id]?.position
        }
        cameraController.tick(deltaMs, followedPos)

        emitSnapshot()
    }

    /**
     * Command a character to walk to a specific tile (interrupts previous movement safely).
     */
    fun commandCharacterToTile(agentId: String, destination: GridCoord): Boolean {
        val char = charactersById[agentId] ?: return false
        val reserved = navigationEngine.reserveDestination(agentId, destination) ?: return false
        val path = navigationEngine.findPath(char.position.toGridCoord(), reserved, agentId)
        charactersById[agentId] = char.copy(
            currentPath = path,
            targetPosition = reserved.toWorldCenter(),
            animationState = if (path.isNotEmpty()) CharacterAnimationState.WALKING else char.animationState,
        )
        emitSnapshot()
        return true
    }

    /**
     * Reassign an existing agent to a workspace in [targetRoomId], immediately updating
     * the character's assigned desk in the emitted snapshot and routing them to the new seat.
     */
    fun reassignAgentRoom(agentId: String, targetRoomId: String): Boolean {
        val char = charactersById[agentId] ?: return false
        val descriptor = RegisteredAgentDescriptor(
            agentId = char.agentId,
            agentSlot = char.agentSlot,
            displayName = char.displayName,
            roleType = char.roleType,
        )
        val updatedWs = workspaceManager.reassignAgentToRoom(descriptor, targetRoomId) ?: return false
        char.activeInteractionId?.let { ixId ->
            interactionsById.remove(ixId)
        }
        charactersById[agentId] = char.copy(
            assignedDeskId = updatedWs.deskId,
            activeInteractionId = null,
            interactionTargetId = null,
        )
        recordEvent(
            type = OfficeEventType.WORKSPACE_ALLOCATED,
            timestampMs = simulationTimeMs,
            primaryAgentId = agentId,
            roomId = updatedWs.roomId,
            summary = "Reassigned ${char.displayName} to desk ${updatedWs.deskId} in ${updatedWs.roomId}",
        )
        return commandCharacterToTile(agentId, updatedWs.seatCoord)
    }

    /**
     * Send a character back to its assigned desk.
     */
    fun returnCharacterToDesk(agentId: String): Boolean {
        val ws = workspaceManager.getWorkspaceForAgent(agentId) ?: return false
        val char = charactersById[agentId] ?: return false
        char.activeInteractionId?.let { ixId ->
            interactionsById.remove(ixId)
        }
        charactersById[agentId] = char.copy(
            assignedDeskId = ws.deskId,
            activeInteractionId = null,
            interactionTargetId = null,
        )
        return commandCharacterToTile(agentId, ws.seatCoord)
    }

    fun selectCharacter(agentId: String?) {
        selectedAgentId = if (agentId != null && charactersById.containsKey(agentId)) agentId else null
        emitSnapshot()
    }

    fun selectRoom(roomId: String?, focusCamera: Boolean = true) {
        val room = roomId?.let { roomManager.getRoom(it) }
        selectedRoomId = room?.id
        if (room != null && focusCamera) {
            cameraController.focusOnRoom(room)
        }
        emitSnapshot()
    }

    fun focusOnCharacter(agentId: String, follow: Boolean = false) {
        val char = charactersById[agentId] ?: return
        selectedAgentId = agentId
        if (follow) {
            cameraController.followAgent(agentId, char.position)
        } else {
            cameraController.focusOnPosition(char.position, zoomLevel = maxOf(cameraController.current.zoom, 1.45f))
        }
        emitSnapshot()
    }

    fun switchCameraMode(mode: OfficeCameraMode) {
        cameraController.switchMode(mode)
        emitSnapshot()
    }

    fun acknowledgeExecutiveReport(reportId: String): Boolean {
        val idx = executiveReports.indexOfFirst { it.id == reportId }
        if (idx < 0) return false
        val report = executiveReports[idx]
        executiveReports[idx] = report.copy(isAcknowledged = true)
        recordEvent(
            type = OfficeEventType.EXECUTIVE_REPORT_ACKNOWLEDGED,
            timestampMs = simulationTimeMs,
            primaryAgentId = report.agentId,
            roomId = OfficeRoomManager.ROOM_EXECUTIVE,
            summary = "Acknowledged report: ${report.title}",
        )
        emitSnapshot()
        return true
    }

    fun pause() {
        if (!isPaused) {
            isPaused = true
            emitSnapshot()
        }
    }

    fun resume() {
        if (isPaused) {
            isPaused = false
            emitSnapshot()
        }
    }

    fun computeQualityTier(): OfficeQualityTier = when {
        isPaused -> OfficeQualityTier.LOW_POWER
        charactersById.size > 12 -> OfficeQualityTier.LOW_POWER
        charactersById.size > 6 -> OfficeQualityTier.BALANCED
        else -> OfficeQualityTier.HIGH
    }

    private fun startInteraction(interaction: OfficeInteraction, nowMs: Long) {
        val initiator = charactersById[interaction.initiatorAgentId] ?: return
        // Prefer live position adjacent to target agent so Agent A walks right up to where Agent B actually is.
        // Any decorative idle stroll the target happened to be on is cancelled first: otherwise it keeps
        // walking away while the initiator talks to it, and the conversation never settles into TALKING.
        val liveTargetChar = interaction.targetAgentId?.let { targetId ->
            clearDecorativeMovement(charactersById[targetId])
        }
        val resolvedMeetingCoord = if (liveTargetChar != null) {
            roomManager.findAdjacentWalkableTile(liveTargetChar.position.toGridCoord())
                ?: interaction.meetingCoord
        } else {
            interaction.meetingCoord
        }
        val reserved = navigationEngine.reserveDestination(initiator.agentId, resolvedMeetingCoord)
            ?: resolvedMeetingCoord
        val path = navigationEngine.findPath(initiator.position.toGridCoord(), reserved, initiator.agentId)
        val initialPhase = if (path.isEmpty()) {
            OfficeInteractionPhase.IN_CONVERSATION
        } else {
            OfficeInteractionPhase.WALKING_TO_TARGET
        }
        val stored = interaction.copy(
            meetingCoord = reserved,
            roomId = roomManager.roomAt(reserved)?.id ?: interaction.roomId,
            phase = initialPhase,
            updatedAtMs = simulationTimeMs,
        )
        interactionsById[stored.id] = stored
        charactersById[initiator.agentId] = initiator.copy(
            currentPath = path,
            targetPosition = reserved.toWorldCenter(),
            activeInteractionId = stored.id,
            interactionTargetId = stored.targetAgentId,
            autonomousActivity = AutonomousIdleActivity.NONE,
            currentThought = "",
            animationState = if (path.isNotEmpty()) {
                CharacterAnimationState.WALKING
            } else {
                CharacterAnimationEngine.resolveAnimationState(
                    status = initiator.status,
                    activityType = latestActivityByAgentId[initiator.agentId],
                    isMoving = false,
                    isAtDesk = false,
                    activeInteraction = stored,
                )
            },
        )
        recordEvent(
            type = OfficeEventType.INTERACTION_STARTED,
            timestampMs = nowMs,
            primaryAgentId = stored.initiatorAgentId,
            secondaryAgentId = stored.targetAgentId,
            roomId = stored.roomId,
            summary = stored.message,
        )
    }

    /**
     * Marks the target agent of a live conversation as engaged with [initiatorId], turns it to face
     * the initiator and animates it as talking (only while it is stationary).
     */
    private fun syncConversationTarget(ix: OfficeInteraction, initiatorId: String) {
        val targetId = ix.targetAgentId ?: return
        val initiator = charactersById[initiatorId] ?: return
        // Defensive: if the target is only walking because of decorative idle life, stop it here too.
        val target = clearDecorativeMovement(charactersById[targetId]) ?: return
        if (target.currentPath.isNotEmpty()) return
        val targetFacing = CharacterDirection.fromDelta(
            initiator.position.x - target.position.x,
            initiator.position.z - target.position.z,
        )
        val anim = CharacterAnimationEngine.resolveAnimationState(
            status = target.status,
            activityType = latestActivityByAgentId[targetId],
            isMoving = false,
            isAtDesk = false,
            activeInteraction = ix,
        )
        if (target.interactionTargetId == initiatorId && target.animationState == anim) return
        charactersById[targetId] = target.copy(
            facing = targetFacing,
            animationState = anim,
            interactionTargetId = initiatorId,
        )
    }

    /**
     * Stops a character that is walking only because of decorative autonomous idle life
     * (coffee run, lounge, bookshelf, corridor stroll).
     *
     * Runtime-driven movement is deliberately left untouched, so real work is unaffected. This is
     * what lets a conversation target stay where it is and answer instead of wandering off while
     * the initiator is talking to it.
     */
    private fun clearDecorativeMovement(character: OfficeCharacter?): OfficeCharacter? {
        if (character == null) return null
        if (character.autonomousActivity == AutonomousIdleActivity.NONE || character.currentPath.isEmpty()) {
            return character
        }
        navigationEngine.releaseReservation(character.agentId)
        val idleAnim = CharacterAnimationEngine.resolveAnimationState(
            status = character.status,
            activityType = latestActivityByAgentId[character.agentId],
            isMoving = false,
            isAtDesk = false,
            activeInteraction = null,
        )
        val stopped = character.copy(
            currentPath = emptyList(),
            targetPosition = null,
            autonomousActivity = AutonomousIdleActivity.NONE,
            currentThought = "",
            animationState = idleAnim,
            animationFrame = 0,
            animationElapsedMs = 0L,
        )
        charactersById[character.agentId] = stopped
        return stopped
    }

    /** True when [agentId] is the target of a live interaction. */
    private fun isInteractionTarget(agentId: String): Boolean =
        interactionsById.values.any { it.targetAgentId == agentId }

    private fun advanceInteractions() {
        val completedIds = mutableListOf<String>()
        val entries = interactionsById.values.toList()
        for (ix in entries) {
            val initiator = charactersById[ix.initiatorAgentId]
            if (initiator == null) {
                completedIds += ix.id
                continue
            }
            when (ix.phase) {
                OfficeInteractionPhase.WALKING_TO_TARGET -> {
                    if (initiator.currentPath.isEmpty()) {
                        val updated = ix.copy(
                            phase = OfficeInteractionPhase.IN_CONVERSATION,
                            updatedAtMs = simulationTimeMs,
                        )
                        interactionsById[ix.id] = updated
                        val anim = CharacterAnimationEngine.resolveAnimationState(
                            status = initiator.status,
                            activityType = latestActivityByAgentId[initiator.agentId],
                            isMoving = false,
                            isAtDesk = false,
                            activeInteraction = updated,
                        )
                        val targetChar = ix.targetAgentId?.let { charactersById[it] }
                        val initiatorFacing = if (targetChar != null) {
                            CharacterDirection.fromDelta(
                                targetChar.position.x - initiator.position.x,
                                targetChar.position.z - initiator.position.z,
                            )
                        } else {
                            CharacterDirection.NORTH
                        }
                        charactersById[initiator.agentId] = initiator.copy(
                            facing = initiatorFacing,
                            animationState = anim,
                        )
                        // Turn target agent to face initiator and animate talking together
                        syncConversationTarget(updated, initiator.agentId)
                    }
                }
                OfficeInteractionPhase.IN_CONVERSATION -> {
                    // Idempotent: also covers interactions that start directly in IN_CONVERSATION
                    // (empty path), which never pass through the WALKING_TO_TARGET transition.
                    syncConversationTarget(ix, initiator.agentId)
                    if (simulationTimeMs - ix.updatedAtMs >= CONVERSATION_DURATION_MS) {
                        val ws = workspaceManager.getWorkspaceForAgent(initiator.agentId)
                        if (ws != null) {
                            val reserved = navigationEngine.reserveDestination(initiator.agentId, ws.seatCoord)
                                ?: ws.seatCoord
                            val path = navigationEngine.findPath(initiator.position.toGridCoord(), reserved, initiator.agentId)
                            interactionsById[ix.id] = ix.copy(
                                phase = OfficeInteractionPhase.RETURNING_TO_DESK,
                                updatedAtMs = simulationTimeMs,
                            )
                            charactersById[initiator.agentId] = initiator.copy(
                                currentPath = path,
                                targetPosition = reserved.toWorldCenter(),
                                animationState = if (path.isNotEmpty()) CharacterAnimationState.WALKING else initiator.animationState,
                            )
                        } else {
                            completedIds += ix.id
                        }
                    }
                }
                OfficeInteractionPhase.RETURNING_TO_DESK -> {
                    if (initiator.currentPath.isEmpty()) {
                        completedIds += ix.id
                    }
                }
                OfficeInteractionPhase.COMPLETED -> {
                    completedIds += ix.id
                }
            }
        }

        completedIds.forEach { ixId ->
            val finished = interactionsById.remove(ixId) ?: return@forEach
            val initiator = charactersById[finished.initiatorAgentId]
            if (initiator != null && initiator.activeInteractionId == ixId) {
                val ws = workspaceManager.getWorkspaceForAgent(initiator.agentId)
                val isAtDesk = ws != null && initiator.position.toGridCoord() == ws.seatCoord
                val nextAnim = CharacterAnimationEngine.resolveAnimationState(
                    status = initiator.status,
                    activityType = latestActivityByAgentId[initiator.agentId],
                    isMoving = initiator.currentPath.isNotEmpty(),
                    isAtDesk = isAtDesk,
                    activeInteraction = null,
                )
                charactersById[initiator.agentId] = initiator.copy(
                    activeInteractionId = null,
                    interactionTargetId = null,
                    animationState = nextAnim,
                )
            }
            val finishedTarget = finished.targetAgentId?.let { charactersById[it] }
            if (finishedTarget != null && finishedTarget.interactionTargetId == finished.initiatorAgentId) {
                val targetWs = workspaceManager.getWorkspaceForAgent(finishedTarget.agentId)
                val targetAtDesk = targetWs != null && finishedTarget.position.toGridCoord() == targetWs.seatCoord
                val targetAnim = CharacterAnimationEngine.resolveAnimationState(
                    status = finishedTarget.status,
                    activityType = latestActivityByAgentId[finishedTarget.agentId],
                    isMoving = finishedTarget.currentPath.isNotEmpty(),
                    isAtDesk = targetAtDesk,
                    activeInteraction = null,
                )
                charactersById[finishedTarget.agentId] = finishedTarget.copy(
                    interactionTargetId = null,
                    animationState = targetAnim,
                )
            }
            recordEvent(
                type = OfficeEventType.INTERACTION_COMPLETED,
                timestampMs = simulationTimeMs,
                primaryAgentId = finished.initiatorAgentId,
                secondaryAgentId = finished.targetAgentId,
                roomId = finished.roomId,
                summary = "Completed: ${finished.message}",
            )
        }
    }

    private fun recordEvent(
        type: OfficeEventType,
        timestampMs: Long,
        primaryAgentId: String? = null,
        secondaryAgentId: String? = null,
        roomId: String? = null,
        summary: String,
    ) {
        eventSeq += 1
        recentEvents.addFirst(
            OfficeEvent(
                id = "evt_$eventSeq",
                timestampMs = timestampMs,
                type = type,
                primaryAgentId = primaryAgentId,
                secondaryAgentId = secondaryAgentId,
                roomId = roomId,
                summary = summary,
            ),
        )
        while (recentEvents.size > MAX_RECENT_EVENTS) {
            recentEvents.removeLast()
        }
    }

    private fun emitSnapshot() {
        _snapshot.value = buildSnapshot()
    }

    private fun advanceAutonomousIdleLife() {
        val spots = roomManager.idleActivitySpots()
        if (spots.isEmpty()) return
        val ids = charactersById.keys.toList()
        for (agentId in ids) {
            val char = charactersById[agentId] ?: continue
            if (char.status != OfficeAgentStatus.IDLE ||
                !char.isRuntimeConnected ||
                char.activeInteractionId != null ||
                // A conversation target must hold its ground and talk instead of drifting off to a
                // coffee spot mid-exchange. Targets carry no activeInteractionId of their own, so
                // they need this separate guard.
                isInteractionTarget(agentId) ||
                char.currentPath.isNotEmpty()
            ) {
                continue
            }
            val lastActionAt = lastIdleActionTimeByAgent.getOrPut(agentId) { simulationTimeMs }
            if (simulationTimeMs - lastActionAt < IDLE_WANDER_INTERVAL_MS) continue

            val cycle = idleCycleIndexByAgent.getOrDefault(agentId, 0)
            idleCycleIndexByAgent[agentId] = cycle + 1
            lastIdleActionTimeByAgent[agentId] = simulationTimeMs

            // Every 3rd cycle, return to desk briefly to think/rest; otherwise visit a lively office spot
            val ws = workspaceManager.getWorkspaceForAgent(agentId)
            val (nextActivity, targetCoord) = if (cycle % 3 == 2 && ws != null) {
                AutonomousIdleActivity.THINKING_AT_DESK to ws.seatCoord
            } else {
                val seed = (kotlin.math.abs(agentId.hashCode()) + cycle) % spots.size
                spots[seed]
            }
            val reserved = navigationEngine.reserveDestination(agentId, targetCoord) ?: continue
            val path = navigationEngine.findPath(char.position.toGridCoord(), reserved, agentId)
            val arrivalAnim = when (nextActivity) {
                AutonomousIdleActivity.LOUNGING,
                AutonomousIdleActivity.GETTING_COFFEE -> CharacterAnimationState.RESTING
                AutonomousIdleActivity.BROWSING_BOOKS -> CharacterAnimationState.READING
                AutonomousIdleActivity.VISITING_WHITEBOARD,
                AutonomousIdleActivity.THINKING_AT_DESK -> CharacterAnimationState.THINKING
                else -> CharacterAnimationState.IDLE
            }
            charactersById[agentId] = char.copy(
                currentPath = path,
                targetPosition = if (path.isNotEmpty()) reserved.toWorldCenter() else null,
                animationState = if (path.isNotEmpty()) CharacterAnimationState.WALKING else arrivalAnim,
                autonomousActivity = nextActivity,
                currentThought = nextActivity.defaultThought,
            )
        }
    }

    private fun buildSnapshot(): OfficeWorldSnapshot = OfficeWorldSnapshot(
        gridWidth = roomManager.gridWidth,
        gridHeight = roomManager.gridHeight,
        rooms = roomManager.getRooms(),
        furniture = roomManager.getFurniture(),
        workspaces = workspaceManager.getWorkspaces(),
        characters = charactersById.values.toList(),
        activeInteractions = interactionsById.values.toList(),
        executiveReports = executiveReports.toList(),
        recentEvents = recentEvents.toList(),
        camera = cameraController.current,
        selectedAgentId = selectedAgentId,
        selectedRoomId = selectedRoomId,
        qualityTier = computeQualityTier(),
        isPaused = isPaused,
        isRuntimeConnected = isRuntimeConnected,
        ownerName = ownerName,
        simulationTimeMs = simulationTimeMs,
        ownerCharacter = ownerCharacter,
    )

    companion object {
        const val OWNER_AVATAR_ID = "owner_avatar"
        const val CONVERSATION_DURATION_MS = 3500L
        const val IDLE_WANDER_INTERVAL_MS = 6000L
        const val MAX_RECENT_EVENTS = 60
        const val MAX_EXECUTIVE_REPORTS = 40
    }
}

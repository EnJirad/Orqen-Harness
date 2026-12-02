package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.model.ActivityType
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

    private var selectedAgentId: String? = null
    private var selectedRoomId: String? = null
    private var isPaused: Boolean = false
    private var isRuntimeConnected: Boolean = true
    private var ownerName: String = "Owner"
    private var simulationTimeMs: Long = 0L
    private var eventSeq: Long = 0L
    private var persistedConfig: OfficePersistedConfig = OfficePersistedConfig()

    private val _snapshot = MutableStateFlow(buildSnapshot())
    val snapshot: StateFlow<OfficeWorldSnapshot> = _snapshot.asStateFlow()

    init {
        restorePersistedConfig()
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
                )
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
            val activeIx = char.activeInteractionId?.let { interactionsById[it] }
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

        // 2. Advance active interactions (walking -> in conversation -> returning to desk -> completed)
        advanceInteractions()

        // 3. Advance camera transitions / character following
        val followedPos = cameraController.current.followAgentId?.let { charactersById[it]?.position }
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
        val reserved = navigationEngine.reserveDestination(initiator.agentId, interaction.meetingCoord)
            ?: interaction.meetingCoord
        val path = navigationEngine.findPath(initiator.position.toGridCoord(), reserved, initiator.agentId)
        val initialPhase = if (path.isEmpty()) {
            OfficeInteractionPhase.IN_CONVERSATION
        } else {
            OfficeInteractionPhase.WALKING_TO_TARGET
        }
        val stored = interaction.copy(
            meetingCoord = reserved,
            phase = initialPhase,
            updatedAtMs = simulationTimeMs,
        )
        interactionsById[stored.id] = stored
        charactersById[initiator.agentId] = initiator.copy(
            currentPath = path,
            targetPosition = reserved.toWorldCenter(),
            activeInteractionId = stored.id,
            interactionTargetId = stored.targetAgentId,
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
                        charactersById[initiator.agentId] = initiator.copy(animationState = anim)
                    }
                }
                OfficeInteractionPhase.IN_CONVERSATION -> {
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
    )

    companion object {
        const val CONVERSATION_DURATION_MS = 3500L
        const val MAX_RECENT_EVENTS = 60
        const val MAX_EXECUTIVE_REPORTS = 40
    }
}

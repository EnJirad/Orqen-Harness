package com.jarves.mh.multiagent.ui.office

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.PrioritizedCollaborationEvent
import com.jarves.mh.multiagent.office.OfficeCameraMode
import com.jarves.mh.multiagent.office.OfficePersistenceManager
import com.jarves.mh.multiagent.office.OfficeRuntimeInput
import com.jarves.mh.multiagent.office.OfficeWorldEngine
import com.jarves.mh.multiagent.office.RegisteredAgentDescriptor
import com.jarves.mh.multiagent.office.UniverseViewMode
import com.jarves.mh.multiagent.office.WorldPos
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.SupervisorUiSnapshot
import com.jarves.mh.multiagent.tasks.TeamTask
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Living Isometric Pixel-Art AI Office Screen.
 *
 * Driven strictly by real ORQEN Agent Runtime data ([agents], [tasks], [activeSnapshot],
 * [collaborationEvents], [activeChatTargetSlots]) via [OfficeWorldEngine].
 */
@Composable
fun AiOfficeScreen(
    workspaceDir: File,
    agents: List<AgentState>,
    tasks: List<TeamTask>,
    activeSnapshot: SupervisorUiSnapshot?,
    collaborationEvents: List<PrioritizedCollaborationEvent>,
    isTeamRunning: Boolean,
    ownerName: String,
    activeChatTargetSlots: Set<AgentSlot>,
    onOpenChat: () -> Unit,
    onOpenAgentConfig: (AgentSlot) -> Unit,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    val engine = remember(workspaceDir.absolutePath) {
        val persistence = OfficePersistenceManager(File(workspaceDir, ".orqen/ai_office_config.json"))
        OfficeWorldEngine(persistenceManager = persistence)
    }

    val snapshot by engine.snapshot.collectAsState()
    var cameraRenderTick by remember { mutableIntStateOf(0) }
    var showReportsDialog by remember { mutableStateOf(false) }
    var showTaskDialogForAgentId by remember { mutableStateOf<String?>(null) }

    // Lifecycle-aware simulation pause/resume & config persistence off the Main thread
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, engine) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> engine.resume()
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    engine.pause()
                    coroutineScope.launch(Dispatchers.IO) {
                        engine.persistCurrentConfig(UniverseViewMode.OFFICE)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                engine.persistCurrentConfig(UniverseViewMode.OFFICE)
            }
        }
    }

    // Event-driven synchronization with real ORQEN Agent Runtime state
    LaunchedEffect(
        engine,
        agents,
        tasks,
        activeSnapshot,
        collaborationEvents,
        activeChatTargetSlots,
        isTeamRunning,
        ownerName,
    ) {
        val allUnavailable = activeSnapshot != null &&
            agents.isNotEmpty() &&
            activeSnapshot.agentHealth.isNotEmpty() &&
            activeSnapshot.agentHealth.values.all { it.healthState == AgentHealthState.UNAVAILABLE }

        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(
                agents = agents,
                tasks = tasks,
                activeSnapshot = activeSnapshot,
                collaborationEvents = collaborationEvents,
                activeChatTargetSlots = activeChatTargetSlots,
                isTeamRunning = isTeamRunning,
                isRuntimeConnected = !allUnavailable,
                ownerName = ownerName,
                nowMs = System.currentTimeMillis(),
            ),
        )
    }

    // Adaptive frame ticker (throttles down for larger teams, pauses cleanly when backgrounded)
    LaunchedEffect(engine, snapshot.isPaused, snapshot.qualityTier) {
        while (!snapshot.isPaused) {
            val intervalMs = snapshot.qualityTier.targetFrameIntervalMs
            delay(intervalMs)
            engine.tick(intervalMs)
        }
    }

    val persistConfigAsync: () -> Unit = remember(engine, coroutineScope) {
        {
            coroutineScope.launch(Dispatchers.IO) {
                engine.persistCurrentConfig(UniverseViewMode.OFFICE)
            }
        }
    }

    val selectedCharacter = remember(snapshot.selectedAgentId, snapshot.characters) {
        snapshot.selectedAgentId?.let { id ->
            snapshot.characters.firstOrNull { it.agentId == id }
        }
    }

    val followedAgentName = remember(snapshot.camera.followAgentId, snapshot.characters) {
        snapshot.camera.followAgentId?.let { id ->
            snapshot.characters.firstOrNull { it.agentId == id }?.displayName
        }
    }

    val unacknowledgedReports = remember(snapshot.executiveReports) {
        snapshot.executiveReports.count { !it.isAcknowledged }
    }

    val taskDialogCharacter = remember(showTaskDialogForAgentId, snapshot.characters) {
        showTaskDialogForAgentId?.let { id ->
            snapshot.characters.firstOrNull { it.agentId == id }
        }
    }

    if (showReportsDialog) {
        OfficeExecutiveReportsDialog(
            reports = snapshot.executiveReports,
            onAcknowledge = { reportId -> engine.acknowledgeExecutiveReport(reportId) },
            onFocusAgent = { agentId ->
                engine.focusOnCharacter(agentId, follow = false)
                cameraRenderTick += 1
            },
            onOpenChat = onOpenChat,
            onDismiss = { showReportsDialog = false },
        )
    }

    taskDialogCharacter?.let { char ->
        OfficeTaskDetailsDialog(
            character = char,
            tasks = tasks,
            activeSnapshot = activeSnapshot,
            onDismiss = { showTaskDialogForAgentId = null },
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        AiOfficeCanvas(
            snapshot = snapshot,
            engine = engine,
            cameraRenderTick = cameraRenderTick,
            onCameraGestureMutated = { cameraRenderTick += 1 },
            onCharacterTapped = { agentId ->
                engine.selectCharacter(agentId)
                engine.focusOnCharacter(agentId, follow = false)
                cameraRenderTick += 1
            },
            onRoomTapped = { roomId ->
                engine.selectCharacter(null)
                engine.selectRoom(roomId, focusCamera = true)
                cameraRenderTick += 1
                persistConfigAsync()
            },
            onBackgroundTapped = {
                engine.selectCharacter(null)
            },
        )

        // Top HUD controls (2D/3D switcher, zoom/reset, reports, follow indicator)
        OfficeTopControlBar(
            snapshot = snapshot,
            cameraMode = snapshot.camera.mode,
            unacknowledgedReportCount = unacknowledgedReports,
            followedAgentName = followedAgentName,
            onSwitchCameraMode = { mode: OfficeCameraMode ->
                engine.switchCameraMode(mode)
                cameraRenderTick += 1
                persistConfigAsync()
            },
            onZoomIn = {
                engine.cameraController.zoom(1.18f)
                cameraRenderTick += 1
            },
            onZoomOut = {
                engine.cameraController.zoom(0.84f)
                cameraRenderTick += 1
            },
            onResetCamera = {
                engine.selectCharacter(null)
                engine.cameraController.reset(
                    WorldPos(
                        x = snapshot.gridWidth * 0.5f,
                        y = 0f,
                        z = snapshot.gridHeight * 0.5f,
                    ),
                )
                cameraRenderTick += 1
                persistConfigAsync()
            },
            onOpenReports = { showReportsDialog = true },
            onStopFollowing = {
                engine.cameraController.followAgent(null, null)
                cameraRenderTick += 1
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Bottom overlays: Room navigator, empty-agents helper, and selected Agent Detail Sheet
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            if (snapshot.characters.isEmpty()) {
                OfficeEmptyAgentsOverlay()
            }

            AnimatedOfficeAgentDetailContainer(visible = selectedCharacter != null) {
                selectedCharacter?.let { char ->
                    val activeIx = remember(char.activeInteractionId, snapshot.activeInteractions) {
                        char.activeInteractionId?.let { id ->
                            snapshot.activeInteractions.firstOrNull { it.id == id }
                        }
                    }
                    val agentEvents = remember(char.agentId, snapshot.recentEvents) {
                        snapshot.recentEvents.filter {
                            it.primaryAgentId == char.agentId || it.secondaryAgentId == char.agentId
                        }
                    }
                    val isFollowing = snapshot.camera.followAgentId == char.agentId

                    OfficeAgentDetailPanel(
                        character = char,
                        rooms = snapshot.rooms,
                        activeInteraction = activeIx,
                        recentEvents = agentEvents,
                        isFollowing = isFollowing,
                        onClose = { engine.selectCharacter(null) },
                        onOpenChat = onOpenChat,
                        onOpenTaskDetails = { showTaskDialogForAgentId = char.agentId },
                        onOpenProfile = onOpenAgentConfig,
                        onFocusCamera = {
                            engine.focusOnCharacter(char.agentId, follow = false)
                            cameraRenderTick += 1
                        },
                        onToggleFollow = {
                            if (isFollowing) {
                                engine.cameraController.followAgent(null, null)
                            } else {
                                engine.focusOnCharacter(char.agentId, follow = true)
                            }
                            cameraRenderTick += 1
                        },
                        onReturnToDesk = {
                            engine.returnCharacterToDesk(char.agentId)
                            cameraRenderTick += 1
                        },
                        onAssignRoom = { targetRoomId ->
                            val descriptor = RegisteredAgentDescriptor(
                                agentId = char.agentId,
                                agentSlot = char.agentSlot,
                                displayName = char.displayName,
                                roleType = char.roleType,
                            )
                            val updatedWs = engine.workspaceManager.reassignAgentToRoom(descriptor, targetRoomId)
                            if (updatedWs != null) {
                                engine.returnCharacterToDesk(char.agentId)
                                engine.selectRoom(targetRoomId, focusCamera = true)
                                cameraRenderTick += 1
                                persistConfigAsync()
                            }
                        },
                    )
                }
            }

            if (selectedCharacter == null) {
                OfficeRoomNavigatorBar(
                    rooms = snapshot.rooms,
                    characters = snapshot.characters,
                    selectedRoomId = snapshot.selectedRoomId,
                    onSelectRoom = { roomId ->
                        engine.selectRoom(roomId, focusCamera = true)
                        cameraRenderTick += 1
                        persistConfigAsync()
                    },
                )
            }
        }
    }
}

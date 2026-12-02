package com.jarves.mh.multiagent.office

import com.jarves.mh.multiagent.events.TeamEventType
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.PrioritizedCollaborationEvent
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.SupervisorUiSnapshot
import com.jarves.mh.multiagent.tasks.TaskStatus
import com.jarves.mh.multiagent.tasks.TeamTask

/**
 * Snapshot of REAL ORQEN Agent Runtime state fed into the AI Office simulation.
 */
data class OfficeRuntimeInput(
    val agents: List<AgentState>,
    val tasks: List<TeamTask> = emptyList(),
    val activeSnapshot: SupervisorUiSnapshot? = null,
    val collaborationEvents: List<PrioritizedCollaborationEvent> = emptyList(),
    val activeChatTargetSlots: Set<AgentSlot> = emptySet(),
    val isTeamRunning: Boolean = false,
    val isRuntimeConnected: Boolean = true,
    val ownerName: String = "",
    val nowMs: Long = System.currentTimeMillis(),
)

/**
 * Synchronized per-agent runtime facts (zero fabricated data).
 */
data class SynchronizedAgentRuntime(
    val agentId: String,
    val agentSlot: AgentSlot,
    val displayName: String,
    val roleTitle: String,
    val status: OfficeAgentStatus,
    val activityType: ActivityType,
    val currentTask: String,
    val currentActivity: String,
    val taskProgress: Float?, // Strictly null when no real progress data exists
    val isRuntimeConnected: Boolean,
)

/**
 * Real ORQEN Agent Runtime Synchronizer & Interaction/Executive Report Translator.
 *
 * Strictly enforces:
 * - Zero fake agents (only registered agents from [OfficeRuntimeInput.agents]).
 * - Zero fabricated task progress (only derived from real SupervisorUiSnapshot steps or real TeamTasks).
 * - Zero fabricated AI-to-AI conversations (only from real [PrioritizedCollaborationEvent]s).
 * - Explicit [OfficeAgentStatus.DISCONNECTED] when runtime data is unavailable.
 */
class AgentStateSynchronizer {

    private val seenEventKeys = LinkedHashSet<String>()
    private val maxTrackedEvents = 256

    /**
     * Map real ORQEN [AgentState] + [TeamTask] + [SupervisorUiSnapshot] into clean office runtime states.
     */
    fun mapRuntimeAgents(input: OfficeRuntimeInput): List<SynchronizedAgentRuntime> {
        return input.agents.map { agent ->
            val slot = agent.config.slot
            val agentId = slot.id
            val health = input.activeSnapshot?.agentHealth?.get(agentId)?.healthState
            val isChattingWithOwner = slot in input.activeChatTargetSlots

            val assignedTasks = input.tasks.filter { it.assignedSlot == slot }
            val activeTask = assignedTasks.firstOrNull {
                it.status == TaskStatus.IN_PROGRESS ||
                    it.status == TaskStatus.TESTING ||
                    it.status == TaskStatus.WAITING_FOR_REVIEW
            } ?: assignedTasks.firstOrNull { it.status == TaskStatus.READY }

            val status = resolveStatus(
                agent = agent,
                health = health,
                isChattingWithOwner = isChattingWithOwner,
                isRuntimeConnected = input.isRuntimeConnected,
            )

            val taskTitle = agent.activityState.currentTask.trim()
                .ifBlank { activeTask?.title.orEmpty() }
                .ifBlank {
                    if (input.activeSnapshot?.activeAgentId == agentId) {
                        input.activeSnapshot.activeStepTitle.orEmpty()
                    } else {
                        ""
                    }
                }

            val activityLabel = if (!input.isRuntimeConnected) {
                "Runtime Disconnected"
            } else {
                agent.activityState.lastAction.trim().ifBlank { agent.activityState.activity.name }
            }

            val realProgress = computeRealTaskProgress(
                agentId = agentId,
                assignedTasks = assignedTasks,
                snapshot = input.activeSnapshot,
            )

            SynchronizedAgentRuntime(
                agentId = agentId,
                agentSlot = slot,
                displayName = agent.config.name,
                roleTitle = agent.config.role.title,
                status = status,
                activityType = agent.activityState.activity,
                currentTask = taskTitle,
                currentActivity = activityLabel,
                taskProgress = realProgress,
                isRuntimeConnected = input.isRuntimeConnected,
            )
        }
    }

    /**
     * Extract NEW real Agent-to-Agent interactions and Executive Office reports from actual
     * ORQEN [PrioritizedCollaborationEvent]s. Deduplicates previously processed events.
     */
    fun extractNewEvents(
        input: OfficeRuntimeInput,
        workspacesByAgentId: Map<String, AgentWorkspace>,
        roomManager: OfficeRoomManager,
    ): ExtractedRuntimeInteractions {
        if (!input.isRuntimeConnected) {
            return ExtractedRuntimeInteractions(emptyList(), emptyList())
        }

        val newInteractions = mutableListOf<OfficeInteraction>()
        val newReports = mutableListOf<ExecutiveReport>()
        val agentsById = input.agents.associateBy { it.config.slot.id }

        input.collaborationEvents
            .filter { (input.nowMs - it.event.timestamp) <= RECENT_INTERACTION_WINDOW_MS }
            .forEach { prioritized ->
                val ev = prioritized.event
                val key = "${ev.type.name}|${ev.senderSlot?.id}|${ev.targetSlot?.id}|${ev.taskId}|${ev.timestamp}"
                if (!seenEventKeys.add(key)) return@forEach
                trimSeenEventKeys()

                val senderId = ev.senderSlot?.id ?: return@forEach
                val senderAgent = agentsById[senderId] ?: return@forEach
                val targetId = ev.targetSlot?.id

                // 1. Agent-to-Agent real interaction when both sender and target are distinct real agents
                if (targetId != null && targetId != senderId && agentsById.containsKey(targetId)) {
                    val targetWorkspace = workspacesByAgentId[targetId]
                    val interactionType = when (ev.type) {
                        TeamEventType.REVIEW_REQUESTED -> OfficeInteractionType.CODE_REVIEW
                        TeamEventType.BUG_FOUND,
                        TeamEventType.TASK_BLOCKED -> OfficeInteractionType.ASSISTANCE_REQUEST
                        TeamEventType.TASK_ASSIGNED -> OfficeInteractionType.ARCHITECTURE_DISCUSSION
                        else -> OfficeInteractionType.COLLABORATION
                    }
                    val meetingCoord = targetWorkspace?.approachCoord
                        ?: roomManager.meetingRoomSlots().firstOrNull()
                        ?: GridCoord(14, 10)
                    val roomId = targetWorkspace?.roomId ?: OfficeRoomManager.ROOM_MEETING

                    newInteractions += OfficeInteraction(
                        id = "ix_${ev.timestamp}_${senderId}_$targetId",
                        type = interactionType,
                        initiatorAgentId = senderId,
                        targetAgentId = targetId,
                        roomId = roomId,
                        meetingCoord = meetingCoord,
                        message = ev.message.ifBlank { ev.type.name },
                        phase = OfficeInteractionPhase.WALKING_TO_TARGET,
                        createdAtMs = ev.timestamp,
                        updatedAtMs = input.nowMs,
                    )
                }

                // 2. Executive Office report when an important milestone/error/approval occurs
                val reportType = when (ev.type) {
                    TeamEventType.TASK_COMPLETED -> ExecutiveReportType.TASK_COMPLETION
                    TeamEventType.PART_APPROVED -> ExecutiveReportType.APPROVAL_REQUEST
                    TeamEventType.BUG_FOUND,
                    TeamEventType.TASK_BLOCKED -> ExecutiveReportType.ERROR_NOTIFICATION
                    else -> null
                }
                if (reportType != null) {
                    val visitorCoord = roomManager.executiveVisitorCoord()
                    newReports += ExecutiveReport(
                        id = "rep_${ev.timestamp}_$senderId",
                        agentId = senderId,
                        agentName = senderAgent.config.name,
                        type = reportType,
                        title = ev.type.name.replace('_', ' '),
                        summary = ev.message.ifBlank { "${senderAgent.config.name}: ${ev.type.name}" },
                        taskId = ev.taskId,
                        createdAtMs = ev.timestamp,
                        isAcknowledged = false,
                    )
                    // Also trigger a visit to the Executive Office if not already interacting with another agent
                    if (targetId == null || targetId == senderId) {
                        newInteractions += OfficeInteraction(
                            id = "ix_exec_${ev.timestamp}_$senderId",
                            type = when (reportType) {
                                ExecutiveReportType.ERROR_NOTIFICATION -> OfficeInteractionType.ERROR_NOTIFICATION
                                ExecutiveReportType.APPROVAL_REQUEST -> OfficeInteractionType.APPROVAL_REQUEST
                                else -> OfficeInteractionType.EXECUTIVE_REPORT
                            },
                            initiatorAgentId = senderId,
                            targetAgentId = null,
                            roomId = OfficeRoomManager.ROOM_EXECUTIVE,
                            meetingCoord = visitorCoord,
                            message = ev.message.ifBlank { reportType.name },
                            phase = OfficeInteractionPhase.WALKING_TO_TARGET,
                            createdAtMs = ev.timestamp,
                            updatedAtMs = input.nowMs,
                        )
                    }
                }
            }

        return ExtractedRuntimeInteractions(
            interactions = newInteractions,
            executiveReports = newReports,
        )
    }

    fun clearSeenEvents() {
        seenEventKeys.clear()
    }

    private fun resolveStatus(
        agent: AgentState,
        health: AgentHealthState?,
        isChattingWithOwner: Boolean,
        isRuntimeConnected: Boolean,
    ): OfficeAgentStatus {
        if (!isRuntimeConnected) return OfficeAgentStatus.DISCONNECTED
        if (agent.isPaused || !agent.config.isEnabled) return OfficeAgentStatus.PAUSED
        if (agent.activityState.activity == ActivityType.ERROR ||
            agent.lifecycleState == AgentLifecycleState.ERROR ||
            health in setOf(AgentHealthState.PROVIDER_ERROR, AgentHealthState.TIMEOUT, AgentHealthState.UNAVAILABLE)
        ) {
            return OfficeAgentStatus.FAILED
        }
        if (isChattingWithOwner) return OfficeAgentStatus.COMMUNICATING
        if (agent.lifecycleState == AgentLifecycleState.BLOCKED) return OfficeAgentStatus.WAITING

        if (agent.isWorking || health == AgentHealthState.BUSY) {
            return when (agent.activityState.activity) {
                ActivityType.PLANNING, ActivityType.ANALYZING -> OfficeAgentStatus.PLANNING
                ActivityType.REVIEWING, ActivityType.TESTING -> OfficeAgentStatus.REVIEWING
                ActivityType.WAITING -> OfficeAgentStatus.WAITING
                ActivityType.PAUSED -> OfficeAgentStatus.PAUSED
                else -> OfficeAgentStatus.EXECUTING
            }
        }

        return when (agent.lifecycleState) {
            AgentLifecycleState.PLANNING, AgentLifecycleState.ANALYZING -> OfficeAgentStatus.PLANNING
            AgentLifecycleState.EXECUTING, AgentLifecycleState.COMMITTING -> OfficeAgentStatus.EXECUTING
            AgentLifecycleState.TESTING, AgentLifecycleState.WAITING_FOR_REVIEW -> OfficeAgentStatus.REVIEWING
            AgentLifecycleState.TERMINATED -> OfficeAgentStatus.COMPLETED
            else -> when (agent.activityState.activity) {
                ActivityType.COMPLETED -> OfficeAgentStatus.COMPLETED
                ActivityType.PAUSED -> OfficeAgentStatus.PAUSED
                else -> OfficeAgentStatus.IDLE
            }
        }
    }

    private fun computeRealTaskProgress(
        agentId: String,
        assignedTasks: List<TeamTask>,
        snapshot: SupervisorUiSnapshot?,
    ): Float? {
        // 1. Prefer real Supervisor step ratio when this agent is actively driving the current task
        if (snapshot != null && snapshot.totalSteps > 0 && snapshot.activeAgentId == agentId) {
            return (snapshot.completedSteps.toFloat() / snapshot.totalSteps.toFloat()).coerceIn(0f, 1f)
        }
        // 2. Otherwise compute from real assigned TeamTask completion count
        if (assignedTasks.isNotEmpty()) {
            val done = assignedTasks.count { it.status == TaskStatus.COMPLETED }
            return (done.toFloat() / assignedTasks.size.toFloat()).coerceIn(0f, 1f)
        }
        // 3. No real progress data -> strictly null (never fabricate progress)
        return null
    }

    private fun trimSeenEventKeys() {
        while (seenEventKeys.size > maxTrackedEvents) {
            val first = seenEventKeys.iterator().next()
            seenEventKeys.remove(first)
        }
    }

    companion object {
        const val RECENT_INTERACTION_WINDOW_MS = 180_000L
    }
}

data class ExtractedRuntimeInteractions(
    val interactions: List<OfficeInteraction>,
    val executiveReports: List<ExecutiveReport>,
)

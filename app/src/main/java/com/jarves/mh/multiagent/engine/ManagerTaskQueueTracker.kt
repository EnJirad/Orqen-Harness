package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ManagerQueueItemStatus {
    RUNNING,
    QUEUED,
    COMPLETED,
    CANCELLED,
}

enum class PlanTopicCategory(val label: String, val accentColorArgb: Long) {
    CORE_LOGIC("Core Logic", 0xFF3B82F6L),
    UI_UX("UI / UX", 0xFF8B5CF6L),
    INTEGRATION_CI("Integration & APK", 0xFF10B981L),
    VERIFICATION_QA("QA & Review", 0xFFF59E0BL),
    GENERAL("General", 0xFF06B6D4L),
}

data class QueuedTaskItem(
    val taskId: String,
    val projectId: String,
    val title: String,
    val summary: String,
    val status: ManagerQueueItemStatus,
    val priority: Int = 5,
    val enqueuedAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long? = null,
    val completionReportMarkdown: String? = null,
)

data class DetailedPlanItem(
    val stepId: String,
    val sequenceNumber: Int,
    val title: String,
    val assignedAgentId: String,
    val assignedAgentName: String,
    val status: StepStatus,
    val category: PlanTopicCategory,
    val targetFiles: List<String> = emptyList(),
    val outputSummary: String = "",
)

data class DetailedPlanSection(
    val category: PlanTopicCategory,
    val heading: String,
    val items: List<DetailedPlanItem>,
)

data class ManagerTaskQueueSnapshot(
    val activeItem: QueuedTaskItem? = null,
    val pendingQueue: List<QueuedTaskItem> = emptyList(),
    val completedHistory: List<QueuedTaskItem> = emptyList(),
    val detailedPlanSections: List<DetailedPlanSection> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    val totalPendingAndActive: Int
        get() = (if (activeItem != null) 1 else 0) + pendingQueue.size

    val hasActiveWork: Boolean
        get() = activeItem != null || pendingQueue.isNotEmpty()
}

/**
 * Authoritative, thread-safe Manager Task Queue & Detailed Plan State Tracker.
 *
 * Guarantees:
 * 1. Submitting a new Owner command while another task is running cleanly appends it to
 *    [pendingQueue] with its own ID/status instead of overwriting or corrupting [activeItem].
 * 2. When a task completes 100%, [completeAndPurgeTask] removes it completely from active and
 *    pending queues BEFORE the final completion response is delivered, preventing zombie restarts.
 * 3. Calling [cancelTask] or [stopAll] immediately purges active/pending work so the Stop button
 *    halts running chats/tasks deterministically.
 * 4. [reconcileWithStore] filters out terminal (`COMPLETED`, `CANCELLED`) tasks so reopening a
 *    project never revives completed work as pending.
 */
class ManagerTaskQueueTracker(
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val maxCompletedHistory: Int = 20,
) {
    private val lock = Any()
    private var activeItem: QueuedTaskItem? = null
    private val pendingQueue = ArrayDeque<QueuedTaskItem>()
    private val completedHistory = ArrayDeque<QueuedTaskItem>()
    private var detailedPlanSections: List<DetailedPlanSection> = emptyList()

    private val _snapshot = MutableStateFlow(ManagerTaskQueueSnapshot(updatedAtMs = nowProvider()))
    val snapshot: StateFlow<ManagerTaskQueueSnapshot> = _snapshot.asStateFlow()

    /**
     * Enqueues a new Owner command.
     * - If idle, immediately promotes it to [activeItem] (`RUNNING`).
     * - If another task is currently running, appends it cleanly to [pendingQueue] (`QUEUED`)
     *   in priority-then-FIFO order without disturbing [activeItem].
     */
    fun enqueueCommand(
        taskId: String,
        projectId: String,
        title: String,
        summary: String = title,
        priority: Int = 5,
    ): ManagerTaskQueueSnapshot = synchronized(lock) {
        val now = nowProvider()
        val cleanTitle = title.trim().ifBlank { "New Task ($taskId)" }
        val cleanSummary = summary.trim().ifBlank { cleanTitle }

        // Deduplicate by taskId if already tracked
        if (activeItem?.taskId == taskId) {
            return@synchronized publishLocked(now)
        }
        pendingQueue.removeAll { it.taskId == taskId }

        if (activeItem == null) {
            activeItem = QueuedTaskItem(
                taskId = taskId,
                projectId = projectId,
                title = cleanTitle,
                summary = cleanSummary,
                status = ManagerQueueItemStatus.RUNNING,
                priority = priority,
                enqueuedAtMs = now,
            )
        } else {
            val item = QueuedTaskItem(
                taskId = taskId,
                projectId = projectId,
                title = cleanTitle,
                summary = cleanSummary,
                status = ManagerQueueItemStatus.QUEUED,
                priority = priority,
                enqueuedAtMs = now,
            )
            pendingQueue.addLast(item)
            sortPendingLocked()
        }
        publishLocked(now)
    }

    /**
     * Purges a completed task completely from active/pending queues, records its final summary in
     * [completedHistory], and promotes the next queued command if present.
     * Must be invoked BEFORE sending the final completion message to the Owner.
     */
    fun completeAndPurgeTask(
        taskId: String,
        completionReportMarkdown: String? = null,
    ): QueuedTaskItem? = synchronized(lock) {
        val now = nowProvider()
        val finishedBase = when {
            activeItem?.taskId == taskId -> activeItem.also { activeItem = null }
            else -> pendingQueue.firstOrNull { it.taskId == taskId }?.also {
                pendingQueue.removeAll { q -> q.taskId == taskId }
            }
        }
        // Always ensure taskId is absent from both active and pending queues
        if (activeItem?.taskId == taskId) activeItem = null
        pendingQueue.removeAll { it.taskId == taskId }

        val archived = finishedBase?.copy(
            status = ManagerQueueItemStatus.COMPLETED,
            completedAtMs = now,
            completionReportMarkdown = completionReportMarkdown,
        )
        if (archived != null) {
            completedHistory.removeAll { it.taskId == taskId }
            completedHistory.addFirst(archived)
            while (completedHistory.size > maxCompletedHistory) {
                completedHistory.removeLast()
            }
        }

        // Promote next queued task if active slot is now empty
        if (activeItem == null && pendingQueue.isNotEmpty()) {
            val next = pendingQueue.removeFirst()
            activeItem = next.copy(status = ManagerQueueItemStatus.RUNNING)
        }
        if (activeItem == null) {
            detailedPlanSections = emptyList()
        }
        publishLocked(now)
        archived
    }

    /**
     * Immediately cancels and removes [taskId] from active or pending queues.
     */
    fun cancelTask(taskId: String): ManagerTaskQueueSnapshot = synchronized(lock) {
        val now = nowProvider()
        if (activeItem?.taskId == taskId) {
            activeItem = null
            detailedPlanSections = emptyList()
        }
        pendingQueue.removeAll { it.taskId == taskId }
        if (activeItem == null && pendingQueue.isNotEmpty()) {
            val next = pendingQueue.removeFirst()
            activeItem = next.copy(status = ManagerQueueItemStatus.RUNNING)
        }
        publishLocked(now)
    }

    /**
     * Immediately halts and clears all active and pending work when the Owner taps Stop.
     */
    fun stopAll(): ManagerTaskQueueSnapshot = synchronized(lock) {
        activeItem = null
        pendingQueue.clear()
        detailedPlanSections = emptyList()
        publishLocked(nowProvider())
    }

    /**
     * Updates the structured, color-coded detailed plan sections for the Manager Plan tab.
     */
    fun updateDetailedPlan(
        steps: List<TaskStepEntity>,
        agentNamesById: Map<String, String> = emptyMap(),
    ): ManagerTaskQueueSnapshot = synchronized(lock) {
        detailedPlanSections = buildDetailedPlanSections(steps, agentNamesById)
        publishLocked(nowProvider())
    }

    /**
     * Reconciles queue state with persisted [TaskEntity] rows for [projectId].
     * Strictly excludes terminal (`COMPLETED`, `CANCELLED`, `FAILED`) tasks from active/pending
     * queues so finished work never resurrects on project re-entry.
     */
    fun reconcileWithStore(
        projectId: String,
        tasks: List<TaskEntity>,
    ): ManagerTaskQueueSnapshot = synchronized(lock) {
        val now = nowProvider()
        val projectTasks = tasks.filter { it.projectId == projectId }

        val terminalIds = projectTasks
            .filter {
                it.ownerStopRequested ||
                    it.status == PersistentTaskStatus.COMPLETED ||
                    it.status == PersistentTaskStatus.CANCELLED ||
                    it.status == PersistentTaskStatus.FAILED
            }
            .map { it.taskId }
            .toSet()

        if (activeItem?.taskId in terminalIds) {
            activeItem = null
        }
        pendingQueue.removeAll { it.taskId in terminalIds }

        val activeCandidates = projectTasks
            .filter {
                !it.ownerStopRequested &&
                    !it.pauseRequested &&
                    it.status in setOf(
                        PersistentTaskStatus.RUNNING,
                        PersistentTaskStatus.QUEUED,
                        PersistentTaskStatus.READY,
                        PersistentTaskStatus.RECOVERING,
                    )
            }
            .sortedWith(
                compareByDescending<TaskEntity> { it.status == PersistentTaskStatus.RUNNING }
                    .thenByDescending { it.priority }
                    .thenBy { it.createdAt },
            )

        val runningFromStore = activeCandidates.firstOrNull { it.status == PersistentTaskStatus.RUNNING }
            ?: activeCandidates.firstOrNull()

        if (runningFromStore != null) {
            activeItem = QueuedTaskItem(
                taskId = runningFromStore.taskId,
                projectId = runningFromStore.projectId,
                title = runningFromStore.title,
                summary = runningFromStore.description.take(160),
                status = ManagerQueueItemStatus.RUNNING,
                priority = runningFromStore.priority,
                enqueuedAtMs = runningFromStore.createdAt,
            )
            pendingQueue.clear()
            activeCandidates
                .filter { it.taskId != runningFromStore.taskId }
                .forEach { queued ->
                    pendingQueue.addLast(
                        QueuedTaskItem(
                            taskId = queued.taskId,
                            projectId = queued.projectId,
                            title = queued.title,
                            summary = queued.description.take(160),
                            status = ManagerQueueItemStatus.QUEUED,
                            priority = queued.priority,
                            enqueuedAtMs = queued.createdAt,
                        ),
                    )
                }
        } else {
            activeItem = null
            pendingQueue.clear()
            detailedPlanSections = emptyList()
        }

        // Preserve completed history for quick recall without putting completed tasks in active queue
        projectTasks
            .filter { it.status == PersistentTaskStatus.COMPLETED }
            .sortedByDescending { it.completedAt ?: it.updatedAt }
            .take(maxCompletedHistory)
            .forEach { done ->
                if (completedHistory.none { it.taskId == done.taskId }) {
                    completedHistory.addLast(
                        QueuedTaskItem(
                            taskId = done.taskId,
                            projectId = done.projectId,
                            title = done.title,
                            summary = done.description.take(160),
                            status = ManagerQueueItemStatus.COMPLETED,
                            priority = done.priority,
                            enqueuedAtMs = done.createdAt,
                            completedAtMs = done.completedAt ?: done.updatedAt,
                        ),
                    )
                }
            }
        while (completedHistory.size > maxCompletedHistory) {
            completedHistory.removeLast()
        }

        publishLocked(now)
    }

    private fun sortPendingLocked() {
        val sorted = pendingQueue.sortedWith(
            compareByDescending<QueuedTaskItem> { it.priority }.thenBy { it.enqueuedAtMs },
        )
        pendingQueue.clear()
        sorted.forEach { pendingQueue.addLast(it) }
    }

    private fun publishLocked(now: Long): ManagerTaskQueueSnapshot {
        val snap = ManagerTaskQueueSnapshot(
            activeItem = activeItem,
            pendingQueue = pendingQueue.toList(),
            completedHistory = completedHistory.toList(),
            detailedPlanSections = detailedPlanSections,
            updatedAtMs = now,
        )
        _snapshot.value = snap
        return snap
    }

    companion object {
        fun classifyCategory(step: TaskStepEntity): PlanTopicCategory {
            val title = step.title.lowercase()
            return when {
                step.requiresReview || title.contains("review") || title.contains("qa") ->
                    PlanTopicCategory.VERIFICATION_QA
                title.contains("core") || title.contains("domain") || title.contains("model") || title.contains("engine") ->
                    PlanTopicCategory.CORE_LOGIC
                title.contains("ui") || title.contains("screen") || title.contains("component") || title.contains("theme") ->
                    PlanTopicCategory.UI_UX
                title.contains("integration") || title.contains("apk") || title.contains("build") || title.contains("test") ->
                    PlanTopicCategory.INTEGRATION_CI
                else -> PlanTopicCategory.GENERAL
            }
        }

        fun buildDetailedPlanSections(
            steps: List<TaskStepEntity>,
            agentNamesById: Map<String, String> = emptyMap(),
        ): List<DetailedPlanSection> {
            if (steps.isEmpty()) return emptyList()
            val grouped = linkedMapOf<PlanTopicCategory, MutableList<DetailedPlanItem>>()
            steps.sortedBy { it.sequenceNumber }.forEach { step ->
                val cat = classifyCategory(step)
                val list = grouped.getOrPut(cat) { mutableListOf() }
                list += DetailedPlanItem(
                    stepId = step.stepId,
                    sequenceNumber = step.sequenceNumber,
                    title = step.title,
                    assignedAgentId = step.assignedAgentId,
                    assignedAgentName = agentNamesById[step.assignedAgentId] ?: step.assignedAgentId,
                    status = step.status,
                    category = cat,
                    targetFiles = step.targetFiles,
                    outputSummary = step.outputSummary,
                )
            }
            return grouped.map { (cat, items) ->
                DetailedPlanSection(
                    category = cat,
                    heading = cat.label,
                    items = items.toList(),
                )
            }
        }
    }
}

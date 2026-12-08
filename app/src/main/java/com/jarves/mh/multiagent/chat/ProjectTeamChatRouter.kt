package com.jarves.mh.multiagent.chat

/**
 * Pending "Start AI Team" confirmation prompt scoped strictly to `(projectId, chatId)`.
 * Ensures delayed Start AI Team inspection responses never leak confirmation prompts
 * or confirmed execution output into a different chat or project.
 */
data class PendingStartConfirmation(
    val projectId: String,
    val chatId: String,
    val proactiveObjective: String,
    val hasRecoverableTasks: Boolean,
)

/**
 * Queued owner directive bound to its originating `(projectId, chatId)` so polling it
 * later via "Start AI Team" or standby cycles routes all responses back to the exact
 * originating chat.
 */
data class PendingTeamDirective(
    val projectId: String,
    val chatId: String,
    val objective: String,
)

/**
 * Thread-safe pure-Kotlin router that pins autonomous AI Team lifecycle events,
 * Start AI Team inspections, pending start confirmations, queued directives,
 * resumes, and auto-resumes to their originating `(projectId, chatId)`.
 */
class ProjectTeamChatRouter {
    private val lock = Any()
    private val projectTaskChatIds = LinkedHashMap<String, String>()
    private val taskOriginChatIds = LinkedHashMap<String, String>()
    private val taskProjectIds = LinkedHashMap<String, String>()
    private val pendingConfirmations = LinkedHashMap<String, PendingStartConfirmation>()
    private val directives = ArrayDeque<PendingTeamDirective>()

    fun bindProjectTaskChat(projectId: String, chatId: String, taskId: String? = null) {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return
        synchronized(lock) {
            projectTaskChatIds[cleanProject] = cleanChat
            val cleanTask = taskId?.trim().orEmpty()
            if (cleanTask.isNotBlank()) {
                taskOriginChatIds[cleanTask] = cleanChat
                taskProjectIds[cleanTask] = cleanProject
            }
        }
    }

    fun bindTaskChat(projectId: String, taskId: String, chatId: String) {
        bindProjectTaskChat(projectId = projectId, chatId = chatId, taskId = taskId)
    }

    /**
     * Resolves the authoritative target chat ID for an autonomous team / Start AI Team event:
     * 1. [explicitChatId] if provided (synchronously captured at trigger time),
     * 2. the originating chat bound to [taskId] (survives chat switches during execution/resume),
     * 3. the latest task-origin chat bound to [projectId],
     * 4. [fallbackChatId] if none of the above are bound.
     */
    fun resolveTaskChatId(
        projectId: String,
        taskId: String? = null,
        explicitChatId: String? = null,
        fallbackChatId: String? = null,
    ): String? {
        val explicit = explicitChatId?.trim()?.takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        synchronized(lock) {
            val cleanTask = taskId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanTask != null) {
                taskOriginChatIds[cleanTask]?.let { return it }
            }
            projectTaskChatIds[projectId.trim()]?.let { return it }
        }
        return fallbackChatId?.trim()?.takeIf { it.isNotBlank() }
    }

    fun setPendingStartConfirmation(confirmation: PendingStartConfirmation) {
        val cleanProject = confirmation.projectId.trim()
        val cleanChat = confirmation.chatId.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return
        synchronized(lock) {
            pendingConfirmations[cleanProject] = confirmation.copy(
                projectId = cleanProject,
                chatId = cleanChat,
            )
        }
    }

    fun getPendingStartConfirmation(projectId: String, chatId: String? = null): PendingStartConfirmation? =
        synchronized(lock) {
            val cleanProject = projectId.trim()
            val current = pendingConfirmations[cleanProject] ?: return null
            val requestedChat = chatId?.trim()?.takeIf { it.isNotBlank() }
            if (requestedChat != null && current.chatId != requestedChat) return null
            current
        }

    fun isAwaitingStartConfirmation(projectId: String?, chatId: String?): Boolean {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanChat.isBlank()) return false
        return synchronized(lock) {
            val current = pendingConfirmations[cleanProject]
            current != null && current.chatId == cleanChat
        }
    }

    fun clearPendingStartConfirmation(projectId: String? = null, chatId: String? = null) {
        val cleanProject = projectId?.trim().orEmpty()
        val cleanChat = chatId?.trim().orEmpty()
        synchronized(lock) {
            if (cleanProject.isBlank() && cleanChat.isBlank()) {
                pendingConfirmations.clear()
                return
            }
            if (cleanProject.isNotBlank()) {
                val current = pendingConfirmations[cleanProject] ?: return
                if (cleanChat.isBlank() || current.chatId == cleanChat) {
                    pendingConfirmations.remove(cleanProject)
                }
            } else {
                val toRemove = pendingConfirmations.entries
                    .filter { it.value.chatId == cleanChat }
                    .map { it.key }
                toRemove.forEach { pendingConfirmations.remove(it) }
            }
        }
    }

    fun enqueueDirective(projectId: String, chatId: String, objective: String) {
        val cleanProject = projectId.trim()
        val cleanChat = chatId.trim()
        val cleanObj = objective.trim()
        if (cleanProject.isBlank() || cleanChat.isBlank() || cleanObj.isBlank()) return
        synchronized(lock) {
            directives.addLast(
                PendingTeamDirective(
                    projectId = cleanProject,
                    chatId = cleanChat,
                    objective = cleanObj,
                ),
            )
        }
    }

    /**
     * Polls the next queued directive for [projectId], preferring a directive from [preferredChatId]
     * if one exists. Never returns a directive from a different project, and always preserves
     * the directive's originating `chatId` so replies land strictly in that chat.
     */
    fun pollNextDirective(projectId: String, preferredChatId: String? = null): PendingTeamDirective? =
        synchronized(lock) {
            val cleanProject = projectId.trim()
            val cleanPreferred = preferredChatId?.trim()?.takeIf { it.isNotBlank() }
            val index = if (cleanPreferred != null) {
                directives.indexOfFirst { it.projectId == cleanProject && it.chatId == cleanPreferred }
                    .takeIf { it >= 0 }
                    ?: directives.indexOfFirst { it.projectId == cleanProject }
            } else {
                directives.indexOfFirst { it.projectId == cleanProject }
            }
            if (index < 0) null else directives.removeAt(index)
        }

    fun drainDirectives(projectId: String): List<PendingTeamDirective> =
        synchronized(lock) {
            val cleanProject = projectId.trim()
            val drained = mutableListOf<PendingTeamDirective>()
            val remaining = ArrayDeque<PendingTeamDirective>()
            for (d in directives) {
                if (d.projectId == cleanProject) {
                    drained += d
                } else {
                    remaining.addLast(d)
                }
            }
            directives.clear()
            directives.addAll(remaining)
            drained
        }

    fun pendingDirectiveCount(projectId: String? = null): Int =
        synchronized(lock) {
            val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanProject == null) directives.size else directives.count { it.projectId == cleanProject }
        }

    fun hasPendingDirectives(projectId: String? = null): Boolean = pendingDirectiveCount(projectId) > 0

    fun clearDirectives(projectId: String? = null) {
        synchronized(lock) {
            val cleanProject = projectId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanProject == null) {
                directives.clear()
            } else {
                val kept = directives.filterNot { it.projectId == cleanProject }
                directives.clear()
                directives.addAll(kept)
            }
        }
    }

    fun clearProject(projectId: String) {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return
        synchronized(lock) {
            projectTaskChatIds.remove(cleanProject)
            val taskIdsToRemove = taskProjectIds.entries
                .filter { it.value == cleanProject }
                .map { it.key }
            taskIdsToRemove.forEach { tid ->
                taskProjectIds.remove(tid)
                taskOriginChatIds.remove(tid)
            }
            pendingConfirmations.remove(cleanProject)
            val kept = directives.filterNot { it.projectId == cleanProject }
            directives.clear()
            directives.addAll(kept)
        }
    }

    companion object {
        /**
         * Returns true only when the user is currently viewing the exact `(targetProjectId, targetChatId)`.
         * Prevents delayed background Start AI Team inspections from overwriting a different chat's banner.
         */
        fun isViewingChat(
            activeProjectId: String?,
            activeChatId: String?,
            targetProjectId: String,
            targetChatId: String,
        ): Boolean = activeProjectId == targetProjectId && activeChatId == targetChatId

        /**
         * Returns true when a short Task Mode reply confirms a pending Start AI Team prompt
         * (e.g., tapping the "โอเค ทำต่อเลย" chip or sending "ok" / "continue" / "ทำต่อ").
         * Longer new task instructions return false so they start a fresh objective instead.
         */
        fun isStartConfirmationReply(text: String): Boolean {
            val normalized = text.trim().lowercase().replace(Regex("\\s+"), " ")
            if (normalized.isBlank() || normalized.length > 64) return false
            val confirmationPhrases = listOf(
                "โอเค",
                "ทำต่อ",
                "ต่อเลย",
                "ตกลง",
                "ยืนยัน",
                "เริ่มเลย",
                "ลุยเลย",
                "ดำเนินการต่อ",
                "ok",
                "okay",
                "yes",
                "continue",
                "proceed",
                "confirm",
                "go ahead",
                "start",
            )
            return confirmationPhrases.any { phrase ->
                normalized == phrase ||
                    normalized.startsWith("$phrase ") ||
                    normalized.endsWith(" $phrase") ||
                    (phrase.length >= 4 && normalized.contains(phrase))
            }
        }
    }
}

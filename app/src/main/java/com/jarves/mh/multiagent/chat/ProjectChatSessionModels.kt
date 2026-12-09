package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentSlot
import java.util.UUID

/**
 * Strongly-typed identity scoping all chat storage, drafts, typing indicators,
 * and AI context assembly strictly to a `(projectId, chatId)` pair.
 */
data class ProjectChatSessionKey(
    val projectId: String,
    val chatId: String,
) {
    init {
        require(projectId.isNotBlank()) { "projectId must not be blank" }
        require(chatId.isNotBlank()) { "chatId must not be blank" }
    }

    fun toStorageKey(): String = "$projectId::$chatId"

    /**
     * Draft storage key segment inside [com.jarves.mh.data.ChatDraftStore] so each chat
     * inside a project keeps its own unsent input draft without colliding with `:` delimiters.
     */
    fun toDraftConversationId(): String = "chat_${sanitizeSegment(chatId)}"

    /**
     * Deterministic, chat-isolated AI session identifier passed to [com.jarves.mh.runtime.TeamAgentRunner]
     * so creating a new chat starts a clean context window without reusing an older chat's bucket.
     */
    fun toAiSessionId(agentId: String): String {
        val safeProject = sanitizeSegment(projectId)
        val safeChat = sanitizeSegment(chatId)
        val safeAgent = sanitizeSegment(agentId.ifBlank { "agent" })
        return "team-chat-$safeProject-$safeChat-$safeAgent"
    }

    companion object {
        internal fun sanitizeSegment(raw: String): String =
            raw.trim()
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('_')
                .ifBlank { "default" }
                .take(64)
    }
}

/**
 * Metadata for one persistent conversation inside a Team Project.
 */
data class ProjectChatSession(
    val chatId: String = "chat-${UUID.randomUUID().toString().take(12)}",
    val projectId: String,
    val title: String = DEFAULT_CHAT_TITLE,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = createdAtMillis,
    val messageCount: Int = 0,
    val lastMessagePreview: String = "",
) {
    companion object {
        const val DEFAULT_CHAT_TITLE = "New Chat"
        const val LEGACY_CHAT_ID = "legacy-default"
        const val LEGACY_CHAT_TITLE = "Previous Chat"

        val DEFAULT_TITLE_CANDIDATES: Set<String> = setOf(
            "",
            "new chat",
            "main chat",
            "แชทใหม่",
            "เปิดแชทใหม่",
            "แชทหลัก",
            "แชทเดิม",
            "previous chat",
        )

        fun isDefaultTitle(title: String): Boolean =
            title.trim().lowercase() in DEFAULT_TITLE_CANDIDATES

        fun deriveTitleFromUserMessage(messageText: String, fallback: String = DEFAULT_CHAT_TITLE): String {
            val cleaned = messageText
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleaned.isBlank()) return fallback
            return if (cleaned.length <= 44) cleaned else cleaned.take(43).trimEnd() + "..."
        }

        fun derivePreview(messageText: String): String {
            val cleaned = messageText
                .replace(Regex("\\s+"), " ")
                .trim()
            return if (cleaned.length <= 80) cleaned else cleaned.take(79).trimEnd() + "..."
        }
    }
}

/**
 * Unique identity for an in-flight AI reply / request / typing indicator so concurrent
 * turns in different chats of the same project never overwrite or cancel each other.
 */
data class ProjectChatTurnTarget(
    val projectId: String,
    val chatId: String,
    val agentSlot: AgentSlot,
)

/**
 * Complete UI-ready snapshot for a project's multi-chat state.
 */
data class ProjectChatSnapshot(
    val projectId: String,
    val sessions: List<ProjectChatSession>,
    val activeChatId: String,
    val activeMessages: List<GroupChatMessage>,
) {
    /**
     * `false` for a fresh project that has no persisted chat history yet, so the history list
     * renders an empty state without auto-creating a placeholder session.
     */
    val hasHistory: Boolean
        get() = sessions.isNotEmpty()
}

/**
 * Result of persisting a message to a specific `(projectId, chatId)`.
 * [belongsToActiveChat] tells observers whether the message belongs to the currently visible chat
 * or landed safely in a background chat without leaking into the current screen.
 */
data class AppendChatMessageResult(
    val projectId: String,
    val chatId: String,
    val message: GroupChatMessage,
    val updatedChatMessages: List<GroupChatMessage>,
    val updatedSessions: List<ProjectChatSession>,
    val activeChatId: String,
    val belongsToActiveChat: Boolean,
)

/**
 * Pure-Kotlin snapshot of typing/streaming state filtered strictly for the currently viewed `(projectId, chatId)`.
 */
data class ActiveChatTypingSnapshot(
    val typingAgents: Map<AgentSlot, String> = emptyMap(),
    val typingAgentName: String? = null,
    val typingAgentSlot: AgentSlot? = null,
    val streamingAgentName: String? = null,
    val streamingAgentSlot: AgentSlot? = null,
    val streamingText: String = "",
)

/**
 * Thread-safe tracker isolating in-flight typing and streaming indicators per `(projectId, chatId, agentSlot)`.
 * Switching to a new chat hides typing from the previous chat without cancelling the background turn;
 * switching back immediately restores the live indicator if the turn is still running.
 */
class ProjectChatTypingTracker {
    private val lock = Any()
    private val typingByTarget = LinkedHashMap<ProjectChatTurnTarget, String>()
    private val streamingByTarget = LinkedHashMap<ProjectChatTurnTarget, Pair<String, String>>()

    fun markTyping(target: ProjectChatTurnTarget, agentName: String) {
        synchronized(lock) {
            typingByTarget[target] = agentName
        }
    }

    fun clearTyping(target: ProjectChatTurnTarget) {
        synchronized(lock) {
            typingByTarget.remove(target)
            streamingByTarget.remove(target)
        }
    }

    fun updateStreaming(target: ProjectChatTurnTarget, agentName: String, text: String) {
        synchronized(lock) {
            if (text.isBlank()) {
                streamingByTarget.remove(target)
            } else {
                streamingByTarget[target] = agentName to text
            }
        }
    }

    fun clearStreaming(target: ProjectChatTurnTarget) {
        synchronized(lock) {
            streamingByTarget.remove(target)
        }
    }

    fun clearAllForProject(projectId: String) {
        synchronized(lock) {
            typingByTarget.keys.removeAll { it.projectId == projectId }
            streamingByTarget.keys.removeAll { it.projectId == projectId }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            typingByTarget.clear()
            streamingByTarget.clear()
        }
    }

    fun hasAnyActiveTyping(): Boolean = synchronized(lock) { typingByTarget.isNotEmpty() }

    fun allActiveTypingNames(): List<String> = synchronized(lock) {
        typingByTarget.values.distinct()
    }

    fun snapshotFor(projectId: String?, chatId: String?): ActiveChatTypingSnapshot {
        if (projectId.isNullOrBlank() || chatId.isNullOrBlank()) {
            return ActiveChatTypingSnapshot()
        }
        synchronized(lock) {
            val matchingTyping = LinkedHashMap<AgentSlot, String>()
            for ((target, name) in typingByTarget) {
                if (target.projectId == projectId && target.chatId == chatId) {
                    matchingTyping[target.agentSlot] = name
                }
            }
            val lastTyping = matchingTyping.entries.lastOrNull()
            val lastStreaming = streamingByTarget.entries.lastOrNull { (target, _) ->
                target.projectId == projectId && target.chatId == chatId
            }
            return ActiveChatTypingSnapshot(
                typingAgents = matchingTyping,
                typingAgentName = lastTyping?.value,
                typingAgentSlot = lastTyping?.key,
                streamingAgentName = lastStreaming?.value?.first,
                streamingAgentSlot = lastStreaming?.key?.agentSlot,
                streamingText = lastStreaming?.value?.second.orEmpty(),
            )
        }
    }
}

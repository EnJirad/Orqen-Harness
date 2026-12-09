package com.jarves.mh.multiagent.chat

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin, crash-safe persistent store managing multiple isolated chat sessions per Team Project.
 *
 * Storage layout (outside the project's git/workspace tree so workspace files stay clean):
 * - `<sessionsRootDir>/<safeProjectId>/index.json`
 * - `<sessionsRootDir>/<safeProjectId>/chat_<safeChatId>.json`
 *
 * Guarantees:
 * - Every read and write is keyed strictly by `(projectId, chatId)`.
 * - Per-project fine-grained locking + lock-free snapshot cache: loading or migrating a large
 *   project NEVER blocks opening, peeking, or mutating any other project.
 * - Streaming bounded JSON parsing (`ChatHistoryStorageGuard`) reads even multi-megabyte legacy
 *   or bloated chat files with constant heap memory and automatically compacts them on disk.
 * - Bounded LRU RAM cache automatically evicts idle clean projects/chats while preserving active
 *   and dirty entries.
 * - First initialization automatically migrates non-empty legacy `.orqen_chat.json` messages into the initial chat session.
 * - Fresh projects with no saved history keep an empty session list (zero files written on disk) until a message
 *   is persisted or the user explicitly creates a new chat.
 * - Listing or inspecting history never auto-creates a session.
 * - Creating a new chat starts with an empty message list while preserving all previous chats on disk.
 * - Delayed replies routed to `(projectId, originChatId)` persist strictly to `originChatId` even after
 *   the user has switched to another chat or created a new chat.
 * - All file paths are validated against canonical boundaries to prevent directory traversal.
 */
class ProjectChatSessionStore(
    private val sessionsRootDir: File,
    private val legacyChatFileProvider: (projectId: String) -> File? = { null },
    private val maxMessagesPerChat: Int = DEFAULT_MAX_MESSAGES_PER_CHAT,
    /**
     * When true, durable disk writes run on a single coalescing background daemon thread while
     * in-memory caches stay immediately consistent. Enabling this in the Android app eliminates
     * main-thread JSON serialization / atomic file-write stalls when sending messages, switching
     * chats, or clearing chats while background coroutines read/write chat files.
     */
    private val asyncPersistence: Boolean = false,
    private val storageBudget: ChatStorageBudget = ChatStorageBudget(maxMessagesPerChat = maxMessagesPerChat),
) {
    private data class ProjectIndexState(
        @Volatile var activeChatId: String,
        val sessions: MutableList<ProjectChatSession>,
        val taskOwners: MutableMap<String, String> = LinkedHashMap(),
        var defaultTitle: String = ProjectChatSession.DEFAULT_CHAT_TITLE,
    )

    private data class IndexWriteSnapshot(
        val projectId: String,
        val activeChatId: String,
        val sessions: List<ProjectChatSession>,
        val taskOwners: Map<String, String>,
    )

    private val effectiveMaxMessages: Int = maxMessagesPerChat.coerceAtLeast(1)
    private val effectiveBudget: ChatStorageBudget =
        if (storageBudget.maxMessagesPerChat == effectiveMaxMessages) {
            storageBudget
        } else {
            storageBudget.copy(maxMessagesPerChat = effectiveMaxMessages)
        }

    // Per-project locks prevent a slow disk read / legacy migration on Project A from ever
    // stalling Project B (root cause of small-project "Loading older messages" ANR hangs).
    private val projectLocks = ConcurrentHashMap<String, Any>()
    private val indexCache = ConcurrentHashMap<String, ProjectIndexState>()
    private val messagesCache = ConcurrentHashMap<ProjectChatSessionKey, MutableList<GroupChatMessage>>()
    // Immutable lock-free snapshots for O(1) main-thread-safe peeks with zero monitor contention.
    private val snapshotCache = ConcurrentHashMap<String, ProjectChatSnapshot>()
    private val messagesSnapshotCache = ConcurrentHashMap<ProjectChatSessionKey, List<GroupChatMessage>>()
    private val accessClock = AtomicLong(0L)
    private val projectLastAccess = ConcurrentHashMap<String, Long>()
    private val chatLastAccess = ConcurrentHashMap<ProjectChatSessionKey, Long>()

    private val pendingWriteLock = Any()
    private val pendingIndexWrites = LinkedHashMap<String, IndexWriteSnapshot>()
    private val pendingMessageWrites = LinkedHashMap<ProjectChatSessionKey, List<GroupChatMessage>>()
    private val pendingProjectDeletes = LinkedHashSet<String>()
    private val flushQueued = AtomicBoolean(false)
    private val writer: ExecutorService? = if (asyncPersistence) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "orqen-chat-session-writer").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
    } else {
        null
    }

    private fun projectLock(projectId: String): Any =
        projectLocks.computeIfAbsent(projectId) { Any() }

    private fun touchProject(projectId: String) {
        projectLastAccess[projectId] = accessClock.incrementAndGet()
    }

    private fun touchChat(key: ProjectChatSessionKey) {
        chatLastAccess[key] = accessClock.incrementAndGet()
    }

    private fun publishActiveSnapshotLocked(
        projectId: String,
        state: ProjectIndexState,
        activeMessages: List<GroupChatMessage>,
    ): ProjectChatSnapshot {
        val snap = ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = state.activeChatId,
            activeMessages = activeMessages,
        )
        snapshotCache[projectId] = snap
        touchProject(projectId)
        return snap
    }

    /**
     * Pure in-memory lock-free O(1) check whether [projectId] is already warm in RAM.
     * Never performs disk I/O and never blocks behind other projects.
     */
    fun hasCachedProject(projectId: String): Boolean = indexCache.containsKey(projectId)

    /**
     * Diagnostic helper: current number of projects warm in RAM.
     */
    fun cachedProjectCount(): Int = indexCache.size

    /**
     * Diagnostic helper: current number of chat message lists warm in RAM.
     */
    fun cachedChatCount(): Int = messagesCache.size

    /**
     * Pure in-memory lock-free fast-path for instant project re-entry: returns the active
     * [ProjectChatSnapshot] if [projectId]'s index and active chat messages are already cached in RAM,
     * or `null` if disk loading is required. Never performs disk I/O and never acquires any lock,
     * so it is safe to call synchronously even while another project is loading from disk.
     */
    fun peekCachedSnapshot(projectId: String): ProjectChatSnapshot? {
        val snap = snapshotCache[projectId] ?: return null
        touchProject(projectId)
        return snap
    }

    /**
     * Pure in-memory fast-path for switching to [chatId] when its messages are already cached.
     * Locks only [projectId] (never blocks other projects), updates `activeChatId` in memory
     * (and schedules async index persistence if enabled) without blocking on disk reads; returns
     * `null` if [projectId] or [chatId] must be loaded from disk.
     */
    fun peekCachedChatSnapshot(projectId: String, chatId: String): ProjectChatSnapshot? = synchronized(projectLock(projectId)) {
        val state = indexCache[projectId] ?: return@synchronized null
        val target = state.sessions.firstOrNull { it.chatId == chatId && it.projectId == projectId }
            ?: return@synchronized null
        val key = ProjectChatSessionKey(projectId, target.chatId)
        val cachedMessages = messagesCache[key]?.toList() ?: return@synchronized null
        touchChat(key)
        if (state.activeChatId != target.chatId) {
            state.activeChatId = target.chatId
            persistIndexLocked(projectId, state)
        }
        publishActiveSnapshotLocked(projectId, state, cachedMessages)
    }

    /**
     * Pure in-memory lock-free lookup of cached messages for `(projectId, chatId)`.
     * Returns `null` on cache miss so callers can load on `Dispatchers.IO`.
     */
    fun peekCachedMessages(projectId: String, chatId: String): List<GroupChatMessage>? {
        val key = ProjectChatSessionKey(projectId, chatId)
        messagesSnapshotCache[key]?.let {
            touchChat(key)
            return it
        }
        val snap = snapshotCache[projectId]
        if (snap != null) {
            return if (snap.sessions.none { it.chatId == chatId && it.projectId == projectId }) {
                emptyList()
            } else {
                null
            }
        }
        val state = indexCache[projectId] ?: return null
        return synchronized(projectLock(projectId)) {
            if (state.sessions.none { it.chatId == chatId && it.projectId == projectId }) {
                emptyList()
            } else {
                messagesSnapshotCache[key] ?: messagesCache[key]?.toList()
            }
        }
    }

    /**
     * Pure in-memory lock-free lookup of the cached active chat ID for [projectId], or `null` if not loaded.
     */
    fun peekCachedActiveChatId(projectId: String): String? =
        snapshotCache[projectId]?.activeChatId ?: indexCache[projectId]?.activeChatId

    /**
     * Blocks until all queued background writes (when [asyncPersistence] is enabled) have finished
     * hitting disk. Useful for deterministic tests and clean ViewModel shutdown.
     */
    fun flushPendingWrites() {
        val exec = writer ?: return
        drainPendingWritesAsync(exec)
        runCatching { exec.submit {}.get() }
    }

    fun ensureInitialized(
        projectId: String,
        defaultTitle: String = ProjectChatSession.DEFAULT_CHAT_TITLE,
        legacyTitle: String = ProjectChatSession.LEGACY_CHAT_TITLE,
        nowMillis: Long = System.currentTimeMillis(),
        checkCancelled: () -> Unit = {},
    ): ProjectChatSnapshot {
        val snapshot = synchronized(projectLock(projectId)) {
            val state = loadOrPrepareProjectIndexLocked(projectId, defaultTitle, legacyTitle, checkCancelled)
            val activeMessages = if (state.sessions.any { it.chatId == state.activeChatId }) {
                loadMessagesLocked(projectId, state.activeChatId, checkCancelled).toList()
            } else {
                emptyList()
            }
            checkCancelled()
            publishActiveSnapshotLocked(projectId, state, activeMessages)
        }
        evictOverflowLru(keepProjectId = projectId, keepChatId = snapshot.activeChatId)
        return snapshot
    }

    fun createNewChat(
        projectId: String,
        title: String = ProjectChatSession.DEFAULT_CHAT_TITLE,
        nowMillis: Long = System.currentTimeMillis(),
    ): ProjectChatSnapshot {
        val snapshot = synchronized(projectLock(projectId)) {
            val state = loadOrPrepareProjectIndexLocked(projectId, title, ProjectChatSession.LEGACY_CHAT_TITLE)
            val cleanTitle = title.trim().ifBlank { ProjectChatSession.DEFAULT_CHAT_TITLE }
            var candidateId = newChatId()
            while (candidateId == state.activeChatId || state.sessions.any { it.chatId == candidateId }) {
                candidateId = newChatId()
            }
            val newSession = ProjectChatSession(
                chatId = candidateId,
                projectId = projectId,
                title = cleanTitle,
                createdAtMillis = nowMillis,
                updatedAtMillis = nowMillis,
                messageCount = 0,
                lastMessagePreview = "",
            )
            state.sessions.add(0, newSession)
            state.activeChatId = newSession.chatId
            val key = ProjectChatSessionKey(projectId, newSession.chatId)
            messagesCache[key] = mutableListOf()
            messagesSnapshotCache[key] = emptyList()
            touchChat(key)
            persistMessagesLocked(projectId, newSession.chatId, emptyList())
            persistIndexLocked(projectId, state)
            publishActiveSnapshotLocked(projectId, state, emptyList())
        }
        evictOverflowLru(keepProjectId = projectId, keepChatId = snapshot.activeChatId)
        return snapshot
    }

    fun switchChat(projectId: String, chatId: String, checkCancelled: () -> Unit = {}): ProjectChatSnapshot? {
        val snapshot = synchronized(projectLock(projectId)) {
            val state = loadExistingProjectIndexLocked(projectId, ProjectChatSession.LEGACY_CHAT_TITLE, checkCancelled)
                ?: return@synchronized null
            val target = state.sessions.firstOrNull { it.chatId == chatId && it.projectId == projectId }
                ?: return@synchronized null
            val messages = loadMessagesLocked(projectId, target.chatId, checkCancelled).toList()
            checkCancelled()
            state.activeChatId = target.chatId
            persistIndexLocked(projectId, state)
            publishActiveSnapshotLocked(projectId, state, messages)
        }
        if (snapshot != null) {
            evictOverflowLru(keepProjectId = projectId, keepChatId = snapshot.activeChatId)
        }
        return snapshot
    }

    fun getActiveChatId(
        projectId: String,
        defaultTitle: String = ProjectChatSession.DEFAULT_CHAT_TITLE,
    ): String = synchronized(projectLock(projectId)) {
        touchProject(projectId)
        loadOrPrepareProjectIndexLocked(projectId, defaultTitle, ProjectChatSession.LEGACY_CHAT_TITLE).activeChatId
    }

    fun listSessions(projectId: String): List<ProjectChatSession> = synchronized(projectLock(projectId)) {
        val state = loadExistingProjectIndexLocked(projectId, ProjectChatSession.LEGACY_CHAT_TITLE)
            ?: return@synchronized emptyList()
        touchProject(projectId)
        sortedSessionsLocked(state)
    }

    fun getMessages(projectId: String, chatId: String): List<GroupChatMessage> {
        val result = synchronized(projectLock(projectId)) {
            val state = loadExistingProjectIndexLocked(projectId, ProjectChatSession.LEGACY_CHAT_TITLE)
                ?: return@synchronized emptyList()
            if (state.sessions.none { it.chatId == chatId && it.projectId == projectId }) {
                return@synchronized emptyList()
            }
            touchProject(projectId)
            loadMessagesLocked(projectId, chatId).toList()
        }
        evictOverflowLru(keepProjectId = projectId, keepChatId = chatId)
        return result
    }

    /**
     * Persists the originating `(taskId -> chatId)` ownership mapping for [projectId] in `index.json`
     * so task-chat routing and live-handover ownership checks survive app restarts.
     *
     * When [overwrite] is `false` (default), an already-persisted owner chat for [taskId] is preserved
     * so reconciliation, resume, or another chat can never hijack an existing task's owner.
     */
    fun bindTaskOwner(
        projectId: String,
        taskId: String,
        chatId: String,
        overwrite: Boolean = false,
    ): String? {
        val cleanProject = projectId.trim()
        val cleanTask = taskId.trim()
        val cleanChat = chatId.trim()
        if (cleanProject.isBlank() || cleanTask.isBlank() || cleanChat.isBlank()) return null
        return synchronized(projectLock(cleanProject)) {
            val state = loadOrPrepareProjectIndexLocked(
                cleanProject,
                ProjectChatSession.DEFAULT_CHAT_TITLE,
                ProjectChatSession.LEGACY_CHAT_TITLE,
            )
            val existing = state.taskOwners[cleanTask]?.trim()?.takeIf { it.isNotBlank() }
            if (existing != null && !overwrite) {
                return@synchronized existing
            }
            if (existing != cleanChat) {
                state.taskOwners[cleanTask] = cleanChat
                persistIndexLocked(cleanProject, state)
            }
            cleanChat
        }
    }

    fun getTaskOwnerChatId(projectId: String, taskId: String?): String? {
        val cleanProject = projectId.trim()
        val cleanTask = taskId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanTask.isBlank()) return null
        return synchronized(projectLock(cleanProject)) {
            val state = loadExistingProjectIndexLocked(
                cleanProject,
                ProjectChatSession.LEGACY_CHAT_TITLE,
            ) ?: return@synchronized null
            state.taskOwners[cleanTask]?.trim()?.takeIf { it.isNotBlank() }
        }
    }

    fun getTaskOwners(projectId: String): Map<String, String> {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return emptyMap()
        return synchronized(projectLock(cleanProject)) {
            val state = loadExistingProjectIndexLocked(
                cleanProject,
                ProjectChatSession.LEGACY_CHAT_TITLE,
            ) ?: return@synchronized emptyMap()
            LinkedHashMap(state.taskOwners)
        }
    }

    fun appendMessage(
        projectId: String,
        chatId: String,
        message: GroupChatMessage,
        nowMillis: Long = message.timestamp,
    ): AppendChatMessageResult {
        val (compactedMessage, _) = ChatHistoryStorageGuard.compactMessage(message, effectiveBudget)
        return synchronized(projectLock(projectId)) {
            val state = loadOrPrepareProjectIndexLocked(
                projectId,
                ProjectChatSession.DEFAULT_CHAT_TITLE,
                ProjectChatSession.LEGACY_CHAT_TITLE,
            )
            val activeWasEphemeral = state.sessions.none { it.chatId == state.activeChatId }
            val existingIdx = state.sessions.indexOfFirst { it.chatId == chatId && it.projectId == projectId }
            val currentSession = if (existingIdx >= 0) {
                state.sessions[existingIdx]
            } else {
                val recovered = ProjectChatSession(
                    chatId = chatId,
                    projectId = projectId,
                    title = state.defaultTitle.trim().ifBlank { ProjectChatSession.DEFAULT_CHAT_TITLE },
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                )
                state.sessions.add(recovered)
                recovered
            }
            if (activeWasEphemeral) {
                state.activeChatId = chatId
            }

            val key = ProjectChatSessionKey(projectId, chatId)
            val list = loadMessagesLocked(projectId, chatId)
            list.add(compactedMessage)
            if (list.size > effectiveMaxMessages) {
                val trimmed = list.takeLast(effectiveMaxMessages).toMutableList()
                messagesCache[key] = trimmed
            }
            val finalList = messagesCache[key] ?: list
            val immutableMessages = finalList.toList()
            messagesSnapshotCache[key] = immutableMessages
            touchChat(key)

            val updatedTitle = if (compactedMessage.isUser && ProjectChatSession.isDefaultTitle(currentSession.title)) {
                ProjectChatSession.deriveTitleFromUserMessage(compactedMessage.text, fallback = currentSession.title)
            } else {
                currentSession.title
            }
            val updatedSession = currentSession.copy(
                title = updatedTitle,
                updatedAtMillis = maxOf(currentSession.updatedAtMillis, nowMillis),
                messageCount = immutableMessages.size,
                lastMessagePreview = ProjectChatSession.derivePreview(compactedMessage.text),
            )
            val replaceIdx = state.sessions.indexOfFirst { it.chatId == chatId }
            if (replaceIdx >= 0) {
                state.sessions[replaceIdx] = updatedSession
            }

            val sortedSessions = sortedSessionsLocked(state)
            val belongsToActive = (state.activeChatId == chatId)
            if (belongsToActive) {
                snapshotCache[projectId] = ProjectChatSnapshot(
                    projectId = projectId,
                    sessions = sortedSessions,
                    activeChatId = state.activeChatId,
                    activeMessages = immutableMessages,
                )
            } else {
                snapshotCache[projectId]?.let { existingSnap ->
                    snapshotCache[projectId] = existingSnap.copy(sessions = sortedSessions)
                }
            }
            touchProject(projectId)

            persistMessagesLocked(projectId, chatId, immutableMessages)
            persistIndexLocked(projectId, state)

            AppendChatMessageResult(
                projectId = projectId,
                chatId = chatId,
                message = compactedMessage,
                updatedChatMessages = immutableMessages,
                updatedSessions = sortedSessions,
                activeChatId = state.activeChatId,
                belongsToActiveChat = belongsToActive,
            )
        }
    }

    fun clearChat(projectId: String, chatId: String, nowMillis: Long = System.currentTimeMillis()): ProjectChatSnapshot =
        synchronized(projectLock(projectId)) {
            val state = loadOrPrepareProjectIndexLocked(
                projectId,
                ProjectChatSession.DEFAULT_CHAT_TITLE,
                ProjectChatSession.LEGACY_CHAT_TITLE,
            )
            val key = ProjectChatSessionKey(projectId, chatId)
            messagesCache[key] = mutableListOf()
            messagesSnapshotCache[key] = emptyList()
            touchChat(key)
            val idx = state.sessions.indexOfFirst { it.chatId == chatId }
            if (idx >= 0) {
                persistMessagesLocked(projectId, chatId, emptyList())
                state.sessions[idx] = state.sessions[idx].copy(
                    messageCount = 0,
                    lastMessagePreview = "",
                    updatedAtMillis = nowMillis,
                )
                persistIndexLocked(projectId, state)
            }
            val activeMessages = if (state.activeChatId == chatId || state.sessions.none { it.chatId == state.activeChatId }) {
                emptyList()
            } else {
                loadMessagesLocked(projectId, state.activeChatId).toList()
            }
            publishActiveSnapshotLocked(projectId, state, activeMessages)
        }

    fun deleteProjectData(projectId: String) = synchronized(projectLock(projectId)) {
        indexCache.remove(projectId)
        snapshotCache.remove(projectId)
        projectLastAccess.remove(projectId)
        messagesCache.keys.removeAll { it.projectId == projectId }
        messagesSnapshotCache.keys.removeAll { it.projectId == projectId }
        chatLastAccess.keys.removeAll { it.projectId == projectId }
        val exec = writer
        if (exec != null) {
            synchronized(pendingWriteLock) {
                pendingIndexWrites.remove(projectId)
                pendingMessageWrites.keys.removeAll { it.projectId == projectId }
                pendingProjectDeletes.add(projectId)
            }
            scheduleBackgroundFlushLocked(exec)
        } else {
            runCatching {
                val dir = safeProjectDirLocked(projectId, create = false)
                if (dir.exists()) dir.deleteRecursively()
            }
        }
    }

    fun evictInMemoryCache(keepProjectId: String?, keepChatId: String?) {
        val dirtyProjects: Set<String>
        val dirtyChatKeys: Set<ProjectChatSessionKey>
        synchronized(pendingWriteLock) {
            dirtyProjects = pendingIndexWrites.keys.toSet() + pendingMessageWrites.keys.map { it.projectId }.toSet()
            dirtyChatKeys = pendingMessageWrites.keys.toSet()
        }
        val inactiveProjects = indexCache.keys.filter { it != keepProjectId && it !in dirtyProjects }
        inactiveProjects.forEach { pid ->
            synchronized(projectLock(pid)) {
                val stillDirty = synchronized(pendingWriteLock) {
                    pid in pendingIndexWrites || pendingMessageWrites.keys.any { it.projectId == pid }
                }
                if (!stillDirty) {
                    indexCache.remove(pid)
                    snapshotCache.remove(pid)
                    projectLastAccess.remove(pid)
                    messagesCache.keys.removeAll { it.projectId == pid }
                    messagesSnapshotCache.keys.removeAll { it.projectId == pid }
                    chatLastAccess.keys.removeAll { it.projectId == pid }
                }
            }
        }
        val inactiveKeys = messagesCache.keys.filter { key ->
            key !in dirtyChatKeys &&
                (key.projectId != keepProjectId || (keepChatId != null && key.chatId != keepChatId))
        }
        inactiveKeys.forEach { key ->
            synchronized(projectLock(key.projectId)) {
                val stillDirty = synchronized(pendingWriteLock) { key in pendingMessageWrites }
                if (!stillDirty) {
                    messagesCache.remove(key)
                    messagesSnapshotCache.remove(key)
                    chatLastAccess.remove(key)
                    val activeId = indexCache[key.projectId]?.activeChatId
                    if (activeId == key.chatId) {
                        snapshotCache.remove(key.projectId)
                    }
                }
            }
        }
    }

    private fun evictOverflowLru(keepProjectId: String?, keepChatId: String?) {
        if (indexCache.size <= effectiveBudget.maxCachedProjects &&
            messagesCache.size <= effectiveBudget.maxCachedChats
        ) {
            return
        }
        val dirtyProjects: Set<String>
        val dirtyChatKeys: Set<ProjectChatSessionKey>
        synchronized(pendingWriteLock) {
            dirtyProjects = pendingIndexWrites.keys.toSet() + pendingMessageWrites.keys.map { it.projectId }.toSet()
            dirtyChatKeys = pendingMessageWrites.keys.toSet()
        }

        if (indexCache.size > effectiveBudget.maxCachedProjects) {
            val overflowProjects = indexCache.size - effectiveBudget.maxCachedProjects
            val victims = indexCache.keys
                .filter { it != keepProjectId && it !in dirtyProjects }
                .sortedBy { projectLastAccess[it] ?: 0L }
                .take(overflowProjects)
            victims.forEach { pid ->
                synchronized(projectLock(pid)) {
                    val stillDirty = synchronized(pendingWriteLock) {
                        pid in pendingIndexWrites || pendingMessageWrites.keys.any { it.projectId == pid }
                    }
                    if (!stillDirty) {
                        indexCache.remove(pid)
                        snapshotCache.remove(pid)
                        projectLastAccess.remove(pid)
                        messagesCache.keys.removeAll { it.projectId == pid }
                        messagesSnapshotCache.keys.removeAll { it.projectId == pid }
                        chatLastAccess.keys.removeAll { it.projectId == pid }
                    }
                }
            }
        }

        if (messagesCache.size > effectiveBudget.maxCachedChats) {
            val overflowChats = messagesCache.size - effectiveBudget.maxCachedChats
            val victims = messagesCache.keys
                .filter { key ->
                    key !in dirtyChatKeys &&
                        !(key.projectId == keepProjectId && (keepChatId == null || key.chatId == keepChatId))
                }
                .sortedBy { chatLastAccess[it] ?: 0L }
                .take(overflowChats)
            victims.forEach { key ->
                synchronized(projectLock(key.projectId)) {
                    val stillDirty = synchronized(pendingWriteLock) { key in pendingMessageWrites }
                    if (!stillDirty) {
                        messagesCache.remove(key)
                        messagesSnapshotCache.remove(key)
                        chatLastAccess.remove(key)
                        if (indexCache[key.projectId]?.activeChatId == key.chatId) {
                            snapshotCache.remove(key.projectId)
                        }
                    }
                }
            }
        }
    }

    private fun newChatId(): String = "chat-${UUID.randomUUID().toString().take(12)}"

    private fun loadExistingProjectIndexLocked(
        projectId: String,
        legacyTitle: String,
        checkCancelled: () -> Unit = {},
    ): ProjectIndexState? {
        checkCancelled()
        indexCache[projectId]?.let { return it }
        val isPendingDelete = synchronized(pendingWriteLock) { projectId in pendingProjectDeletes }
        if (isPendingDelete) return null

        val indexFile = indexFileLocked(projectId, createDir = false)
        if (indexFile.isFile) {
            val parsed = parseIndexFile(projectId, indexFile)
            if (parsed != null && (parsed.sessions.isNotEmpty() || parsed.taskOwners.isNotEmpty())) {
                if (parsed.sessions.isNotEmpty() && parsed.sessions.none { it.chatId == parsed.activeChatId }) {
                    parsed.activeChatId = parsed.sessions.first().chatId
                }
                indexCache[projectId] = parsed
                touchProject(projectId)
                return parsed
            }
        }

        // First initialization for this project: migrate legacy `.orqen_chat.json` using the
        // streaming bounded parser so even a multi-megabyte legacy file cannot OOM or stall.
        val legacyFile = runCatching { legacyChatFileProvider(projectId) }.getOrNull()
        val legacyMessages = if (legacyFile != null && legacyFile.isFile) {
            ChatHistoryStorageGuard.streamParseMessagesFile(
                file = legacyFile,
                maxMessages = effectiveMaxMessages,
                budget = effectiveBudget,
                checkCancelled = checkCancelled,
            ).messages
        } else {
            emptyList()
        }
        if (legacyMessages.isEmpty()) {
            return null
        }

        val firstUserMsg = legacyMessages.firstOrNull { it.isUser }
        val lastMsg = legacyMessages.last()
        val resolvedTitle = firstUserMsg?.let {
            ProjectChatSession.deriveTitleFromUserMessage(it.text, fallback = legacyTitle)
        } ?: legacyTitle
        val initialSession = ProjectChatSession(
            chatId = ProjectChatSession.LEGACY_CHAT_ID,
            projectId = projectId,
            title = resolvedTitle,
            createdAtMillis = legacyMessages.first().timestamp,
            updatedAtMillis = lastMsg.timestamp,
            messageCount = legacyMessages.size,
            lastMessagePreview = ProjectChatSession.derivePreview(lastMsg.text),
        )

        val created = ProjectIndexState(
            activeChatId = initialSession.chatId,
            sessions = mutableListOf(initialSession),
        )
        indexCache[projectId] = created
        val key = ProjectChatSessionKey(projectId, initialSession.chatId)
        val trimmedLegacy = legacyMessages.takeLast(effectiveMaxMessages).toMutableList()
        val immutableLegacy = trimmedLegacy.toList()
        messagesCache[key] = trimmedLegacy
        messagesSnapshotCache[key] = immutableLegacy
        touchChat(key)
        publishActiveSnapshotLocked(projectId, created, immutableLegacy)
        persistMessagesLocked(projectId, initialSession.chatId, immutableLegacy)
        persistIndexLocked(projectId, created)
        return created
    }

    private fun loadOrPrepareProjectIndexLocked(
        projectId: String,
        defaultTitle: String,
        legacyTitle: String,
        checkCancelled: () -> Unit = {},
    ): ProjectIndexState {
        val cleanDefault = defaultTitle.trim().ifBlank { ProjectChatSession.DEFAULT_CHAT_TITLE }
        loadExistingProjectIndexLocked(projectId, legacyTitle, checkCancelled)?.let { existing ->
            if (existing.sessions.isEmpty() && cleanDefault != ProjectChatSession.DEFAULT_CHAT_TITLE) {
                existing.defaultTitle = cleanDefault
            }
            return existing
        }

        // Fresh project with no saved chats or legacy messages: prepare an in-memory active chat ID
        // without creating a phantom history session or writing files to disk.
        val fresh = ProjectIndexState(
            activeChatId = newChatId(),
            sessions = mutableListOf(),
            defaultTitle = cleanDefault,
        )
        indexCache[projectId] = fresh
        touchProject(projectId)
        return fresh
    }

    private fun loadMessagesLocked(projectId: String, chatId: String, checkCancelled: () -> Unit = {}): MutableList<GroupChatMessage> {
        checkCancelled()
        val key = ProjectChatSessionKey(projectId, chatId)
        messagesCache[key]?.let {
            touchChat(key)
            return it
        }
        val file = messagesFileLocked(projectId, chatId, createDir = false)
        val loadResult = if (file.isFile) {
            ChatHistoryStorageGuard.streamParseMessagesFile(
                file = file,
                maxMessages = effectiveMaxMessages,
                budget = effectiveBudget,
                checkCancelled = checkCancelled,
            )
        } else {
            null
        }
        val loaded = loadResult?.messages?.toMutableList() ?: mutableListOf()
        val immutable = loaded.toList()
        messagesCache[key] = loaded
        messagesSnapshotCache[key] = immutable
        touchChat(key)
        // Automatically shrink bloated/corrupt-tail files on disk so future opens are instant.
        if (loadResult != null && loadResult.needsDiskCompaction) {
            persistMessagesLocked(projectId, chatId, immutable)
        }
        return loaded
    }

    private fun sortedSessionsLocked(state: ProjectIndexState): List<ProjectChatSession> =
        state.sessions.sortedWith(
            compareByDescending<ProjectChatSession> { it.updatedAtMillis }
                .thenByDescending { it.createdAtMillis },
        )

    private fun safeProjectDirLocked(projectId: String, create: Boolean): File {
        val safeProj = ProjectChatSessionKey.sanitizeSegment(projectId)
        val rootCanonical = sessionsRootDir.canonicalFile
        val dir = File(rootCanonical, safeProj).canonicalFile
        require(dir.path == rootCanonical.path || dir.path.startsWith(rootCanonical.path + File.separator)) {
            "Invalid project directory outside sessions root"
        }
        if (create && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun indexFileLocked(projectId: String, createDir: Boolean): File {
        val dir = safeProjectDirLocked(projectId, create = createDir)
        return File(dir, "index.json")
    }

    private fun messagesFileLocked(projectId: String, chatId: String, createDir: Boolean): File {
        val dir = safeProjectDirLocked(projectId, create = createDir)
        val safeChat = ProjectChatSessionKey.sanitizeSegment(chatId)
        val target = File(dir, "chat_$safeChat.json").canonicalFile
        require(target.path.startsWith(dir.path + File.separator)) {
            "Invalid chat file outside project directory"
        }
        return target
    }

    private fun persistIndexLocked(projectId: String, state: ProjectIndexState) {
        val snapshot = IndexWriteSnapshot(
            projectId = projectId,
            activeChatId = state.activeChatId,
            sessions = sortedSessionsLocked(state),
            taskOwners = LinkedHashMap(state.taskOwners),
        )
        val exec = writer
        if (exec != null) {
            synchronized(pendingWriteLock) {
                pendingProjectDeletes.remove(projectId)
                pendingIndexWrites[projectId] = snapshot
            }
            scheduleBackgroundFlushLocked(exec)
        } else {
            writeIndexSnapshotToDisk(snapshot)
        }
    }

    private fun persistMessagesLocked(projectId: String, chatId: String, messages: List<GroupChatMessage>) {
        val snapshot = messages.takeLast(effectiveMaxMessages).toList()
        val exec = writer
        if (exec != null) {
            val key = ProjectChatSessionKey(projectId, chatId)
            synchronized(pendingWriteLock) {
                pendingProjectDeletes.remove(projectId)
                pendingMessageWrites[key] = snapshot
            }
            scheduleBackgroundFlushLocked(exec)
        } else {
            writeMessagesSnapshotToDisk(projectId, chatId, snapshot)
        }
    }

    private fun scheduleBackgroundFlushLocked(exec: ExecutorService) {
        if (flushQueued.compareAndSet(false, true)) {
            drainPendingWritesAsync(exec)
        }
    }

    private fun drainPendingWritesAsync(exec: ExecutorService) {
        runCatching {
            exec.execute {
                while (true) {
                    val deletes: List<String>
                    val messageBatch: List<Pair<ProjectChatSessionKey, List<GroupChatMessage>>>
                    val indexBatch: List<IndexWriteSnapshot>
                    synchronized(pendingWriteLock) {
                        flushQueued.set(false)
                        if (pendingProjectDeletes.isEmpty() && pendingMessageWrites.isEmpty() && pendingIndexWrites.isEmpty()) {
                            return@execute
                        }
                        deletes = pendingProjectDeletes.toList()
                        pendingProjectDeletes.clear()
                        messageBatch = pendingMessageWrites.entries.map { it.key to it.value }
                        pendingMessageWrites.clear()
                        indexBatch = pendingIndexWrites.values.toList()
                        pendingIndexWrites.clear()
                    }
                    deletes.forEach { projId ->
                        runCatching {
                            val dir = safeProjectDirLocked(projId, create = false)
                            if (dir.exists()) dir.deleteRecursively()
                        }
                    }
                    messageBatch.forEach { (key, msgs) ->
                        writeMessagesSnapshotToDisk(key.projectId, key.chatId, msgs)
                    }
                    indexBatch.forEach { idxSnap ->
                        writeIndexSnapshotToDisk(idxSnap)
                    }
                    synchronized(pendingWriteLock) {
                        if (pendingProjectDeletes.isEmpty() && pendingMessageWrites.isEmpty() && pendingIndexWrites.isEmpty()) {
                            return@execute
                        }
                    }
                }
            }
        }
    }

    private fun writeIndexSnapshotToDisk(snapshot: IndexWriteSnapshot) {
        runCatching {
            val file = indexFileLocked(snapshot.projectId, createDir = true)
            val arr = JSONArray()
            snapshot.sessions.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("chatId", s.chatId)
                        .put("projectId", s.projectId)
                        .put("title", s.title)
                        .put("createdAtMillis", s.createdAtMillis)
                        .put("updatedAtMillis", s.updatedAtMillis)
                        .put("messageCount", s.messageCount)
                        .put("lastMessagePreview", s.lastMessagePreview),
                )
            }
            val taskOwnersObj = JSONObject()
            snapshot.taskOwners.forEach { (tid, cid) ->
                if (tid.isNotBlank() && cid.isNotBlank()) {
                    taskOwnersObj.put(tid, cid)
                }
            }
            val root = JSONObject()
                .put("version", 1)
                .put("projectId", snapshot.projectId)
                .put("activeChatId", snapshot.activeChatId)
                .put("sessions", arr)
                .put("taskOwners", taskOwnersObj)
            atomicWriteText(file, root.toString())
        }
    }

    private fun writeMessagesSnapshotToDisk(projectId: String, chatId: String, snapshot: List<GroupChatMessage>) {
        runCatching {
            val file = messagesFileLocked(projectId, chatId, createDir = true)
            val arr = JSONArray()
            snapshot.forEach { msg ->
                arr.put(
                    JSONObject().apply {
                        put("id", msg.id)
                        put("senderSlot", msg.senderSlot?.id.orEmpty())
                        put("senderName", msg.senderName)
                        put("isUser", msg.isUser)
                        put("text", msg.text)
                        put("timestamp", msg.timestamp)
                        put("messageType", msg.messageType.name)
                        put("relatedTaskId", msg.relatedTaskId.orEmpty())
                        put("relatedFilePath", msg.relatedFilePath.orEmpty())
                        put("relatedCommitSha", msg.relatedCommitSha.orEmpty())
                        put("workStatus", msg.workStatus.orEmpty())
                        put("workDetails", JSONArray(msg.workDetails))
                        put("imagePaths", JSONArray(msg.imagePaths))
                        put("suggestedTaskPrompt", msg.suggestedTaskPrompt.orEmpty())
                        put("apkFilePath", msg.apkFilePath.orEmpty())
                    },
                )
            }
            atomicWriteText(file, arr.toString())
        }
    }

    private fun parseIndexFile(projectId: String, file: File): ProjectIndexState? = runCatching {
        val root = JSONObject(file.readText())
        val activeChatId = root.optString("activeChatId").trim()
        val arr = root.optJSONArray("sessions") ?: JSONArray()
        val sessions = mutableListOf<ProjectChatSession>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val cid = obj.optString("chatId").trim()
            if (cid.isBlank()) continue
            val created = obj.optLong("createdAtMillis", System.currentTimeMillis())
            sessions += ProjectChatSession(
                chatId = cid,
                projectId = projectId,
                title = obj.optString("title").ifBlank { ProjectChatSession.DEFAULT_CHAT_TITLE },
                createdAtMillis = created,
                updatedAtMillis = obj.optLong("updatedAtMillis", created),
                messageCount = obj.optInt("messageCount", 0),
                lastMessagePreview = obj.optString("lastMessagePreview"),
            )
        }
        val taskOwners = LinkedHashMap<String, String>()
        root.optJSONObject("taskOwners")?.let { ownersObj ->
            val keys = ownersObj.keys()
            while (keys.hasNext()) {
                val tid = keys.next().trim()
                val cid = ownersObj.optString(tid).trim()
                if (tid.isNotBlank() && cid.isNotBlank()) {
                    taskOwners[tid] = cid
                }
            }
        }
        if (sessions.isEmpty() && taskOwners.isEmpty()) return null
        val resolvedActive = if (sessions.isNotEmpty()) {
            activeChatId.takeIf { id -> sessions.any { it.chatId == id } } ?: sessions.first().chatId
        } else {
            activeChatId.ifBlank { newChatId() }
        }
        ProjectIndexState(activeChatId = resolvedActive, sessions = sessions, taskOwners = taskOwners)
    }.getOrNull()

    private fun atomicWriteText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES_PER_CHAT = 200
    }
}

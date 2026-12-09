package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentSlot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin, crash-safe persistent store managing multiple isolated chat sessions per Team Project.
 *
 * Storage layout (outside the project's git/workspace tree so workspace files stay clean):
 * - `<sessionsRootDir>/<safeProjectId>/index.json`
 * - `<sessionsRootDir>/<safeProjectId>/chat_<safeChatId>.json`
 *
 * Guarantees:
 * - Every read and write is keyed strictly by `(projectId, chatId)`.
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
) {
    private data class ProjectIndexState(
        var activeChatId: String,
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

    private val lock = Any()
    private val indexCache = mutableMapOf<String, ProjectIndexState>()
    private val messagesCache = mutableMapOf<ProjectChatSessionKey, MutableList<GroupChatMessage>>()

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

    /**
     * Pure in-memory O(1) check whether [projectId] is already warm in RAM.
     * Never performs disk I/O.
     */
    fun hasCachedProject(projectId: String): Boolean = synchronized(lock) {
        indexCache.containsKey(projectId)
    }

    /**
     * Pure in-memory fast-path for instant project re-entry: returns the active [ProjectChatSnapshot]
     * if [projectId]'s index and active chat messages are already cached in RAM, or `null` if disk
     * loading is required. Never performs disk I/O, so it is safe to call synchronously on the
     * Android Main Thread to prevent empty-chat flashes when exiting and re-entering a project.
     */
    fun peekCachedSnapshot(projectId: String): ProjectChatSnapshot? = synchronized(lock) {
        val state = indexCache[projectId] ?: return@synchronized null
        val activeSessionExists = state.sessions.any { it.chatId == state.activeChatId }
        val activeMessages = if (activeSessionExists) {
            messagesCache[ProjectChatSessionKey(projectId, state.activeChatId)]?.toList()
                ?: return@synchronized null
        } else {
            emptyList()
        }
        ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = state.activeChatId,
            activeMessages = activeMessages,
        )
    }

    /**
     * Pure in-memory fast-path for switching to [chatId] when its messages are already cached.
     * Updates `activeChatId` in memory (and schedules async index persistence if enabled) without
     * blocking on disk reads; returns `null` if [projectId] or [chatId] must be loaded from disk.
     */
    fun peekCachedChatSnapshot(projectId: String, chatId: String): ProjectChatSnapshot? = synchronized(lock) {
        val state = indexCache[projectId] ?: return@synchronized null
        val target = state.sessions.firstOrNull { it.chatId == chatId && it.projectId == projectId }
            ?: return@synchronized null
        val cachedMessages = messagesCache[ProjectChatSessionKey(projectId, target.chatId)]?.toList()
            ?: return@synchronized null
        if (state.activeChatId != target.chatId) {
            state.activeChatId = target.chatId
            persistIndexLocked(projectId, state)
        }
        ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = target.chatId,
            activeMessages = cachedMessages,
        )
    }

    /**
     * Pure in-memory lookup of cached messages for `(projectId, chatId)`.
     * Returns `null` on cache miss so callers can load on `Dispatchers.IO`.
     */
    fun peekCachedMessages(projectId: String, chatId: String): List<GroupChatMessage>? = synchronized(lock) {
        val state = indexCache[projectId] ?: return@synchronized null
        if (state.sessions.none { it.chatId == chatId && it.projectId == projectId }) {
            return@synchronized emptyList()
        }
        messagesCache[ProjectChatSessionKey(projectId, chatId)]?.toList()
    }

    /**
     * Pure in-memory lookup of the cached active chat ID for [projectId], or `null` if not loaded.
     */
    fun peekCachedActiveChatId(projectId: String): String? = synchronized(lock) {
        indexCache[projectId]?.activeChatId
    }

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
    ): ProjectChatSnapshot = synchronized(lock) {
        val state = loadOrPrepareProjectIndexLocked(projectId, defaultTitle, legacyTitle)
        val activeMessages = if (state.sessions.any { it.chatId == state.activeChatId }) {
            loadMessagesLocked(projectId, state.activeChatId).toList()
        } else {
            emptyList()
        }
        ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = state.activeChatId,
            activeMessages = activeMessages,
        )
    }

    fun createNewChat(
        projectId: String,
        title: String = ProjectChatSession.DEFAULT_CHAT_TITLE,
        nowMillis: Long = System.currentTimeMillis(),
    ): ProjectChatSnapshot = synchronized(lock) {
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
        persistMessagesLocked(projectId, newSession.chatId, emptyList())
        persistIndexLocked(projectId, state)
        ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = newSession.chatId,
            activeMessages = emptyList(),
        )
    }

    fun switchChat(projectId: String, chatId: String): ProjectChatSnapshot? = synchronized(lock) {
        val state = loadExistingProjectIndexLocked(projectId, ProjectChatSession.LEGACY_CHAT_TITLE)
            ?: return@synchronized null
        val target = state.sessions.firstOrNull { it.chatId == chatId && it.projectId == projectId }
            ?: return@synchronized null
        state.activeChatId = target.chatId
        persistIndexLocked(projectId, state)
        val messages = loadMessagesLocked(projectId, target.chatId).toList()
        ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = target.chatId,
            activeMessages = messages,
        )
    }

    fun getActiveChatId(
        projectId: String,
        defaultTitle: String = ProjectChatSession.DEFAULT_CHAT_TITLE,
    ): String = synchronized(lock) {
        loadOrPrepareProjectIndexLocked(projectId, defaultTitle, ProjectChatSession.LEGACY_CHAT_TITLE).activeChatId
    }

    fun listSessions(projectId: String): List<ProjectChatSession> = synchronized(lock) {
        val state = loadExistingProjectIndexLocked(projectId, ProjectChatSession.LEGACY_CHAT_TITLE)
            ?: return@synchronized emptyList()
        sortedSessionsLocked(state)
    }

    fun getMessages(projectId: String, chatId: String): List<GroupChatMessage> = synchronized(lock) {
        val state = loadExistingProjectIndexLocked(projectId, ProjectChatSession.LEGACY_CHAT_TITLE)
            ?: return@synchronized emptyList()
        if (state.sessions.none { it.chatId == chatId && it.projectId == projectId }) {
            return@synchronized emptyList()
        }
        loadMessagesLocked(projectId, chatId).toList()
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
    ): String? = synchronized(lock) {
        val cleanProject = projectId.trim()
        val cleanTask = taskId.trim()
        val cleanChat = chatId.trim()
        if (cleanProject.isBlank() || cleanTask.isBlank() || cleanChat.isBlank()) return@synchronized null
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

    fun getTaskOwnerChatId(projectId: String, taskId: String?): String? = synchronized(lock) {
        val cleanProject = projectId.trim()
        val cleanTask = taskId?.trim().orEmpty()
        if (cleanProject.isBlank() || cleanTask.isBlank()) return@synchronized null
        val state = loadExistingProjectIndexLocked(
            cleanProject,
            ProjectChatSession.LEGACY_CHAT_TITLE,
        ) ?: return@synchronized null
        state.taskOwners[cleanTask]?.trim()?.takeIf { it.isNotBlank() }
    }

    fun getTaskOwners(projectId: String): Map<String, String> = synchronized(lock) {
        val cleanProject = projectId.trim()
        if (cleanProject.isBlank()) return@synchronized emptyMap()
        val state = loadExistingProjectIndexLocked(
            cleanProject,
            ProjectChatSession.LEGACY_CHAT_TITLE,
        ) ?: return@synchronized emptyMap()
        LinkedHashMap(state.taskOwners)
    }

    fun appendMessage(
        projectId: String,
        chatId: String,
        message: GroupChatMessage,
        nowMillis: Long = message.timestamp,
    ): AppendChatMessageResult = synchronized(lock) {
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

        val list = loadMessagesLocked(projectId, chatId)
        list.add(message)
        if (list.size > maxMessagesPerChat) {
            val trimmed = list.takeLast(maxMessagesPerChat).toMutableList()
            messagesCache[ProjectChatSessionKey(projectId, chatId)] = trimmed
        }
        val finalList = messagesCache[ProjectChatSessionKey(projectId, chatId)] ?: list

        val updatedTitle = if (message.isUser && ProjectChatSession.isDefaultTitle(currentSession.title)) {
            ProjectChatSession.deriveTitleFromUserMessage(message.text, fallback = currentSession.title)
        } else {
            currentSession.title
        }
        val updatedSession = currentSession.copy(
            title = updatedTitle,
            updatedAtMillis = maxOf(currentSession.updatedAtMillis, nowMillis),
            messageCount = finalList.size,
            lastMessagePreview = ProjectChatSession.derivePreview(message.text),
        )
        val replaceIdx = state.sessions.indexOfFirst { it.chatId == chatId }
        if (replaceIdx >= 0) {
            state.sessions[replaceIdx] = updatedSession
        }

        persistMessagesLocked(projectId, chatId, finalList)
        persistIndexLocked(projectId, state)

        AppendChatMessageResult(
            projectId = projectId,
            chatId = chatId,
            message = message,
            updatedChatMessages = finalList.toList(),
            updatedSessions = sortedSessionsLocked(state),
            activeChatId = state.activeChatId,
            belongsToActiveChat = (state.activeChatId == chatId),
        )
    }

    fun clearChat(projectId: String, chatId: String, nowMillis: Long = System.currentTimeMillis()): ProjectChatSnapshot = synchronized(lock) {
        val state = loadOrPrepareProjectIndexLocked(
            projectId,
            ProjectChatSession.DEFAULT_CHAT_TITLE,
            ProjectChatSession.LEGACY_CHAT_TITLE,
        )
        val key = ProjectChatSessionKey(projectId, chatId)
        messagesCache[key] = mutableListOf()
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
        ProjectChatSnapshot(
            projectId = projectId,
            sessions = sortedSessionsLocked(state),
            activeChatId = state.activeChatId,
            activeMessages = activeMessages,
        )
    }

    fun deleteProjectData(projectId: String) = synchronized(lock) {
        indexCache.remove(projectId)
        messagesCache.keys.removeAll { it.projectId == projectId }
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

    fun evictInMemoryCache(keepProjectId: String?, keepChatId: String?) = synchronized(lock) {
        val dirtyProjects: Set<String>
        val dirtyChatKeys: Set<ProjectChatSessionKey>
        synchronized(pendingWriteLock) {
            dirtyProjects = pendingIndexWrites.keys.toSet() + pendingMessageWrites.keys.map { it.projectId }.toSet()
            dirtyChatKeys = pendingMessageWrites.keys.toSet()
        }
        val inactiveProjects = indexCache.keys.filter { it != keepProjectId && it !in dirtyProjects }
        inactiveProjects.forEach { indexCache.remove(it) }
        val inactiveKeys = messagesCache.keys.filter { key ->
            key !in dirtyChatKeys &&
                (key.projectId != keepProjectId || (keepChatId != null && key.chatId != keepChatId))
        }
        inactiveKeys.forEach { messagesCache.remove(it) }
    }

    private fun newChatId(): String = "chat-${UUID.randomUUID().toString().take(12)}"

    private fun loadExistingProjectIndexLocked(
        projectId: String,
        legacyTitle: String,
    ): ProjectIndexState? {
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
                return parsed
            }
        }

        // First initialization for this project: migrate legacy `.orqen_chat.json` only if it contains messages.
        val legacyFile = runCatching { legacyChatFileProvider(projectId) }.getOrNull()
        val legacyMessages = if (legacyFile != null && legacyFile.isFile) {
            parseMessagesJson(legacyFile)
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
        val trimmedLegacy = legacyMessages.takeLast(maxMessagesPerChat).toMutableList()
        messagesCache[key] = trimmedLegacy
        persistMessagesLocked(projectId, initialSession.chatId, trimmedLegacy)
        persistIndexLocked(projectId, created)
        return created
    }

    private fun loadOrPrepareProjectIndexLocked(
        projectId: String,
        defaultTitle: String,
        legacyTitle: String,
    ): ProjectIndexState {
        val cleanDefault = defaultTitle.trim().ifBlank { ProjectChatSession.DEFAULT_CHAT_TITLE }
        loadExistingProjectIndexLocked(projectId, legacyTitle)?.let { existing ->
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
        return fresh
    }

    private fun loadMessagesLocked(projectId: String, chatId: String): MutableList<GroupChatMessage> {
        val key = ProjectChatSessionKey(projectId, chatId)
        messagesCache[key]?.let { return it }
        val file = messagesFileLocked(projectId, chatId, createDir = false)
        val loaded = if (file.isFile) parseMessagesJson(file).toMutableList() else mutableListOf()
        messagesCache[key] = loaded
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
        val snapshot = messages.takeLast(maxMessagesPerChat).toList()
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

    private fun parseMessagesJson(file: File): List<GroupChatMessage> = runCatching {
        val raw = file.readText()
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        val loaded = mutableListOf<GroupChatMessage>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val slotId = obj.optString("senderSlot").takeIf { it.isNotBlank() && it != "null" }
            val slot = slotId?.let { AgentSlot.fromId(it) }
            val typeName = obj.optString("messageType", GroupMessageType.NORMAL.name)
            val msgType = runCatching { GroupMessageType.valueOf(typeName) }.getOrDefault(GroupMessageType.NORMAL)
            val details = mutableListOf<String>()
            obj.optJSONArray("workDetails")?.let { dArr ->
                for (j in 0 until dArr.length()) details += dArr.optString(j)
            }
            val imgs = mutableListOf<String>()
            obj.optJSONArray("imagePaths")?.let { iArr ->
                for (j in 0 until iArr.length()) imgs += iArr.optString(j)
            }
            loaded += GroupChatMessage(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                senderSlot = slot,
                senderName = obj.optString("senderName"),
                isUser = obj.optBoolean("isUser", slot == null),
                text = obj.optString("text"),
                timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                messageType = msgType,
                relatedTaskId = obj.optString("relatedTaskId").takeIf { it.isNotBlank() },
                relatedFilePath = obj.optString("relatedFilePath").takeIf { it.isNotBlank() },
                relatedCommitSha = obj.optString("relatedCommitSha").takeIf { it.isNotBlank() },
                workStatus = obj.optString("workStatus").takeIf { it.isNotBlank() },
                workDetails = details,
                imagePaths = imgs,
                suggestedTaskPrompt = obj.optString("suggestedTaskPrompt").takeIf { it.isNotBlank() },
                apkFilePath = obj.optString("apkFilePath").takeIf { it.isNotBlank() },
            )
        }
        loaded
    }.getOrDefault(emptyList())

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

package com.jarves.mh.multiagent.chat

import android.content.Context
import com.jarves.mh.multiagent.model.AgentSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class GroupMessageType {
    NORMAL,
    TASK_ASSIGNMENT,
    PROGRESS_UPDATE,
    COMPLETION_REPORT,
    BUG_REPORT,
    REVIEW_REQUEST,
    APPROVAL,
    SYSTEM,
}

data class GroupChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val senderSlot: AgentSlot?, // null = User
    val senderName: String,
    val isUser: Boolean = (senderSlot == null),
    val text: String,
    val messageType: GroupMessageType = GroupMessageType.NORMAL,
    val relatedTaskId: String? = null,
    val relatedFilePath: String? = null,
    val relatedCommitSha: String? = null,
    val workStatus: String? = null,
    val workDetails: List<String> = emptyList(),
    val imagePaths: List<String> = emptyList(),
    val suggestedTaskPrompt: String? = null,
    val apkFilePath: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

class TeamChatManager(
    context: Context,
    private val teamId: String,
    /**
     * When true, initial SharedPreferences JSON hydration and subsequent coalesced writes run on
     * a single low-priority background daemon thread instead of stalling the Android Main Thread
     * on startup or triggering SharedPreferences `QueuedWork.waitToFinish()` ANRs during `onPause`.
     */
    private val asyncPersistence: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences("orqen_team_chat_$teamId", Context.MODE_PRIVATE)
    }

    private val stateLock = Any()
    private val _messages = MutableStateFlow<List<GroupChatMessage>>(emptyList())
    val messages: StateFlow<List<GroupChatMessage>> = _messages.asStateFlow()

    private val pendingSaveSnapshot = AtomicReference<List<GroupChatMessage>?>(null)
    private val pendingClear = AtomicBoolean(false)
    private val saveQueued = AtomicBoolean(false)
    private var clearedLocally = false
    private val writer: ExecutorService? = if (asyncPersistence) {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "orqen-team-chat-mgr").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
    } else {
        null
    }

    init {
        val exec = writer
        if (exec != null) {
            runCatching { exec.execute { hydrateFromPrefsAsync() } }
        } else {
            loadHistorySync()
        }
    }

    private fun hydrateFromPrefsAsync() {
        val loaded = parsePersistedHistory()
        synchronized(stateLock) {
            if (clearedLocally) return
            val existing = _messages.value
            val merged = if (existing.isEmpty()) {
                loaded
            } else {
                val existingIds = existing.mapTo(HashSet(existing.size)) { it.id }
                (loaded.filter { it.id !in existingIds } + existing).takeLast(MAX_PERSISTED_MESSAGES)
            }
            _messages.value = merged
        }
    }

    private fun loadHistorySync() {
        synchronized(stateLock) {
            _messages.value = parsePersistedHistory()
        }
    }

    private fun parsePersistedHistory(): List<GroupChatMessage> {
        val raw = runCatching { prefs.getString("chat_history", null) }.getOrNull()
        val list = mutableListOf<GroupChatMessage>()
        if (raw != null && raw.length <= MAX_PREFS_JSON_CHARS) {
            try {
                val array = JSONArray(raw)
                val startIdx = (array.length() - MAX_PERSISTED_MESSAGES).coerceAtLeast(0)
                for (i in startIdx until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val slotStr = obj.optString("senderSlot", "").takeIf { it.isNotBlank() && it != "null" }
                    val slot = slotStr?.let { AgentSlot.fromId(it) }
                    val type = runCatching { GroupMessageType.valueOf(obj.optString("messageType", GroupMessageType.NORMAL.name)) }
                        .getOrDefault(GroupMessageType.NORMAL)
                    val detailsArr = obj.optJSONArray("workDetails")
                    val details = buildList {
                        if (detailsArr != null) {
                            val dStart = (detailsArr.length() - ChatStorageBudget.DEFAULT_MAX_WORK_DETAIL_ENTRIES).coerceAtLeast(0)
                            for (j in dStart until detailsArr.length()) {
                                val s = detailsArr.optString(j)
                                if (s.isNotBlank()) add(ChatHistoryStorageGuard.boundText(s, ChatStorageBudget.DEFAULT_MAX_WORK_DETAIL_ENTRY_CHARS))
                            }
                        }
                    }
                    val imgArr = obj.optJSONArray("imagePaths")
                    val imgs = buildList {
                        if (imgArr != null) {
                            val iStart = (imgArr.length() - ChatStorageBudget.DEFAULT_MAX_IMAGE_PATHS).coerceAtLeast(0)
                            for (j in iStart until imgArr.length()) {
                                val s = imgArr.optString(j)
                                if (s.isNotBlank()) add(s)
                            }
                        }
                    }
                    val rawMsg = GroupChatMessage(
                        id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                        senderSlot = slot,
                        senderName = obj.optString("senderName"),
                        isUser = obj.optBoolean("isUser", slot == null),
                        text = obj.optString("text"),
                        messageType = type,
                        relatedTaskId = obj.optString("relatedTaskId").takeIf { it.isNotEmpty() },
                        relatedFilePath = obj.optString("relatedFilePath").takeIf { it.isNotEmpty() },
                        relatedCommitSha = obj.optString("relatedCommitSha").takeIf { it.isNotEmpty() },
                        workStatus = obj.optString("workStatus").takeIf { it.isNotEmpty() },
                        workDetails = details,
                        imagePaths = imgs,
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                    )
                    list.add(ChatHistoryStorageGuard.compactMessage(rawMsg).first)
                }
            } catch (_: Exception) { }
        }
        if (list.isEmpty()) {
            list.add(
                GroupChatMessage(
                    senderSlot = null,
                    senderName = "System",
                    isUser = false,
                    text = "AI Development Team created. Agent 01, 02, 03, 04 are ready in the shared workspace.",
                    messageType = GroupMessageType.SYSTEM,
                )
            )
        }
        return list
    }

    fun postMessage(
        senderSlot: AgentSlot?,
        senderName: String,
        text: String,
        messageType: GroupMessageType = GroupMessageType.NORMAL,
        relatedTaskId: String? = null,
        relatedFilePath: String? = null,
        relatedCommitSha: String? = null,
        workStatus: String? = null,
        workDetails: List<String> = emptyList(),
        imagePaths: List<String> = emptyList(),
        apkFilePath: String? = null,
    ): GroupChatMessage {
        val rawMsg = GroupChatMessage(
            senderSlot = senderSlot,
            senderName = senderName,
            isUser = (senderSlot == null),
            text = text,
            messageType = messageType,
            relatedTaskId = relatedTaskId,
            relatedFilePath = relatedFilePath,
            relatedCommitSha = relatedCommitSha,
            workStatus = workStatus,
            workDetails = workDetails,
            imagePaths = imagePaths,
            apkFilePath = apkFilePath,
        )
        val msg = ChatHistoryStorageGuard.compactMessage(rawMsg).first
        val snapshot: List<GroupChatMessage>
        synchronized(stateLock) {
            val current = _messages.value.toMutableList()
            current.add(msg)
            snapshot = if (current.size > MAX_PERSISTED_MESSAGES) {
                current.takeLast(MAX_PERSISTED_MESSAGES)
            } else {
                current.toList()
            }
            _messages.value = snapshot
        }
        schedulePersist(snapshot)
        return msg
    }

    fun getPrivateMessagesForAgent(slot: AgentSlot): List<GroupChatMessage> {
        return _messages.value.filter { it.senderSlot == slot || (it.isUser && it.text.contains("@${slot.defaultName}")) }
    }

    fun clearHistory() {
        synchronized(stateLock) {
            clearedLocally = true
            _messages.value = emptyList()
        }
        val exec = writer
        if (exec != null) {
            pendingSaveSnapshot.set(null)
            pendingClear.set(true)
            enqueueBackgroundFlush(exec)
        } else {
            runCatching { prefs.edit().remove("chat_history").apply() }
        }
    }

    fun flushPendingWrites() {
        val exec = writer ?: return
        enqueueBackgroundFlush(exec)
        runCatching { exec.submit {}.get() }
    }

    private fun schedulePersist(list: List<GroupChatMessage>) {
        val exec = writer
        if (exec != null) {
            pendingClear.set(false)
            pendingSaveSnapshot.set(list)
            enqueueBackgroundFlush(exec)
        } else {
            saveHistoryToPrefs(list)
        }
    }

    private fun enqueueBackgroundFlush(exec: ExecutorService) {
        if (saveQueued.compareAndSet(false, true)) {
            runCatching {
                exec.execute {
                    saveQueued.set(false)
                    if (pendingClear.getAndSet(false)) {
                        runCatching { prefs.edit().remove("chat_history").commit() }
                    }
                    val snap = pendingSaveSnapshot.getAndSet(null)
                    if (snap != null) {
                        saveHistoryToPrefs(snap, synchronousCommit = true)
                    }
                }
            }.onFailure { saveQueued.set(false) }
        }
    }

    private fun saveHistoryToPrefs(list: List<GroupChatMessage>, synchronousCommit: Boolean = false) {
        runCatching {
            val array = JSONArray()
            val trimmed = if (list.size > MAX_PERSISTED_MESSAGES) list.takeLast(MAX_PERSISTED_MESSAGES) else list
            for (m in trimmed) {
                val detailsArr = JSONArray()
                m.workDetails.forEach { detailsArr.put(it) }
                val imgArr = JSONArray()
                m.imagePaths.forEach { imgArr.put(it) }
                val obj = JSONObject()
                    .put("id", m.id)
                    .put("senderSlot", m.senderSlot?.id ?: "")
                    .put("senderName", m.senderName)
                    .put("isUser", m.isUser)
                    .put("text", m.text)
                    .put("messageType", m.messageType.name)
                    .put("relatedTaskId", m.relatedTaskId ?: "")
                    .put("relatedFilePath", m.relatedFilePath ?: "")
                    .put("relatedCommitSha", m.relatedCommitSha ?: "")
                    .put("workStatus", m.workStatus ?: "")
                    .put("workDetails", detailsArr)
                    .put("imagePaths", imgArr)
                    .put("timestamp", m.timestamp)
                array.put(obj)
            }
            val editor = prefs.edit().putString("chat_history", array.toString())
            if (synchronousCommit) editor.commit() else editor.apply()
        }
    }

    companion object {
        const val MAX_PERSISTED_MESSAGES = 200
        private const val MAX_PREFS_JSON_CHARS = 4 * 1024 * 1024
    }
}

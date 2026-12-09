package com.jarves.mh.multiagent.ui

import androidx.compose.ui.text.AnnotatedString
import com.jarves.mh.multiagent.chat.GroupChatMessage
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight, structurally-stable projection of an agent's display identity for chat rendering.
 *
 * Passing full [AgentState] lists into Compose `remember(...)` keys invalidates every visible
 * message bubble whenever any agent's live `activityState`, `isWorking`, or elapsed timestamp
 * ticks. Keying chat formatting on [AgentMentionIdentity] eliminates redundant regex formatting
 * storms during active agent execution and scrolling.
 */
data class AgentMentionIdentity(
    val slot: AgentSlot,
    val name: String,
)

/**
 * Progressive slice of a project's chat history so opening a chat with hundreds of messages
 * renders only the recent tail immediately on frame 0 without measuring or laying out the
 * entire history on the Android Main Thread.
 */
data class ChatMessageWindow(
    val visibleMessages: List<GroupChatMessage>,
    val hiddenCount: Int,
    val totalCount: Int,
    val nextVisibleCount: Int,
) {
    val canLoadMore: Boolean get() = hiddenCount > 0
}

/**
 * Precompiled regexes used by chat message rendering and file-path extraction.
 * Compiling regexes once avoids allocating 6+ `Pattern` instances per message bubble on every
 * recomposition or scroll pass.
 */
internal object ChatFormattingRegexes {
    val FILE_PATH = Regex(
        """(?<![A-Za-z0-9_])([A-Za-z0-9_\-./]+\.(?:kt|java|xml|html|css|js|ts|tsx|jsx|json|py|md|gradle|kts|yml|yaml|txt|sh|sql|vue|svelte|dart|swift|c|cpp|h|go|rs))(?![A-Za-z0-9_])""",
        RegexOption.IGNORE_CASE,
    )
    val MD_FILE_LINK = Regex("""\[([^\]]+)\]\(file:///[^)]+\)""")
    val BARE_FILE_URI = Regex("""\(?file:///([^\s)]+)\)?""")
    val REL_PATH = Regex("""(?<![:/\w])((?:\.?[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+\.[A-Za-z0-9]{1,8})""")
    val MULTI_NEWLINE = Regex("\n{3,}")
    val BOLD_SPAN = Regex("""\*\*([^*]+)\*\*""")
    val MENTION_TOKEN = Regex("""@(?:เจ้าของบริษัท|Agent\s*\d+|[^\s,:;()]+)""")
    val NUMBERED_LIST_ITEM = Regex("""^\d+[.)]\s+.+""")
    val NUMBERED_LIST_PREFIX = Regex("""^\d+[.)]\s+""")
}

/**
 * Pure-Kotlin UI rendering performance & smoothness utilities for chat history screens.
 */
object ChatRenderPerformance {
    const val INITIAL_VISIBLE_MESSAGES = 40
    const val LOAD_MORE_STEP = 40
    const val MAX_DISPLAY_MESSAGE_CHARS = 12_000
    const val MAX_FILE_EXTRACT_TEXT_CHARS = 8_000
    const val MAX_FILE_EXTRACT_WORK_DETAILS = 30
    const val MAX_FILE_EXTRACT_WORK_DETAIL_CHARS = 600
    const val MAX_EXTRACTED_FILES = 8
    const val MAX_FILE_LINK_SPANS = 48
    const val MAX_BOLD_SPANS = 64
    const val MAX_MENTION_SPANS = 48
    const val MAX_FORMATTED_CACHE_ENTRIES = 256

    private val hhmmFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }

    fun agentMentionIdentities(agents: List<AgentState>): List<AgentMentionIdentity> {
        if (agents.isEmpty()) return emptyList()
        return agents.map { AgentMentionIdentity(slot = it.config.slot, name = it.config.name) }
    }

    fun computeChatMessageWindow(
        messages: List<GroupChatMessage>,
        requestedVisibleCount: Int = INITIAL_VISIBLE_MESSAGES,
        loadMoreStep: Int = LOAD_MORE_STEP,
    ): ChatMessageWindow {
        val total = messages.size
        if (total == 0) {
            return ChatMessageWindow(
                visibleMessages = emptyList(),
                hiddenCount = 0,
                totalCount = 0,
                nextVisibleCount = requestedVisibleCount.coerceAtLeast(INITIAL_VISIBLE_MESSAGES),
            )
        }
        val safeRequested = requestedVisibleCount.coerceAtLeast(1)
        val safeStep = loadMoreStep.coerceAtLeast(1)
        if (total <= safeRequested) {
            return ChatMessageWindow(
                visibleMessages = messages,
                hiddenCount = 0,
                totalCount = total,
                nextVisibleCount = total,
            )
        }
        val startIdx = (total - safeRequested).coerceAtLeast(0)
        val visible = messages.subList(startIdx, total)
        val hidden = startIdx
        val nextCount = (safeRequested + safeStep).coerceAtMost(total)
        return ChatMessageWindow(
            visibleMessages = visible,
            hiddenCount = hidden,
            totalCount = total,
            nextVisibleCount = nextCount,
        )
    }

    /**
     * Bounds raw display text before running rich-text span formatting so an unusually huge
     * message (e.g. a 200 KB log dump) never stalls Compose text measurement on the Main Thread.
     */
    fun boundDisplayTextForFormatting(
        raw: String,
        maxChars: Int = MAX_DISPLAY_MESSAGE_CHARS,
    ): String {
        val safeMax = maxChars.coerceAtLeast(256)
        if (raw.length <= safeMax) return raw
        val omitted = raw.length - safeMax
        return raw.take(safeMax).trimEnd() + "\n… ($omitted more characters truncated for smooth display)"
    }

    /**
     * Extracts up to [maxFiles] referenced source paths from a message without scanning unbounded
     * text or megabytes of raw `workDetails` entries on the Main Thread.
     */
    fun extractMentionedFilesBounded(
        message: GroupChatMessage,
        maxFiles: Int = MAX_EXTRACTED_FILES,
    ): List<String> {
        val limit = maxFiles.coerceAtLeast(1)
        val found = linkedSetOf<String>()
        message.relatedFilePath?.trim()?.takeIf { it.isNotBlank() }?.let { found.add(it) }
        if (found.size >= limit) return found.toList()

        val textSlice = if (message.text.length > MAX_FILE_EXTRACT_TEXT_CHARS) {
            message.text.take(MAX_FILE_EXTRACT_TEXT_CHARS)
        } else {
            message.text
        }
        for (match in ChatFormattingRegexes.FILE_PATH.findAll(textSlice)) {
            val path = match.groupValues[1].trim().removePrefix("./")
            if (path.length in 3..120 && !path.startsWith("http")) {
                found.add(path)
                if (found.size >= limit) return found.toList()
            }
        }

        val boundedDetails = if (message.workDetails.size > MAX_FILE_EXTRACT_WORK_DETAILS) {
            message.workDetails.takeLast(MAX_FILE_EXTRACT_WORK_DETAILS)
        } else {
            message.workDetails
        }
        for (detail in boundedDetails) {
            val detailSlice = if (detail.length > MAX_FILE_EXTRACT_WORK_DETAIL_CHARS) {
                detail.take(MAX_FILE_EXTRACT_WORK_DETAIL_CHARS)
            } else {
                detail
            }
            for (match in ChatFormattingRegexes.FILE_PATH.findAll(detailSlice)) {
                val path = match.groupValues[1].trim().removePrefix("./")
                if (path.length in 3..120 && !path.startsWith("http")) {
                    found.add(path)
                    if (found.size >= limit) return found.toList()
                }
            }
        }
        return found.toList()
    }

    fun formatChatTimeHHmm(timestampMs: Long): String {
        val fmt = hhmmFormatter.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())
        return fmt.format(Date(timestampMs))
    }
}

/**
 * Bounded thread-safe LRU cache for formatted chat [AnnotatedString]s so scrolling up/down or
 * re-entering a project renders bubbles in O(1) without repeating regex formatting passes.
 */
class FormattedMessageCache(
    private val maxEntries: Int = ChatRenderPerformance.MAX_FORMATTED_CACHE_ENTRIES,
) {
    data class CacheKey(
        val messageId: String,
        val textLength: Int,
        val textHash: Int,
        val isUser: Boolean,
        val accentColorArgb: Long,
        val mentionIdentities: List<AgentMentionIdentity>,
    )

    private val lock = Any()
    private val lru = object : LinkedHashMap<CacheKey, AnnotatedString>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, AnnotatedString>?): Boolean =
            size > maxEntries
    }

    fun getOrPut(key: CacheKey, compute: () -> AnnotatedString): AnnotatedString {
        synchronized(lock) {
            lru[key]?.let { return it }
        }
        val computed = compute()
        synchronized(lock) {
            lru[key] = computed
        }
        return computed
    }

    fun size(): Int = synchronized(lock) { lru.size }

    fun clear() = synchronized(lock) { lru.clear() }
}

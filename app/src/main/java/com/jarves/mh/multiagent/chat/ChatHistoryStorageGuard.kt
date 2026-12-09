package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentSlot
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.Reader
import java.util.UUID

/**
 * Pure-Kotlin storage and memory budget governing persisted team chat history.
 *
 * Prevents unbounded per-message payloads (massive tool logs / workDetails dumps) and unbounded
 * multi-project RAM caches from triggering stop-the-world GC pauses, OOM crashes, or ANRs when
 * opening projects with long histories.
 */
data class ChatStorageBudget(
    val maxMessagesPerChat: Int = DEFAULT_MAX_MESSAGES_PER_CHAT,
    val maxMessageTextChars: Int = DEFAULT_MAX_MESSAGE_TEXT_CHARS,
    val maxWorkDetailEntries: Int = DEFAULT_MAX_WORK_DETAIL_ENTRIES,
    val maxWorkDetailEntryChars: Int = DEFAULT_MAX_WORK_DETAIL_ENTRY_CHARS,
    val maxImagePaths: Int = DEFAULT_MAX_IMAGE_PATHS,
    val maxCachedProjects: Int = DEFAULT_MAX_CACHED_PROJECTS,
    val maxCachedChats: Int = DEFAULT_MAX_CACHED_CHATS,
    val compactionTriggerBytes: Long = DEFAULT_COMPACTION_TRIGGER_BYTES,
) {
    init {
        require(maxMessagesPerChat > 0) { "maxMessagesPerChat must be > 0" }
        require(maxMessageTextChars >= 256) { "maxMessageTextChars must be >= 256" }
        require(maxWorkDetailEntries >= 0) { "maxWorkDetailEntries must be >= 0" }
        require(maxWorkDetailEntryChars >= 64) { "maxWorkDetailEntryChars must be >= 64" }
        require(maxImagePaths >= 0) { "maxImagePaths must be >= 0" }
        require(maxCachedProjects > 0) { "maxCachedProjects must be > 0" }
        require(maxCachedChats > 0) { "maxCachedChats must be > 0" }
        require(compactionTriggerBytes > 0L) { "compactionTriggerBytes must be > 0" }
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES_PER_CHAT = 200
        const val DEFAULT_MAX_MESSAGE_TEXT_CHARS = 65_536
        const val DEFAULT_MAX_WORK_DETAIL_ENTRIES = 40
        const val DEFAULT_MAX_WORK_DETAIL_ENTRY_CHARS = 1_024
        const val DEFAULT_MAX_IMAGE_PATHS = 32
        const val DEFAULT_MAX_CACHED_PROJECTS = 6
        const val DEFAULT_MAX_CACHED_CHATS = 12
        const val DEFAULT_COMPACTION_TRIGGER_BYTES = 512L * 1024L
        const val TRUNCATION_MARKER = "\n… [truncated for smooth performance]"
    }
}

/**
 * Structured outcome returned by [ChatHistoryStorageGuard.streamParseMessagesFile].
 */
data class ChatMessageLoadResult(
    val messages: List<GroupChatMessage>,
    val totalParsedCount: Int,
    val droppedOldCount: Int,
    val compactedMessageCount: Int,
    val needsDiskCompaction: Boolean,
)

/**
 * Pure-Kotlin streaming chat history reader & payload compactor.
 *
 * Key guarantees:
 * - Reads `chat_*.json` and legacy `.orqen_chat.json` via a 16 KiB [BufferedReader] without ever
 *   loading the entire file into a single [String] or allocating a whole-file `JSONArray` DOM.
 * - Retains only a bounded ring buffer (`ArrayDeque`) of the newest [maxMessages] entries in RAM.
 * - Truncates oversized string fields on the fly while streaming so even a multi-megabyte single
 *   message cannot trigger OutOfMemoryError or GC freezes.
 * - Tolerates trailing corruption/truncation cleanly, preserving all valid messages parsed before
 *   the corrupt tail instead of dropping the entire history.
 */
object ChatHistoryStorageGuard {
    private const val STREAM_BUFFER_BYTES = 16 * 1024
    private const val SHORT_FIELD_MAX_CHARS = 4_096

    /**
     * Bounds a single [GroupChatMessage] to [budget]. Returns the original instance unchanged
     * (zero allocations) when already within budget, paired with `wasCompacted = false`.
     */
    fun compactMessage(
        message: GroupChatMessage,
        budget: ChatStorageBudget = ChatStorageBudget(),
    ): Pair<GroupChatMessage, Boolean> {
        var changed = false

        val boundedText = if (message.text.length > budget.maxMessageTextChars) {
            changed = true
            boundString(message.text, budget.maxMessageTextChars)
        } else {
            message.text
        }

        val needsWorkDetailCompaction = message.workDetails.size > budget.maxWorkDetailEntries ||
            message.workDetails.any { it.length > budget.maxWorkDetailEntryChars }
        val boundedWorkDetails = if (needsWorkDetailCompaction) {
            changed = true
            val kept = if (message.workDetails.size > budget.maxWorkDetailEntries) {
                message.workDetails.takeLast(budget.maxWorkDetailEntries)
            } else {
                message.workDetails
            }
            kept.map { entry ->
                if (entry.length > budget.maxWorkDetailEntryChars) {
                    boundString(entry, budget.maxWorkDetailEntryChars)
                } else {
                    entry
                }
            }
        } else {
            message.workDetails
        }

        val boundedImagePaths = if (message.imagePaths.size > budget.maxImagePaths) {
            changed = true
            message.imagePaths.takeLast(budget.maxImagePaths)
        } else {
            message.imagePaths
        }

        val boundedPrompt = if ((message.suggestedTaskPrompt?.length ?: 0) > SHORT_FIELD_MAX_CHARS) {
            changed = true
            message.suggestedTaskPrompt?.let { boundString(it, SHORT_FIELD_MAX_CHARS) }
        } else {
            message.suggestedTaskPrompt
        }

        if (!changed) return message to false
        return message.copy(
            text = boundedText,
            workDetails = boundedWorkDetails,
            imagePaths = boundedImagePaths,
            suggestedTaskPrompt = boundedPrompt,
        ) to true
    }

    /**
     * Bounds an arbitrary text payload (used for solo chat compaction or auxiliary log fields).
     */
    fun boundText(text: String, maxChars: Int = ChatStorageBudget.DEFAULT_MAX_MESSAGE_TEXT_CHARS): String {
        if (text.length <= maxChars) return text
        return boundString(text, maxChars)
    }

    /**
     * Streams a JSON array of [GroupChatMessage] objects from [file] using constant memory
     * proportional to [maxMessages].
     */
    fun streamParseMessagesFile(
        file: File,
        maxMessages: Int = ChatStorageBudget.DEFAULT_MAX_MESSAGES_PER_CHAT,
        budget: ChatStorageBudget = ChatStorageBudget(maxMessagesPerChat = maxMessages),
        checkCancelled: () -> Unit = {},
    ): ChatMessageLoadResult {
        if (!file.isFile || file.length() <= 0L) {
            return ChatMessageLoadResult(
                messages = emptyList(),
                totalParsedCount = 0,
                droppedOldCount = 0,
                compactedMessageCount = 0,
                needsDiskCompaction = false,
            )
        }
        val fileLength = file.length()
        val effectiveLimit = maxMessages.coerceAtLeast(1)
        val ring = ArrayDeque<GroupChatMessage>(minOf(effectiveLimit, 64))
        var totalParsed = 0
        var droppedOld = 0
        var compactedCount = 0
        var encounteredMalformedTail = false

        runCatching {
            BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), STREAM_BUFFER_BYTES).use { reader ->
                val scanner = StreamingJsonScanner(reader, checkCancelled)
                if (!scanner.consumeExpected('[')) {
                    return@use
                }
                scanner.skipWhitespace()
                if (scanner.peek() == ']'.code) {
                    scanner.readChar()
                    return@use
                }
                while (true) {
                    scanner.skipWhitespace()
                    val next = scanner.peek()
                    if (next == -1) {
                        encounteredMalformedTail = true
                        break
                    }
                    if (next == ']'.code) {
                        scanner.readChar()
                        break
                    }
                    if (next == '{'.code) {
                        val parsed = parseMessageObject(scanner, budget)
                        if (parsed == null) {
                            encounteredMalformedTail = true
                            break
                        }
                        val (msg, wasCompacted) = parsed
                        totalParsed++
                        if (wasCompacted) compactedCount++
                        if (ring.size >= effectiveLimit) {
                            ring.removeFirst()
                            droppedOld++
                        }
                        ring.addLast(msg)
                    } else {
                        if (!scanner.skipValue()) {
                            encounteredMalformedTail = true
                            break
                        }
                    }

                    scanner.skipWhitespace()
                    when (scanner.peek()) {
                        ','.code -> scanner.readChar()
                        ']'.code -> {
                            scanner.readChar()
                            break
                        }
                        else -> {
                            encounteredMalformedTail = true
                            break
                        }
                    }
                }
            }
        }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }

        val needsCompaction = droppedOld > 0 ||
            compactedCount > 0 ||
            encounteredMalformedTail ||
            (fileLength >= budget.compactionTriggerBytes && ring.isNotEmpty())

        return ChatMessageLoadResult(
            messages = ring.toList(),
            totalParsedCount = totalParsed,
            droppedOldCount = droppedOld,
            compactedMessageCount = compactedCount,
            needsDiskCompaction = needsCompaction,
        )
    }

    private fun parseMessageObject(
        scanner: StreamingJsonScanner,
        budget: ChatStorageBudget,
    ): Pair<GroupChatMessage, Boolean>? {
        if (!scanner.consumeExpected('{')) return null
        var id: String? = null
        var senderSlotRaw: String? = null
        var senderName = ""
        var isUserSet = false
        var isUserValue = false
        var text = ""
        var timestampSet = false
        var timestamp = 0L
        var messageTypeRaw: String? = null
        var relatedTaskId: String? = null
        var relatedFilePath: String? = null
        var relatedCommitSha: String? = null
        var workStatus: String? = null
        var workDetails: List<String> = emptyList()
        var imagePaths: List<String> = emptyList()
        var suggestedTaskPrompt: String? = null
        var apkFilePath: String? = null
        var wasCompacted = false

        scanner.skipWhitespace()
        if (scanner.peek() == '}'.code) {
            scanner.readChar()
        } else {
            while (true) {
                scanner.skipWhitespace()
                if (scanner.peek() != '"'.code) return null
                val keyRes = scanner.readBoundedString(maxChars = 128) ?: return null
                val key = keyRes.value
                scanner.skipWhitespace()
                if (!scanner.consumeExpected(':')) return null
                scanner.skipWhitespace()

                when (key) {
                    "id" -> id = scanner.readNullableBoundedString(SHORT_FIELD_MAX_CHARS)?.value
                    "senderSlot" -> senderSlotRaw = scanner.readNullableBoundedString(128)?.value
                    "senderName" -> senderName = scanner.readNullableBoundedString(512)?.value.orEmpty()
                    "isUser" -> {
                        val b = scanner.readBooleanOrNull()
                        if (b != null) {
                            isUserSet = true
                            isUserValue = b
                        }
                    }
                    "text" -> {
                        val res = scanner.readNullableBoundedString(budget.maxMessageTextChars)
                        if (res != null) {
                            text = if (res.truncated) {
                                wasCompacted = true
                                appendTruncationMarker(res.value, budget.maxMessageTextChars)
                            } else {
                                res.value
                            }
                        }
                    }
                    "timestamp" -> {
                        val ts = scanner.readLongOrNull()
                        if (ts != null) {
                            timestampSet = true
                            timestamp = ts
                        }
                    }
                    "messageType" -> messageTypeRaw = scanner.readNullableBoundedString(128)?.value
                    "relatedTaskId" -> relatedTaskId = scanner.readNullableBoundedString(SHORT_FIELD_MAX_CHARS)?.value
                    "relatedFilePath" -> relatedFilePath = scanner.readNullableBoundedString(SHORT_FIELD_MAX_CHARS)?.value
                    "relatedCommitSha" -> relatedCommitSha = scanner.readNullableBoundedString(256)?.value
                    "workStatus" -> workStatus = scanner.readNullableBoundedString(512)?.value
                    "workDetails" -> {
                        val listRes = scanner.readBoundedStringArray(
                            maxEntries = budget.maxWorkDetailEntries,
                            maxEntryChars = budget.maxWorkDetailEntryChars,
                            keepTail = true,
                        ) ?: return null
                        workDetails = listRes.items
                        if (listRes.compacted) wasCompacted = true
                    }
                    "imagePaths" -> {
                        val listRes = scanner.readBoundedStringArray(
                            maxEntries = budget.maxImagePaths,
                            maxEntryChars = SHORT_FIELD_MAX_CHARS,
                            keepTail = true,
                        ) ?: return null
                        imagePaths = listRes.items
                        if (listRes.compacted) wasCompacted = true
                    }
                    "suggestedTaskPrompt" -> {
                        val res = scanner.readNullableBoundedString(SHORT_FIELD_MAX_CHARS)
                        if (res != null) {
                            suggestedTaskPrompt = if (res.truncated) {
                                wasCompacted = true
                                appendTruncationMarker(res.value, SHORT_FIELD_MAX_CHARS)
                            } else {
                                res.value
                            }
                        }
                    }
                    "apkFilePath" -> apkFilePath = scanner.readNullableBoundedString(SHORT_FIELD_MAX_CHARS)?.value
                    else -> {
                        if (!scanner.skipValue()) return null
                    }
                }

                scanner.skipWhitespace()
                when (scanner.peek()) {
                    ','.code -> scanner.readChar()
                    '}'.code -> {
                        scanner.readChar()
                        break
                    }
                    else -> return null
                }
            }
        }

        val cleanSlotId = senderSlotRaw?.takeIf { it.isNotBlank() && it != "null" }
        val slot = cleanSlotId?.let { AgentSlot.fromId(it) }
        val msgType = messageTypeRaw
            ?.let { runCatching { GroupMessageType.valueOf(it) }.getOrNull() }
            ?: GroupMessageType.NORMAL

        val message = GroupChatMessage(
            id = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            senderSlot = slot,
            senderName = senderName,
            isUser = if (isUserSet) isUserValue else (slot == null),
            text = text,
            timestamp = if (timestampSet) timestamp else System.currentTimeMillis(),
            messageType = msgType,
            relatedTaskId = relatedTaskId?.takeIf { it.isNotBlank() },
            relatedFilePath = relatedFilePath?.takeIf { it.isNotBlank() },
            relatedCommitSha = relatedCommitSha?.takeIf { it.isNotBlank() },
            workStatus = workStatus?.takeIf { it.isNotBlank() },
            workDetails = workDetails,
            imagePaths = imagePaths,
            suggestedTaskPrompt = suggestedTaskPrompt?.takeIf { it.isNotBlank() },
            apkFilePath = apkFilePath?.takeIf { it.isNotBlank() },
        )
        return message to wasCompacted
    }

    private fun boundString(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        val marker = ChatStorageBudget.TRUNCATION_MARKER
        val keep = (maxChars - marker.length).coerceAtLeast(32)
        return value.substring(0, keep).trimEnd() + marker
    }

    private fun appendTruncationMarker(prefix: String, maxChars: Int): String {
        val marker = ChatStorageBudget.TRUNCATION_MARKER
        val keep = (maxChars - marker.length).coerceAtLeast(32)
        val trimmed = if (prefix.length > keep) prefix.substring(0, keep) else prefix
        return trimmed.trimEnd() + marker
    }

    private data class BoundedStringResult(val value: String, val truncated: Boolean)
    private data class BoundedListResult(val items: List<String>, val compacted: Boolean)

    /**
     * Minimal RFC 8259 streaming JSON scanner over [Reader] with on-the-fly string & array bounds.
     * Never buffers arbitrarily large strings into heap: characters past [maxChars] are consumed
     * and discarded directly from the stream.
     */
    private class StreamingJsonScanner(
        private val reader: Reader,
        private val checkCancelled: () -> Unit,
    ) {
        private var remainingBeforeCheck = 0

        private fun readFromSource(): Int {
            if (remainingBeforeCheck == 0) {
                checkCancelled()
                remainingBeforeCheck = STREAM_BUFFER_BYTES
            }
            remainingBeforeCheck--
            return reader.read()
        }

        private var hasPeeked = false
        private var peekedChar = -1

        fun peek(): Int {
            if (!hasPeeked) {
                peekedChar = readFromSource()
                hasPeeked = true
            }
            return peekedChar
        }

        fun readChar(): Int {
            return if (hasPeeked) {
                hasPeeked = false
                peekedChar
            } else {
                readFromSource()
            }
        }

        fun skipWhitespace() {
            while (true) {
                val c = peek()
                if (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code || c == 0xFEFF) {
                    readChar()
                } else {
                    break
                }
            }
        }

        fun consumeExpected(expected: Char): Boolean {
            skipWhitespace()
            if (peek() != expected.code) return false
            readChar()
            return true
        }

        fun readBoundedString(maxChars: Int): BoundedStringResult? {
            skipWhitespace()
            if (peek() != '"'.code) return null
            readChar() // opening quote
            val sb = StringBuilder(minOf(maxChars, 256))
            var truncated = false
            while (true) {
                val c = readChar()
                if (c == -1) return null
                if (c == '"'.code) {
                    return BoundedStringResult(sb.toString(), truncated)
                }
                val decoded: Char = if (c == '\\'.code) {
                    when (val esc = readChar()) {
                        -1 -> return null
                        '"'.code -> '"'
                        '\\'.code -> '\\'
                        '/'.code -> '/'
                        'b'.code -> '\b'
                        'f'.code -> '\u000C'
                        'n'.code -> '\n'
                        'r'.code -> '\r'
                        't'.code -> '\t'
                        'u'.code -> {
                            val codeUnit = readHex4() ?: return null
                            codeUnit.toChar()
                        }
                        else -> esc.toChar()
                    }
                } else {
                    c.toChar()
                }
                if (sb.length < maxChars) {
                    sb.append(decoded)
                } else {
                    truncated = true
                }
            }
        }

        fun readNullableBoundedString(maxChars: Int): BoundedStringResult? {
            skipWhitespace()
            return when (peek()) {
                '"'.code -> readBoundedString(maxChars)
                'n'.code -> {
                    skipLiteral("null")
                    null
                }
                '{'.code, '['.code -> {
                    skipValue()
                    null
                }
                else -> {
                    // Gracefully coerce primitive numbers/booleans if encountered
                    val token = readPrimitiveToken() ?: return null
                    BoundedStringResult(token.take(maxChars), token.length > maxChars)
                }
            }
        }

        fun readBooleanOrNull(): Boolean? {
            skipWhitespace()
            return when (peek()) {
                't'.code -> if (skipLiteral("true")) true else null
                'f'.code -> if (skipLiteral("false")) false else null
                'n'.code -> {
                    skipLiteral("null")
                    null
                }
                '"'.code -> readBoundedString(16)?.value?.toBooleanStrictOrNull()
                else -> {
                    skipValue()
                    null
                }
            }
        }

        fun readLongOrNull(): Long? {
            skipWhitespace()
            return when (peek()) {
                'n'.code -> {
                    skipLiteral("null")
                    null
                }
                '"'.code -> readBoundedString(64)?.value?.toLongOrNull()
                else -> {
                    val token = readPrimitiveToken() ?: return null
                    token.toLongOrNull() ?: token.toDoubleOrNull()?.toLong()
                }
            }
        }

        fun readBoundedStringArray(
            maxEntries: Int,
            maxEntryChars: Int,
            keepTail: Boolean,
        ): BoundedListResult? {
            skipWhitespace()
            if (peek() == 'n'.code) {
                skipLiteral("null")
                return BoundedListResult(emptyList(), compacted = false)
            }
            if (peek() != '['.code) {
                if (!skipValue()) return null
                return BoundedListResult(emptyList(), compacted = false)
            }
            readChar() // '['
            val deque = ArrayDeque<String>(minOf(maxEntries.coerceAtLeast(1), 32))
            var compacted = false
            scannerLoop@ while (true) {
                skipWhitespace()
                val c = peek()
                if (c == -1) return null
                if (c == ']'.code) {
                    readChar()
                    break@scannerLoop
                }
                val itemRes = readNullableBoundedString(maxEntryChars)
                if (itemRes != null) {
                    val value = if (itemRes.truncated) {
                        compacted = true
                        appendTruncationMarker(itemRes.value, maxEntryChars)
                    } else {
                        itemRes.value
                    }
                    if (maxEntries == 0) {
                        compacted = true
                    } else if (deque.size < maxEntries) {
                        deque.addLast(value)
                    } else if (keepTail) {
                        deque.removeFirst()
                        deque.addLast(value)
                        compacted = true
                    } else {
                        compacted = true
                    }
                }
                skipWhitespace()
                when (peek()) {
                    ','.code -> readChar()
                    ']'.code -> {
                        readChar()
                        break@scannerLoop
                    }
                    else -> return null
                }
            }
            return BoundedListResult(deque.toList(), compacted)
        }

        fun skipValue(depth: Int = 0): Boolean {
            if (depth > 64) return false
            skipWhitespace()
            when (peek()) {
                -1 -> return false
                '"'.code -> return skipString()
                '{'.code -> {
                    readChar()
                    skipWhitespace()
                    if (peek() == '}'.code) {
                        readChar()
                        return true
                    }
                    while (true) {
                        skipWhitespace()
                        if (!skipString()) return false
                        skipWhitespace()
                        if (!consumeExpected(':')) return false
                        if (!skipValue(depth + 1)) return false
                        skipWhitespace()
                        when (peek()) {
                            ','.code -> readChar()
                            '}'.code -> {
                                readChar()
                                return true
                            }
                            else -> return false
                        }
                    }
                }
                '['.code -> {
                    readChar()
                    skipWhitespace()
                    if (peek() == ']'.code) {
                        readChar()
                        return true
                    }
                    while (true) {
                        if (!skipValue(depth + 1)) return false
                        skipWhitespace()
                        when (peek()) {
                            ','.code -> readChar()
                            ']'.code -> {
                                readChar()
                                return true
                            }
                            else -> return false
                        }
                    }
                }
                else -> return readPrimitiveToken() != null
            }
        }

        private fun skipString(): Boolean {
            if (peek() != '"'.code) return false
            readChar()
            while (true) {
                val c = readChar()
                if (c == -1) return false
                if (c == '"'.code) return true
                if (c == '\\'.code) {
                    val esc = readChar()
                    if (esc == -1) return false
                    if (esc == 'u'.code) {
                        if (readHex4() == null) return false
                    }
                }
            }
        }

        private fun skipLiteral(literal: String): Boolean {
            for (ch in literal) {
                if (readChar() != ch.code) return false
            }
            return true
        }

        private fun readPrimitiveToken(): String? {
            val sb = StringBuilder(24)
            while (true) {
                val c = peek()
                if (c == -1 || c == ','.code || c == '}'.code || c == ']'.code ||
                    c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code
                ) {
                    break
                }
                readChar()
                if (sb.length < 64) sb.append(c.toChar())
            }
            return sb.takeIf { it.isNotEmpty() }?.toString()
        }

        private fun readHex4(): Int? {
            var result = 0
            repeat(4) {
                val c = readChar()
                val digit = when (c) {
                    in '0'.code..'9'.code -> c - '0'.code
                    in 'a'.code..'f'.code -> c - 'a'.code + 10
                    in 'A'.code..'F'.code -> c - 'A'.code + 10
                    else -> return null
                }
                result = (result shl 4) or digit
            }
            return result
        }
    }
}

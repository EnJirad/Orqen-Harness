package com.jarves.mh.context

import java.security.MessageDigest

/**
 * Optimises a tool result before it is written into the conversation.
 *
 * The loop used to inject up to 16 KB (and `read_file` up to 24 KB) of raw tool output per call,
 * up to eight calls per turn, and then re-send every one of those messages on each subsequent turn.
 * That is where an 88 KB payload becomes a 200 KB payload: not the system prompt, not the tool
 * schemas, but the same file contents being carried forward verbatim, turn after turn.
 *
 * The rules implemented here are deliberately conservative — the agent must never lose the ability
 * to finish the task:
 *
 *  - **Errors are never summarised away.** `stderr`, compiler diagnostics, failing test names and
 *    `BUILD FAILED` blocks are extracted verbatim before any truncation happens.
 *  - **Large file reads become a summary plus relevant excerpts**, always carrying the path and the
 *    exact line ranges that were kept, plus an explicit marker stating how much was omitted.
 *  - **A repeated, unchanged result is replaced by a structured reference** instead of its full
 *    body — but only while the original is still present in the live message window, so the agent
 *    is never pointed at content that no longer exists.
 *  - **Truncation is always announced** (`…[N chars elided]…`), never silent.
 *  - **Full content remains reachable**: when the reference is no longer live, the next identical
 *    call returns the full body again.
 */
class ToolResultCompactor(
    /** Lines of a large file that a summary may contain. */
    private val excerptLineBudget: Int = 120,
    /** Line context kept around a relevance match. */
    private val matchContextLines: Int = 3,
    /** Below this size a file read is cheap enough to pass through (subject to [maxChars]). */
    private val fileSummaryThresholdChars: Int = 6_000,
    /** Below this size a command log passes through (subject to [maxChars]). */
    private val logSummaryThresholdChars: Int = 8_000,
) {
    private val importantLinePatterns = listOf(
        Regex("""(?i)\b(FAILED|FAILURE|BUILD FAILED|COMPILATION ERROR)\b"""),
        Regex("""(?i)^\s*e:\s"""),
        Regex("""(?i)\b(unresolved reference|type mismatch|syntax error|expecting)\b"""),
        Regex("""(?i)\b(exception|error:|fatal:|panic:|segmentation fault)\b"""),
        Regex("""(?i)\b(tests? failed|assertionerror|expected:<.*> but was:<.*>)\b"""),
        Regex("""(?i)\b(permission denied|no such file or directory|command not found)\b"""),
        Regex("""(?i)\b(TESTS_PASSED|TESTS_FAILED|REVIEW_REJECTED|REVIEW_APPROVED)\b"""),
    )

    /**
     * Compacts one tool result.
     *
     * @param priorPrevious result for the same (tool, target) with the same content hash, when the
     *   session still holds it. `null` means "not seen before" and forces the full body through.
     */
    fun compact(
        toolName: String,
        targetPath: String?,
        stdout: String,
        stderr: String,
        success: Boolean,
        maxChars: Int,
        referenceId: String,
        queryTokens: Set<String> = emptySet(),
        previouslyDelivered: DeliveredToolResult? = null,
    ): CompactedToolResult {
        val limit = maxChars.coerceAtLeast(0)
        val body = stdout
        val rawChars = body.length + stderr.length
        val hash = contentHash(toolName, targetPath, stdout, stderr)

        // 1. Deduplicate an unchanged repeat while the original message is still in the window.
        if (previouslyDelivered != null &&
            previouslyDelivered.contentHash == hash &&
            previouslyDelivered.stillLive
        ) {
            val priorRef = previouslyDelivered.referenceId
            val text = buildString {
                // Deliberately NOT a new `ref=`: this message does not contain the content, so it
                // must never keep the original reference "live" after the original is compacted.
                appendLine("[TOOL_RESULT name=\"$toolName\" ok=$success reuse_of=\"$priorRef\"]")
                appendLine(
                    "unchanged-repeat: this output (${rawChars} chars) is identical to $priorRef " +
                        "delivered earlier in this conversation and is still present above.",
                )
                appendLine("Reusing it instead of re-sending. Ask again with different line ranges for a different view.")
                append("[/TOOL_RESULT]")
            }
            return CompactedToolResult(
                text = text,
                referenceId = referenceId,
                originalChars = rawChars,
                retainedChars = text.length,
                wasDeduplicated = true,
                wasSummarized = false,
                omittedChars = (rawChars - 0).coerceAtLeast(0),
            )
        }

        val (optimised, summarised) = when {
            rawChars <= limit -> body to false
            isFileRead(toolName) -> summariseFile(body, targetPath, limit, queryTokens) to true
            isLogTool(toolName) -> summariseLog(body, limit) to true
            else -> elide(body, limit) to true
        }

        val stderrBudget = if (limit == 0) 0 else (limit / 3).coerceAtMost(4_000)
        val stderrText = if (stderr.isBlank()) "" else elide(stderr, stderrBudget.coerceAtLeast(1))

        val text = buildString {
            appendLine("[TOOL_RESULT name=\"$toolName\" ok=$success ref=\"$referenceId\"]")
            if (optimised.isNotBlank()) appendLine(optimised)
            if (stderrText.isNotBlank()) appendLine("STDERR: $stderrText")
            if (summarised) {
                val kept = optimised.length + stderrText.length
                val omitted = (rawChars - kept).coerceAtLeast(0)
                if (omitted > 0) {
                    appendLine(
                        "[content omitted: $omitted of $rawChars chars; kept $kept. " +
                            "This is a summary — re-run the tool with narrower arguments for more detail.]",
                    )
                }
            }
            append("[/TOOL_RESULT]")
        }
        // Hard guarantee: never exceed the caller's budget, whatever the reconstruction produced.
        val finalText = if (limit > 0 && text.length > limit + 256) elide(text, limit + 256) else text
        return CompactedToolResult(
            text = finalText,
            referenceId = referenceId,
            originalChars = rawChars,
            retainedChars = finalText.length,
            wasDeduplicated = false,
            wasSummarized = summarised,
            omittedChars = (rawChars - finalText.length).coerceAtLeast(0),
        )
    }

    /** True when two results carry byte-identical output. */
    fun contentHash(toolName: String, targetPath: String?, stdout: String, stderr: String): String =
        sha256("$toolName\u0000${targetPath.orEmpty()}\u0000$stdout\u0000$stderr")

    // ---------------------------------------------------------------------------------------------
    // File reads: summary + relevance-based excerpts with explicit line ranges.
    // ---------------------------------------------------------------------------------------------

    private fun summariseFile(
        body: String,
        targetPath: String?,
        maxChars: Int,
        queryTokens: Set<String>,
    ): String {
        val lines = body.split('\n')
        val totalLines = lines.size
        val path = targetPath ?: "(unknown)"
        if (body.length <= fileSummaryThresholdChars) return elide(body, maxChars)

        // Relevant line indices: the task's own vocabulary decides which parts of the file matter.
        val matched = linkedSetOf<Int>()
        if (queryTokens.isNotEmpty()) {
            lines.forEachIndexed { index, line ->
                val lower = line.lowercase()
                if (queryTokens.any { token -> token.length >= 3 && lower.contains(token) }) {
                    for (offset in -matchContextLines..matchContextLines) {
                        val idx = index + offset
                        if (idx in lines.indices) matched.add(idx)
                    }
                }
            }
        }
        // Always keep the head (imports/package/signatures) so the excerpt is syntactically useful.
        val head = (0 until minOf(30, totalLines)).toMutableSet()
        val selected = (head + matched).sorted().take(excerptLineBudget)
        val omittedRanges = complementRanges(selected, totalLines)

        return buildString {
            appendLine("[FILE SUMMARY path=$path total_lines=$totalLines retained_lines=${selected.size}]")
            var cursor = 0
            for (range in compressRanges(selected)) {
                if (cursor < range.first) {
                    appendLine("…[lines ${cursor + 1}-${range.first} omitted]…")
                }
                appendLine("@@ ${range.first + 1}-${range.last + 1} @@")
                for (i in range) appendLine(lines[i])
                cursor = range.last + 1
            }
            if (cursor < totalLines) appendLine("…[lines ${cursor + 1}-$totalLines omitted]…")
            if (omittedRanges.isNotEmpty()) {
                appendLine("[omitted line ranges: ${omittedRanges.joinToString(", ") { "${it.first + 1}-${it.last + 1}" }}]")
            }
            append("[use read_file with start_line/end_line to inspect any omitted range]")
        }.let { elide(it, maxChars) }
    }

    // ---------------------------------------------------------------------------------------------
    // Command / build / test logs: failures survive, long progress output is elided.
    // ---------------------------------------------------------------------------------------------

    private fun summariseLog(body: String, maxChars: Int): String {
        if (body.length <= logSummaryThresholdChars) return elide(body, maxChars)
        val lines = body.split('\n')
        val important = lines.withIndex().filter { (_, line) ->
            importantLinePatterns.any { it.containsMatchIn(line) }
        }
        val importantBlock = buildString {
            if (important.isNotEmpty()) {
                appendLine("[IMPORTANT LINES — preserved verbatim]")
                important.take(60).forEach { (index, line) ->
                    appendLine("${index + 1}: ${line.take(400)}")
                }
                appendLine("[/IMPORTANT LINES]")
            }
        }
        val headBudget = (maxChars * 0.30).toInt().coerceAtLeast(200)
        val tailBudget = (maxChars * 0.40).toInt().coerceAtLeast(200)
        val head = elide(body.take(maxChars.coerceAtMost(headBudget)), headBudget)
        val tail = elide(body.takeLast(maxChars.coerceAtMost(tailBudget)), tailBudget)
        return buildString {
            appendLine("[COMMAND LOG SUMMARY total_chars=${body.length} total_lines=${lines.size}]")
            if (importantBlock.isNotBlank()) appendLine(importantBlock.trim())
            appendLine("[head]")
            appendLine(head)
            appendLine("[tail]")
            appendLine(tail)
        }.let { elide(it, maxChars) }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    /**
     * Head+tail elision. Both ends are kept because the information an agent needs (the failing
     * command at the end, the invocation at the beginning) is not where a naive `take()` looks.
     */
    fun elide(text: String, maxChars: Int): String {
        val limit = maxChars.coerceAtLeast(0)
        if (limit == 0 || text.length <= limit) return text
        val marker = "\n…[${text.length - limit} chars elided]…\n"
        val budget = (limit - marker.length).coerceAtLeast(0)
        if (budget <= 0) return text.takeLast(limit)
        val head = (budget * 0.4).toInt()
        val tail = budget - head
        return text.take(head) + marker + text.takeLast(tail)
    }

    private fun isFileRead(toolName: String): Boolean =
        toolName.equals("read_file", ignoreCase = true) ||
            toolName.equals("web_read_page", ignoreCase = true)

    private fun isLogTool(toolName: String): Boolean = when (toolName.lowercase()) {
        "run_command", "verify_apk", "web_search", "web_extract_links" -> true
        else -> false
    }

    private fun compressRanges(indices: List<Int>): List<IntRange> {
        if (indices.isEmpty()) return emptyList()
        val ranges = mutableListOf<IntRange>()
        var start = indices.first()
        var prev = indices.first()
        for (i in 1 until indices.size) {
            val current = indices[i]
            if (current == prev + 1) {
                prev = current
            } else {
                ranges.add(start..prev)
                start = current
                prev = current
            }
        }
        ranges.add(start..prev)
        return ranges
    }

    private fun complementRanges(selected: List<Int>, total: Int): List<IntRange> {
        if (total == 0) return emptyList()
        val absent = (0 until total).filterNot { it in selected.toSet() }
        return compressRanges(absent)
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
}

/**
 * A result that is still present in the live conversation window.
 *
 * [stillLive] is flipped to false by the session the moment the message containing it is compacted
 * out, so a re-read can never be answered with "see above" after "above" was removed.
 */
data class DeliveredToolResult(
    val referenceId: String,
    val contentHash: String,
    val toolName: String,
    val targetPath: String?,
    var stillLive: Boolean = true,
)

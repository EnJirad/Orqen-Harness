package com.jarves.mh.multiagent.engine

/**
 * Pure-Kotlin (no Android dependency) engine behind the Owner's two long-standing requests:
 *
 *  1. **"คัดลอกข้อความตรงส่วนไหนของแชทก็ได้"** — any part of a chat bubble must be copyable.
 *     Compose's `SelectionContainer` breaks down inside `LazyColumn` items and never produces a
 *     clean clipboard payload, so the UI asks this object for the text instead:
 *       - [plainText] flattens a rendered markdown message into readable clipboard text
 *         (code fences kept verbatim, `**bold**` / `[links](url)` / headings / bullets cleaned up).
 *       - [buildMessageCopy] formats a whole message (optional speaker/timestamp header).
 *       - [buildSelectionCopy] formats an arbitrary partial selection, optionally prefixed with
 *         the speaker so a quoted snippet still makes sense out of context.
 *
 *  2. **"ไม่ต้องตอบเป็นรายการแผน 6 ขั้นตอน"** — the internal pipeline must not leak into chat.
 *     [hasPlanDumpReply] detects the raw `วางแผนงานเสร็จแล้ว (6 ขั้นตอน): • #1 Part 1 ...` dump and
 *     [stripPlanDumpReply] removes exactly those boilerplate lines while keeping the actionable
 *     prose, so [SpvPlanResponseFormatter] can render the human-friendly brief instead.
 *
 * Everything here is deterministic and unit-tested in `ChatCopyFormatterTest`.
 */
object ChatCopyFormatter {

    /** Who produced the message; drives the speaker prefix used when copying. */
    enum class SpeakerRole { OWNER, AGENT, SYSTEM, UNKNOWN }

    /** One chat message as the copy engine sees it (UI models map onto this). */
    data class ChatCopyMessage(
        val speaker: String,
        val role: SpeakerRole = SpeakerRole.UNKNOWN,
        val markdown: String,
        val timestampMillis: Long? = null,
    )

    /** Controls which metadata surrounds the copied body. */
    data class CopyOptions(
        val includeSpeaker: Boolean = true,
        val includeTimestamp: Boolean = false,
        val includeQuoteContext: Boolean = false,
    )

    /** Fallback header when a role has no display name. */
    private fun roleLabel(role: SpeakerRole): String = when (role) {
        SpeakerRole.OWNER -> "Owner"
        SpeakerRole.AGENT -> "Agent"
        SpeakerRole.SYSTEM -> "System"
        SpeakerRole.UNKNOWN -> "Message"
    }

    // ==================== 1. MARKDOWN -> CLIPBOARD TEXT ====================

    private val INLINE_CODE = Regex("`([^`\n]*)`")
    private val IMAGE = Regex("""!\[([^\]]*)]\(([^)\s]*)(?:\s+"[^"]*")?\)""")
    private val LINK = Regex("""\[([^\]]*)]\(([^)\s]*)(?:\s+"[^"]*")?\)""")
    private val HEADING = Regex("""^\s{0,3}#{1,6}\s+""")
    private val BLOCK_QUOTE = Regex("""^\s{0,3}>\s?""")
    private val ASTERISK_BULLET = Regex("""^(\s*)[*+]\s+""")
    private val HORIZONTAL_RULE = Regex("""^\s*([-*_])(?:\s*\1){2,}\s*$""")

    /** `**bold**` — markers only, the words survive. */
    private val BOLD_ASTERISK = Regex("""\*\*(.+?)\*\*""")

    /**
     * `__bold__` is only treated as emphasis at word boundaries, so real identifiers such as
     * `my__var` or `read_file` are never mangled by the clipboard formatter.
     */
    private val BOLD_UNDERSCORE = Regex("""(?<![\p{L}\p{N}_])__(?=\S)(.+?)(?<=\S)__(?![\p{L}\p{N}_])""")

    /** `~~strikethrough~~` — keep the text, drop the markers. */
    private val STRIKE = Regex("""~~(.+?)~~""")
    private val SENTINEL_START = '\u0001'
    private val SENTINEL_END = '\u0002'

    /**
     * Flattens a markdown message into clipboard-friendly plain text.
     *
     * * fenced code blocks (``` / ~~~) lose their fence lines but keep the body byte-for-byte,
     *   including indentation and blank lines;
     * * headings, block quotes and horizontal rules are dropped, `*`/`+` bullets become `- `;
     * * `**bold**`, `__bold__` and `~~strike~~` markers are removed, `[text](url)` becomes
     *   `text (url)` and `![alt](url)` becomes `alt`;
     * * snake_case identifiers (`read_file`, `git_revision`) and single `_`/`*` characters that
     *   are not emphasis markers survive untouched.
     */
    fun plainText(markdown: String): String {
        if (markdown.isBlank()) return ""
        val source = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val inlineCodes = mutableListOf<String>()
        val rendered = StringBuilder()
        var inFence = false

        for (rawLine in source.split('\n')) {
            val fenceProbe = rawLine.trimStart()
            if (fenceProbe.startsWith("```") || fenceProbe.startsWith("~~~")) {
                inFence = !inFence
                continue
            }
            if (inFence) {
                rendered.append(rawLine).append('\n')
                continue
            }
            // A horizontal rule is pure decoration: drop the line entirely instead of leaving a
            // blank gap behind, so `ข้อสอง\n---\nท้ายสุด` pastes as two adjacent lines.
            if (HORIZONTAL_RULE.matches(rawLine)) continue
            rendered.append(renderInline(rawLine, inlineCodes)).append('\n')
        }

        return restoreInlineCode(rendered.toString(), inlineCodes).let(::tidyBlock)
    }

    private fun renderInline(line: String, inlineCodes: MutableList<String>): String {
        if (line.isBlank()) return ""
        if (HORIZONTAL_RULE.matches(line)) return ""

        var working = line
        // Inline code is protected first so `a * b` or `snake_case` inside it is never reformatted.
        working = INLINE_CODE.replace(working) { match ->
            inlineCodes += match.groupValues[1]
            "$SENTINEL_START${inlineCodes.lastIndex}$SENTINEL_END"
        }

        working = HEADING.replace(working, "")
        working = BLOCK_QUOTE.replace(working, "")
        working = ASTERISK_BULLET.replace(working) { match -> "${match.groupValues[1]}- " }
        working = IMAGE.replace(working) { match -> match.groupValues[1] }
        working = LINK.replace(working) { match ->
            val text = match.groupValues[1].trim()
            val url = match.groupValues[2].trim()
            when {
                text.isBlank() -> url
                url.isBlank() || text == url -> text
                else -> "$text ($url)"
            }
        }
        working = BOLD_ASTERISK.replace(working) { it.groupValues[1] }
        working = BOLD_UNDERSCORE.replace(working) { it.groupValues[1] }
        working = STRIKE.replace(working) { it.groupValues[1] }

        return working.trimEnd()
    }

    private fun restoreInlineCode(text: String, inlineCodes: List<String>): String {
        if (inlineCodes.isEmpty()) return text
        val pattern = Regex("""$SENTINEL_START(\d+)$SENTINEL_END""")
        return pattern.replace(text) { match ->
            inlineCodes.getOrElse(match.groupValues[1].toInt()) { match.value }
        }
    }

    /** Trims trailing spaces per line, drops edge blank lines and collapses blank runs. */
    private fun tidyBlock(text: String): String {
        val cleaned = text.split('\n').map { it.trimEnd() }
        val result = StringBuilder()
        var blankRun = 0
        for (line in cleaned) {
            if (line.isEmpty()) {
                blankRun++
                continue
            }
            if (blankRun > 0 && result.isNotEmpty()) result.append('\n')
            blankRun = 0
            result.append(line).append('\n')
        }
        return result.toString().trim()
    }

    // ==================== 2. COPY PAYLOADS ====================

    /**
     * Whole-message clipboard payload.
     *
     * Returns `""` for a blank message so callers can simply skip the clipboard write.
     */
    fun buildMessageCopy(
        message: ChatCopyMessage,
        options: CopyOptions = CopyOptions(),
    ): String {
        val body = plainText(message.markdown)
        if (body.isEmpty()) return ""
        return assemble(body = body, message = message, options = options)
    }

    /**
     * Clipboard payload for a partial selection (Compose hands back the raw selected substring).
     *
     * The selection is trimmed and its blank runs collapsed, but leading indentation of every line
     * is preserved so a copied code snippet stays valid. When [includeQuoteContext] is true the
     * whole selection is prefixed with the speaker so the snippet reads correctly on its own.
     */
    fun buildSelectionCopy(
        selection: String,
        source: ChatCopyMessage? = null,
        includeQuoteContext: Boolean = source != null,
    ): String {
        val body = tidyKeepIndent(selection.replace("\r\n", "\n").replace('\r', '\n'))
        if (body.isEmpty()) return ""
        if (source == null || !includeQuoteContext) return body
        val options = CopyOptions(includeSpeaker = true, includeTimestamp = false, includeQuoteContext = true)
        return assemble(body = body, message = source, options = options)
    }

    /** Convenience overload for a plain-looking selection (no speaker context available). */
    fun buildSelectionCopy(selection: String): String = buildSelectionCopy(selection, null, false)

    private fun assemble(body: String, message: ChatCopyMessage, options: CopyOptions): String {
        val header = StringBuilder()
        if (options.includeSpeaker) {
            val name = message.speaker.trim().ifBlank { roleLabel(message.role) }
            header.append(name)
        }
        if (options.includeTimestamp) {
            val stamp = formatTimestamp(message.timestampMillis)
            if (stamp.isNotEmpty()) {
                if (header.isNotEmpty()) header.append(" · ")
                header.append(stamp)
            }
        }
        if (header.isEmpty()) return body
        return "$header\n$body"
    }

    /** `HH:mm`-style label from epoch millis (UTC-ish deterministic formatting for copy headers). */
    fun formatTimestamp(timestampMillis: Long?): String {
        if (timestampMillis == null || timestampMillis <= 0L) return ""
        val totalMinutes = (timestampMillis / 60_000L) % (24 * 60)
        val hours = (totalMinutes / 60).toInt().toString().padStart(2, '0')
        val minutes = (totalMinutes % 60).toInt().toString().padStart(2, '0')
        return "$hours:$minutes"
    }

    private fun tidyKeepIndent(text: String): String {
        val lines = text.split('\n').map { it.trimEnd() }
        val result = mutableListOf<String>()
        var pendingBlank = false
        for (line in lines) {
            if (line.isBlank()) {
                pendingBlank = result.isNotEmpty()
                continue
            }
            if (pendingBlank) result += ""
            pendingBlank = false
            result += line
        }
        return result.joinToString("\n").trim()
    }

    // ==================== 3. PLAN-DUMP GUARD ====================

    private val PLAN_DUMP_MARKERS = listOf(
        "วางแผนงานเสร็จแล้ว",
        "part 1: core logic",
        "part 1 review & qa",
        "part 2: ui components",
        "part 2 review & qa",
        "part 3: integration",
        "part 3 review & qa",
        "plan is ready",
        "execution plan (",
    )

    private val PLAN_STEP_LINE = Regex("""^\s*[•\-*#]?\s*#?\d*\s*part\s*\d+\s*[:\-–]""", RegexOption.IGNORE_CASE)

    /** A bullet / numbered line, the only shape the internal plan dump ever uses. */
    private val PLAN_BULLET_LINE = Regex("""^\s*(?:[•\-*]|#?\d+[.)#])\s*\S""")

    /**
     * True when the reply is (or contains) the raw internal plan dump the Owner explicitly asked
     * not to receive, e.g. `วางแผนงานเสร็จแล้ว (6 ขั้นตอน): • #1 Part 1: Core Logic ... → Dev`.
     */
    fun hasPlanDumpReply(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        if (PLAN_DUMP_MARKERS.any { lower.contains(it) }) return true
        return text.lineSequence().any { PLAN_STEP_LINE.containsMatchIn(it) }
    }

    /**
     * Removes only the boilerplate plan-dump lines and keeps the actionable prose.
     *
     * A reply that consisted purely of the dump collapses to `""` so the caller can substitute a
     * friendly brief; a reply with a real answer keeps that answer untouched.
     */
    fun stripPlanDumpReply(text: String): String {
        if (text.isBlank() || !hasPlanDumpReply(text)) return text.trim()
        val kept = text.lineSequence().filterNot { line ->
            val trimmed = line.trim()
            val lower = trimmed.lowercase()
            lower.startsWith("วางแผนงานเสร็จแล้ว") ||
                // Bullet lines are the only shape the dump uses, so a marker anywhere inside a
                // bullet is enough — "• #2 Part 1 Review & QA: ... → SPV" has no `Part N:` colon.
                (PLAN_BULLET_LINE.containsMatchIn(trimmed) && PLAN_DUMP_MARKERS.any { lower.contains(it) }) ||
                PLAN_STEP_LINE.containsMatchIn(trimmed)
        }
        return tidyKeepIndent(kept.joinToString("\n"))
    }
}

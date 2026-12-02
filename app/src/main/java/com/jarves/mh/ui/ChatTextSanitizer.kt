package com.jarves.mh.ui

/**
 * Removes internal tool-usage narration from conversational replies.
 *
 * The AI Team already renders every tool call in the agent activity strip (and the Manager tool
 * timeline), so repeating "ใช้เครื่องมือ read_file", "Tool: write_file", "Running run_command…"
 * inside the chat bubble only adds noise — the Owner asked to keep the answer clean and leave the
 * tool trace in the work strip.
 *
 * How it works:
 *  1. Whole lines that only announce tool/file work are dropped (the common case: the model lists
 *     the tools it called before answering).
 *  2. For remaining lines, tool mentions are excised in place so the surrounding answer survives.
 *     Thai prose rarely has full stops, so removal happens inside the sentence and any dangling
 *     connector ("แล้ว", "to", "and") is trimmed afterwards.
 *  3. Sentences that collapse to a bare fragment are dropped; if the whole reply would collapse,
 *     the original text is returned so the Owner never sees an empty bubble.
 *
 * Every alternative requires a tool-shaped token (`read_file`, `run_command`, "the tool"), so
 * ordinary prose such as "uses Jetpack Compose" is never matched.
 *
 * Pure Kotlin (no Android dependencies) so it can be unit-tested directly.
 */
object ChatTextSanitizer {

    private const val TOOL_ID = "[A-Za-z][A-Za-z0-9]*_[A-Za-z0-9_]*"
    /**
     * Raw tool markers must never reach the Owner. A model that drops the `name="…"` attribute
     * used to have its whole `[TOOL_CALL args={…}]` block rendered as chat text.
     */
    private val RAW_TOOL_BLOCK = Regex(
        """\[\s*TOOL_CALL\b.*?(?:\]|\}\s*\])""" ,
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** DeepSeek-style markup some providers emit instead of a tool call. */
    private val DSML_BLOCK = Regex(
        """<\|?\s*DSML\s*\|?[^>]*>.*?(?=<\|?\s*/?\s*DSML\s*\|?\s*\w*>|$)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val DSML_TAG = Regex("""<\|?\s*DSML[^>]*>""", setOf(RegexOption.IGNORE_CASE))

    /**
     * Repeated literal "null" runs ("nullnullnull...") emitted when an SSE/JSON stream parser
     * accidentally coerces JSON null content fields via org.json.JSONObject.optString().
     * Requires at least 2 consecutive "null" tokens so legitimate prose/code like "val x = null"
     * is never touched.
     */
    private val REPEATED_NULL_RUN = Regex("""(?i)(?:\bnull(?:\s*null)+)""")
    private val BARE_NULL_LINE = Regex("""(?i)^\s*null\s*$""")

    /**
     * Removes corrupted "nullnullnull..." stream artifacts and standalone bare "null" lines
     * while preserving legitimate single mentions of `null` in prose or code.
     */
    fun stripCorruptedNullRuns(text: String): String {
        if (text.isBlank()) return text
        if (!text.contains("null", ignoreCase = true)) return text
        val lines = text.lines()
        val lastIdx = lines.lastIndex
        val stripped = lines
            .map { line ->
                val withoutRuns = REPEATED_NULL_RUN.replace(line, " ")
                if (BARE_NULL_LINE.matches(withoutRuns)) "" else withoutRuns.replace(WHITESPACE_RUN, " ").trimEnd()
            }
            .filterIndexed { idx, line ->
                line.isNotBlank() || (idx > 0 && idx < lastIdx)
            }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return stripped
    }

    /** Removes raw tool markers (and any trailing dangling text they leave) from displayed text. */
    fun stripRawToolMarkers(text: String): String {
        val nullCleaned = stripCorruptedNullRuns(text)
        val hasMarker = listOf("[TOOL_CALL", "[TOOL_RESULT", "DSML").any { nullCleaned.contains(it, ignoreCase = true) }
        if (!hasMarker) return nullCleaned
        var cleaned = DSML_BLOCK.replace(nullCleaned, " ")
        cleaned = DSML_TAG.replace(cleaned, " ")
        cleaned = RAW_TOOL_BLOCK.replace(cleaned, " ")
        return cleaned
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }


    /** Whole lines that are nothing but tool/file-work narration. */
    private val TOOL_CHATTER_LINE = Regex(
        "(?i)^\\s*(?:[-*•>]\\s*)?(?:" +
            "tools?\\s*(?:used|call(?:ed)?|running|execut(?:ed|ing))|" +
            "(?:used|using|calling)\\s+(?:the\\s+)?tool|used\\s+tool|" +
            "(?:read|write|edit|list|search)(?:_file|_dir|_files)?\\s*(?:tool)?\\s*[:>-]|" +
            "(?:reading|writing|editing|opening|running|executing|invoking|calling)\\s+" +
            "[`\"']?[\\w./-]+\\.(?:md|kt|kts|java|py|ts|js|json|xml|gradle|sh|txt|yaml|yml)|" +
            "ใช้เครื่องมือ|กำลังใช้เครื่องมือ|เรียกใช้เครื่องมือ|เรียกเครื่องมือ|เครื่องมือที่ใช้" +
            ").*$",
    )

    /** A tool mention plus the pronoun/auxiliary introducing it (Thai and English). */
    private val TOOL_MENTION_SPAN = Regex(
        "(?i)" +
            "(?:ผม|ฉัน|เรา|ดิฉัน|ทีม)?\\s*(?:กำลัง)?\\s*(?:ใช้|เรียกใช้|เรียก)\\s*" +
            "(?:(?:เครื่องมือ|ทูล|ทูลล์|tool)\\s*[`\"']?[A-Za-z_][\\w.-]*[`\"']?|$TOOL_ID)" +
            "|\\b(?:I|we|he|she|it|they)\\s+(?:am|are|is)?\\s*\\b" +
            "(?:using|called|calling|ran|running|invoked|invoking|executed|executing|used|reading|writing|editing)\\s+" +
            "(?:the\\s+)?(?:tool\\s+)?$TOOL_ID(?:\\s+tool)?" +
            "|\\b(?:using|called|calling|ran|running|invoked|invoking|executed|executing|used|reading|writing|editing)\\s+" +
            "(?:the\\s+)?(?:tool\\s+)?$TOOL_ID(?:\\s+tool)?" +
            "|\\b(?:used|using|calling|called|invoked|executed)\\s+(?:the\\s+)?tools?\\b" +
            "|\\btool(?:\\s*call)?\\s*[:=]\\s*[`\"']?[\\w./-]+" +
            "|\\b[A-Za-z][A-Za-z0-9]*_(?:file|files|dir|dirs|command|commands|task|tasks|tool|tools)\\b",
    )

    /** Connectors left dangling after a tool mention is removed. */
    private val DANGLING_CONNECTOR = Regex(
        "(?i)^(?:to|and|or|for|then|but|so|the|แล้ว|และ|จากนั้น|จึง|โดย)\\s*[,，;:]*\\s*",
    )

    private val SENTENCE_SPLIT = Regex("(?<=[.!?。！？;；])\\s+")
    private val WHITESPACE_RUN = Regex("[ \\t]{2,}")
    private val BLANK_BEFORE_NEWLINE = Regex("[ \\t]+\\n")

    /** Minimum letters/digits a sentence must keep to be worth showing. */
    private const val MIN_MEANINGFUL_CHARS = 10

    fun stripToolChatter(text: String): String {
        if (text.isBlank()) return text
        val deNulled = stripCorruptedNullRuns(text)
        // If the entire message was corrupted "nullnullnull..." stream garbage, never echo it back.
        if (deNulled.isBlank()) return ""

        val cleaned = deNulled.lines()
            .filterNot { TOOL_CHATTER_LINE.containsMatchIn(it) }
            .map { line -> stripFromLine(line) }
            .joinToString("\n")
            .replace(BLANK_BEFORE_NEWLINE, "\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

        // Nothing readable survived (e.g. a reply made only of tool lines): keep the de-nulled
        // text rather than returning an empty bubble.
        return cleaned.ifBlank { deNulled.trim() }
    }

    private fun stripFromLine(line: String): String {
        if (line.isBlank() || !TOOL_MENTION_SPAN.containsMatchIn(line)) return line

        val kept = SENTENCE_SPLIT.split(line)
            .mapNotNull { sentence ->
                var cleaned = sentence.replace(TOOL_MENTION_SPAN, "")
                    .replace(WHITESPACE_RUN, " ")
                    .trim()
                    .trimStart(',', '，', ':', '-', '–', ';')
                    .trim()
                // Peel connectors that only existed to introduce the removed tool mention.
                while (true) {
                    val match = DANGLING_CONNECTOR.find(cleaned) ?: break
                    if (match.range.first != 0 || match.value.isBlank()) break
                    cleaned = cleaned.substring(match.range.last + 1).trim()
                }
                cleaned.takeIf { meaningfulLength(it) >= MIN_MEANINGFUL_CHARS }
            }
            .joinToString(" ")
            .replace(WHITESPACE_RUN, " ")
            .trim()
        return kept
    }

    private fun meaningfulLength(text: String): Int = text.count { it.isLetterOrDigit() }
}

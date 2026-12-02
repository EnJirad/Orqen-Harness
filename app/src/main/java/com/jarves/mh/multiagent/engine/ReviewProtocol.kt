package com.jarves.mh.multiagent.engine

/**
 * SPV Intelligent Verification — structured review protocol.
 *
 * Why this exists: the old check was `outputText.contains("REVIEW_APPROVED")`. Any echo of the
 * instruction ("include REVIEW_APPROVED in your answer"), any truncated stream that still carried
 * the system prompt, or any accidental mention flipped a review to APPROVED — including runs that
 * had actually timed out. Approval must now be an explicit, standalone verdict that survives
 * validation, never a substring of prose.
 */

enum class ReviewStatus {
    PENDING,
    RUNNING,
    APPROVED,
    REJECTED,
    NEEDS_INFO,
    TIMEOUT,
    ERROR,
    CANCELLED,
    ;

    val isTerminal: Boolean get() = this != PENDING && this != RUNNING
    val isApproval: Boolean get() = this == APPROVED
}

/** One review result, independent from the free-text summary. */
data class ReviewResult(
    val taskId: String,
    val agentId: String,
    val reviewedCommitSha: String?,
    val status: ReviewStatus,
    val findings: List<String> = emptyList(),
    val blockingIssues: List<String> = emptyList(),
    val evidenceReferences: List<String> = emptyList(),
    val startedAtMillis: Long = 0L,
    val completedAtMillis: Long = 0L,
    val errorDetails: String? = null,
) {
    val durationMillis: Long get() = (completedAtMillis - startedAtMillis).coerceAtLeast(0L)
}

/** What the parser extracted from an agent's output. Approval is *not* final until gated. */
data class ParsedReview(
    val approved: Boolean,
    val blocked: Boolean,
    val reason: String?,
    /** True when a machine-readable review block was found (preferred over prose). */
    val structured: Boolean = false,
)

object ReviewProtocol {
    private const val VERDICT_TOKEN_LENGTH = 15 // len("REVIEW_APPROVED")
    private val SENTENCE_BOUNDARY = Regex("[.!?]\\s+|\n")
    private val LEADING_DECORATION = Regex("^[^\\p{L}\\p{N}]*")
    private val OTHER_VERDICT_TOKENS = Regex(
        """(?:TESTS_PASSED|BUILD_OK)\s*[.!]?$""",
        RegexOption.IGNORE_CASE,
    )
    private val APPROVED_LINE = Regex("""^[^\p{L}\p{N}]*REVIEW_APPROVED[^\p{L}\p{N}]*$""", RegexOption.IGNORE_CASE)
    private val APPROVED_WITH_NOTE = Regex(
        """^REVIEW_APPROVED\s*[:—-]\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val REJECTED_TOKEN = Regex("""\b(REVIEW_REJECTED|CHANGES_REQUESTED)\b""", RegexOption.IGNORE_CASE)
    private val SENTENCE_SPLIT_IN_LINE = Regex("""[.!?]\s+""")
    private val VERDICT_LABEL_PREFIX = Regex(
        """^(?:(?:final|review)\s+)?(?:verdict|status|outcome|result)[*`_]*\s*[:—–-]\s*""",
        RegexOption.IGNORE_CASE,
    )
    private val REJECTION_VERDICT_PREFIX = Regex(
        """^(REVIEW_REJECTED|CHANGES_REQUESTED)(?![\p{L}\p{N}_])""",
        RegexOption.IGNORE_CASE,
    )
    private val CLOSING_INLINE_DECORATION = Regex("""^[*`_]+""")
    private val REASON_SEPARATOR = Regex("""^[:—–-]\s*""")
    private val FENCED_BLOCK = Regex("```(?:json)?\\s*(.*?)```", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val JSON_STATUS = Regex(
        """["']?status["']?\s*:\s*["'](APPROVED|REJECTED|NEEDS_INFO|TIMEOUT|ERROR|CANCELLED)["']""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /**
     * Parses a reviewer's output into a verdict.
     *
     * Rules, in order:
     *  1. An explicit structured `{"status":"..."}` block always wins.
     *  2. Any explicit standalone/verdict-position rejection token (`REVIEW_REJECTED` /
     *     `CHANGES_REQUESTED` at the start of a line, sentence, or `Verdict:` field) means NOT
     *     approved, even if `REVIEW_APPROVED` also appears. Mid-sentence or inline-code prose
     *     mentions (e.g. "fixes false `CHANGES_REQUESTED` rework loops") do not trigger rejection.
     *  3. Approval requires a standalone `REVIEW_APPROVED` line, outside code fences, and outside
     *     any echoed prompt section.
     */
    fun parse(outputText: String): ParsedReview {
        val raw = outputText.trim()
        if (raw.isEmpty()) {
            return ParsedReview(approved = false, blocked = true, reason = "Reviewer returned an empty response.")
        }

        val structuredStatus = JSON_STATUS.find(raw)?.groupValues?.get(1)?.uppercase()
        if (structuredStatus != null) {
            return when (structuredStatus) {
                "APPROVED" -> ParsedReview(approved = true, blocked = false, reason = null, structured = true)
                "NEEDS_INFO" -> ParsedReview(false, true, "Reviewer requested more information (NEEDS_INFO).", true)
                "TIMEOUT" -> ParsedReview(false, true, "Reviewer reported a timeout.", true)
                "ERROR" -> ParsedReview(false, true, "Reviewer reported an execution error.", true)
                "CANCELLED" -> ParsedReview(false, true, "Reviewer reported cancellation.", true)
                else -> ParsedReview(false, true, "Reviewer rejected the work (REJECTED).", true)
            }
        }

        val visible = stripEchoAndCode(raw)

        extractStandaloneRejection(visible)?.let { reason ->
            return ParsedReview(
                approved = false,
                blocked = false,
                reason = reason.ifBlank { "Reviewer rejected the work." },
            )
        }

        for (sentence in SENTENCE_BOUNDARY.split(visible)) {
            if (isStandaloneVerdict(sentence)) {
                return ParsedReview(approved = true, blocked = false, reason = null)
            }
        }

        val mentionedInProse = visible.contains("REVIEW_APPROVED", ignoreCase = true)
        return ParsedReview(
            approved = false,
            blocked = true,
            reason = if (mentionedInProse) {
                "Reviewer mentioned REVIEW_APPROVED but never emitted it as a standalone verdict line."
            } else {
                "Reviewer output did not include an explicit approval."
            },
        )
    }

    /**
     * Extracts a rejection reason only when `REVIEW_REJECTED` or `CHANGES_REQUESTED` appears in
     * explicit verdict position (start of a line/sentence or after a `Verdict:`/`Status:` label)
     * and either stands alone or introduces a reason with `:`, `-`, `—`, `–`, or `(`.
     *
     * This prevents prose/inline-code mentions in a passing review summary (such as
     * ``"fixed false `CHANGES_REQUESTED` rework loops"``) from fabricating a rejection verdict.
     */
    private fun extractStandaloneRejection(visible: String): String? {
        val lines = visible.lines()
        for (lineIdx in lines.indices) {
            val line = lines[lineIdx]
            if (!REJECTED_TOKEN.containsMatchIn(line)) continue

            val candidateOffsets = buildList {
                add(0)
                for (split in SENTENCE_SPLIT_IN_LINE.findAll(line)) {
                    add(split.range.last + 1)
                }
            }

            for (offset in candidateOffsets) {
                val candidate = line.substring(offset).trim()
                if (candidate.isEmpty()) continue

                var body = candidate.replace(LEADING_DECORATION, "")
                val strippedLabel = body.replace(VERDICT_LABEL_PREFIX, "")
                if (strippedLabel.length != body.length) {
                    body = strippedLabel.replace(LEADING_DECORATION, "")
                }

                val tokenMatch = REJECTION_VERDICT_PREFIX.find(body) ?: continue
                val afterToken = body.substring(tokenMatch.range.last + 1)
                val rest = afterToken.replace(CLOSING_INLINE_DECORATION, "").trim()

                if (rest.isEmpty() || rest.none { it.isLetterOrDigit() }) {
                    return "Reviewer rejected the work."
                }
                if (REASON_SEPARATOR.containsMatchIn(rest)) {
                    val inlineReason = rest.replace(REASON_SEPARATOR, "").trim()
                    if (inlineReason.isNotBlank()) {
                        return inlineReason.take(400)
                    }
                    val nextLineReason = lines.drop(lineIdx + 1)
                        .firstOrNull { it.isNotBlank() }
                        ?.trim()
                        ?.take(400)
                        .orEmpty()
                    return nextLineReason.ifBlank { "Reviewer rejected the work." }
                }
                if (rest.startsWith("(")) {
                    return rest.take(400)
                }
            }
        }
        return null
    }

    /**
     * A verdict is accepted only when the sentence *starts* with `REVIEW_APPROVED` — the way a real
     * reviewer writes "Verified the change. REVIEW_APPROVED TESTS_PASSED", or a standalone
     * "REVIEW_APPROVED: looks correct".
     *
     * It is deliberately NOT accepted when the token merely appears inside a sentence, because that
     * is exactly how an instruction echo ("say REVIEW_APPROVED if it is correct") or a prose mention
     * ("the reviewer said REVIEW_APPROVED would be needed") leaks in. A trailing note is allowed; a
     * trailing conditional ("is not needed") is not.
     */
    private fun isStandaloneVerdict(sentence: String): Boolean {
        val body = sentence.trim().replace(LEADING_DECORATION, "")
        if (body.length < VERDICT_TOKEN_LENGTH) return false
        if (!body.regionMatches(0, "REVIEW_APPROVED", 0, VERDICT_TOKEN_LENGTH, ignoreCase = true)) {
            return false
        }
        // "REVIEW_APPROVED_ISH" / "REVIEW_APPROVEDLY" must not pass as the verdict token.
        val next = body.getOrNull(VERDICT_TOKEN_LENGTH)
        if (next != null && (next.isLetter() || next == '_')) return false

        val rest = body.substring(VERDICT_TOKEN_LENGTH).trim()
        if (rest.isEmpty()) return true
        // A bare decoration tail ("REVIEW_APPROVED**") is still the token on its own.
        if (rest.none { it.isLetterOrDigit() }) return true
        if (rest.startsWith(":") || rest.startsWith("—") || rest.startsWith("–") || rest.startsWith("-")) return true
        return OTHER_VERDICT_TOKENS.matches(rest)
    }

    /**
     * Removes fenced code and echoed prompt sections, which are the two places an instruction
     * phrase ("include REVIEW_APPROVED") can leak into an answer and fake an approval.
     */
    fun stripEchoAndCode(text: String): String {
        var cleaned = FENCED_BLOCK.replace(text) { match ->
            // Keep structured blocks out of prose scanning; they are handled separately.
            if (match.groupValues[1].contains("\"status\"")) " " else " "
        }
        val echoMarkers = listOf(
            "Previous response:",
            "Real MCP tool results:",
            "## WORKSPACE EXECUTION TOOLS",
            "REQUIRED OUTPUT FORMAT",
            "SYSTEM INSTRUCTIONS",
        )
        for (marker in echoMarkers) {
            val index = cleaned.indexOf(marker, ignoreCase = true)
            if (index > 0) cleaned = cleaned.substring(0, index)
        }
        return cleaned
    }
}

/**
 * Typed passing test evidence, produced by the executor that actually ran a command.
 *
 * Deliberately not a string: prose cannot fabricate an exit code. [references] exists only so the
 * evidence can be traced in the final report.
 */
data class ReviewTestEvidence(
    val taskId: String,
    val stepId: String,
    val command: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
) {
    val isPassing: Boolean get() = exitCode == 0 && !timedOut

    fun references(): List<String> =
        listOf("prior-test:$taskId:$stepId:$exitCode")
}

/**
 * Gate that must pass before an approved review becomes an actual approval.
 * Timeout, error, malformed output, missing evidence and commit mismatch all fail closed.
 */
object ReviewEvidenceGate {
    data class Decision(
        val approved: Boolean,
        val status: ReviewStatus,
        val reason: String?,
        /**
         * True when the rejection is caused by the reviewer's verdict or by evidence the reviewer
         * could still produce on another attempt. False when the failure is structural — the
         * verification target itself cannot be established — because no amount of developer rework
         * can change that, and cycling developer steps against it would loop forever.
         */
        val repairable: Boolean = true,
    )

    fun evaluate(
        parsed: ParsedReview,
        executionSucceeded: Boolean,
        timedOut: Boolean,
        reviewedCommitSha: String?,
        expectedCommitSha: String?,
        evidenceReferences: List<String>,
        requiredEvidenceCount: Int = 1,
    ): Decision = evaluate(
        parsed = parsed,
        executionSucceeded = executionSucceeded,
        timedOut = timedOut,
        reviewedCommitSha = reviewedCommitSha,
        expectedCommitSha = expectedCommitSha,
        evidenceReferences = evidenceReferences,
        typedPassingEvidence = emptyList(),
        requiredEvidenceCount = requiredEvidenceCount,
    )

    /**
     * Same gate, backed by **typed** passing test evidence in addition to reference strings.
     *
     * The string form alone is weak: reviewer output that happens to contain a `test:...` line
     * would satisfy it. A [ReviewTestEvidence] is emitted by the code that ran the command, so it
     * cannot be fabricated by prose. Only evidence that genuinely passed is credited.
     */
    fun evaluate(
        parsed: ParsedReview,
        executionSucceeded: Boolean,
        timedOut: Boolean,
        reviewedCommitSha: String?,
        expectedCommitSha: String?,
        evidenceReferences: List<String>,
        typedPassingEvidence: List<ReviewTestEvidence>,
        requiredEvidenceCount: Int = 1,
    ): Decision {
        // A timeout or execution error is decided first: no amount of evidence turns a run that
        // never completed into an approval.
        if (timedOut) {
            return Decision(false, ReviewStatus.TIMEOUT, "Review timed out; a timeout is never an approval.")
        }
        if (!executionSucceeded) {
            return Decision(false, ReviewStatus.ERROR, "Execution failed; a failed run is never an approval.")
        }
        val qualifying = typedPassingEvidence.filter { it.isPassing }
        // Count distinct proof sources, so the same reference listed twice is still one proof.
        val effectiveCount = evidenceReferences.distinct().size +
            qualifying.map { "${it.taskId}:${it.stepId}" }.distinct().size
        return evaluateCore(
            parsed = parsed,
            reviewedCommitSha = reviewedCommitSha,
            expectedCommitSha = expectedCommitSha,
            effectiveEvidenceCount = effectiveCount,
            requiredEvidenceCount = requiredEvidenceCount,
        )
    }

    private fun evaluateCore(
        parsed: ParsedReview,
        reviewedCommitSha: String?,
        expectedCommitSha: String?,
        effectiveEvidenceCount: Int,
        requiredEvidenceCount: Int,
    ): Decision {
        if (parsed.blocked) {
            return Decision(false, ReviewStatus.NEEDS_INFO, parsed.reason)
        }
        if (!parsed.approved) {
            return Decision(false, ReviewStatus.REJECTED, parsed.reason ?: "Review was not approved.")
        }
        if (reviewedCommitSha.isNullOrBlank() || expectedCommitSha.isNullOrBlank()) {
            // Fail closed: an approval that cannot be tied to a revision is not evidence of anything.
            // This is not repairable by the developer: the defect is in the verification target,
            // not in the code under review.
            return Decision(
                false,
                ReviewStatus.NEEDS_INFO,
                "Approval requires a reviewed commit and a verification target commit; one of them is missing.",
                repairable = false,
            )
        }
        if (!reviewedCommitSha.equals(expectedCommitSha, ignoreCase = true)) {
            return Decision(
                false,
                ReviewStatus.NEEDS_INFO,
                "Review refers to commit $reviewedCommitSha but verification targets $expectedCommitSha.",
            )
        }
        if (effectiveEvidenceCount < requiredEvidenceCount) {
            return Decision(
                false,
                ReviewStatus.NEEDS_INFO,
                "Approval requires at least $requiredEvidenceCount verifiable evidence reference(s); " +
                    "none were recorded.",
            )
        }
        return Decision(true, ReviewStatus.APPROVED, null)
    }
}

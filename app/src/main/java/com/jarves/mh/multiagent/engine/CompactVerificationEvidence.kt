package com.jarves.mh.multiagent.engine

import java.io.File

/**
 * Decisive 1-line verification evidence record:
 * `step | verdict | HEAD | runId | exitCode | artifactSha`
 *
 * Keeps verification reports and ledgers short, deterministic, and trivial to deduplicate,
 * and allows the supervisor to accept pre-verified green CI evidence (REVIEW_APPROVED +
 * green CI run + matching artifact digest + matching HEAD) without re-running local Gradle.
 */
data class CompactEvidenceRecord(
    val step: String,
    val verdict: String,
    val headSha: String,
    val runId: String,
    val exitCode: Int,
    val artifactSha: String,
    val testCommand: String = "",
) {
    /** Canonical 1-line format: `step | verdict | HEAD | runId | exitCode | artifactSha`. */
    fun formatOneLine(): String =
        "${cleanCell(step)} | ${cleanCell(verdict)} | ${cleanCell(headSha)} | " +
            "${cleanCell(runId)} | $exitCode | ${cleanCell(artifactSha)}"

    /** Stable deduplication key scoped by step and commit revision. */
    fun dedupeKey(): String = "${cleanCell(step)}|${cleanCell(headSha).take(12).lowercase()}"

    /**
     * True only when this record represents a verified passing green CI review:
     * - explicit `REVIEW_APPROVED` verdict (never `REVIEW_REJECTED`/`CHANGES_REQUESTED`),
     * - `exitCode == 0`,
     * - non-blank `headSha`, numeric/non-blank `runId`, and non-blank `artifactSha` digest.
     */
    val isGreenCiApproval: Boolean
        get() {
            val upper = verdict.uppercase()
            if (!upper.contains("REVIEW_APPROVED")) return false
            if (upper.contains("REVIEW_REJECTED") || upper.contains("CHANGES_REQUESTED")) return false
            if (exitCode != 0) return false
            if (headSha.isBlank() || headSha.equals("unknown", ignoreCase = true)) return false
            if (runId.isBlank() || runId.equals("none", ignoreCase = true)) return false
            if (artifactSha.isBlank() || artifactSha.equals("none", ignoreCase = true)) return false
            return true
        }

    fun matchesHead(expectedHeadSha: String?): Boolean {
        val expected = expectedHeadSha?.trim()?.lowercase().orEmpty()
        if (expected.isEmpty()) return true
        val actual = headSha.trim().lowercase().removeSuffix("…").removeSuffix("...")
        if (actual.length < 7) return false
        return expected.startsWith(actual) || actual.startsWith(expected)
    }

    private fun cleanCell(value: String): String =
        value.replace('|', '/').replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()
}

object CompactEvidenceParser {
    private val HEX_SHA_REGEX = Regex("""\b([0-9a-f]{7,40})\b""", RegexOption.IGNORE_CASE)
    private val HEAD_LINE_REGEX = Regex(
        """(?i)(?:head[_\s-]*sha|verification\s+head|\bhead\b)[^0-9a-f\n]{0,24}([0-9a-f]{7,40})""",
    )
    private val RUN_ID_REGEX = Regex(
        """(?i)(?:workflow\s+run|github\s+actions\s+run|ci\s+run|\brun(?:\s+id)?)\s*[:=#`*\s]{1,6}(\d{6,20})\b""",
    )
    private val ARTIFACT_SHA_REGEX = Regex(
        """(?i)(?:sha256\s*[:=]\s*`?([0-9a-f]{8,64}(?:[…\.]{1,3}[0-9a-f]{4,16})?)`?|digest\s*[:=]\s*`?(?:sha256:)?([0-9a-f]{8,64}(?:[…\.]{1,3}[0-9a-f]{4,16})?)`?)""",
    )
    private val EXIT_ZERO_REGEX = Regex(
        """(?i)(?:\bexit(?:[_\s-]*code)?\s*[:=]\s*0\b|\bBUILD\s+SUCCESSFUL\b|\bconclusion\s*=\s*success\b|\bTESTS_PASSED\b|\b0\s+failures?,\s*0\s+errors?\b)""",
    )
    private val NON_ZERO_EXIT_REGEX = Regex(
        """(?i)(?:\bexit(?:[_\s-]*code)?\s*[:=]\s*[1-9]\d*\b|\bBUILD\s+FAILED\b|\bconclusion\s*=\s*failure\b|\bTESTS_FAILED\b)""",
    )
    private val TEST_COMMAND_REGEX = Regex(
        """(?i)(\./gradlew\s+[A-Za-z0-9:_-]*(?:test|check)[A-Za-z0-9:_ -]{0,80})""",
    )

    /**
     * Parses a canonical 6-column decisive 1-line evidence row:
     * `step | verdict | HEAD | runId | exitCode | artifactSha`
     */
    fun parseOneLine(line: String): CompactEvidenceRecord? {
        val cleaned = line.trim().trim('`').trim()
        val cells = cleaned.split('|').map { it.trim().trim('`', '*', ' ') }
        if (cells.size != 6) return null
        val step = cells[0]
        val verdict = cells[1]
        val headSha = cells[2]
        val runId = cells[3]
        val exitCode = cells[4].removePrefix("exit=").removePrefix("exitCode=").toIntOrNull() ?: return null
        val artifactSha = cells[5]
        if (step.isBlank() || verdict.isBlank() || headSha.isBlank() || runId.isBlank() || artifactSha.isBlank()) {
            return null
        }
        // Reject header template rows like "step | verdict | HEAD | runId | exitCode | artifactSha".
        if (step.equals("step", ignoreCase = true) && verdict.equals("verdict", ignoreCase = true)) {
            return null
        }
        return CompactEvidenceRecord(
            step = step,
            verdict = verdict,
            headSha = headSha,
            runId = runId,
            exitCode = exitCode,
            artifactSha = artifactSha,
        )
    }

    /**
     * Extracts pre-verified green CI evidence from reviewer output or a verification report
     * (such as `.orqen/reports/verification_report.md` or `.orqen/reports/part_2_verify_round3.md`).
     *
     * Returns non-null ONLY when ALL of the following hold:
     * 1. Explicit `REVIEW_APPROVED` verdict (parsed via [ReviewProtocol.parse] or canonical 1-line row),
     * 2. Green CI run ID + passing exit 0 / `conclusion=success` (and no non-zero failure marker),
     * 3. Non-empty artifact sha256 digest,
     * 4. If [expectedHeadSha] is provided, the evidence HEAD matches [expectedHeadSha] (fail closed on stale commits).
     */
    fun extractGreenCiEvidence(
        text: String,
        expectedHeadSha: String? = null,
        defaultStepId: String = "verify",
    ): CompactEvidenceRecord? {
        if (text.isBlank()) return null

        // Fast path: canonical 6-column 1-line evidence record.
        for (line in text.lineSequence()) {
            val parsed = parseOneLine(line) ?: continue
            if (parsed.isGreenCiApproval && parsed.matchesHead(expectedHeadSha)) {
                val cmd = TEST_COMMAND_REGEX.find(text)?.groupValues?.get(1)?.trim().orEmpty()
                return if (cmd.isNotBlank()) parsed.copy(testCommand = cmd) else parsed
            }
        }

        // Structured report/review path: requires explicit REVIEW_APPROVED via ReviewProtocol.
        val review = ReviewProtocol.parse(text)
        if (!review.approved) return null
        if (NON_ZERO_EXIT_REGEX.containsMatchIn(text)) return null
        if (!EXIT_ZERO_REGEX.containsMatchIn(text)) return null

        val runId = RUN_ID_REGEX.find(text)?.groupValues?.get(1)?.trim().orEmpty()
        if (runId.isBlank()) return null

        val artifactMatch = ARTIFACT_SHA_REGEX.find(text)
        val rawDigest = artifactMatch?.groupValues?.getOrNull(1)?.ifBlank { null }
            ?: artifactMatch?.groupValues?.getOrNull(2)?.ifBlank { null }
            ?: return null
        val artifactSha = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
            rawDigest
        } else {
            "sha256:$rawDigest"
        }

        val headSha = HEAD_LINE_REGEX.find(text)?.groupValues?.get(1)?.trim()
            ?: expectedHeadSha?.trim()?.takeIf { it.isNotBlank() && HEX_SHA_REGEX.matches(it) }
            ?: return null

        val testCommand = TEST_COMMAND_REGEX.find(text)?.groupValues?.get(1)?.trim().orEmpty()
        val record = CompactEvidenceRecord(
            step = defaultStepId,
            verdict = "REVIEW_APPROVED",
            headSha = headSha,
            runId = runId,
            exitCode = 0,
            artifactSha = artifactSha,
            testCommand = testCommand,
        )
        return if (record.isGreenCiApproval && record.matchesHead(expectedHeadSha)) record else null
    }

    /**
     * Scans canonical `.orqen/reports/` verification files for pre-verified green CI evidence
     * matching [expectedHeadSha]. Never accepts stale evidence from a different commit.
     */
    fun findPreVerifiedReportEvidence(
        workspaceDir: File,
        expectedHeadSha: String?,
        defaultStepId: String = "verify",
    ): CompactEvidenceRecord? {
        val reportsDir = File(workspaceDir, ".orqen/reports")
        if (!reportsDir.isDirectory) return null
        val candidates = reportsDir.listFiles()
            ?.filter { f ->
                f.isFile && f.extension.equals("md", ignoreCase = true) && (
                    f.name == "verification_report.md" ||
                        f.name.startsWith("part_") && (f.name.contains("verify") || f.name.endsWith("_report.md"))
                    )
            }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        for (file in candidates) {
            val content = runCatching { file.readText() }.getOrNull().orEmpty()
            val match = extractGreenCiEvidence(
                text = content,
                expectedHeadSha = expectedHeadSha,
                defaultStepId = defaultStepId,
            )
            if (match != null) return match
        }
        return null
    }
}

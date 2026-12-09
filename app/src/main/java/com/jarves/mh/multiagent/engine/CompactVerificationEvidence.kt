package com.jarves.mh.multiagent.engine

import java.io.File

data class CompactEvidenceRecord(
    val step: String,
    val verdict: String,
    val headSha: String,
    val runId: String,
    val exitCode: Int,
    val artifactSha: String,
) {
    fun formatOneLine(): String = listOf(step, verdict, headSha, runId, exitCode.toString(), artifactSha)
        .joinToString(" | ") { it.replace('|', '/').replace(Regex("[\\r\\n\\t]"), " ").trim() }

    val isGreenCiApproval: Boolean
        get() = verdict == "REVIEW_APPROVED" && exitCode == 0 &&
            fullHead.matches(headSha) && (runId.toLongOrNull() ?: 0) > 0 &&
            normalizeDigest(artifactSha) != null

    fun matchesHead(expectedHeadSha: String?): Boolean =
        fullHead.matches(headSha) && headSha.equals(expectedHeadSha, ignoreCase = true)

    companion object {
        private val fullHead = Regex("[a-fA-F0-9]{40}")
        private val fullDigest = Regex("(?:sha256:)?([a-f0-9]{64})", RegexOption.IGNORE_CASE)

        fun normalizeDigest(value: String): String? =
            fullDigest.matchEntire(value)?.groupValues?.get(1)?.lowercase()?.let { "sha256:$it" }
    }
}

data class CiVerificationMetadata(
    val runId: String,
    val headSha: String,
    val conclusion: String,
    val unitTestConclusion: String,
    val testCommand: String,
    val artifactDigests: Set<String>,
    val repositorySlug: String? = null,
    val builtDebugApk: Boolean = false,
)

object CompactEvidenceParser {
    fun parseOneLine(line: String): CompactEvidenceRecord? {
        val cells = line.trim().removePrefix("- ").trim('`').split('|').map(String::trim)
        if (cells.size != 6 || cells.any(String::isBlank)) return null
        return CompactEvidenceRecord(
            cells[0], cells[1], cells[2], cells[3], cells[4].toIntOrNull() ?: return null, cells[5],
        )
    }

    internal fun verify(
        candidate: CompactEvidenceRecord,
        stepId: String,
        head: String,
        testCommand: String,
        metadata: CiVerificationMetadata,
    ): Boolean {
        if (!candidate.isGreenCiApproval || !candidate.matchesHead(head) || candidate.step != stepId) return false
        val digest = CompactEvidenceRecord.normalizeDigest(candidate.artifactSha)
        return metadata.runId == candidate.runId && candidate.matchesHead(metadata.headSha) &&
            metadata.conclusion == "success" && metadata.unitTestConclusion == "success" &&
            testCommand.isNotBlank() && commandScope(testCommand) == commandScope(metadata.testCommand) &&
            metadata.artifactDigests.any { CompactEvidenceRecord.normalizeDigest(it) == digest }
    }

    private val exitFailure = Regex(
        """(?i)\b(?:exit(?:[_\s-]*code)?\s*[:=]\s*-?[1-9]\d*|TESTS_FAILED|BUILD FAILED|REVIEW_REJECTED|CHANGES_REQUESTED|conclusion\s*[:=]\s*(?:failure|cancelled|timed_out))\b""",
    )

    internal fun candidates(text: String, stepId: String, head: String): Sequence<CompactEvidenceRecord> {
        if (exitFailure.containsMatchIn(text)) return emptySequence()
        val rows = text.lineSequence().mapNotNull(::parseOneLine)
        val structured = structuredReport(text, stepId)
        return (rows + listOfNotNull(structured))
            .filter { it.step == stepId && it.isGreenCiApproval && it.matchesHead(head) }
            .distinct()
    }

    private fun structuredReport(text: String, stepId: String): CompactEvidenceRecord? {
        fun field(expression: String): String? =
            Regex(expression, setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)).findAll(text)
                .map { it.groupValues[1] }.distinct().singleOrNull()

        val step = field("""^[ \t]*[-*]?[ \t]*\**Step(?: ID)?:\**[ \t]*`?([A-Za-z0-9_-]+)`?[ \t]*$""")
        if (step != stepId || text.lineSequence().none {
                Regex("""(?i)^\s*[-*]?\s*(?:\**Verdict:\**\s*)?`?REVIEW_APPROVED`?(?:\s+[—-]\s+TESTS_PASSED)?\s*$""")
                    .matches(it)
            }) return null
        val head = field("""^[ \t]*[-*]?[ \t]*\**(?:Verification HEAD|HEAD SHA|HEAD):\**[ \t]*`?([0-9a-f]{40})`?[ \t]*$""")
            ?: return null
        val run = field("""\b(?:workflow run|CI run|run id)[ \t:#*`]+([0-9]+)\b""") ?: return null
        val digest = field("""(?:sha256:)([0-9a-f]{64})(?![0-9a-f.…])""") ?: return null
        val exit = field("""\bexit(?:[_\s-]*code)?[ \t]*[:=][ \t]*(-?\d+)\b""")?.toIntOrNull()
            ?: return null
        return CompactEvidenceRecord(step, "REVIEW_APPROVED", head, run, exit, "sha256:$digest")
    }

    internal fun reportCandidates(workspaceDir: File, partId: String, stepId: String, head: String): Sequence<CompactEvidenceRecord> {
        val partNumber = Regex("part-([0-9]+)").matchEntire(partId)?.groupValues?.get(1) ?: return emptySequence()
        return File(workspaceDir, ".orqen/reports").listFiles().orEmpty().asSequence()
            .filter { it.isFile && it.length() <= 256 * 1024 &&
                (it.name == "verification_report.md" || it.name.startsWith("part_${partNumber}_") && it.extension == "md") }
            .sortedByDescending(File::lastModified)
            .flatMap { file ->
                val text = runCatching { file.readText() }.getOrDefault("")
                val declaredParts = PART_FIELD.findAll(text).map { it.groupValues[1] }.toSet()
                // A Part report's name supplies the scope when it has no explicit Part field.
                if (declaredParts.any { it != partId } ||
                    file.name == "verification_report.md" && declaredParts.isEmpty()
                ) emptySequence() else candidates(text, stepId, head)
            }
    }

    private val PART_FIELD = Regex("""(?im)^[ \t]*[-*]?[ \t]*\**Part(?: ID)?:\**[ \t]*`?(part-[0-9]+)`?[ \t]*$""")

    internal fun commandScope(command: String): String {
        var scope = command.trim()
        while (scope.substringAfterLast(' ') in DISPLAY_FLAGS) {
            scope = scope.substringBeforeLast(' ', "").trimEnd()
        }
        return scope
    }

    private val DISPLAY_FLAGS = setOf("--stacktrace", "--console=plain", "--no-daemon")
}

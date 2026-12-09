package com.jarves.mh.multiagent.engine

import java.security.MessageDigest

/**
 * The 6 deterministic completion conditions required by Section 13.4 (Completion Gate)
 * before closing an Android/APK delivery task.
 *
 * Notice that ZIP download, archive extraction, local APK storage, and on-device installation
 * are intentionally NOT part of the gate: once all 6 conditions hold, the task completes immediately.
 */
enum class CompletionGateCondition {
    CODE_CHANGES_COMPLETED,
    ACCEPTANCE_CRITERIA_PASSED,
    COMMIT_AND_PUSH_SUCCEEDED,
    GITHUB_ACTIONS_CI_PASSED,
    ARTIFACT_MATCHED_COMMIT_AND_RUN,
    SAFE_ARTIFACT_DOWNLOAD_LINK_READY,
}

data class ApkDeliveryCompletionGateInput(
    val codeChangesCompleted: Boolean,
    val acceptanceCriteriaPassed: Boolean,
    val commitAndPushSucceeded: Boolean,
    val pushedCommitSha: String?,
    val ciCompletedSuccess: Boolean,
    val workflowRunId: Long?,
    val workflowRunHeadSha: String?,
    val artifactId: Long?,
    val artifactExpired: Boolean = false,
    val artifactDownloadUrl: String?,
    val secretTokenForRedactionCheck: String? = null,
)

data class ApkDeliveryCompletionGateEvaluation(
    val canCompleteImmediately: Boolean,
    val satisfiedConditions: Set<CompletionGateCondition>,
    val missingConditions: List<CompletionGateCondition>,
    val artifactBrowserUrl: String?,
)

/**
 * Pure Native Kotlin evaluator for the 6-condition APK Delivery Completion Gate (Section 13.4).
 * Zero LLM calls, zero AI tokens, fail-closed on commit SHA mismatch or unsafe URLs.
 */
object ApkDeliveryCompletionGate {

    fun evaluate(input: ApkDeliveryCompletionGateInput): ApkDeliveryCompletionGateEvaluation {
        val satisfied = linkedSetOf<CompletionGateCondition>()

        if (input.codeChangesCompleted) {
            satisfied += CompletionGateCondition.CODE_CHANGES_COMPLETED
        }
        if (input.acceptanceCriteriaPassed) {
            satisfied += CompletionGateCondition.ACCEPTANCE_CRITERIA_PASSED
        }
        val validPushedSha = ApkDeliveryManager.isValidCommitSha(input.pushedCommitSha)
        if (input.commitAndPushSucceeded && validPushedSha) {
            satisfied += CompletionGateCondition.COMMIT_AND_PUSH_SUCCEEDED
        }
        val validRunId = input.workflowRunId != null && input.workflowRunId > 0L
        val shaMatchesRun = ApkDeliveryManager.commitShaMatches(input.workflowRunHeadSha, input.pushedCommitSha)
        if (input.ciCompletedSuccess && validRunId && shaMatchesRun) {
            satisfied += CompletionGateCondition.GITHUB_ACTIONS_CI_PASSED
        }
        val validArtifactId = input.artifactId != null && input.artifactId > 0L
        if (validRunId && validArtifactId && !input.artifactExpired && shaMatchesRun) {
            satisfied += CompletionGateCondition.ARTIFACT_MATCHED_COMMIT_AND_RUN
        }
        val safeUrl = input.artifactDownloadUrl
            ?.takeIf { ApkDeliveryManager.isSafeTokenFreeGitHubUrl(it, input.secretTokenForRedactionCheck) }
            ?.takeIf { url ->
                val expectedSegment = if (validRunId && validArtifactId) {
                    "/actions/runs/${input.workflowRunId}/artifacts/${input.artifactId}"
                } else {
                    ""
                }
                expectedSegment.isNotEmpty() && url.endsWith(expectedSegment)
            }
        if (safeUrl != null) {
            satisfied += CompletionGateCondition.SAFE_ARTIFACT_DOWNLOAD_LINK_READY
        }

        val missing = CompletionGateCondition.entries.filter { it !in satisfied }
        return ApkDeliveryCompletionGateEvaluation(
            canCompleteImmediately = missing.isEmpty(),
            satisfiedConditions = satisfied,
            missingConditions = missing,
            artifactBrowserUrl = safeUrl,
        )
    }

    fun fromDeliveryResult(
        codeChangesCompleted: Boolean,
        acceptanceCriteriaPassed: Boolean,
        commitAndPushSucceeded: Boolean,
        pushedCommitSha: String?,
        deliveryResult: ApkDeliveryResult,
        secretTokenForRedactionCheck: String? = null,
    ): ApkDeliveryCompletionGateEvaluation {
        val state = deliveryResult.state
        return evaluate(
            ApkDeliveryCompletionGateInput(
                codeChangesCompleted = codeChangesCompleted,
                acceptanceCriteriaPassed = acceptanceCriteriaPassed,
                commitAndPushSucceeded = commitAndPushSucceeded,
                pushedCommitSha = pushedCommitSha,
                ciCompletedSuccess = deliveryResult.success && state.status == ApkDeliveryStatus.ARTIFACT_READY,
                workflowRunId = deliveryResult.runId,
                workflowRunHeadSha = deliveryResult.commitSha,
                artifactId = deliveryResult.artifactId,
                artifactExpired = false,
                artifactDownloadUrl = deliveryResult.artifactDownloadUrl,
                secretTokenForRedactionCheck = secretTokenForRedactionCheck,
            ),
        )
    }
}

data class ExtractedCiFailureFeedback(
    val relevantLines: List<String>,
    val conciseSummary: String,
    val errorFingerprint: String,
)

/**
 * Pure Native Kotlin CI log filter that extracts ONLY relevant build/compiler/test error lines
 * to feed back to AI on GitHub Actions build failures, redacting secrets and stripping CI noise.
 */
object CiBuildFailureFeedbackExtractor {
    private val TIMESTAMP_PREFIX_REGEX = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z\s+""")
    private val ERROR_SIGNAL_REGEX = Regex(
        """(?i)(^e:\s|::error::|FAILURE:|What went wrong:|Execution failed for task|> Task .* FAILED|Compilation error|Unresolved reference|Type mismatch|AssertionError|ComparisonFailure|Exception:|Error:|FAILED\b|\d+\s+tests? completed,\s+[1-9]\d*\s+failed)""",
    )
    private val SECRET_BEARER_REGEX = Regex("""(?i)(Authorization:\s*(?:Bearer|token)\s+)[^\s"']+""")

    fun extract(
        rawLog: String,
        secretToken: String? = null,
        maxLines: Int = 25,
        maxChars: Int = 2400,
    ): ExtractedCiFailureFeedback {
        val cleanedLines = rawLog.lineSequence()
            .map { line ->
                val stripped = line
                    .replace(TIMESTAMP_PREFIX_REGEX, "")
                    .replace(SECRET_BEARER_REGEX, "$1***")
                    .let { ApkDeliveryManager.redactToken(it, secretToken) }
                    .trim()
                stripped
            }
            .filter { it.isNotBlank() }
            .toList()

        val matched = cleanedLines
            .filter { ERROR_SIGNAL_REGEX.containsMatchIn(it) }
            .distinct()
            .take(maxLines)

        val selected = if (matched.isNotEmpty()) {
            matched
        } else {
            cleanedLines.takeLast(maxLines.coerceAtMost(10))
        }

        val summary = buildString {
            for (line in selected) {
                if (length + line.length + 1 > maxChars) break
                if (isNotEmpty()) append('\n')
                append(line)
            }
        }.ifBlank { "GitHub Actions build failed without diagnostic log lines." }

        val fingerprint = computeFingerprint(selected.ifEmpty { listOf(summary) })
        return ExtractedCiFailureFeedback(
            relevantLines = selected,
            conciseSummary = summary,
            errorFingerprint = fingerprint,
        )
    }

    private fun computeFingerprint(lines: List<String>): String {
        val normalized = lines.joinToString("\n") { line ->
            line.lowercase()
                .replace(Regex("""\b\d+ms\b|\b\d+s\b|\brun\s*#?\d+\b"""), "<n>")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }
}

data class CiRetryDecision(
    val allowRetry: Boolean,
    val reason: String,
    val attemptNumber: Int,
    val errorFingerprint: String,
    val relevantErrorExcerpt: String,
)

/**
 * Pure Native Kotlin no-progress loop guard for CI build failures (Section 13.4).
 * Prevents endless AI fix-and-rebuild loops when:
 * - maximum retry attempts are reached,
 * - consecutive failures occur on the exact same commit SHA (zero code progress), or
 * - consecutive failures repeat the exact same error fingerprint [maxIdenticalFailureStreak] times.
 */
class CiBuildRetryGuard(
    private val maxAttempts: Int = 3,
    private val maxIdenticalFailureStreak: Int = 2,
) {
    private var attempts: Int = 0
    private var lastCommitSha: String? = null
    private var lastErrorFingerprint: String? = null
    private var identicalFailureStreak: Int = 0

    fun recordFailureAndDecide(
        commitSha: String?,
        rawFailureLog: String,
        secretToken: String? = null,
    ): CiRetryDecision {
        attempts++
        val feedback = CiBuildFailureFeedbackExtractor.extract(rawFailureLog, secretToken = secretToken)
        val normalizedSha = commitSha?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

        val sameCommitWithoutProgress = attempts > 1 &&
            normalizedSha != null &&
            normalizedSha == lastCommitSha

        if (feedback.errorFingerprint == lastErrorFingerprint) {
            identicalFailureStreak++
        } else {
            identicalFailureStreak = 1
        }

        lastCommitSha = normalizedSha
        lastErrorFingerprint = feedback.errorFingerprint

        val stopReason = when {
            sameCommitWithoutProgress ->
                "หยุดวงวนแก้ไขอัตโนมัติ: Commit SHA ไม่เปลี่ยนแปลง ($normalizedSha) หลังการลองใหม่"
            identicalFailureStreak >= maxIdenticalFailureStreak ->
                "หยุดวงวนแก้ไขอัตโนมัติ: พบ Error เดิมซ้ำติดกัน $identicalFailureStreak ครั้ง (${feedback.errorFingerprint})"
            attempts >= maxAttempts ->
                "หยุดวงวนแก้ไขอัตโนมัติ: ครบจำนวนครั้งสูงสุดในการลองบิ้วใหม่ ($maxAttempts ครั้ง)"
            else -> null
        }

        return CiRetryDecision(
            allowRetry = stopReason == null,
            reason = stopReason ?: "ส่งเฉพาะ Error ที่เกี่ยวข้องกลับไปให้ AI แก้ไขและบิ้วใหม่ (ครั้งที่ $attempts/$maxAttempts)",
            attemptNumber = attempts,
            errorFingerprint = feedback.errorFingerprint,
            relevantErrorExcerpt = feedback.conciseSummary,
        )
    }

    fun reset() {
        attempts = 0
        lastCommitSha = null
        lastErrorFingerprint = null
        identicalFailureStreak = 0
    }
}

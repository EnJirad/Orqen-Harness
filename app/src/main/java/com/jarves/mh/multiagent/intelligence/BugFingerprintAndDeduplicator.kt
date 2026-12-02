package com.jarves.mh.multiagent.intelligence

import com.jarves.mh.multiagent.persistence.SecretSanitizer
import java.security.MessageDigest

enum class DuplicateMatchKind {
    NONE,
    EXACT_SHA256,
    SEMANTIC_SAME_ROOT_CAUSE,
    SAME_SYMPTOM_DIFFERENT_ROOT_CAUSE,
}

data class DuplicateAnalysisResult(
    val matchKind: DuplicateMatchKind,
    val matchedExperience: ExperienceMemoryEntity? = null,
    val problemSimilarity: Double = 0.0,
    val rootCauseSimilarity: Double = 0.0,
    val shouldMerge: Boolean = false,
    val rationale: String = "",
)

/**
 * Phase 2.3 & 2.4 — Technical Bug Fingerprinting & Root-Cause-Preserving Deduplication.
 *
 * Guarantees:
 * - Fingerprints consider exception type, error code, normalized error message, stack trace
 *   signature, failing operation, and environment metadata (language, framework, dependencies,
 *   runtime, OS, build tool, API/protocol, affected component).
 * - Never merges two experiences solely because they share an error message or error code
 *   when their underlying root causes differ.
 */
object BugFingerprintAndDeduplicator {

    private val exceptionRegex = Regex("""\b([A-Z][A-Za-z0-9_]*(?:Exception|Error|Failure|Fault))\b""")
    private val errorCodeRegex = Regex("""\b((?:HTTP|SQLITE|ERR|E|AAPT|KOTLINC|GRADLE)[_\-\s]?\d{2,5})\b""", RegexOption.IGNORE_CASE)
    private val stackFrameRegex = Regex("""at\s+([A-Za-z0-9_.$]+)\([^)]*\)""")
    private val uuidRegex = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")
    private val hexAddrRegex = Regex("""@[0-9a-fA-F]{4,16}\b|0x[0-9a-fA-F]{4,16}\b""")
    private val lineNumRegex = Regex(""":\d+(?::\d+)?\b""")
    private val timestampRegex = Regex("""\b\d{4}-\d{2}-\d{2}[T\s]\d{2}:\d{2}:\d{2}(?:\.\d+)?Z?\b""")
    private val numericIdRegex = Regex("""\b\d{5,}\b""")

    fun buildFingerprint(
        errorMessage: String,
        stackTrace: String = "",
        failingOperation: String = "",
        environment: EnvironmentFingerprint = EnvironmentFingerprint(),
    ): BugFingerprint {
        val cleanError = SecretSanitizer.sanitize(errorMessage)
        val cleanStack = SecretSanitizer.sanitize(stackTrace)
        val cleanOp = SecretSanitizer.sanitize(failingOperation.trim())

        val exceptionType = exceptionRegex.find(cleanError)?.groupValues?.getOrNull(1)
            ?: exceptionRegex.find(cleanStack)?.groupValues?.getOrNull(1)
            ?: ""

        val errorCode = errorCodeRegex.find(cleanError)?.groupValues?.getOrNull(1)?.uppercase()
            ?.replace(Regex("\\s+"), "_")
            ?: ""

        val normalizedMsg = normalizeErrorMessage(cleanError)
        val stackSig = extractStackTraceSignature(cleanStack)

        val canonicalKey = listOf(
            exceptionType.lowercase(),
            errorCode.lowercase(),
            normalizedMsg,
            stackSig,
            cleanOp.lowercase(),
            environment.language.lowercase(),
            environment.framework.lowercase(),
            environment.buildTool.lowercase(),
            environment.affectedComponent.lowercase(),
        ).joinToString("|")

        return BugFingerprint(
            exceptionType = exceptionType,
            errorCode = errorCode,
            normalizedErrorMessage = normalizedMsg,
            stackTraceSignature = stackSig,
            failingOperation = cleanOp,
            environment = environment,
            fingerprintSha256 = sha256Hex(canonicalKey),
        )
    }

    fun computeContentSha256(
        category: ExperienceCategory,
        title: String,
        problemDescription: String,
        rootCause: String,
        solution: String,
    ): String {
        val canonical = listOf(
            category.name,
            normalizeText(SecretSanitizer.sanitize(title)),
            normalizeText(SecretSanitizer.sanitize(problemDescription)),
            normalizeText(SecretSanitizer.sanitize(rootCause)),
            normalizeText(SecretSanitizer.sanitize(solution)),
        ).joinToString("|")
        return sha256Hex(canonical)
    }

    /**
     * Evaluates whether [candidate] duplicates any record in [existingRecords].
     * Strictly preserves distinct root causes even if symptoms/error codes match identically.
     */
    fun analyzeDuplicate(
        candidate: ExperienceMemoryEntity,
        existingRecords: List<ExperienceMemoryEntity>,
    ): DuplicateAnalysisResult {
        val activeExisting = existingRecords.filter { !it.isDeleted && it.status != KnowledgeStatus.REVOKED }
        if (activeExisting.isEmpty()) {
            return DuplicateAnalysisResult(matchKind = DuplicateMatchKind.NONE)
        }

        // 1. Exact SHA-256 content match
        val exactMatch = activeExisting.firstOrNull {
            candidate.contentSha256.isNotBlank() &&
                it.contentSha256 == candidate.contentSha256 &&
                it.category == candidate.category
        }
        if (exactMatch != null) {
            return DuplicateAnalysisResult(
                matchKind = DuplicateMatchKind.EXACT_SHA256,
                matchedExperience = exactMatch,
                problemSimilarity = 1.0,
                rootCauseSimilarity = 1.0,
                shouldMerge = true,
                rationale = "Exact SHA-256 match with ${exactMatch.experienceId}.",
            )
        }

        // 2. Semantic comparison (preserving distinct root causes)
        val candProblemText = "${candidate.title} ${candidate.problemDescription} ${candidate.errorSymptoms}"
        val candRootText = candidate.rootCause
        val candSolText = candidate.solution

        var bestSemanticMatch: ExperienceMemoryEntity? = null
        var bestProblemSim = 0.0
        var bestRootSim = 0.0
        var bestSolSim = 0.0

        for (existing in activeExisting) {
            if (existing.category != candidate.category) continue
            val exProblemText = "${existing.title} ${existing.problemDescription} ${existing.errorSymptoms}"
            val problemSim = semanticSimilarity(candProblemText, exProblemText)
            val fpSame = candidate.bugFingerprint.fingerprintSha256.isNotBlank() &&
                candidate.bugFingerprint.fingerprintSha256 == existing.bugFingerprint.fingerprintSha256
            val effectiveProblemSim = if (fpSame) maxOf(problemSim, 0.85) else problemSim

            if (effectiveProblemSim < 0.45) continue

            val bothHaveRootCause = candRootText.isNotBlank() && existing.rootCause.isNotBlank()
            val rootSim = if (bothHaveRootCause) semanticSimilarity(candRootText, existing.rootCause) else 0.0
            val solSim = if (candSolText.isNotBlank() && existing.solution.isNotBlank()) {
                semanticSimilarity(candSolText, existing.solution)
            } else 0.0

            val combined = effectiveProblemSim * 0.4 + rootSim * 0.4 + solSim * 0.2
            val bestCombined = bestProblemSim * 0.4 + bestRootSim * 0.4 + bestSolSim * 0.2
            if (combined > bestCombined) {
                bestSemanticMatch = existing
                bestProblemSim = effectiveProblemSim
                bestRootSim = rootSim
                bestSolSim = solSim
            }
        }

        val matched = bestSemanticMatch ?: return DuplicateAnalysisResult(matchKind = DuplicateMatchKind.NONE)

        val bothHaveRootCause = candidate.rootCause.isNotBlank() && matched.rootCause.isNotBlank()
        // Distinct root causes MUST NOT be merged even if error code/symptom is identical
        if (bothHaveRootCause && bestRootSim < DISTINCT_ROOT_CAUSE_THRESHOLD) {
            return DuplicateAnalysisResult(
                matchKind = DuplicateMatchKind.SAME_SYMPTOM_DIFFERENT_ROOT_CAUSE,
                matchedExperience = matched,
                problemSimilarity = bestProblemSim,
                rootCauseSimilarity = bestRootSim,
                shouldMerge = false,
                rationale = "Preserved separate record: similar symptom (${"%.2f".format(bestProblemSim)}) " +
                    "but distinct root cause (${"%.2f".format(bestRootSim)}) vs ${matched.experienceId}.",
            )
        }

        val isSemanticDuplicate = (bothHaveRootCause && bestProblemSim >= 0.55 && bestRootSim >= 0.60) ||
            (!bothHaveRootCause && bestProblemSim >= 0.75 && bestSolSim >= 0.65)

        return if (isSemanticDuplicate) {
            DuplicateAnalysisResult(
                matchKind = DuplicateMatchKind.SEMANTIC_SAME_ROOT_CAUSE,
                matchedExperience = matched,
                problemSimilarity = bestProblemSim,
                rootCauseSimilarity = bestRootSim,
                shouldMerge = true,
                rationale = "Semantic duplicate of ${matched.experienceId} (problem=${"%.2f".format(bestProblemSim)}, rootCause=${"%.2f".format(bestRootSim)}).",
            )
        } else {
            DuplicateAnalysisResult(
                matchKind = DuplicateMatchKind.NONE,
                matchedExperience = matched,
                problemSimilarity = bestProblemSim,
                rootCauseSimilarity = bestRootSim,
                shouldMerge = false,
            )
        }
    }

    fun normalizeErrorMessage(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.trim()
            .let { uuidRegex.replace(it, "<UUID>") }
            .let { timestampRegex.replace(it, "<TS>") }
            .let { hexAddrRegex.replace(it, "<ADDR>") }
            .let { lineNumRegex.replace(it, ":<LINE>") }
            .let { numericIdRegex.replace(it, "<ID>") }
            .replace(Regex("\\s+"), " ")
            .lowercase()
            .take(280)
    }

    fun extractStackTraceSignature(stackTrace: String): String {
        if (stackTrace.isBlank()) return ""
        return stackFrameRegex.findAll(stackTrace)
            .map { it.groupValues[1] }
            .filter { frame ->
                !frame.startsWith("java.lang.Thread") &&
                    !frame.startsWith("kotlin.coroutines") &&
                    !frame.startsWith("kotlinx.coroutines")
            }
            .take(4)
            .joinToString("->")
            .lowercase()
    }

    fun semanticSimilarity(a: String, b: String): Double {
        val tokensA = tokenize(a)
        val tokensB = tokenize(b)
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        val intersection = tokensA.count { it in tokensB }
        val union = (tokensA + tokensB).size
        val jaccard = if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
        val dice = (2.0 * intersection) / (tokensA.size + tokensB.size).toDouble()
        return (jaccard * 0.55 + dice * 0.45).coerceIn(0.0, 1.0)
    }

    fun tokenize(text: String): Set<String> = text.lowercase()
        .split(Regex("[^a-z0-9_\\u0E00-\\u0E7F]+"))
        .filter { it.length >= 2 && it !in STOP_WORDS }
        .toSet()

    private fun normalizeText(text: String): String = text.lowercase()
        .replace(Regex("\\s+"), " ")
        .trim()

    fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private const val DISTINCT_ROOT_CAUSE_THRESHOLD = 0.45

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "from", "that", "this", "into", "when", "where",
        "was", "were", "are", "is", "be", "been", "not", "but", "have", "has", "had",
        "can", "will", "should", "must", "use", "using", "used", "error", "issue",
    )
}

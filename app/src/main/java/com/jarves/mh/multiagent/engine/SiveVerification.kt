package com.jarves.mh.multiagent.engine

import java.io.File
import java.security.MessageDigest

/**
 * SIVE (SPV Intelligent Verification Engine) — Phases 2–4 building blocks.
 *
 * Everything in this file is deliberately free of Android imports so the logic can be compiled and
 * executed on a plain JVM and proven, instead of only "written". Callers pass in plain data.
 *
 * Design rule repeated everywhere: when the engine is not sure, it must choose the SAFER option
 * (broader verification, no cache reuse, UNVERIFIED artifact) and must say why.
 */

// ---------------------------------------------------------------------------------------------
// Phase 2.1 — Smart Change Impact Analyzer
// ---------------------------------------------------------------------------------------------

enum class ChangeArea {
    UI,
    BUSINESS_LOGIC,
    DATABASE,
    API,
    AUTH,
    BUILD_CONFIG,
    SHARED_MODULE,
    DOCUMENTATION,
    TEST,
    UNKNOWN,
}

enum class VerificationLevel { FAST, STANDARD, FULL }

data class ChangedFile(val path: String, val status: Char = 'M') {
    val isDeleted: Boolean get() = status == 'D'
    val isRenamed: Boolean get() = status == 'R'
}

data class ImpactReport(
    val areas: Set<ChangeArea>,
    val affectedModules: Set<String>,
    val changedFiles: List<ChangedFile>,
    val riskScore: Int,
    val level: VerificationLevel,
    val requiredChecks: List<String>,
    val rationale: List<String>,
) {
    val hasUnknownImpact: Boolean get() = ChangeArea.UNKNOWN in areas
}

object ChangeImpactAnalyzer {
    private val AREA_RULES: List<Pair<ChangeArea, Regex>> = listOf(
        ChangeArea.TEST to Regex("""(?i)(^|/)(test|androidTest|tests)/|(?i)(Test|Spec)\.(kt|java|js|ts)$"""),
        ChangeArea.BUILD_CONFIG to Regex(
            """(?i)(^|/)(build\.gradle(\.kts)?|settings\.gradle(\.kts)?|gradle\.properties|gradle-wrapper\.properties|libs\.versions\.toml|AndroidManifest\.xml|proguard.*\.pro)$""",
        ),
        ChangeArea.DATABASE to Regex("""(?i)(^|/)(db|database|dao|migration|migrations|entities?)(/|$)|Room|Entity\.kt$|Dao\.kt$"""),
        ChangeArea.AUTH to Regex("""(?i)(auth|login|session|token|credential|oauth|permission)"""),
        ChangeArea.API to Regex("""(?i)(api|network|client|endpoint|dto|retrofit|graphql|routes?)(/|\.|$)"""),
        ChangeArea.UI to Regex("""(?i)(ui|screen|compose|fragment|activity|view|layout|theme)(/|\.|$)"""),
        ChangeArea.DOCUMENTATION to Regex("""(?i)\.(md|txt|rst|adoc)$"""),
        ChangeArea.BUSINESS_LOGIC to Regex("""(?i)\.(kt|java|py|js|ts|go|rs|rb|php|swift|c|cpp)$"""),
    )

    /** Files that can never affect compiled behaviour on their own. */
    private val NON_CODE = Regex("""(?i)(\.md|\.txt|\.png|\.jpg|\.jpeg|\.webp|\.gif|\.svg|\.ico)$""")

    fun analyze(
        files: List<ChangedFile>,
        moduleOf: (String) -> String = { path -> path.substringBefore('/').ifBlank { "app" } },
        dependencyMap: Map<String, Set<String>> = emptyMap(),
        sharedModules: Set<String> = emptySet(),
    ): ImpactReport {
        if (files.isEmpty()) {
            return ImpactReport(
                areas = emptySet(),
                affectedModules = emptySet(),
                changedFiles = emptyList(),
                riskScore = 0,
                level = VerificationLevel.FAST,
                requiredChecks = listOf("compile"),
                rationale = listOf("No files changed; only a cheap compilation check is required."),
            )
        }

        val areas = linkedSetOf<ChangeArea>()
        val rationale = mutableListOf<String>()
        files.forEach { file ->
            val matched = AREA_RULES.firstOrNull { it.second.containsMatchIn(file.path) }?.first
            val area = matched ?: if (NON_CODE.containsMatchIn(file.path)) {
                ChangeArea.DOCUMENTATION
            } else {
                ChangeArea.UNKNOWN
            }
            if (areas.add(area)) {
                rationale += when (area) {
                    ChangeArea.UNKNOWN -> "Could not classify ${file.path}; impact unknown, verification widened."
                    else -> "${file.path} classified as ${area.name}."
                }
            }
            if (file.isRenamed) rationale += "${file.path} was renamed; references may still point at the old path."
        }

        val direct = files.map { moduleOf(it.path) }.toSet()
        val affected = linkedSetOf<String>()
        affected += direct
        // One level of dependents: if a shared/low-level module changes, its consumers are affected.
        dependencyMap.forEach { (module, deps) ->
            if (deps.any { it in direct }) affected += module
        }
        if (direct.any { it in sharedModules }) {
            rationale += "A shared module changed; every dependent module is included."
            dependencyMap.forEach { (module, deps) -> if (deps.any { it in direct }) affected += module }
        }

        var risk = 0
        if (ChangeArea.BUILD_CONFIG in areas) risk += 40
        if (ChangeArea.AUTH in areas) risk += 30
        if (ChangeArea.DATABASE in areas) risk += 25
        if (ChangeArea.API in areas) risk += 20
        if (ChangeArea.SHARED_MODULE in areas || direct.any { it in sharedModules }) risk += 20
        if (ChangeArea.BUSINESS_LOGIC in areas) risk += 10
        if (ChangeArea.UI in areas) risk += 5
        if (ChangeArea.UNKNOWN in areas) risk += 50
        if (files.any { it.isDeleted }) risk += 10
        if (files.size > 30) risk += 10

        val level = when {
            ChangeArea.UNKNOWN in areas -> VerificationLevel.FULL
            risk >= 40 -> VerificationLevel.FULL
            risk >= 15 -> VerificationLevel.STANDARD
            files.all { NON_CODE.containsMatchIn(it.path) } -> VerificationLevel.FAST
            else -> VerificationLevel.STANDARD
        }

        val checks = when (level) {
            VerificationLevel.FAST -> listOf("compile")
            VerificationLevel.STANDARD -> listOf("compile", "unit_tests")
            VerificationLevel.FULL -> listOf("compile", "unit_tests", "integration_tests", "assemble_debug")
        }

        rationale += when (level) {
            VerificationLevel.FAST -> "Low risk (score $risk): fast focused verification."
            VerificationLevel.STANDARD -> "Moderate risk (score $risk): impacted modules plus unit tests."
            VerificationLevel.FULL -> "High or unknown risk (score $risk): full verification."
        }

        return ImpactReport(
            areas = areas,
            affectedModules = affected,
            changedFiles = files,
            riskScore = risk,
            level = level,
            requiredChecks = checks,
            rationale = rationale,
        )
    }

    /** Parses `git diff --name-status` output into [ChangedFile]s. */
    fun parseNameStatus(output: String): List<ChangedFile> = output.lineSequence()
        .mapNotNull { line ->
            val parts = line.trim().split('\t')
            if (parts.size < 2) return@mapNotNull null
            val status = parts[0].firstOrNull()?.uppercaseChar() ?: 'M'
            val path = when (status) {
                'R' -> parts.getOrNull(2) ?: parts[1]
                else -> parts[1]
            }
            ChangedFile(path, status)
        }
        .toList()
}

// ---------------------------------------------------------------------------------------------
// Phase 2.2 — Adaptive Verification Planner
// ---------------------------------------------------------------------------------------------

data class VerificationStep(val name: String, val reason: String, val mandatory: Boolean)

data class VerificationPlan(
    val level: VerificationLevel,
    val steps: List<VerificationStep>,
    val skipped: List<VerificationStep>,
    val affectedModules: Set<String>,
    val rationale: List<String>,
) {
    fun commandFor(step: String): String? = when (step) {
        "compile" -> "./gradlew compileDebugKotlin --offline"
        "unit_tests" -> "./gradlew testDebugUnitTest --offline"
        "integration_tests" -> "./gradlew testDebugUnitTest --tests '*Integration*' --offline"
        "assemble_debug" -> "./gradlew assembleDebug --offline"
        else -> null
    }
}

object VerificationPlanner {
    fun plan(
        impact: ImpactReport,
        alwaysMandatory: Set<String> = setOf("compile", "unit_tests"),
    ): VerificationPlan {
        val wanted = impact.requiredChecks.toMutableSet()
        // Mandatory checks can never be skipped, even for a FAST plan.
        wanted += alwaysMandatory

        val steps = mutableListOf<VerificationStep>()
        val skipped = mutableListOf<VerificationStep>()

        VERIFICATION_CATALOGUE.keys.forEach { check ->
            if (check in wanted) {
                steps += VerificationStep(
                    name = check,
                    reason = reasonFor(check, impact),
                    mandatory = check in alwaysMandatory || impact.level == VerificationLevel.FULL,
                )
            } else {
                skipped += VerificationStep(
                    name = check,
                    reason = "Not required for risk score ${impact.riskScore} (${impact.level.name}).",
                    mandatory = false,
                )
            }
        }

        val rationale = buildList {
            addAll(impact.rationale)
            add("Plan level ${impact.level.name} selected from risk score ${impact.riskScore}.")
            if (impact.hasUnknownImpact) add("Unknown impact forced full verification; nothing was skipped for convenience.")
        }

        return VerificationPlan(
            level = impact.level,
            steps = steps,
            skipped = skipped,
            affectedModules = impact.affectedModules,
            rationale = rationale,
        )
    }

    private val VERIFICATION_CATALOGUE: Map<String, String> = linkedMapOf(
        "compile" to "Compilation catches broken references immediately.",
        "unit_tests" to "Unit tests cover the changed logic.",
        "integration_tests" to "API/database changes need integration coverage.",
        "assemble_debug" to "Build configuration changes must still produce an APK.",
    )

    private fun reasonFor(check: String, impact: ImpactReport): String = when {
        check in impact.requiredChecks && impact.areas.isNotEmpty() ->
            "Required because the change includes ${impact.areas.joinToString { it.name }}."
        else -> VERIFICATION_CATALOGUE[check] ?: "Selected by the verification plan."
    }
}

// ---------------------------------------------------------------------------------------------
// Phase 2.5 — Safe Verification Cache
// ---------------------------------------------------------------------------------------------

data class VerificationCacheInputs(
    val sourceHashes: List<String>,
    val dependencyHashes: List<String> = emptyList(),
    val buildScripts: List<String> = emptyList(),
    val jdkVersion: String = "",
    val androidSdkVersion: String = "",
    val gradleVersion: String = "",
    val pluginVersions: List<String> = emptyList(),
    val testCommand: String = "",
    val environmentFingerprint: String = "",
    val dependsOnExternalServices: Boolean = false,
)

data class CacheDecision(val reusable: Boolean, val reason: String)

object VerificationCache {
    fun fingerprint(inputs: VerificationCacheInputs): String {
        val canonical = buildString {
            appendLine(inputs.sourceHashes.sorted().joinToString(","))
            appendLine(inputs.dependencyHashes.sorted().joinToString(","))
            appendLine(inputs.buildScripts.sorted().joinToString(","))
            appendLine(inputs.jdkVersion)
            appendLine(inputs.androidSdkVersion)
            appendLine(inputs.gradleVersion)
            appendLine(inputs.pluginVersions.sorted().joinToString(","))
            appendLine(inputs.testCommand)
            appendLine(inputs.environmentFingerprint)
        }
        return sha256(canonical.toByteArray())
    }

    fun decide(
        inputs: VerificationCacheInputs,
        cachedFingerprint: String?,
        cachedAtMillis: Long?,
        nowMillis: Long,
        ttlMillis: Long = 6 * 60 * 60 * 1000L,
    ): CacheDecision {
        if (inputs.dependsOnExternalServices) {
            return CacheDecision(false, "Verification depends on an external service; results are never reused.")
        }
        if (cachedFingerprint.isNullOrBlank() || cachedAtMillis == null) {
            return CacheDecision(false, "No cached verification evidence.")
        }
        if (cachedFingerprint != fingerprint(inputs)) {
            return CacheDecision(false, "An input that affects validity changed (source, dependency, toolchain or command).")
        }
        if (nowMillis - cachedAtMillis > ttlMillis) {
            return CacheDecision(false, "Cached evidence expired.")
        }
        return CacheDecision(true, "Cached evidence reused: inputs and environment are identical.")
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

// ---------------------------------------------------------------------------------------------
// Phase 3.5 — Final Artifact Integrity
// ---------------------------------------------------------------------------------------------

enum class ArtifactStatus { VERIFIED, UNVERIFIED, FAILED }

data class ArtifactIntegrityResult(
    val status: ArtifactStatus,
    val sha256: String?,
    val sizeBytes: Long,
    val reason: String,
)

object ArtifactIntegrity {
    /**
     * Ties an APK to the source revision that produced it. A timestamp alone is never accepted as
     * proof: without a recorded revision the result is UNVERIFIED, not "probably fine".
     */
    fun verify(
        apk: File?,
        builtCommitSha: String?,
        expectedCommitSha: String?,
        expectedSha256: String? = null,
        buildExitCode: Int? = null,
    ): ArtifactIntegrityResult {
        if (buildExitCode != null && buildExitCode != 0) {
            return ArtifactIntegrityResult(ArtifactStatus.FAILED, null, 0L, "Build exited with code $buildExitCode.")
        }
        if (apk == null || !apk.isFile) {
            return ArtifactIntegrityResult(ArtifactStatus.FAILED, null, 0L, "APK not found on disk.")
        }
        if (apk.length() <= 0L) {
            return ArtifactIntegrityResult(ArtifactStatus.FAILED, null, 0L, "APK is empty.")
        }
        if (builtCommitSha.isNullOrBlank()) {
            return ArtifactIntegrityResult(
                ArtifactStatus.UNVERIFIED,
                null,
                apk.length(),
                "APK exists but the source revision used for the build was not recorded.",
            )
        }
        if (!expectedCommitSha.isNullOrBlank() &&
            !builtCommitSha.equals(expectedCommitSha, ignoreCase = true)
        ) {
            return ArtifactIntegrityResult(
                ArtifactStatus.FAILED,
                null,
                apk.length(),
                "APK was built from $builtCommitSha but $expectedCommitSha is being verified; rebuild required.",
            )
        }
        val actual = runCatching { VerificationCache.sha256(apk) }.getOrNull()
            ?: return ArtifactIntegrityResult(ArtifactStatus.UNVERIFIED, null, apk.length(), "Could not hash the APK.")
        if (!expectedSha256.isNullOrBlank() && !actual.equals(expectedSha256, ignoreCase = true)) {
            return ArtifactIntegrityResult(
                ArtifactStatus.FAILED,
                actual,
                apk.length(),
                "APK checksum does not match the recorded value; artifact is not trustworthy.",
            )
        }
        return ArtifactIntegrityResult(
            ArtifactStatus.VERIFIED,
            actual,
            apk.length(),
            "APK built from $builtCommitSha, sha256=$actual, ${apk.length()} bytes.",
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Phases 3.4 / 4.1 / 4.2 — execution state, metrics, adaptive timeouts
// ---------------------------------------------------------------------------------------------

enum class ExecutionState { QUEUED, STARTING, RUNNING, WAITING, CANCELLING, COMPLETED, FAILED, TIMEOUT, CANCELLED, UNKNOWN }

data class ExecutionHeartbeat(
    val operationId: String,
    val state: ExecutionState,
    val startedAtMillis: Long,
    val lastHeartbeatMillis: Long,
    val processId: Long? = null,
    val processInspectable: Boolean = true,
) {
    /**
     * A silent heartbeat is a diagnostic signal, not proof of death. When the platform cannot
     * inspect the process we return UNKNOWN instead of inventing a state.
     */
    fun evaluate(
        nowMillis: Long,
        stallAfterMillis: Long = 120_000L,
        lostAfterMillis: Long = 900_000L,
    ): ExecutionState {
        if (state in setOf(
                ExecutionState.COMPLETED,
                ExecutionState.FAILED,
                ExecutionState.TIMEOUT,
                ExecutionState.CANCELLED,
            )
        ) {
            return state
        }
        val silentFor = nowMillis - lastHeartbeatMillis
        if (!processInspectable) {
            return if (silentFor > lostAfterMillis) ExecutionState.UNKNOWN else ExecutionState.RUNNING
        }
        return when {
            silentFor > lostAfterMillis -> ExecutionState.UNKNOWN
            silentFor > stallAfterMillis -> ExecutionState.WAITING
            else -> ExecutionState.RUNNING
        }
    }
}

enum class VerificationCategory { MODEL_REQUEST, AI_REVIEW, GRADLE_COMPILE, UNIT_TEST, INTEGRATION_TEST, INSTRUMENTATION_TEST, APK_PACKAGING }

data class TimeoutPolicy(
    val category: VerificationCategory,
    val minimumMs: Long,
    val defaultMs: Long,
    val maximumMs: Long,
)

object TimeoutBudget {
    private val POLICIES = mapOf(
        VerificationCategory.MODEL_REQUEST to TimeoutPolicy(VerificationCategory.MODEL_REQUEST, 60_000, 300_000, 900_000),
        VerificationCategory.AI_REVIEW to TimeoutPolicy(VerificationCategory.AI_REVIEW, 120_000, 420_000, 1_200_000),
        VerificationCategory.GRADLE_COMPILE to TimeoutPolicy(VerificationCategory.GRADLE_COMPILE, 120_000, 600_000, 1_800_000),
        VerificationCategory.UNIT_TEST to TimeoutPolicy(VerificationCategory.UNIT_TEST, 120_000, 600_000, 1_800_000),
        VerificationCategory.INTEGRATION_TEST to TimeoutPolicy(VerificationCategory.INTEGRATION_TEST, 180_000, 900_000, 2_400_000),
        VerificationCategory.INSTRUMENTATION_TEST to TimeoutPolicy(VerificationCategory.INSTRUMENTATION_TEST, 300_000, 1_200_000, 3_000_000),
        VerificationCategory.APK_PACKAGING to TimeoutPolicy(VerificationCategory.APK_PACKAGING, 120_000, 480_000, 1_500_000),
    )

    fun policyFor(category: VerificationCategory): TimeoutPolicy = POLICIES.getValue(category)

    /**
     * Recommends a timeout from measured durations. Uses p95 * 1.5, clamped into the category's
     * safe bounds, and never lowers below the default on a small sample.
     */
    fun recommend(category: VerificationCategory, historicalMillis: List<Long>): TimeoutPolicy {
        val policy = policyFor(category)
        val samples = historicalMillis.filter { it > 0L }.sorted()
        if (samples.size < 5) return policy
        val p95 = samples[((samples.size - 1) * 0.95).toInt()]
        val suggested = (p95 * 1.5).toLong().coerceIn(policy.minimumMs, policy.maximumMs)
        return policy.copy(defaultMs = maxOf(suggested, policy.defaultMs).coerceAtMost(policy.maximumMs))
    }
}

data class VerificationMetrics(
    val totalDurationMs: Long = 0L,
    val reviewDurationMs: Long = 0L,
    val buildDurationMs: Long = 0L,
    val testDurationMs: Long = 0L,
    val retries: Int = 0,
    val timeouts: Int = 0,
    val duplicateExecutions: Int = 0,
    val cacheHits: Int = 0,
    val cacheMisses: Int = 0,
    val repairRounds: Int = 0,
    val falseApprovals: Int = 0,
) {
    val cacheHitRate: Double
        get() = if (cacheHits + cacheMisses == 0) 0.0 else cacheHits.toDouble() / (cacheHits + cacheMisses)

    fun summary(): String = buildString {
        append("verification=${totalDurationMs}ms")
        append(" review=${reviewDurationMs}ms")
        append(" build=${buildDurationMs}ms")
        append(" tests=${testDurationMs}ms")
        append(" retries=$retries")
        append(" timeouts=$timeouts")
        append(" duplicate=$duplicateExecutions")
        append(" cache=${"%.0f".format(cacheHitRate * 100)}%")
        append(" repairs=$repairRounds")
        append(" falseApprovals=$falseApprovals")
    }
}

object VerificationMetricsStore {
    private val byTask = java.util.concurrent.ConcurrentHashMap<String, VerificationMetrics>()

    fun record(taskId: String, update: (VerificationMetrics) -> VerificationMetrics) {
        byTask.compute(taskId) { _, current -> update(current ?: VerificationMetrics()) }
    }

    fun snapshot(taskId: String): VerificationMetrics = byTask[taskId] ?: VerificationMetrics()

    fun forget(taskId: String) {
        byTask.remove(taskId)
    }

    /** Emits a bounded set of metric lines for the activity feed instead of persistent spam. */
    fun reportLine(taskId: String): String = "SIVE ${snapshot(taskId).summary()}"
}

/**
 * SIVE Phase 4.4 — the observability record the UI renders.
 *
 * Every field here is a *recorded fact*: a stage that actually ran, a counter the engine actually
 * incremented, or an operation whose state is genuinely known. There is deliberately no
 * percentage-of-completion field: a verification cycle has no measurable total, so any such
 * number would be fabricated. Callers that want progress use [CompletedStep] milestones, which
 * only advance when a step really finished.
 *
 * The model is pure data so it can be asserted in the JVM harness; the composable that renders it
 * stays a thin mapping.
 */
data class VerificationStatusReport(
    val taskId: String,
    /** Current stage label, e.g. "reviewing", "building", "testing", "diagnosing". Null = idle. */
    val stage: String? = null,
    val activeOperations: List<ActiveOperation> = emptyList(),
    val completedMilestones: List<String> = emptyList(),
    val pendingMilestones: List<String> = emptyList(),
    val reviewStatus: ReviewStatus? = null,
    val reviewDetail: String? = null,
    val metrics: VerificationMetrics = VerificationMetrics(),
    val evidenceComplete: Boolean = false,
    val artifactStatus: StampedArtifactVerifier.Result? = null,
    val lastFailureExplanation: String? = null,
) {
    /**
     * Milestone progress is only meaningful when the plan is known. An empty plan reports
     * "unknown" rather than 0%, and a plan with no finished step reports 0 — both are facts.
     */
    val milestoneProgress: Float?
        get() {
            val total = completedMilestones.size + pendingMilestones.size
            if (total == 0) return null
            return completedMilestones.size.toFloat() / total
        }

    /** True when everything the cycle planned has finished, so a final result may be emitted. */
    val allMilestonesSettled: Boolean
        get() = pendingMilestones.isEmpty() && completedMilestones.isNotEmpty()

    /**
     * A human-readable one-liner for the activity feed. Built from facts only; never asserts
     * success that the evidence does not support.
     */
    fun headline(): String = buildString {
        append(stage?.let { "Stage: $it" } ?: "Idle")
        val review = reviewStatus
        if (review != null) append(" | review: ${review.name}")
        if (activeOperations.isNotEmpty()) append(" | active: ${activeOperations.size}")
        milestoneProgress?.let { append(" | steps ${completedMilestones.size}/${completedMilestones.size + pendingMilestones.size}") }
        append(" | evidence: ${if (evidenceComplete) "complete" else "incomplete"}")
        artifactStatus?.let { append(" | artifact: ${it.status.name}") }
    }
}

/** One operation that is genuinely running right now. */
data class ActiveOperation(
    val executionId: String,
    val label: String,
    val state: ExecutionState,
    val startedAtMillis: Long,
    val lastHeartbeatMillis: Long,
    val stalled: Boolean = false,
)

/**
 * SIVE Phase 4.3 — adaptive hints derived from *measured* history.
 *
 * These are advisory: the planner may use them to order work, but they can never remove a
 * mandatory check. [basedOnSamples] is exposed so the UI can show how thin the evidence is.
 */
data class VerificationStrategyHint(
    val suggestedLevel: VerificationLevel?,
    val basedOnSamples: Int,
    val measured: Boolean,
    val rationale: String,
)

object VerificationStrategyAdvisor {
    /**
     * Below this many observations, history is too thin to justify changing strategy, so the
     * caller is told to keep its risk-based default. Prevents "adapting" off one lucky run.
     */
    const val MIN_SAMPLES = 5

    /**
     * Recommend a level for the next cycle from prior outcomes.
     *
     * A cycle whose previous rounds needed repairs is *raised* to at least STANDARD; a clean
     * history with enough samples may be lowered to FAST. Mandatory full checks are still the
     * planner's call — this only steers the starting point.
     */
    fun recommend(
        completedCycles: Int,
        repairRoundsTotal: Int,
        previousLevel: VerificationLevel?,
        riskRequiresFull: Boolean,
    ): VerificationStrategyHint {
        if (riskRequiresFull) {
            return VerificationStrategyHint(
                suggestedLevel = VerificationLevel.FULL,
                basedOnSamples = completedCycles,
                measured = true,
                rationale = "Change impact requires FULL verification; history cannot lower it.",
            )
        }
        if (completedCycles < MIN_SAMPLES) {
            return VerificationStrategyHint(
                suggestedLevel = null,
                basedOnSamples = completedCycles,
                measured = false,
                rationale = "Only $completedCycles completed cycle(s); need $MIN_SAMPLES before adapting. Keep risk-based default.",
            )
        }
        val reworkRate = repairRoundsTotal.toDouble() / completedCycles
        val suggested = when {
            reworkRate >= 0.5 -> VerificationLevel.FULL
            reworkRate >= 0.2 -> VerificationLevel.STANDARD
            else -> VerificationLevel.FAST
        }
        return VerificationStrategyHint(
            suggestedLevel = suggested,
            basedOnSamples = completedCycles,
            measured = true,
            rationale = "Rework rate ${"%.0f".format(reworkRate * 100)}% over $completedCycles cycles" +
                (previousLevel?.let { " (previous: ${it.name})" } ?: "") +
                " -> ${suggested.name}.",
        )
    }
}

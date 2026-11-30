package com.jarves.mh.multiagent.engine

import com.jarves.mh.runtime.LedgerStatus

/**
 * SIVE Phase 6 + Phase 8 — failure diagnosis, repair-loop prevention and immediate reporting.
 *
 * Why this exists: a failed verification used to produce `"Completed."` or a raw tail of the log.
 * The user could not tell which test failed, why, which file to open, or what to run next. Worse,
 * the pipeline would re-run the whole suite from the beginning, and if the same failure came back
 * it would repair again — up to the review budget, repeatedly, with no memory of having already
 * seen that exact failure.
 *
 * What this file does:
 *  - Extracts the *actual* failing tests and compile errors from a real build/test log.
 *  - Groups them, names the root cause and the affected files, and proposes a concrete next action.
 *  - Tracks how many times each distinct failure signature has been repaired, so an identical
 *    failure that survives a repair stops the loop and escalates instead of spinning.
 *  - Renders a structured report with an explicit status, never a bare "Completed."
 *
 * No Android imports: pure log parsing and bookkeeping, executed on a plain JVM by the harness.
 */

enum class FailureCategory {
    COMPILATION,
    ASSERTION,
    DEPENDENCY,
    NETWORK,
    TIMEOUT,
    CONFIGURATION,
    TEST_INFRA,
    UNKNOWN,
}

/** One concrete failure extracted from the log. */
data class TestFailure(
    val name: String,
    val category: FailureCategory,
    val message: String,
    val file: String? = null,
    val line: Int? = null,
) {
    /** Identity used to detect "the same failure came back". Deliberately ignores volatile text. */
    val signature: String
        get() = buildString {
            append(category.name).append('|').append(name.trim().lowercase())
            if (!file.isNullOrBlank()) append('|').append(file.trim().substringAfterLast('/').lowercase())
            if (line != null) append(':').append(line)
        }

    fun describe(): String = buildString {
        append(name)
        if (!file.isNullOrBlank()) {
            append(" (").append(file)
            if (line != null) append(':').append(line)
            append(')')
        }
        append(": ").append(message)
    }
}

data class FailureDiagnosis(
    val failures: List<TestFailure>,
    val rootCauses: List<String>,
    val affectedFiles: List<String>,
    val recommendations: List<String>,
    /** Set when every failure belongs to one category, i.e. they share a single cause. */
    val sharedCause: FailureCategory? = null,
    /** Narrow re-run command covering only the failing tests, when it can be derived. */
    val rerunCommand: String? = null,
    val exitCode: Int? = null,
) {
    val hasFailures: Boolean get() = failures.isNotEmpty()

    /** Stable identity of the whole failure set, used by [RepairLoopGuard]. */
    val signature: String
        get() = failures.map { it.signature }.sorted().joinToString(";")

    val failedTestNames: List<String> get() = failures.map { it.name }.distinct()

    fun summary(): String {
        if (!hasFailures) return "No failure detected in the captured output."
        return buildString {
            append(failures.size).append(" failure(s)")
            sharedCause?.let { append(" sharing one cause (").append(it.name).append(')') }
            append(": ")
            append(failedTestNames.take(8).joinToString(", "))
            if (failedTestNames.size > 8) append(" …")
        }
    }
}

object FailureDiagnoser {
    private val KOTLIN_COMPILE = Regex(
        """^\s*e:\s*(?:file://)?(.+?\.(?:kt|kts|java)):(\d+)(?::(\d+))?\s*(.+)$""",
    )
    private val JAVA_COMPILE = Regex(
        """^\s*(?:.*/)?(.+?\.(?:java|kt)):(\d+):\s*(?:error|warning):\s*(.+)$""",
    )
    private val GRADLE_TEST_FAILED = Regex(
        """^\s*([\w.$]+)\s*[>.]\s*(.+?)\s+FAILED\s*$""",
    )
    private val TASK_FAILED = Regex("""^\s*>\s*Task\s+(\S+)\s+FAILED\s*$""")
    private val STACK_FRAME = Regex(
        """^\s*at\s+([\w.$]+)\.([\w$<>]+)\(([\w.]*?\.(?:kt|java))(?::(\d+))?\)""",
    )
    private val EXCEPTION = Regex("""^\s*(?:Caused by:\s*)?([\w.$]+(?:Exception|Error))(?::\s*(.*))?$""")
    private val WHAT_WENT_WRONG = Regex(
        """(?m)^\s*\*\s*What went wrong:\s*$([\s\S]{0,1200}?)(?:^\s*\*\s*Try:|^\s*\*|^\s*FAILURE:|\z)""",
    )

    private val DEPENDENCY_HINTS = Regex(
        "(?i)(could not resolve|could not find|could not download|no matching variant|" +
            "failed to resolve|unresolved dependency|offline mode)",
    )
    private val NETWORK_HINTS = Regex(
        "(?i)(connection refused|connection reset|unknown host|no route to host|timed out|" +
            "ssl handshake|tls handshake|dns)",
    )
    private val CONFIG_HINTS = Regex(
        "(?i)(could not determine java version|unsupported class file|incompatible version|" +
            "sdk location not found|android_home|unknown property)",
    )
    private val TEST_INFRA_HINTS = Regex(
        "(?i)(no tests found|test events were not received|there were failing tests|no test source)",
    )

    /**
     * Diagnoses a real log. Never invents a failure: when nothing matches, the result is empty and
     * the caller must report the raw exit code instead of a fabricated cause.
     */
    fun diagnose(output: String, exitCode: Int? = null, maxFailures: Int = 200): FailureDiagnosis {
        val lines = output.lineSequence().toList()
        val failures = linkedMapOf<String, TestFailure>()
        val taskFailures = mutableListOf<TestFailure>()

        fun add(failure: TestFailure) {
            if (failures.size >= maxFailures) return
            // The same failing test can appear twice: once as a Gradle "FAILED" line and once as an
            // exception with a stack frame. Keep the richer record instead of counting it twice.
            val existing = failures.values.firstOrNull {
                it.category == failure.category && it.name.equals(failure.name, ignoreCase = true)
            }
            when {
                existing == null -> failures[failure.signature] = failure
                existing.file == null && failure.file != null -> {
                    failures.remove(existing.signature)
                    failures[failure.signature] = failure
                }
            }
        }

        // 1) Per-line patterns.
        for (line in lines) {
            val compileMatch = KOTLIN_COMPILE.find(line)
            if (compileMatch != null) {
                add(
                    TestFailure(
                        name = "compile:${compileMatch.groupValues[1].substringAfterLast('/')}",
                        category = FailureCategory.COMPILATION,
                        message = compileMatch.groupValues[4].trim(),
                        file = compileMatch.groupValues[1],
                        line = compileMatch.groupValues[2].toIntOrNull(),
                    ),
                )
                continue
            }

            JAVA_COMPILE.find(line)?.let { m ->
                if (line.contains("error:", ignoreCase = true)) {
                    add(
                        TestFailure(
                            name = "compile:${m.groupValues[1].substringAfterLast('/')}",
                            category = FailureCategory.COMPILATION,
                            message = m.groupValues[3].trim(),
                            file = m.groupValues[1],
                            line = m.groupValues[2].toIntOrNull(),
                        ),
                    )
                }
            }

            GRADLE_TEST_FAILED.find(line)?.let { m ->
                add(
                    TestFailure(
                        name = "${m.groupValues[1]}.${m.groupValues[2].trim()}",
                        category = FailureCategory.ASSERTION,
                        message = "Test reported FAILED.",
                    ),
                )
            }

            TASK_FAILED.find(line)?.let { m ->
                // A failed task is only a symptom; it is reported below *only* when no specific
                // test or compile failure was found, so it never inflates the failure count.
                taskFailures += TestFailure(
                    name = "task:${m.groupValues[1]}",
                    category = FailureCategory.CONFIGURATION,
                    message = "Gradle task '${m.groupValues[1]}' failed.",
                )
            }
        }

        // 2) Exception + first stack frame gives the real error site.
        for ((index, line) in lines.withIndex()) {
            val exception = EXCEPTION.find(line) ?: continue
            val frame = lines.drop(index + 1).take(6)
                .firstNotNullOfOrNull { STACK_FRAME.find(it) }
            val simple = exception.groupValues[1].substringAfterLast('.')
            val detail = exception.groupValues[2].trim().ifBlank { simple }
            val testName = frame?.let { "${it.groupValues[1]}.${it.groupValues[2]}" } ?: simple
            add(
                TestFailure(
                    name = testName,
                    category = if (simple.contains("Assertion", ignoreCase = true)) {
                        FailureCategory.ASSERTION
                    } else {
                        FailureCategory.UNKNOWN
                    },
                    message = detail.take(400),
                    file = frame?.groupValues?.get(3),
                    line = frame?.groupValues?.getOrNull(4)?.toIntOrNull(),
                ),
            )
        }

        // 3) A failed Gradle task is only reported when nothing more specific was captured.
        if (failures.isEmpty()) {
            taskFailures.forEach(::add)
        }

        // 3b) Gradle's "What went wrong" block, when nothing more specific was found.
        if (failures.isEmpty()) {
            WHAT_WENT_WRONG.find(output)?.let { m ->
                val block = m.groupValues[1].trim()
                val first = block.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                if (!first.isNullOrBlank()) {
                    val category = when {
                        DEPENDENCY_HINTS.containsMatchIn(block) -> FailureCategory.DEPENDENCY
                        NETWORK_HINTS.containsMatchIn(block) -> FailureCategory.NETWORK
                        TEST_INFRA_HINTS.containsMatchIn(block) -> FailureCategory.TEST_INFRA
                        CONFIG_HINTS.containsMatchIn(block) -> FailureCategory.CONFIGURATION
                        else -> FailureCategory.UNKNOWN
                    }
                    add(
                        TestFailure(
                            name = "build",
                            category = category,
                            message = first.take(400),
                        ),
                    )
                }
            }
        }

        // 4) Categorised hints when only a bare failure marker was found.
        if (failures.isEmpty() && (exitCode ?: 0) != 0) {
            val category = when {
                DEPENDENCY_HINTS.containsMatchIn(output) -> FailureCategory.DEPENDENCY
                NETWORK_HINTS.containsMatchIn(output) -> FailureCategory.NETWORK
                CONFIG_HINTS.containsMatchIn(output) -> FailureCategory.CONFIGURATION
                TEST_INFRA_HINTS.containsMatchIn(output) -> FailureCategory.TEST_INFRA
                else -> FailureCategory.UNKNOWN
            }
            if (category != FailureCategory.UNKNOWN) {
                add(
                    TestFailure(
                        name = "build",
                        category = category,
                        message = firstMatchingLine(output, category) ?: "Command failed with exit code $exitCode.",
                    ),
                )
            }
        }

        val list = failures.values.toList()
        if (list.isEmpty()) {
            return FailureDiagnosis(
                failures = emptyList(),
                rootCauses = emptyList(),
                affectedFiles = emptyList(),
                recommendations = emptyList(),
                exitCode = exitCode,
            )
        }

        val files = list.mapNotNull { it.file }.distinct()
        val categories = list.map { it.category }.toSet()
        val shared = categories.singleOrNull()
        val roots = buildList {
            if (shared != null) add(rootCauseFor(shared, list.size, files.size))
            addAll(list.take(6).map { it.describe() })
            if (list.size > 6) add("…and ${list.size - 6} more failure(s) of the same run.")
        }
        val recommendations = buildList {
            categories.forEach { add(recommendationFor(it, list.filter { f -> f.category == it }, files)) }
            add("Re-run only the failing scope after the fix; unaffected passing evidence is preserved.")
        }

        return FailureDiagnosis(
            failures = list,
            rootCauses = roots,
            affectedFiles = files,
            recommendations = recommendations.distinct(),
            sharedCause = shared,
            rerunCommand = rerunCommandFor(list),
            exitCode = exitCode,
        )
    }

    private fun rootCauseFor(category: FailureCategory, count: Int, files: Int): String = when (category) {
        FailureCategory.COMPILATION ->
            "$count compilation error(s) across $files file(s); the module does not build, so no test result is meaningful."
        FailureCategory.ASSERTION ->
            "$count assertion failure(s); the implemented behaviour does not match the expected behaviour."
        FailureCategory.DEPENDENCY ->
            "One dependency could not be resolved, so nothing downstream of it could be verified."
        FailureCategory.NETWORK ->
            "The run depends on a network resource that was unreachable."
        FailureCategory.TIMEOUT ->
            "An operation exceeded its time budget before producing a result."
        FailureCategory.CONFIGURATION ->
            "The build configuration/toolchain is inconsistent with the project."
        FailureCategory.TEST_INFRA ->
            "The test infrastructure could not execute the requested tests."
        FailureCategory.UNKNOWN ->
            "The failures could not be attributed to a single cause."
    }

    private fun recommendationFor(
        category: FailureCategory,
        failures: List<TestFailure>,
        files: List<String>,
    ): String {
        val where = files.take(3).joinToString(", ").ifBlank { "the affected files" }
        return when (category) {
            FailureCategory.COMPILATION ->
                "Fix the compilation error in $where and re-run compilation before touching tests."
            FailureCategory.ASSERTION ->
                "Inspect ${failures.first().name}: correct the behaviour or the expectation at $where, " +
                    "then re-run only the failing test class."
            FailureCategory.DEPENDENCY ->
                "Restore the missing dependency in the Gradle configuration or the offline cache; do not disable the check."
            FailureCategory.NETWORK ->
                "Replace the network dependency with a local fixture, or retry when the resource is reachable."
            FailureCategory.TIMEOUT ->
                "Collect measured durations and raise the category timeout within its safe bounds instead of removing the check."
            FailureCategory.CONFIGURATION ->
                "Align the toolchain configuration in $where with the project's required version."
            FailureCategory.TEST_INFRA ->
                "Fix the test source/task selection so the requested tests actually run; an empty selection is not a pass."
            FailureCategory.UNKNOWN ->
                "Inspect the reported output for ${failures.first().name} before changing code."
        }
    }

    /** Derives a narrow `--tests` re-run covering only the failing test classes. */
    private fun rerunCommandFor(failures: List<TestFailure>): String? {
        val classes = failures
            .filter { it.category == FailureCategory.ASSERTION }
            .map { it.name.substringBeforeLast('.', it.name) }
            .filter { it.contains('.') }
            .distinct()
        if (classes.isEmpty()) return null
        val filters = classes.joinToString(" ") { "--tests \"$it\"" }
        return "./gradlew testDebugUnitTest $filters"
    }

    private fun firstMatchingLine(output: String, category: FailureCategory): String? {
        val hint = when (category) {
            FailureCategory.DEPENDENCY -> DEPENDENCY_HINTS
            FailureCategory.NETWORK -> NETWORK_HINTS
            FailureCategory.CONFIGURATION -> CONFIG_HINTS
            FailureCategory.TEST_INFRA -> TEST_INFRA_HINTS
            else -> return null
        }
        return output.lineSequence().firstOrNull { hint.containsMatchIn(it) }?.trim()?.take(400)
    }
}

/**
 * Stops a repair loop that is not converging.
 *
 * A repair is only worth attempting when either the failure changed, or the sources actually
 * changed since the previous attempt. Repairing the identical failure against identical sources is
 * a guaranteed no-op that burns the whole budget.
 */
data class RepairLoopDecision(
    val allow: Boolean,
    val escalate: Boolean,
    val reason: String,
    val attemptsForSignature: Int,
    val sourceChanged: Boolean,
)

class RepairLoopGuard(
    /** How many times the *same* failure signature may be repaired. */
    private val maxAttemptsPerSignature: Int = 2,
) {
    private val attemptsBySignature = HashMap<String, Int>()
    private var lastSignature: String? = null
    private var repairsSinceChange = 0

    @Synchronized
    fun decide(
        diagnosis: FailureDiagnosis,
        sourceChanged: Boolean,
    ): RepairLoopDecision {
        if (!diagnosis.hasFailures) {
            return RepairLoopDecision(
                // Nothing to repair is not a success: report the real state instead.
                allow = false,
                escalate = false,
                reason = "No failure was captured; there is nothing to repair.",
                attemptsForSignature = 0,
                sourceChanged = sourceChanged,
            )
        }
        val signature = diagnosis.signature
        val attempts = attemptsBySignature[signature] ?: 0

        if (lastSignature == signature && !sourceChanged) {
            return RepairLoopDecision(
                allow = false,
                escalate = true,
                reason = "The identical failure (${diagnosis.summary()}) returned and no source changed " +
                    "since the last repair. Retrying cannot converge; escalating to the Supervisor.",
                attemptsForSignature = attempts,
                sourceChanged = false,
            )
        }
        if (attempts >= maxAttemptsPerSignature) {
            return RepairLoopDecision(
                allow = false,
                escalate = true,
                reason = "This failure has already been repaired $attempts time(s) " +
                    "(limit $maxAttemptsPerSignature) without converging. Escalating to the Supervisor.",
                attemptsForSignature = attempts,
                sourceChanged = sourceChanged,
            )
        }
        return RepairLoopDecision(
            allow = true,
            escalate = false,
            reason = "Repair attempt ${attempts + 1}/$maxAttemptsPerSignature for ${diagnosis.summary()}.",
            attemptsForSignature = attempts,
            sourceChanged = sourceChanged,
        )
    }

    /** Records that a repair was actually started for this diagnosis. */
    @Synchronized
    fun recordRepair(diagnosis: FailureDiagnosis) {
        if (!diagnosis.hasFailures) return
        val signature = diagnosis.signature
        attemptsBySignature[signature] = (attemptsBySignature[signature] ?: 0) + 1
        lastSignature = signature
        repairsSinceChange += 1
    }

    /** Called when the sources genuinely changed, which re-arms a previously identical failure. */
    @Synchronized
    fun onSourceChanged() {
        lastSignature = null
        repairsSinceChange = 0
    }

    @Synchronized
    fun reset() {
        attemptsBySignature.clear()
        lastSignature = null
        repairsSinceChange = 0
    }

    @Synchronized
    fun attemptsFor(signature: String): Int = attemptsBySignature[signature] ?: 0
}

// ---------------------------------------------------------------------------------------------
// Phase 8 — immediate structured reporting
// ---------------------------------------------------------------------------------------------

enum class VerificationReportStatus {
    ALL_PASSED,
    FAILED_WITH_DIAGNOSIS,
    PARTIALLY_VERIFIED,
    BLOCKED,
    STALLED,
    CANCELLED,
}

data class VerificationStepResult(
    val name: String,
    val status: LedgerStatus,
    val detail: String,
    val evidence: List<String> = emptyList(),
    val cached: Boolean = false,
) {
    val isPassed: Boolean get() = status == LedgerStatus.PASSED
}

/**
 * The report the Manager must return once the required checks are finished — or as soon as there is
 * enough evidence that the run has failed. It never renders as "Completed.": the status is one of
 * the explicit values above and the body always says what happened.
 */
data class VerificationReport(
    val status: VerificationReportStatus,
    val commitSha: String?,
    val steps: List<VerificationStepResult>,
    val passedTests: Int = 0,
    val failedTests: Int = 0,
    val diagnoses: List<FailureDiagnosis> = emptyList(),
    val durationMs: Long = 0L,
    val blocker: String? = null,
) {
    val completedSteps: List<VerificationStepResult> get() = steps.filter { it.status.isTerminalForReport }
    val pendingSteps: List<VerificationStepResult> get() = steps.filterNot { it.status.isTerminalForReport }

    fun render(): String = buildString {
        appendLine("Verification: ${status.name}")
        appendLine("Commit: ${commitSha ?: "unknown"}")
        appendLine(
            "Steps: ${completedSteps.size}/${steps.size} complete, " +
                "passed tests=$passedTests, failed tests=$failedTests",
        )
        if (steps.isNotEmpty()) {
            appendLine("Detail:")
            steps.forEach { step ->
                append("  - ${step.name}: ${step.status.name}")
                if (step.cached) append(" (cached evidence reused)")
                if (step.detail.isNotBlank()) append(" — ${step.detail}")
                appendLine()
            }
        }
        diagnoses.forEach { d ->
            appendLine("Failure: ${d.summary()}")
            d.rootCauses.forEach { appendLine("  root cause: $it") }
            if (d.affectedFiles.isNotEmpty()) appendLine("  files: ${d.affectedFiles.joinToString(", ")}")
            d.recommendations.forEach { appendLine("  fix: $it") }
            d.rerunCommand?.let { appendLine("  re-run: $it") }
        }
        blocker?.let { appendLine("Blocker: $it") }
        if (durationMs > 0) appendLine("Duration: ${durationMs}ms")
    }.trim()
}

object VerificationReportComposer {
    /**
     * Picks the report status from real step outcomes. Order matters: a cancelled run is cancelled
     * even if other steps passed, and a run with unfinished mandatory steps is never ALL_PASSED.
     */
    fun compose(
        steps: List<VerificationStepResult>,
        diagnoses: List<FailureDiagnosis> = emptyList(),
        commitSha: String? = null,
        durationMs: Long = 0L,
        cancelled: Boolean = false,
        passedTests: Int = 0,
        failedTests: Int = 0,
        blocker: String? = null,
    ): VerificationReport {
        val status = when {
            cancelled || steps.any { it.status == LedgerStatus.CANCELLED } -> VerificationReportStatus.CANCELLED
            steps.any { it.status == LedgerStatus.STALLED } -> VerificationReportStatus.STALLED
            steps.any { it.status == LedgerStatus.FAILED } ->
                if (steps.any { it.isPassed }) VerificationReportStatus.FAILED_WITH_DIAGNOSIS
                else VerificationReportStatus.FAILED_WITH_DIAGNOSIS
            steps.any { it.status == LedgerStatus.BLOCKED } -> VerificationReportStatus.BLOCKED
            steps.any { it.status == LedgerStatus.UNKNOWN } -> VerificationReportStatus.PARTIALLY_VERIFIED
            steps.any { !it.status.isTerminalForReport } -> VerificationReportStatus.PARTIALLY_VERIFIED
            steps.isEmpty() -> VerificationReportStatus.PARTIALLY_VERIFIED
            else -> VerificationReportStatus.ALL_PASSED
        }
        return VerificationReport(
            status = status,
            commitSha = commitSha,
            steps = steps,
            passedTests = passedTests,
            failedTests = failedTests,
            diagnoses = diagnoses,
            durationMs = durationMs,
            blocker = blocker,
        )
    }
}

/** A step is "finished" only once its real outcome is known. RUNNING/PENDING never count. */
private val LedgerStatus.isTerminalForReport: Boolean
    get() = this == LedgerStatus.PASSED ||
        this == LedgerStatus.FAILED ||
        this == LedgerStatus.BLOCKED ||
        this == LedgerStatus.CANCELLED ||
        this == LedgerStatus.UNKNOWN ||
        this == LedgerStatus.STALLED

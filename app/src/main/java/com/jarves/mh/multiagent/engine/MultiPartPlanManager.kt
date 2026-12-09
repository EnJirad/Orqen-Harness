package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class SpvPlanningStage {
    DISCUSSION,
    PLANNING,
    PLAN_PERSISTING,
    PLAN_VERIFICATION,
    PLAN_APPROVED,
    DELEGATING,
    EXECUTING,
    COMPLETED,
    CANCELLED,
}

enum class ExecutionPartStatus {
    PENDING,
    READY,
    EXECUTING,
    WAITING_FOR_REVIEW,
    WAITING_FOR_TESTS,
    VERIFYING,
    RETRYING,
    RECOVERING,
    BLOCKED,
    FAILED,
    COMPLETED,
}

data class PlanRevisionEntry(
    val version: Int,
    val reason: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class MultiPartSpec(
    val partId: String,
    val partNumber: Int,
    val title: String,
    val slug: String,
    val specRelativePath: String,
    val objective: String,
    val scope: String,
    val backgroundAnalysis: String = "",
    val requirements: List<String> = emptyList(),
    val architectureApproach: String = "",
    val relevantFiles: List<String> = emptyList(),
    val assignedAgentId: String = "agent-02",
    val assignedModelId: String = "",
    val dependencies: List<String> = emptyList(),
    val requiredMcpTools: List<String> = emptyList(),
    val requiredPermissions: List<String> = emptyList(),
    val implementationSteps: List<String> = emptyList(),
    val verificationProcedures: List<String> = emptyList(),
    val acceptanceCriteria: List<String> = emptyList(),
    val risksAndRecovery: List<String> = emptyList(),
    val deliverables: List<String> = emptyList(),
    val requireIndependentReview: Boolean = true,
    val requireTestsPass: Boolean = true,
    val requireBuildPass: Boolean = false,
    val status: ExecutionPartStatus = ExecutionPartStatus.PENDING,
    val executionAttempts: Int = 0,
    val reviewerVerdict: String? = null,
    val testExitCode: Int? = null,
    val testSummary: String? = null,
    val buildVerified: Boolean? = null,
    val lastError: String? = null,
    val reportRelativePath: String = ".orqen/reports/part_${partNumber}_report.md",
    val completedAtMs: Long? = null,
    val testCommand: String = "",
)

data class MultiPartExecutionPlan(
    val planId: String = "plan-${UUID.randomUUID().toString().take(8)}",
    val version: Int = 1,
    val taskId: String,
    val projectId: String,
    val title: String,
    val objective: String,
    val stage: SpvPlanningStage = SpvPlanningStage.PLANNING,
    val parts: List<MultiPartSpec>,
    val revisionHistory: List<PlanRevisionEntry> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class MultiPartExecutionState(
    val planId: String,
    val version: Int,
    val stage: SpvPlanningStage,
    val currentPartId: String? = null,
    val currentStepId: String? = null,
    val activeDelegationPartId: String? = null,
    val lastCheckpointId: String? = null,
    val failureReason: String? = null,
    val recoveryState: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long? = null,
    val completionSummary: String? = null,
)

data class MultiPartValidationResult(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
)

data class PartVerificationInput(
    val modifiedFiles: List<String>,
    val reviewerApproved: Boolean,
    val reviewerNotes: String,
    val testExitCode: Int?,
    val testSummary: String,
    val buildPassed: Boolean? = null,
    val buildArtifactPath: String? = null,
    val unresolvedIssues: List<String> = emptyList(),
    val testCommand: String? = null,
    val ciRunId: String? = null,
    val headCommitSha: String? = null,
    val artifactSha: String? = null,
    val preVerifiedCiEvidence: Boolean = false,
)

data class PartAdvancementResult(
    val passed: Boolean,
    val updatedPlan: MultiPartExecutionPlan,
    val updatedPart: MultiPartSpec,
    val reportFile: File,
    val failureReasons: List<String> = emptyList(),
)

/**
 * Multi-Part Planning & Sequential Autonomous Execution Manager.
 *
 * Manages the canonical `.orqen/` workspace layout:
 * - `.orqen/plan/overview.md`
 * - `.orqen/plan/part_N_<slug>.md`
 * - `.orqen/state/execution.json`
 * - `.orqen/state/parts.json`
 * - `.orqen/reports/part_N_report.md`
 *
 * Guarantees:
 * - Plan integrity verification (file existence, non-empty specs, unique IDs, valid DAG, zero cycles)
 * - Strictly gated sequential Part execution (Part N+1 cannot start until Part N passes all gates)
 * - Real Part verification reports written to disk
 * - Crash/restart state restoration & duplicate delegation prevention
 * - Legacy `.orqen/plan.md` migration & backward compatibility
 */
object MultiPartPlanManager {
    const val OVERVIEW_REL_PATH = ".orqen/plan/overview.md"
    const val EXECUTION_STATE_REL_PATH = ".orqen/state/execution.json"
    const val PARTS_STATE_REL_PATH = ".orqen/state/parts.json"
    const val EXECUTION_REPORT_REL_PATH = ".orqen/reports/execution_report.md"
    const val REVIEW_REPORT_REL_PATH = ".orqen/reports/review_report.md"
    const val VERIFICATION_REPORT_REL_PATH = ".orqen/reports/verification_report.md"
    const val LEGACY_PLAN_REL_PATH = ".orqen/plan.md"

    private val planWriteLock = Any()

    fun slugify(input: String): String = input.lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .take(36)
        .ifBlank { "module" }

    /**
     * Generates a structured Multi-Part Execution Plan from an objective and optional subtasks.
     * Small trivial requests legitimately produce 1 Part; substantial requests produce multiple
     * logically sequenced, independently verifiable Parts.
     */
    fun createPlan(
        projectId: String,
        taskId: String,
        projectName: String,
        objective: String,
        workspaceDir: File,
        explicitSubtasks: List<String> = emptyList(),
        isAndroidProject: Boolean = false,
        leaderAgentId: String = "agent-01",
        devAgentId: String = "agent-02",
        qaAgentId: String = "agent-03",
        coderAgentIds: List<String> = listOf(devAgentId),
        forceParallelAllAgents: Boolean = false,
        /**
         * Explicit owner/team decision about independent review. `null` keeps the tier default, so
         * callers that already know better (a team with `requireIndependentReview`, completion
         * criteria that demand reviewer approval) can override without changing the objective text.
         */
        requireIndependentReviewOverride: Boolean? = null,
    ): MultiPartExecutionPlan {
        val cleanObj = objective.trim()
        val inspection = com.jarves.mh.runtime.SharedWorkspaceExecutionService(workspaceDir, projectId).inspectWorkspaceSummary()
        val workspaceSummary = buildString {
            appendLine("Detected stack: ${inspection.detectedStack} | Build system: ${inspection.buildSystem} | Git: ${inspection.hasGitRepo}")
            if (inspection.topLevelEntries.isNotEmpty()) {
                appendLine("Top-level entries: ${inspection.topLevelEntries.take(20).joinToString(", ")}")
            }
            if (inspection.sourceFiles.isNotEmpty()) {
                appendLine("Sample source files (${inspection.sourceFiles.size} total): ${inspection.sourceFiles.take(15).joinToString(", ")}")
            }
            if (inspection.testFiles.isNotEmpty()) {
                appendLine("Existing test files: ${inspection.testFiles.take(10).joinToString(", ")}")
            }
        }.trim().ifBlank { inspectWorkspaceSummary(workspaceDir) }
        val relevantSourceSample = inspection.sourceFiles.filterNot { it.startsWith(".orqen/") }.take(10)
        val complexity = assessTaskComplexity(cleanObj, explicitSubtasks)
        val shortObjTitle = cleanObj.lineSequence()
            .map { it.trim().removePrefix("-").removePrefix("•").trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("Context", ignoreCase = true) }
            ?.take(56)
            ?.ifBlank { projectName }
            ?: projectName
        val effectiveCoders = coderAgentIds.filter { it.isNotBlank() }.distinct().ifEmpty { listOf(devAgentId) }
        // The owner's Parallel Swarm switch is necessary but no longer sufficient: a request that is
        // small must stay one Part even with the switch on. Splitting a one-line fix across three
        // agents duplicated the whole shared context and bought no parallelism.
        val shape = LeanExecutionPolicy.shape(
            objective = cleanObj,
            explicitSubtasks = explicitSubtasks,
            requestedParallel = forceParallelAllAgents,
            enabledCoderCount = effectiveCoders.size,
        )
        val generatedPartDefs: List<Pair<String, String>> = when {
            // Explicit owner subtasks are honoured verbatim (and are never silently capped).
            explicitSubtasks.isNotEmpty() -> explicitSubtasks.mapIndexed { idx, sub ->
                "Part ${idx + 1}: ${sub.take(48)}" to sub
            }
            shape.allowParallelFanOut -> buildParallelSwarmBreakdown(
                objective = cleanObj,
                isAndroidProject = isAndroidProject,
                agentCount = minOf(effectiveCoders.size, shape.maxParts),
            )
            complexity == TaskComplexityTier.LARGE -> buildDefaultMultiPartBreakdown(cleanObj, isAndroidProject)
            complexity == TaskComplexityTier.MEDIUM -> buildMediumMultiPartBreakdown(cleanObj, isAndroidProject)
            else -> listOf(shortObjTitle to cleanObj)
        }
        val rawPartDefs = if (explicitSubtasks.isNotEmpty()) {
            generatedPartDefs
        } else {
            generatedPartDefs.take(shape.maxParts.coerceAtLeast(1))
        }

        val enableParallelCoders = effectiveCoders.size >= 2 && rawPartDefs.size >= 2 && shape.allowParallelFanOut

        val resolvedDefaultTestCommand = resolveDefaultTestCommand(workspaceDir, isAndroidProject)
        val parts = mutableListOf<MultiPartSpec>()
        rawPartDefs.forEachIndexed { idx, (partTitle, partObjective) ->
            val num = idx + 1
            val partId = "part-$num"
            val slug = slugify(partTitle)
            val isFinal = idx == rawPartDefs.lastIndex
            // Multi-coder parallel planning: when 2+ coding agents are active, allow independent
            // implementation parts to execute concurrently; final integration/build part waits for them.
            val prevDeps = when {
                idx == 0 -> emptyList()
                explicitSubtasks.size > 1 -> emptyList()
                enableParallelCoders && !isFinal -> emptyList()
                enableParallelCoders && isFinal && rawPartDefs.size >= 3 -> (1 until num).map { "part-$it" }
                enableParallelCoders && rawPartDefs.size == 2 -> emptyList()
                else -> listOf("part-$idx")
            }
            val assignedCoderId = effectiveCoders[idx % effectiveCoders.size]
            val scopedRelevantFiles = if (enableParallelCoders && relevantSourceSample.size >= effectiveCoders.size) {
                relevantSourceSample.filterIndexed { fileIdx, _ -> fileIdx % effectiveCoders.size == (idx % effectiveCoders.size) }
            } else if (enableParallelCoders) {
                emptyList()
            } else {
                relevantSourceSample
            }
            val specPath = ".orqen/plan/part_${num}_${slug}.md"
            val reportPath = ".orqen/reports/part_${num}_report.md"

            parts += MultiPartSpec(
                partId = partId,
                partNumber = num,
                title = partTitle,
                slug = slug,
                specRelativePath = specPath,
                objective = partObjective,
                scope = "Implement and verify '$partTitle' within project '$projectName'.",
                backgroundAnalysis = workspaceSummary,
                requirements = listOf(
                    partObjective,
                    "Preserve existing working functionality and follow project architecture.",
                ),
                architectureApproach = if (idx == 0) {
                    "Inspect existing project structure (${inspection.detectedStack}), establish core data/domain contracts, and ensure clean modularity."
                } else if (prevDeps.isEmpty()) {
                    "Collaborate in parallel with other coding agents on disjoint files/modules, inspect workspace interfaces, and implement cleanly."
                } else {
                    "Build cleanly on verified outputs from ${prevDeps.joinToString(", ")}."
                },
                relevantFiles = scopedRelevantFiles,
                // P0 Fix: Implementation Parts must ALWAYS be assigned to a Developer worker, never Manager.
                assignedAgentId = assignedCoderId,
                dependencies = prevDeps,
                requiredMcpTools = if (isAndroidProject) listOf("workspace_files", "terminal_gradle") else listOf("workspace_files", "terminal"),
                requiredPermissions = listOf("workspace:read", "workspace:write", "terminal:execute_tests"),
                implementationSteps = listOf(
                    "Read $specPath and inspect relevant project files.",
                    "Implement changes cleanly for: $partObjective",
                    "Run unit/integration tests and fix any errors.",
                ),
                verificationProcedures = buildList {
                    add("Inspect actual changed files in workspace.")
                    if (resolvedDefaultTestCommand.isNotBlank()) {
                        add("Execute real automated tests (`$resolvedDefaultTestCommand`) and capture exit code.")
                    } else {
                        add("Execute real automated tests and capture exit code.")
                    }
                    if (isAndroidProject && isFinal) add("Run Gradle assembleDebug and verify non-empty APK artifact.")
                    add("Independent review by $qaAgentId.")
                },
                acceptanceCriteria = buildList {
                    add("All requirements for '$partTitle' implemented in real workspace files.")
                    add("Automated tests pass with exit code 0.")
                    add("Independent reviewer records REVIEW_APPROVED.")
                    if (isAndroidProject && isFinal) add("Debug APK builds cleanly and is verified non-empty on disk.")
                },
                risksAndRecovery = listOf(
                    "On tool/provider timeout or failure, preserve modified files and resume from last valid checkpoint.",
                    "If review or tests fail, schedule targeted remediation without resetting completed Parts.",
                ),
                deliverables = buildList {
                    add("Verified source changes for $partTitle")
                    add(reportPath)
                    if (isAndroidProject && isFinal) add("app/build/outputs/apk/debug/*.apk")
                },
                // Lean execution: a trivial single-part task does not pay for a separate reviewer.
                // Owner teams that require independent review pass an explicit override here, which
                // takes precedence over the tier default.
                requireIndependentReview = requireIndependentReviewOverride ?: shape.independentReview,
                requireTestsPass = true,
                requireBuildPass = isAndroidProject && isFinal,
                status = if (prevDeps.isEmpty()) ExecutionPartStatus.READY else ExecutionPartStatus.PENDING,
                reportRelativePath = reportPath,
                testCommand = resolvedDefaultTestCommand,
            )
        }

        return MultiPartExecutionPlan(
            taskId = taskId,
            projectId = projectId,
            title = cleanObj.take(80),
            objective = cleanObj,
            stage = SpvPlanningStage.PLANNING,
            parts = parts,
            revisionHistory = listOf(PlanRevisionEntry(version = 1, reason = "Initial SPV multi-part master plan")),
        )
    }

    /**
     * Persists `overview.md`, all `part_N_<slug>.md`, `state/parts.json`, `state/execution.json`,
     * and keeps legacy `.orqen/plan.md` synchronized.
     */
    fun persistPlan(
        workspaceDir: File,
        plan: MultiPartExecutionPlan,
        currentPartId: String? = null,
        currentStepId: String? = null,
    ): MultiPartValidationResult = synchronized(planWriteLock) {
        val persistingPlan = plan.copy(
            stage = SpvPlanningStage.PLAN_PERSISTING,
            updatedAtMs = System.currentTimeMillis(),
        )
        runCatching {
            val planDir = File(workspaceDir, ".orqen/plan").apply { mkdirs() }
            File(workspaceDir, ".orqen/state").mkdirs()
            File(workspaceDir, ".orqen/reports").mkdirs()

            // Archive previous active plan snapshot before replacing it
            val existingOverview = File(workspaceDir, OVERVIEW_REL_PATH)
            val prevPlan = loadPlan(workspaceDir)
            if (existingOverview.isFile && prevPlan != null &&
                (prevPlan.planId != persistingPlan.planId || prevPlan.version != persistingPlan.version)
            ) {
                val historyDir = File(planDir, "history/v${prevPlan.version}_${prevPlan.planId}_${System.currentTimeMillis()}").apply { mkdirs() }
                planDir.listFiles()?.filter { it.isFile && it.extension.equals("md", ignoreCase = true) }?.forEach { md ->
                    runCatching { md.copyTo(File(historyDir, md.name), overwrite = true) }
                }
            }

            val overviewFile = File(workspaceDir, OVERVIEW_REL_PATH)
            overviewFile.writeText(renderOverviewMarkdown(persistingPlan))

            persistingPlan.parts.forEach { part ->
                require(WorkspacePathValidator.isPathInsideRoot(workspaceDir, part.specRelativePath)) {
                    "Unsafe Part spec path: ${part.specRelativePath}"
                }
                val partFile = File(workspaceDir, part.specRelativePath)
                partFile.parentFile?.mkdirs()
                partFile.writeText(renderPartMarkdown(persistingPlan, part))
            }

            // Persist durable JSON state
            val state = MultiPartExecutionState(
                planId = persistingPlan.planId,
                version = persistingPlan.version,
                stage = SpvPlanningStage.PLAN_VERIFICATION,
                currentPartId = currentPartId ?: selectNextEligiblePart(persistingPlan)?.partId,
                currentStepId = currentStepId,
                updatedAtMs = System.currentTimeMillis(),
            )
            writePartsStateJson(workspaceDir, persistingPlan)
            writeExecutionStateJson(workspaceDir, state)
        }.onFailure { err ->
            return MultiPartValidationResult(false, listOf("Failed to persist multi-part plan: ${err.message}"))
        }

        val validation = verifyPlanIntegrity(workspaceDir, persistingPlan)
        if (validation.valid) {
            val approvedPlan = persistingPlan.copy(stage = SpvPlanningStage.PLAN_APPROVED)
            writePartsStateJson(workspaceDir, approvedPlan)
            writeExecutionStateJson(
                workspaceDir,
                MultiPartExecutionState(
                    planId = approvedPlan.planId,
                    version = approvedPlan.version,
                    stage = SpvPlanningStage.PLAN_APPROVED,
                    currentPartId = currentPartId ?: selectNextEligiblePart(approvedPlan)?.partId,
                    currentStepId = currentStepId,
                ),
            )
        }
        return@synchronized validation
    }

    /**
     * Enforces plan integrity: overview + every Part file physically exist & are non-empty,
     * unique Part IDs & numbers, valid dependencies, and zero circular dependencies.
     */
    fun verifyPlanIntegrity(
        workspaceDir: File,
        plan: MultiPartExecutionPlan,
    ): MultiPartValidationResult {
        val errors = mutableListOf<String>()
        if (plan.parts.isEmpty()) errors += "Plan must contain at least one Part."

        val overview = File(workspaceDir, OVERVIEW_REL_PATH)
        if (!overview.isFile || overview.length() <= 0L) {
            errors += "Master plan '$OVERVIEW_REL_PATH' is missing or empty."
        }

        val seenIds = mutableSetOf<String>()
        val seenNumbers = mutableSetOf<Int>()
        for (part in plan.parts) {
            if (!seenIds.add(part.partId)) errors += "Duplicate Part ID: ${part.partId}"
            if (!seenNumbers.add(part.partNumber)) errors += "Duplicate Part number: ${part.partNumber}"
            if (!WorkspacePathValidator.isPathInsideRoot(workspaceDir, part.specRelativePath)) {
                errors += "Unsafe Part spec path: ${part.specRelativePath}"
                continue
            }
            val specFile = File(workspaceDir, part.specRelativePath)
            if (!specFile.isFile || specFile.length() <= 0L) {
                errors += "Missing or empty Part specification file: ${part.specRelativePath}"
            }
        }

        for (part in plan.parts) {
            for (dep in part.dependencies) {
                if (dep !in seenIds) errors += "Part '${part.partId}' references unknown dependency '$dep'."
                if (dep == part.partId) errors += "Part '${part.partId}' cannot depend on itself."
            }
        }

        if (hasCycle(plan.parts)) {
            errors += "Circular dependency detected in Multi-Part plan."
        }

        return MultiPartValidationResult(valid = errors.isEmpty(), errors = errors)
    }

    /**
     * Selects the earliest eligible Part whose dependencies are ALL COMPLETED.
     * Prevents Part N+1 from ever starting before Part N passes verification.
     */
    fun selectNextEligiblePart(plan: MultiPartExecutionPlan): MultiPartSpec? {
        val completedIds = plan.parts.filter { it.status == ExecutionPartStatus.COMPLETED }.map { it.partId }.toSet()
        return plan.parts
            .sortedBy { it.partNumber }
            .firstOrNull { part ->
                part.status in setOf(ExecutionPartStatus.PENDING, ExecutionPartStatus.READY, ExecutionPartStatus.RETRYING, ExecutionPartStatus.RECOVERING) &&
                    part.dependencies.all { it in completedIds }
            }
    }

    /**
     * Marks a Part as EXECUTING with duplicate-delegation guard.
     * Returns null if this Part (or another Part) is already actively delegated.
     */
    fun beginPartExecution(
        workspaceDir: File,
        plan: MultiPartExecutionPlan,
        partId: String,
    ): MultiPartExecutionPlan? {
        val existingState = loadExecutionState(workspaceDir)
        if (existingState?.activeDelegationPartId == partId) {
            return null // Duplicate delegation prevented!
        }
        val target = plan.parts.firstOrNull { it.partId == partId } ?: return null
        if (target.status == ExecutionPartStatus.COMPLETED) return null
        val completedIds = plan.parts.filter { it.status == ExecutionPartStatus.COMPLETED }.map { it.partId }.toSet()
        if (!target.dependencies.all { it in completedIds }) return null

        val updatedParts = plan.parts.map { p ->
            if (p.partId == partId) p.copy(status = ExecutionPartStatus.EXECUTING, executionAttempts = p.executionAttempts + 1, lastError = null)
            else p
        }
        val updatedPlan = plan.copy(
            stage = SpvPlanningStage.EXECUTING,
            parts = updatedParts,
            updatedAtMs = System.currentTimeMillis(),
        )
        writePartsStateJson(workspaceDir, updatedPlan)
        writeExecutionStateJson(
            workspaceDir,
            MultiPartExecutionState(
                planId = updatedPlan.planId,
                version = updatedPlan.version,
                stage = SpvPlanningStage.EXECUTING,
                currentPartId = partId,
                activeDelegationPartId = partId,
            ),
        )
        return updatedPlan
    }

    /**
     * Evaluates actual Part verification evidence, generates `.orqen/reports/part_N_report.md`,
     * transitions the Part to COMPLETED only if ALL required gates pass (or FAILED otherwise),
     * and unlocks the next dependent Part only upon success.
     */
    fun recordPartVerificationAndReport(
        workspaceDir: File,
        plan: MultiPartExecutionPlan,
        partId: String,
        verification: PartVerificationInput,
        writeReport: Boolean = true,
    ): PartAdvancementResult {
        val part = plan.parts.first { it.partId == partId }
        val failures = mutableListOf<String>()

        val hasGreenCiBypass = verification.reviewerApproved &&
            verification.preVerifiedCiEvidence &&
            verification.testExitCode == 0 &&
            (verification.ciRunId?.toLongOrNull() ?: 0) > 0 &&
            verification.artifactSha?.let { CompactEvidenceRecord.normalizeDigest(it) } != null
        val effectiveTestExitCode = verification.testExitCode
        val effectiveBuildPassed = verification.buildPassed ?: if (hasGreenCiBypass) true else null
        val effectiveTestCommand = verification.testCommand?.takeIf { it.isNotBlank() } ?: part.testCommand
        val effectiveTestSummary = when {
            verification.testSummary.isNotBlank() &&
                !verification.testSummary.equals("No test command recorded", ignoreCase = true) ->
                verification.testSummary
            hasGreenCiBypass ->
                "Verified via green CI run ${verification.ciRunId} (artifact ${verification.artifactSha})"
            else -> verification.testSummary
        }

        if (part.requireIndependentReview && !verification.reviewerApproved) {
            failures += "Independent review not approved: ${verification.reviewerNotes}"
        }
        if (part.requireTestsPass && effectiveTestExitCode != 0) {
            failures += "Automated tests did not pass (exitCode=$effectiveTestExitCode): $effectiveTestSummary"
        }
        if (part.requireBuildPass && effectiveBuildPassed != true) {
            failures += "Required build verification failed or APK missing."
        }
        if (verification.unresolvedIssues.isNotEmpty()) {
            failures += "Unresolved issues: ${verification.unresolvedIssues.joinToString("; ")}"
        }

        val passed = failures.isEmpty()
        val now = System.currentTimeMillis()
        val updatedPart = part.copy(
            status = if (passed) ExecutionPartStatus.COMPLETED else ExecutionPartStatus.FAILED,
            reviewerVerdict = if (verification.reviewerApproved) "REVIEW_APPROVED" else "REVIEW_REJECTED",
            testExitCode = effectiveTestExitCode,
            testSummary = effectiveTestSummary,
            buildVerified = effectiveBuildPassed,
            lastError = if (passed) null else failures.joinToString(" | "),
            completedAtMs = if (passed) now else null,
            testCommand = effectiveTestCommand,
        )

        val completedIds = plan.parts
            .map { if (it.partId == partId) updatedPart else it }
            .filter { it.status == ExecutionPartStatus.COMPLETED }
            .map { it.partId }
            .toSet()

        val updatedParts = plan.parts.map { p ->
            when {
                p.partId == partId -> updatedPart
                passed && p.status == ExecutionPartStatus.PENDING && p.dependencies.all { it in completedIds } ->
                    p.copy(status = ExecutionPartStatus.READY)
                else -> p
            }
        }

        val allPartsCompleted = updatedParts.isNotEmpty() && updatedParts.all { it.status == ExecutionPartStatus.COMPLETED }
        val nextStage = if (allPartsCompleted) SpvPlanningStage.COMPLETED else SpvPlanningStage.EXECUTING

        val updatedPlan = plan.copy(
            stage = nextStage,
            parts = updatedParts,
            updatedAtMs = now,
        )

        val reportFile = File(workspaceDir, updatedPart.reportRelativePath).apply {
            if (writeReport) {
                parentFile?.mkdirs()
                writeText(renderPartReportMarkdown(updatedPlan, updatedPart, verification, failures))
            }
        }
        File(workspaceDir, OVERVIEW_REL_PATH).writeText(renderOverviewMarkdown(updatedPlan))
        writePartsStateJson(workspaceDir, updatedPlan)
        writeExecutionStateJson(
            workspaceDir,
            MultiPartExecutionState(
                planId = updatedPlan.planId,
                version = updatedPlan.version,
                stage = nextStage,
                currentPartId = if (allPartsCompleted) null else selectNextEligiblePart(updatedPlan)?.partId,
                currentStepId = null,
                activeDelegationPartId = null,
                failureReason = updatedPart.lastError,
                recoveryState = if (passed) null else "RETRY_OR_REMEDIATE",
                updatedAtMs = now,
                completedAtMs = if (allPartsCompleted) now else null,
            ),
        )

        return PartAdvancementResult(
            passed = passed,
            updatedPlan = updatedPlan,
            updatedPart = updatedPart,
            reportFile = reportFile,
            failureReasons = failures,
        )
    }

    /**
     * Writes real-time unified execution, review, and verification reports under `.orqen/reports/`:
     * - `.orqen/reports/execution_report.md`
     * - `.orqen/reports/review_report.md`
     * - `.orqen/reports/verification_report.md`
     */
    fun syncUnifiedReports(
        workspaceDir: File,
        task: com.jarves.mh.multiagent.persistence.TaskEntity,
        steps: List<com.jarves.mh.multiagent.persistence.TaskStepEntity>,
        evidence: List<com.jarves.mh.multiagent.persistence.VerificationEvidenceEntity>,
    ) = synchronized(planWriteLock) {
        runCatching {
            File(workspaceDir, ".orqen/reports").mkdirs()

            val execReport = buildString {
                appendLine("# Execution Report — ${task.title}")
                appendLine()
                appendLine("- **Task ID**: `${task.taskId}`")
                appendLine("- **Plan ID**: `${task.planId.orEmpty()}` (v${task.planVersion})")
                appendLine("- **Status**: `${task.status.name}`")
                appendLine("- **Completed Steps**: ${steps.count { it.status == com.jarves.mh.multiagent.persistence.StepStatus.COMPLETED }}/${steps.size}")
                appendLine()
                appendLine("## Step Progress")
                steps.sortedBy { it.sequenceNumber }.forEach { s ->
                    val box = if (s.status == com.jarves.mh.multiagent.persistence.StepStatus.COMPLETED) "[x]" else "[ ]"
                    appendLine("- $box #${s.sequenceNumber} **${s.title}** (`${s.assignedAgentId}`) — `${s.status.name}`")
                    if (s.outputSummary.isNotBlank()) {
                        appendLine("  - Summary: ${s.outputSummary.replace('\n', ' ').take(240)}")
                    }
                }
            }
            File(workspaceDir, EXECUTION_REPORT_REL_PATH).writeText(execReport)

            val reviews = evidence.filter { it.evidenceType == "REVIEW" }
            val currentHead = runCatching { GitRevision.readHeadCommit(workspaceDir)?.take(12) }.getOrNull() ?: "unknown"
            val reviewReport = buildString {
                appendLine("# Review Report — ${task.title}")
                appendLine()
                if (reviews.isEmpty()) {
                    appendLine("_No independent review records recorded yet._")
                } else {
                    appendLine("## Decisive Evidence (step | verdict | HEAD | runId | exitCode | artifactSha)")
                    val seenRows = LinkedHashSet<String>()
                    reviews.forEach { r ->
                        val parsedCi = r.runId?.let { CompactEvidenceRecord(r.stepId, r.reviewVerdict.orEmpty(), r.sourceRevision.orEmpty(), it, r.exitCode ?: return@forEach, r.artifactPath.orEmpty()) }
                        val row = CompactEvidenceRecord(
                            step = r.stepId,
                            verdict = r.reviewVerdict ?: "UNKNOWN",
                            headSha = parsedCi?.headSha ?: currentHead,
                            runId = parsedCi?.runId ?: "local",
                            exitCode = parsedCi?.exitCode ?: r.exitCode ?: return@forEach,
                            artifactSha = parsedCi?.artifactSha ?: r.artifactPath.orEmpty().ifBlank { "none" },
                        )
                        val formatted = row.formatOneLine()
                        if (seenRows.add(formatted)) {
                            appendLine("- `$formatted`")
                        }
                    }
                    appendLine()
                    reviews.forEachIndexed { idx, r ->
                        appendLine("## Review #${idx + 1} (Step `${r.stepId}`)")
                        appendLine("- **Verdict**: `${r.reviewVerdict ?: "UNKNOWN"}`")
                        if (r.changedFiles.isNotEmpty()) {
                            val distinctChanged = r.changedFiles.distinct()
                            val shown = distinctChanged.take(20).joinToString(", ")
                            val suffix = if (distinctChanged.size > 20) " (+${distinctChanged.size - 20} more)" else ""
                            appendLine("- **Changed Files**: $shown$suffix")
                        }
                        if (r.stdout.isNotBlank()) {
                            appendLine("- **Notes**: ${r.stdout.take(400)}")
                        }
                        appendLine()
                    }
                }
            }
            File(workspaceDir, REVIEW_REPORT_REL_PATH).writeText(reviewReport)

            val testsAndBuilds = evidence.filter { it.evidenceType == "TEST" || it.evidenceType == "BUILD" }
            val verifReport = buildString {
                appendLine("# Verification Report — ${task.title}")
                appendLine()
                if (testsAndBuilds.isEmpty()) {
                    appendLine("_No test or build execution evidence recorded yet._")
                } else {
                    appendLine("## Decisive Evidence (step | verdict | HEAD | runId | exitCode | artifactSha)")
                    val seenVerifRows = LinkedHashSet<String>()
                    testsAndBuilds.forEach { ev ->
                        val verdict = if (ev.exitCode == 0) "${ev.evidenceType}_PASSED" else "${ev.evidenceType}_FAILED"
                        val parsedCi = ev.runId?.let { CompactEvidenceRecord(ev.stepId, verdict, ev.sourceRevision.orEmpty(), it, ev.exitCode ?: return@forEach, ev.artifactPath.orEmpty()) }
                        val row = CompactEvidenceRecord(
                            step = ev.stepId,
                            verdict = verdict,
                            headSha = parsedCi?.headSha ?: currentHead,
                            runId = parsedCi?.runId ?: "local",
                            exitCode = ev.exitCode ?: return@forEach,
                            artifactSha = parsedCi?.artifactSha ?: ev.artifactPath.orEmpty().ifBlank { "none" },
                        )
                        val formatted = row.formatOneLine()
                        if (seenVerifRows.add(formatted)) {
                            appendLine("- `$formatted`")
                        }
                    }
                    appendLine()
                    testsAndBuilds.forEachIndexed { idx, ev ->
                        appendLine("## ${ev.evidenceType} #${idx + 1} (Step `${ev.stepId}`)")
                        appendLine("- **Command**: `${ev.command}`")
                        if (ev.workingDir.isNotBlank()) appendLine("- **Working Dir**: `${ev.workingDir}`")
                        appendLine("- **Exit Code**: `${ev.exitCode}`")
                        if (ev.passedCount != null || ev.failedCount != null) {
                            appendLine("- **Counts**: passed=${ev.passedCount ?: 0}, failed=${ev.failedCount ?: 0}, skipped=${ev.skippedCount ?: 0}")
                        }
                        if (!ev.artifactPath.isNullOrBlank()) {
                            appendLine("- **Artifact**: `${ev.artifactPath}` (${ev.artifactSizeBytes} bytes)")
                        }
                        appendLine()
                    }
                }
            }
            File(workspaceDir, VERIFICATION_REPORT_REL_PATH).writeText(verifReport)
        }
    }

    /**
     * Revises an existing plan while strictly preserving all COMPLETED Parts and recording the revision reason.
     */
    fun revisePlanPreservingCompleted(
        workspaceDir: File,
        existingPlan: MultiPartExecutionPlan,
        revisedPendingParts: List<MultiPartSpec>,
        reason: String,
    ): MultiPartExecutionPlan {
        val completedParts = existingPlan.parts.filter { it.status == ExecutionPartStatus.COMPLETED }
        val completedIds = completedParts.map { it.partId }.toSet()
        val merged = completedParts + revisedPendingParts.filter { it.partId !in completedIds }
        val newVersion = existingPlan.version + 1
        val revised = existingPlan.copy(
            version = newVersion,
            parts = merged.sortedBy { it.partNumber },
            revisionHistory = existingPlan.revisionHistory + PlanRevisionEntry(newVersion, reason),
            updatedAtMs = System.currentTimeMillis(),
        )
        persistPlan(workspaceDir, revised)
        return revised
    }

    /**
     * Migrates a legacy single-file `.orqen/plan.md` into the canonical Multi-Part directory
     * without discarding existing content.
     */
    fun migrateLegacyPlanIfNeeded(
        workspaceDir: File,
        projectId: String,
        taskId: String,
        projectName: String,
    ): MultiPartExecutionPlan? {
        val existing = loadPlan(workspaceDir)
        if (existing != null) return existing
        val legacyFile = File(workspaceDir, LEGACY_PLAN_REL_PATH)
        if (!legacyFile.isFile || legacyFile.length() <= 0L) return null
        val legacyContent = runCatching { legacyFile.readText() }.getOrDefault("").trim()
        if (legacyContent.isBlank()) return null

        val migratedPart = MultiPartSpec(
            partId = "part-1",
            partNumber = 1,
            title = "Migrated Legacy Plan",
            slug = "migrated-legacy-plan",
            specRelativePath = ".orqen/plan/part_1_migrated-legacy-plan.md",
            objective = "Execute migrated plan from legacy .orqen/plan.md",
            scope = "Preserved legacy plan content for project '$projectName'.",
            backgroundAnalysis = legacyContent.take(2000),
            requirements = listOf("Complete all unchecked items from migrated legacy plan."),
            status = ExecutionPartStatus.READY,
        )
        val plan = MultiPartExecutionPlan(
            taskId = taskId,
            projectId = projectId,
            title = "Migrated Plan ($projectName)",
            objective = "Migrated from legacy .orqen/plan.md",
            stage = SpvPlanningStage.PLAN_APPROVED,
            parts = listOf(migratedPart),
            revisionHistory = listOf(PlanRevisionEntry(1, "Migrated from legacy .orqen/plan.md")),
        )
        persistPlan(workspaceDir, plan)
        return loadPlan(workspaceDir) ?: plan
    }

    fun loadPlan(workspaceDir: File): MultiPartExecutionPlan? {
        val file = File(workspaceDir, PARTS_STATE_REL_PATH)
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching {
            val root = JSONObject(file.readText())
            val partsArr = root.getJSONArray("parts")
            val parts = (0 until partsArr.length()).map { idx ->
                val o = partsArr.getJSONObject(idx)
                MultiPartSpec(
                    partId = o.getString("partId"),
                    partNumber = o.getInt("partNumber"),
                    title = o.getString("title"),
                    slug = o.optString("slug", slugify(o.getString("title"))),
                    specRelativePath = o.getString("specRelativePath"),
                    objective = o.optString("objective"),
                    scope = o.optString("scope"),
                    assignedAgentId = o.optString("assignedAgentId", "agent-02"),
                    assignedModelId = o.optString("assignedModelId"),
                    dependencies = jsonArrayToList(o.optJSONArray("dependencies")),
                    requireIndependentReview = o.optBoolean("requireIndependentReview", true),
                    requireTestsPass = o.optBoolean("requireTestsPass", true),
                    requireBuildPass = o.optBoolean("requireBuildPass", false),
                    status = runCatching { ExecutionPartStatus.valueOf(o.getString("status")) }.getOrDefault(ExecutionPartStatus.PENDING),
                    executionAttempts = o.optInt("executionAttempts", 0),
                    reviewerVerdict = o.optString("reviewerVerdict").ifBlank { null },
                    testExitCode = if (o.has("testExitCode") && !o.isNull("testExitCode")) o.getInt("testExitCode") else null,
                    testSummary = o.optString("testSummary").ifBlank { null },
                    buildVerified = if (o.has("buildVerified") && !o.isNull("buildVerified")) o.getBoolean("buildVerified") else null,
                    lastError = o.optString("lastError").ifBlank { null },
                    reportRelativePath = o.optString("reportRelativePath", ".orqen/reports/part_${o.getInt("partNumber")}_report.md"),
                    completedAtMs = if (o.has("completedAtMs") && !o.isNull("completedAtMs")) o.getLong("completedAtMs") else null,
                    testCommand = o.optString("testCommand", ""),
                )
            }
            val revArr = root.optJSONArray("revisionHistory")
            val revisions = if (revArr != null) {
                (0 until revArr.length()).map { i ->
                    val r = revArr.getJSONObject(i)
                    PlanRevisionEntry(r.getInt("version"), r.getString("reason"), r.optLong("timestampMs"))
                }
            } else emptyList()
            MultiPartExecutionPlan(
                planId = root.getString("planId"),
                version = root.optInt("version", 1),
                taskId = root.optString("taskId"),
                projectId = root.optString("projectId"),
                title = root.optString("title"),
                objective = root.optString("objective"),
                stage = runCatching { SpvPlanningStage.valueOf(root.optString("stage", SpvPlanningStage.PLAN_APPROVED.name)) }.getOrDefault(SpvPlanningStage.PLAN_APPROVED),
                parts = parts,
                revisionHistory = revisions,
                createdAtMs = root.optLong("createdAtMs"),
                updatedAtMs = root.optLong("updatedAtMs"),
            )
        }.getOrNull()
    }

    fun loadExecutionState(workspaceDir: File): MultiPartExecutionState? {
        val file = File(workspaceDir, EXECUTION_STATE_REL_PATH)
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching {
            val o = JSONObject(file.readText())
            MultiPartExecutionState(
                planId = o.getString("planId"),
                version = o.optInt("version", 1),
                stage = runCatching { SpvPlanningStage.valueOf(o.getString("stage")) }.getOrDefault(SpvPlanningStage.PLANNING),
                currentPartId = o.optString("currentPartId").ifBlank { null },
                currentStepId = o.optString("currentStepId").ifBlank { null },
                activeDelegationPartId = o.optString("activeDelegationPartId").ifBlank { null },
                lastCheckpointId = o.optString("lastCheckpointId").ifBlank { null },
                failureReason = o.optString("failureReason").ifBlank { null },
                recoveryState = o.optString("recoveryState").ifBlank { null },
                updatedAtMs = o.optLong("updatedAtMs"),
                completedAtMs = if (o.has("completedAtMs") && !o.isNull("completedAtMs")) o.getLong("completedAtMs") else null,
                completionSummary = if (o.has("completionSummary") && !o.isNull("completionSummary")) {
                    o.optString("completionSummary").ifBlank { null }
                } else null,
            )
        }.getOrNull()
    }

    /**
     * Returns true when the latest persisted plan / execution state in [workspaceDir] has been
     * permanently committed as [SpvPlanningStage.COMPLETED] or [SpvPlanningStage.CANCELLED]
     * (or every part is already COMPLETED).
     * Recovery must check this guard first and never restart finished or stopped work.
     */
    fun isExecutionPermanentlyCompleted(workspaceDir: File): Boolean {
        val execState = loadExecutionState(workspaceDir)
        if (execState?.stage == SpvPlanningStage.COMPLETED) return true
        val plan = loadPlan(workspaceDir) ?: return false
        if (plan.stage == SpvPlanningStage.COMPLETED) return true
        return plan.parts.isNotEmpty() && plan.parts.all { it.status == ExecutionPartStatus.COMPLETED }
    }

    fun isPlanTerminal(workspaceDir: File, expectedPlanId: String? = null): Boolean {
        val execState = loadExecutionState(workspaceDir)
        if (execState != null && (expectedPlanId == null || execState.planId == expectedPlanId)) {
            if (execState.stage == SpvPlanningStage.COMPLETED || execState.stage == SpvPlanningStage.CANCELLED) {
                return true
            }
        }
        val plan = loadPlan(workspaceDir) ?: return false
        if (expectedPlanId != null && plan.planId != expectedPlanId) return false
        return plan.stage == SpvPlanningStage.COMPLETED ||
            plan.stage == SpvPlanningStage.CANCELLED ||
            (plan.parts.isNotEmpty() && plan.parts.all { it.status == ExecutionPartStatus.COMPLETED })
    }

    /**
     * Loads the persisted completion summary for a completed plan so re-entering a finished
     * project can display the previous summary instead of restarting completed work.
     */
    fun loadCompletedSummary(workspaceDir: File): String? {
        val state = loadExecutionState(workspaceDir) ?: return null
        if (state.stage != SpvPlanningStage.COMPLETED) return null
        return state.completionSummary?.takeIf { it.isNotBlank() }
    }

    /**
     * Permanently commits the workspace plan and `.orqen/state/execution.json` as COMPLETED,
     * clearing all active delegation pointers, failure reasons, and recovery flags so re-entering
     * the project never falsely reports pending work or restarts completed tasks.
     */
    fun markExecutionCompleted(
        workspaceDir: File,
        planIdFallback: String = "plan-completed",
        completionSummary: String? = null,
    ): MultiPartExecutionState = synchronized(planWriteLock) {
        val now = System.currentTimeMillis()
        val loaded = loadPlan(workspaceDir)
        val existingExec = loadExecutionState(workspaceDir)
        val resolvedSummary = completionSummary?.trim()?.ifBlank { null } ?: existingExec?.completionSummary
        val finalState = if (loaded != null) {
            val completedParts = loaded.parts.map { p ->
                p.copy(
                    status = ExecutionPartStatus.COMPLETED,
                    lastError = null,
                    completedAtMs = p.completedAtMs ?: now,
                )
            }
            val completedPlan = loaded.copy(
                stage = SpvPlanningStage.COMPLETED,
                parts = completedParts,
                updatedAtMs = now,
            )
            runCatching {
                File(workspaceDir, OVERVIEW_REL_PATH).apply { parentFile?.mkdirs() }
                    .writeText(renderOverviewMarkdown(completedPlan))
            }
            writePartsStateJson(workspaceDir, completedPlan)
            MultiPartExecutionState(
                planId = completedPlan.planId,
                version = completedPlan.version,
                stage = SpvPlanningStage.COMPLETED,
                currentPartId = null,
                currentStepId = null,
                activeDelegationPartId = null,
                lastCheckpointId = null,
                failureReason = null,
                recoveryState = null,
                updatedAtMs = now,
                completedAtMs = now,
                completionSummary = resolvedSummary,
            )
        } else {
            MultiPartExecutionState(
                planId = existingExec?.planId ?: planIdFallback,
                version = existingExec?.version ?: 1,
                stage = SpvPlanningStage.COMPLETED,
                currentPartId = null,
                currentStepId = null,
                activeDelegationPartId = null,
                lastCheckpointId = null,
                failureReason = null,
                recoveryState = null,
                updatedAtMs = now,
                completedAtMs = now,
                completionSummary = resolvedSummary,
            )
        }
        writeExecutionStateJson(workspaceDir, finalState)
        finalState
    }

    /**
     * Permanently commits terminal CANCELLED state on disk when the Owner stops a task,
     * clearing all active delegation pointers so reopening the project never resurrects it.
     */
    fun markExecutionCancelled(
        workspaceDir: File,
        reason: String = "Stopped by owner",
        planIdFallback: String = "plan-cancelled",
    ): MultiPartExecutionState = synchronized(planWriteLock) {
        val now = System.currentTimeMillis()
        val loaded = loadPlan(workspaceDir)
        val existingExec = loadExecutionState(workspaceDir)
        val effectivePlanId = loaded?.planId ?: existingExec?.planId ?: planIdFallback
        val effectiveVersion = loaded?.version ?: existingExec?.version ?: 1
        if (loaded != null) {
            val cancelledPlan = loaded.copy(
                stage = SpvPlanningStage.CANCELLED,
                updatedAtMs = now,
            )
            runCatching {
                File(workspaceDir, OVERVIEW_REL_PATH).apply { parentFile?.mkdirs() }
                    .writeText(renderOverviewMarkdown(cancelledPlan))
            }
            writePartsStateJson(workspaceDir, cancelledPlan)
        }
        val cancelledState = MultiPartExecutionState(
            planId = effectivePlanId,
            version = effectiveVersion,
            stage = SpvPlanningStage.CANCELLED,
            currentPartId = null,
            currentStepId = null,
            activeDelegationPartId = null,
            lastCheckpointId = existingExec?.lastCheckpointId,
            failureReason = reason,
            recoveryState = null,
            updatedAtMs = now,
            completedAtMs = null,
            completionSummary = existingExec?.completionSummary,
        )
        writeExecutionStateJson(workspaceDir, cancelledState)
        cancelledState
    }

    /**
     * Restores persisted plan after process restart, clearing any stale in-flight delegation
     * lock and resetting abandoned EXECUTING Parts back to RECOVERING without ever touching COMPLETED Parts.
     */
    fun recoverAfterRestart(workspaceDir: File): MultiPartExecutionPlan? {
        val loaded = loadPlan(workspaceDir) ?: return null
        if (isPlanTerminal(workspaceDir)) {
            return loaded
        }
        val recoveredParts = loaded.parts.map { part ->
            if (part.status == ExecutionPartStatus.EXECUTING || part.status == ExecutionPartStatus.VERIFYING) {
                part.copy(status = ExecutionPartStatus.RECOVERING)
            } else part
        }
        val recovered = loaded.copy(parts = recoveredParts, updatedAtMs = System.currentTimeMillis())
        writePartsStateJson(workspaceDir, recovered)
        writeExecutionStateJson(
            workspaceDir,
            MultiPartExecutionState(
                planId = recovered.planId,
                version = recovered.version,
                stage = recovered.stage,
                currentPartId = selectNextEligiblePart(recovered)?.partId,
                activeDelegationPartId = null,
                recoveryState = "RECOVERED_AFTER_RESTART",
            ),
        )
        return recovered
    }

    fun readPartSpecification(workspaceDir: File, part: MultiPartSpec): String {
        if (!WorkspacePathValidator.isPathInsideRoot(workspaceDir, part.specRelativePath)) return ""
        val f = File(workspaceDir, part.specRelativePath)
        return if (f.isFile) runCatching { f.readText() }.getOrDefault("") else ""
    }

    enum class TaskComplexityTier {
        SMALL,
        MEDIUM,
        LARGE,
    }

    /**
     * Adaptive task sizing:
     * - SMALL: single focused app/feature/screen/bugfix (e.g., Calculator, Todo, UI tweak) -> 1 Part
     *   (Dev: Implement + Build + Tests -> SPV: Independent Review & QA).
     * - MEDIUM: multi-layer feature combining backend/persistence + UI -> 2 Parts.
     * - LARGE: multi-subsystem architecture (auth + database + API + analytics + multiple screens) -> 3+ Parts.
     */
    fun assessTaskComplexity(objective: String, explicitSubtasks: List<String> = emptyList()): TaskComplexityTier {
        if (explicitSubtasks.size >= 3) return TaskComplexityTier.LARGE
        if (explicitSubtasks.size == 2) return TaskComplexityTier.MEDIUM
        val lower = objective.lowercase()
        val smallAppSignals = listOf("calculator", "เครื่องคิดเลข", "todo", "to-do", "timer", "stopwatch", "converter", "counter", "bug", "fix", "แก้บั๊ก", "ปุ่ม", "หน้าจอ")
        val largeArchSignals = listOf(
            "authentication", "oauth", "database", "persistence", "analytics", "dashboard",
            "microservice", "sync", "csv export", "multiple screens", "clean architecture",
            "multi-tenant", "graphql", "backend", "migration", "full-stack", "offline-first",
        )
        val largeHits = largeArchSignals.count { lower.contains(it) }
        if (largeHits >= 3 || (objective.length >= 160 && largeHits >= 2)) {
            return TaskComplexityTier.LARGE
        }
        val explicitMultiStageDelivery = (lower.contains("debug apk") || lower.contains("generate a debug apk")) &&
            (lower.contains("test") || lower.contains("database") || lower.contains("compose"))
        if (explicitMultiStageDelivery) {
            return TaskComplexityTier.MEDIUM
        }
        val isFocusedSmallApp = smallAppSignals.any { lower.contains(it) } && largeHits < 2
        if (isFocusedSmallApp) {
            return TaskComplexityTier.SMALL
        }
        if (largeHits >= 2 || (objective.length >= 110 && largeHits >= 1)) {
            return TaskComplexityTier.MEDIUM
        }
        return TaskComplexityTier.SMALL
    }

    private fun buildParallelSwarmBreakdown(
        objective: String,
        isAndroidProject: Boolean,
        agentCount: Int,
    ): List<Pair<String, String>> {
        val count = agentCount.coerceIn(2, 4)
        return if (isAndroidProject) {
            when (count) {
                2 -> listOf(
                    "Core Logic, Models & State" to "Build clean core domain models, calculation/business logic, and ViewModel/state classes in dedicated non-UI files for: $objective",
                    "UI Screens, Wiring & APK Build" to "Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: $objective",
                )
                3 -> listOf(
                    "Core Logic & Domain Models" to "Implement core business logic, data models, and pure unit-testable engine files (disjoint from UI files) for: $objective",
                    "UI Components & Screens" to "Implement clean Jetpack Compose / Android UI screens, theme, and interactive components (disjoint from core engine files) for: $objective",
                    "Integration, Tests & APK Build" to "Wire UI screens to core logic in MainActivity/navigation, resolve any contract mismatches, run unit tests, and build verified debug APK for: $objective",
                )
                else -> listOf(
                    "Core Engine & Data Models" to "Implement core business logic, algorithms, and immutable data models in dedicated domain files for: $objective",
                    "State Management & Persistence" to "Implement ViewModel/state holder, validation, and local storage/history helpers (disjoint files) for: $objective",
                    "UI Screens & Visual Polish" to "Implement responsive Jetpack Compose / Android UI screens, controls, and visual polish (disjoint UI files) for: $objective",
                    "Final Integration, Tests & APK Build" to "Connect all modules end-to-end, fix any import/signature mismatches, run unit tests, and assemble verified debug APK for: $objective",
                )
            }
        } else {
            when (count) {
                2 -> listOf(
                    "Core Logic & Data Layer" to "Implement core algorithms, data models, and reusable service/logic modules (disjoint files) for: $objective",
                    "UI/Interface, Integration & Tests" to "Implement UI/frontend or entrypoints, wire to core logic, and run automated verification tests for: $objective",
                )
                3 -> listOf(
                    "Core Logic & Data Models" to "Implement core domain logic, algorithms, and data contracts in dedicated files for: $objective",
                    "UI / Presentation Layer" to "Implement UI views, styles, and interactive components in disjoint frontend/presentation files for: $objective",
                    "Integration & Automated Verification" to "Connect core logic and UI cleanly, resolve any interface mismatches, and run real tests/build checks for: $objective",
                )
                else -> listOf(
                    "Core Engine & Contracts" to "Implement core logic, algorithms, and shared interface contracts in dedicated files for: $objective",
                    "State, Helpers & Persistence" to "Implement state management, utilities, and data persistence in disjoint helper files for: $objective",
                    "UI & User Experience" to "Implement UI views, layout, styling, and user interactions in disjoint UI files for: $objective",
                    "Final Integration & Verification" to "Wire all modules end-to-end, resolve any mismatches, and execute full tests/verification for: $objective",
                )
            }
        }
    }

    private fun buildMediumMultiPartBreakdown(objective: String, isAndroid: Boolean): List<Pair<String, String>> =
        if (isAndroid) {
            listOf(
                "Core Domain, Logic & UI Implementation" to "Implement core domain models, business logic, and Android UI for: $objective",
                "Integration, Tests & APK Verification" to "Integrate components, run real unit tests, and verify debug APK build for: $objective",
            )
        } else {
            listOf(
                "Core Implementation" to "Design and implement core modules and features for: $objective",
                "Integration & Verification" to "Integrate components, execute real automated tests, and verify deliverables for: $objective",
            )
        }

    private fun buildDefaultMultiPartBreakdown(objective: String, isAndroid: Boolean): List<Pair<String, String>> =
        if (isAndroid) {
            listOf(
                "Architecture & Data Foundation" to "Analyze existing Android project, define core domain models, state, and architecture for: $objective",
                "Core Feature & UI Implementation" to "Implement Jetpack Compose / Android UI, business logic, and persistence for: $objective",
                "Testing, Verification & APK Delivery" to "Write and execute unit/integration tests, verify UI/logic, and build verified debug APK for: $objective",
            )
        } else {
            listOf(
                "Architecture & Core Foundation" to "Analyze project structure, design architecture, and implement foundational modules for: $objective",
                "Feature Implementation & Integration" to "Implement core features, user flows, and integration points for: $objective",
                "Testing & Final Verification" to "Execute real tests, verify deliverables, and complete independent review for: $objective",
            )
        }

    private fun inspectWorkspaceSummary(workspaceDir: File): String {
        if (!workspaceDir.isDirectory) return "New empty workspace."
        val ignored = setOf(".git", ".gradle", "build", "node_modules")
        val files = workspaceDir.walkTopDown()
            .maxDepth(3)
            .onEnter { it.name !in ignored }
            .filter { it.isFile }
            .take(25)
            .map { it.relativeTo(workspaceDir).path }
            .toList()
        return if (files.isEmpty()) "New workspace (no existing source files)." else "Existing files (${files.size} sampled): ${files.joinToString(", ")}"
    }

    private fun hasCycle(parts: List<MultiPartSpec>): Boolean {
        val graph = parts.associate { it.partId to it.dependencies }
        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        fun dfs(node: String): Boolean {
            if (node in visiting) return true
            if (node in visited) return false
            visiting += node
            for (dep in graph[node].orEmpty()) {
                if (dfs(dep)) return true
            }
            visiting -= node
            visited += node
            return false
        }
        return graph.keys.any { dfs(it) }
    }

    private fun writePartsStateJson(workspaceDir: File, plan: MultiPartExecutionPlan) {
        val root = JSONObject().apply {
            put("planId", plan.planId)
            put("version", plan.version)
            put("taskId", plan.taskId)
            put("projectId", plan.projectId)
            put("title", plan.title)
            put("objective", plan.objective)
            put("stage", plan.stage.name)
            put("createdAtMs", plan.createdAtMs)
            put("updatedAtMs", plan.updatedAtMs)
            put(
                "parts",
                JSONArray().apply {
                    plan.parts.forEach { p ->
                        put(
                            JSONObject().apply {
                                put("partId", p.partId)
                                put("partNumber", p.partNumber)
                                put("title", p.title)
                                put("slug", p.slug)
                                put("specRelativePath", p.specRelativePath)
                                put("objective", p.objective)
                                put("scope", p.scope)
                                put("assignedAgentId", p.assignedAgentId)
                                put("assignedModelId", p.assignedModelId)
                                put("dependencies", JSONArray(p.dependencies))
                                put("requireIndependentReview", p.requireIndependentReview)
                                put("requireTestsPass", p.requireTestsPass)
                                put("requireBuildPass", p.requireBuildPass)
                                put("status", p.status.name)
                                put("executionAttempts", p.executionAttempts)
                                put("reviewerVerdict", p.reviewerVerdict ?: JSONObject.NULL)
                                put("testExitCode", p.testExitCode ?: JSONObject.NULL)
                                put("testSummary", p.testSummary ?: JSONObject.NULL)
                                put("buildVerified", p.buildVerified ?: JSONObject.NULL)
                                put("lastError", p.lastError ?: JSONObject.NULL)
                                put("reportRelativePath", p.reportRelativePath)
                                put("completedAtMs", p.completedAtMs ?: JSONObject.NULL)
                                put("testCommand", p.testCommand)
                            },
                        )
                    }
                },
            )
            put(
                "revisionHistory",
                JSONArray().apply {
                    plan.revisionHistory.forEach { r ->
                        put(JSONObject().put("version", r.version).put("reason", r.reason).put("timestampMs", r.timestampMs))
                    }
                },
            )
        }
        val target = File(workspaceDir, PARTS_STATE_REL_PATH)
        target.parentFile?.mkdirs()
        target.writeText(root.toString(2))
    }

    private fun writeExecutionStateJson(workspaceDir: File, state: MultiPartExecutionState) {
        val root = JSONObject().apply {
            put("planId", state.planId)
            put("version", state.version)
            put("stage", state.stage.name)
            put("currentPartId", state.currentPartId ?: JSONObject.NULL)
            put("currentStepId", state.currentStepId ?: JSONObject.NULL)
            put("activeDelegationPartId", state.activeDelegationPartId ?: JSONObject.NULL)
            put("lastCheckpointId", state.lastCheckpointId ?: JSONObject.NULL)
            put("failureReason", state.failureReason ?: JSONObject.NULL)
            put("recoveryState", state.recoveryState ?: JSONObject.NULL)
            put("updatedAtMs", state.updatedAtMs)
            put("completedAtMs", state.completedAtMs ?: JSONObject.NULL)
            put("completionSummary", state.completionSummary ?: JSONObject.NULL)
        }
        val target = File(workspaceDir, EXECUTION_STATE_REL_PATH)
        target.parentFile?.mkdirs()
        target.writeText(root.toString(2))
    }

    private fun renderOverviewMarkdown(plan: MultiPartExecutionPlan): String = buildString {
        appendLine("# ORQEN Master Execution Plan (v${plan.version})")
        appendLine()
        appendLine("- **Plan ID:** `${plan.planId}`")
        appendLine("- **Task ID:** `${plan.taskId}`")
        appendLine("- **Stage:** `${plan.stage.name}`")
        appendLine("- **Objective:** ${plan.objective}")
        appendLine("- **Progress:** ${plan.parts.count { it.status == ExecutionPartStatus.COMPLETED }}/${plan.parts.size} Parts Completed")
        appendLine()
        appendLine("## Sequential Execution Parts")
        plan.parts.sortedBy { it.partNumber }.forEach { part ->
            val mark = when (part.status) {
                ExecutionPartStatus.COMPLETED -> "x"
                ExecutionPartStatus.FAILED, ExecutionPartStatus.BLOCKED -> "!"
                ExecutionPartStatus.EXECUTING, ExecutionPartStatus.VERIFYING -> "~"
                else -> " "
            }
            val deps = if (part.dependencies.isEmpty()) "none" else part.dependencies.joinToString(", ")
            appendLine("- [$mark] **Part ${part.partNumber}: ${part.title}** (`${part.partId}` · `${part.status.name}`)")
            appendLine("  - Spec: `${part.specRelativePath}` | Report: `${part.reportRelativePath}`")
            appendLine("  - Agent: `${part.assignedAgentId}` | Dependencies: `$deps`")
            if (!part.reviewerVerdict.isNullOrBlank() || part.testExitCode != null) {
                appendLine("  - Verification: Review=`${part.reviewerVerdict ?: "PENDING"}`, Tests exit=`${part.testExitCode ?: "N/A"}`")
            }
        }
        if (plan.revisionHistory.isNotEmpty()) {
            appendLine()
            appendLine("## Plan Revisions")
            plan.revisionHistory.forEach { r ->
                appendLine("- v${r.version}: ${r.reason}")
            }
        }
    }

    private fun renderPartMarkdown(plan: MultiPartExecutionPlan, part: MultiPartSpec): String = buildString {
        appendLine("# Part ${part.partNumber}: ${part.title}")
        appendLine()
        appendLine("- **Part ID:** `${part.partId}`")
        appendLine("- **Plan ID:** `${plan.planId}` (v${plan.version})")
        appendLine("- **Assigned Agent:** `${part.assignedAgentId}`")
        appendLine("- **Dependencies:** ${if (part.dependencies.isEmpty()) "None" else part.dependencies.joinToString(", ")}")
        if (part.testCommand.isNotBlank()) {
            appendLine("- **Test Command:** `${part.testCommand}`")
        }
        appendLine()
        appendLine("## Objective & Scope")
        appendLine(part.objective)
        appendLine()
        appendLine(part.scope)
        if (part.backgroundAnalysis.isNotBlank()) {
            appendLine()
            appendLine("## Background & Existing Project Analysis")
            appendLine(part.backgroundAnalysis)
        }
        appendLine()
        appendLine("## Requirements")
        part.requirements.forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Architecture & Implementation Approach")
        appendLine(part.architectureApproach.ifBlank { "Follow clean existing project patterns." })
        if (part.relevantFiles.isNotEmpty()) {
            appendLine()
            appendLine("## Relevant Files & Modules")
            part.relevantFiles.forEach { appendLine("- `$it`") }
        }
        appendLine()
        appendLine("## Required MCP Tools & Permissions")
        appendLine("- Tools: ${part.requiredMcpTools.joinToString(", ").ifBlank { "workspace_files" }}")
        appendLine("- Permissions: ${part.requiredPermissions.joinToString(", ").ifBlank { "workspace:read, workspace:write" }}")
        appendLine()
        appendLine("## Implementation Steps")
        part.implementationSteps.forEachIndexed { idx, step -> appendLine("${idx + 1}. $step") }
        appendLine()
        appendLine("## Testing & Verification Procedures")
        part.verificationProcedures.forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Acceptance Criteria")
        part.acceptanceCriteria.forEach { appendLine("- [ ] $it") }
        appendLine()
        appendLine("## Risks & Recovery Strategy")
        part.risksAndRecovery.forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Expected Deliverables")
        part.deliverables.forEach { appendLine("- $it") }
    }

    private fun renderPartReportMarkdown(
        plan: MultiPartExecutionPlan,
        part: MultiPartSpec,
        verification: PartVerificationInput,
        failures: List<String>,
    ): String = buildString {
        appendLine("# Part ${part.partNumber} Verification Report: ${part.title}")
        appendLine()
        appendLine("- **Plan ID:** `${plan.planId}` (v${plan.version})")
        appendLine("- **Part ID:** `${part.partId}`")
        appendLine("- **Final Status:** `${part.status.name}`")
        appendLine("- **Execution Attempts:** ${part.executionAttempts}")
        appendLine("- **Reviewer Verdict:** `${part.reviewerVerdict ?: "NONE"}`")
        if (part.testCommand.isNotBlank()) {
            appendLine("- **Test Command:** `${part.testCommand}`")
        }
        appendLine("- **Test Exit Code:** `${part.testExitCode ?: verification.testExitCode ?: "N/A"}`")
        appendLine("- **Build Verified:** `${part.buildVerified ?: verification.buildPassed ?: "N/A"}`")
        val exit = part.testExitCode ?: verification.testExitCode
        if (exit != null) {
            val compactRow = CompactEvidenceRecord(
                step = part.partId,
                verdict = part.reviewerVerdict.orEmpty(),
                headSha = verification.headCommitSha.orEmpty().ifBlank { "unknown" },
                runId = verification.ciRunId.orEmpty().ifBlank { "local" },
                exitCode = exit,
                artifactSha = verification.artifactSha.orEmpty().ifBlank { "none" },
            )
            appendLine("- **Decisive Evidence:** `${compactRow.formatOneLine()}`")
        }
        if (!verification.buildArtifactPath.isNullOrBlank()) {
            appendLine("- **Build Artifact:** `${verification.buildArtifactPath}`")
        }
        appendLine()
        appendLine("## Modified Files")
        if (verification.modifiedFiles.isEmpty()) appendLine("- (none recorded)")
        else verification.modifiedFiles.distinct().take(30).forEach { appendLine("- `$it`") }
        appendLine()
        appendLine("## Test Summary")
        appendLine((part.testSummary ?: verification.testSummary).ifBlank { "No test output recorded." })
        appendLine()
        appendLine("## Reviewer Notes")
        appendLine(verification.reviewerNotes.ifBlank { "No reviewer notes recorded." })
        if (failures.isNotEmpty()) {
            appendLine()
            appendLine("## Verification Failures / Blockers")
            failures.forEach { appendLine("- $it") }
        }
    }

    /**
     * Resolves the canonical test command for a workspace from CI workflow or Gradle config so
     * specs and verification reports always carry a real executable command from the start.
     */
    fun resolveDefaultTestCommand(workspaceDir: File, isAndroidProject: Boolean = false): String {
        if (com.jarves.mh.runtime.BuildModePolicy.fullOffloadFor(workspaceDir)) {
            com.jarves.mh.runtime.OffloadWorkflow.inferredTests(workspaceDir)?.let { return it }
            val pkg = File(workspaceDir, "package.json")
            if (pkg.isFile) {
                val scripts = runCatching { JSONObject(pkg.readText()).optJSONObject("scripts") }.getOrNull()
                if (!scripts?.optString("test").isNullOrBlank()) {
                    val manager = when {
                        File(workspaceDir, "pnpm-lock.yaml").isFile -> "pnpm"
                        File(workspaceDir, "yarn.lock").isFile -> "yarn"
                        else -> "npm"
                    }
                    return "$manager test"
                }
            }
            if (File(workspaceDir, "Cargo.toml").isFile) return "cargo test"
            if (File(workspaceDir, "go.mod").isFile) return "go test ./..."
            if (File(workspaceDir, "pom.xml").isFile) return if (File(workspaceDir, "mvnw").isFile) "./mvnw test" else "mvn test"
            if (File(workspaceDir, "pytest.ini").isFile || File(workspaceDir, "pyproject.toml")
                    .takeIf(File::isFile)?.readText()?.contains("[tool.pytest") == true
            ) return "pytest"
        }
        val workflowsDir = File(workspaceDir, ".github/workflows")
        if (workflowsDir.isDirectory) {
            val workflowText = workflowsDir.listFiles()
                ?.filter { it.isFile && (it.extension == "yml" || it.extension == "yaml") }
                ?.joinToString("\n") { runCatching { it.readText() }.getOrDefault("") }
                .orEmpty()
            val wfCmd = Regex("""(\./gradlew\s+[A-Za-z0-9:_-]*(?:test|Test)[A-Za-z0-9:_-]*)""")
                .find(workflowText)?.groupValues?.get(1)?.trim()
            if (!wfCmd.isNullOrBlank()) return wfCmd
        }
        val hasGradlew = File(workspaceDir, "gradlew").isFile
        val appGradle = File(workspaceDir, "app/build.gradle.kts").takeIf { it.isFile }
            ?: File(workspaceDir, "app/build.gradle").takeIf { it.isFile }
        if (appGradle != null || (isAndroidProject && hasGradlew)) {
            val gradleText = appGradle?.let { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
            return if (gradleText.contains("\"online\"") || gradleText.contains("'online'")) {
                "./gradlew testOnlineDebugUnitTest"
            } else {
                "./gradlew testDebugUnitTest"
            }
        }
        return if (hasGradlew) "./gradlew test" else ""
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
    }
}

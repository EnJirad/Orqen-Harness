package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.*
import java.io.File
import java.util.UUID

data class PlannedStep(
    val stepId: String = "step-${UUID.randomUUID().toString().take(8)}",
    val sequenceNumber: Int,
    val title: String,
    val description: String,
    val expectedOutput: String,
    val dependencies: List<String> = emptyList(),
    val requiredCapabilities: Set<String> = emptySet(),
    val verificationSpec: VerificationSpec = VerificationSpec(),
    val assignedAgentId: String = "agent-developer",
    val targetFiles: List<String> = emptyList(),
    val requiresReview: Boolean = false,
    val idempotencyKey: String = "idem-${UUID.randomUUID().toString().take(12)}",
    val partId: String? = null,
    val testCommand: String = "",
)

data class TaskPlan(
    val title: String,
    val objective: String,
    val acceptanceCriteria: List<String>,
    val steps: List<PlannedStep>,
    val risks: List<String> = emptyList(),
)

data class PlanValidationResult(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
)

object PlanValidator {
    fun validate(plan: TaskPlan): PlanValidationResult {
        val errors = mutableListOf<String>()
        if (plan.title.isBlank()) errors.add("Plan title must not be blank.")
        if (plan.objective.isBlank()) errors.add("Plan objective must not be blank.")
        if (plan.steps.isEmpty()) errors.add("Plan must contain at least one executable step.")

        val seenIds = mutableSetOf<String>()
        val seenSeq = mutableSetOf<Int>()
        for (step in plan.steps) {
            if (step.stepId.isBlank()) errors.add("Step sequence ${step.sequenceNumber} has blank stepId.")
            if (!seenIds.add(step.stepId)) errors.add("Duplicate stepId: ${step.stepId}")
            if (!seenSeq.add(step.sequenceNumber)) errors.add("Duplicate sequenceNumber: ${step.sequenceNumber}")
            if (step.title.isBlank() || step.description.isBlank()) {
                errors.add("Step '${step.stepId}' must have a meaningful title and description.")
            }
            if (step.expectedOutput.isBlank()) {
                errors.add("Step '${step.stepId}' must declare an expected output.")
            }
        }

        for (step in plan.steps) {
            for (dep in step.dependencies) {
                if (dep !in seenIds) {
                    errors.add("Step '${step.stepId}' references missing dependency '$dep'.")
                }
                if (dep == step.stepId) {
                    errors.add("Step '${step.stepId}' cannot depend on itself.")
                }
            }
        }

        if (DependencyResolver.hasCycle(plan.steps.associate { it.stepId to it.dependencies })) {
            errors.add("Plan contains a circular dependency cycle.")
        }

        return PlanValidationResult(valid = errors.isEmpty(), errors = errors)
    }
}

/**
 * Unified Autonomous AI Team Plan Compiler.
 *
 * Replaces the removed legacy `StructuredTaskPlanner` (fixed Inspect -> Implement -> Verify template
 * and `.orqen/plan.md`). Compiles a verified dynamic [MultiPartExecutionPlan] (`.orqen/plan/overview.md`
 * + `.orqen/plan/part_N_<slug>.md`) into a dependency-accurate SQLite execution DAG and persists it
 * atomically to [OrqenTaskStore].
 */
class DynamicTeamPlanCompiler {

    /**
     * Compiles a verified [MultiPartExecutionPlan] into a dependency-accurate SQLite step DAG.
     * - Dynamic part count: 1 Part for small tasks, N Parts for larger tasks.
     * - Every implementation step receives the actual verified Part specification and workspace path.
     * - Every Part includes an independent Review & QA gate requiring real test/build evidence.
     * - Dependencies honor [MultiPartSpec.dependencies] (enabling safe parallel Parts when independent
     *   and strict sequential gating when dependent).
     */
    fun planFromMultiPart(
        project: ProjectEntity,
        multiPartPlan: MultiPartExecutionPlan,
        workspaceDir: File? = null,
        /**
         * Forces or suppresses the independent review step for every Part.
         *
         * `null` keeps the per-Part decision made by [MultiPartPlanManager.createPlan] (which is
         * derived from the task tier). The supervisor passes an explicit value when the team or the
         * Owner's completion criteria demand independent review regardless of size: an explicit
         * requirement always wins over an optimisation.
         */
        requireIndependentReviewOverride: Boolean? = null,
    ): TaskPlan {
        val steps = mutableListOf<PlannedStep>()
        var seq = 1
        val verifyStepByPartId = linkedMapOf<String, String>()
        val implStepByPartId = linkedMapOf<String, String>()
        val sortedParts = multiPartPlan.parts.sortedBy { it.partNumber }

        for (part in sortedParts) {
            val needsReviewStep = requireIndependentReviewOverride ?: part.requireIndependentReview
            val implStepId = "step-${part.partId}-impl-${UUID.randomUUID().toString().take(6)}"
            val verifyStepId = "step-${part.partId}-verify-${UUID.randomUUID().toString().take(6)}"
            // Depend on the previous Part's review step when there is one, otherwise on its
            // implementation step: a Part without a separate reviewer must not leave a dangling
            // dependency that would block the DAG forever.
            val implDeps = part.dependencies.mapNotNull { depPartId ->
                verifyStepByPartId[depPartId] ?: implStepByPartId[depPartId]
            }

            val specContent = workspaceDir?.let { ws ->
                val specFile = File(ws, part.specRelativePath)
                if (specFile.isFile) runCatching { specFile.readText().take(4_000) }.getOrNull() else null
            }

            steps += PlannedStep(
                stepId = implStepId,
                sequenceNumber = seq++,
                title = "Part ${part.partNumber}: ${part.title}",
                description = buildString {
                    appendLine("Execute Part ${part.partNumber} (${part.partId}) according to `${part.specRelativePath}`.")
                    if (workspaceDir != null) {
                        appendLine("Workspace path: `${workspaceDir.absolutePath}`")
                    }
                    appendLine("Scope: ${part.scope}")
                    appendLine("Objective: ${part.objective}")
                    if (!specContent.isNullOrBlank()) {
                        appendLine()
                        appendLine("--- PART SPECIFICATION (${part.specRelativePath}) ---")
                        appendLine(specContent)
                        appendLine("--- END SPECIFICATION ---")
                    }
                    appendLine("Report actual modified files and real command/test outputs back to SPV.")
                },
                expectedOutput = part.deliverables.joinToString("; ").ifBlank { "Verified implementation for ${part.partId}" },
                dependencies = implDeps,
                requiredCapabilities = setOf("code"),
                verificationSpec = VerificationSpec(mode = VerificationMode.AUTOMATED_VERIFICATION),
                assignedAgentId = part.assignedAgentId,
                targetFiles = part.relevantFiles,
                requiresReview = false,
                partId = part.partId,
                testCommand = part.testCommand,
            )
            implStepByPartId[part.partId] = implStepId
            if (!needsReviewStep) {
                // Single-agent path: the implementation step is the whole Part. It still has to
                // pass the completion gate (real tests / deliverables), it just does not pay for a
                // second model call that re-reads the same workspace.
                continue
            }

            val isGitHubOnlyCi = com.jarves.mh.runtime.BuildModePolicy.githubOnly
            steps += PlannedStep(
                stepId = verifyStepId,
                sequenceNumber = seq++,
                title = "Part ${part.partNumber} Review & QA: ${part.title}",
                description = buildString {
                    appendLine("Independently inspect changed files for Part ${part.partNumber} (${part.partId}) against `${part.specRelativePath}`.")
                    if (part.testCommand.isNotBlank()) {
                        appendLine("Canonical test command: `${part.testCommand}`")
                    }
                    if (isGitHubOnlyCi) {
                        appendLine("GITHUB-ONLY CI MODE IS ENABLED: Do NOT run local `gradle` or `./gradlew` on this device.")
                        appendLine("Commit and push the changes to GitHub so ALL unit tests and APK builds run exclusively on GitHub Actions. Inspect GitHub Actions run status/logs for any errors.")
                        appendLine("Emit `REVIEW_APPROVED` on a standalone line (plus 1-line evidence `step | verdict | HEAD | runId | exitCode | artifactSha`) after inspecting the actual code changes and verifying GitHub Actions CI (or `REVIEW_REJECTED: <specific code/CI defects>` if real defects exist — never reject merely because local Gradle is disabled).")
                    } else {
                        appendLine("Execute actual test commands via `run_command` (and build verification if required). Real exitCode=0 evidence is mandatory.")
                        appendLine("Emit `REVIEW_APPROVED` only after inspecting real changes and confirming tests pass, or `REVIEW_REJECTED: <specific defects>`.")
                    }
                },
                expectedOutput = if (isGitHubOnlyCi) {
                    "Independent REVIEW_APPROVED + GitHub Actions CI verification for ${part.partId}"
                } else {
                    "Independent REVIEW_APPROVED + real passing test execution evidence for ${part.partId}"
                },
                dependencies = listOf(implStepId),
                requiredCapabilities = setOf("review", "qa"),
                verificationSpec = VerificationSpec(
                    mode = if (isGitHubOnlyCi) VerificationMode.AUTOMATED_VERIFICATION else VerificationMode.TEST_VERIFICATION,
                ),
                assignedAgentId = "agent-reviewer",
                targetFiles = part.relevantFiles,
                requiresReview = true,
                partId = part.partId,
                testCommand = part.testCommand,
            )
            verifyStepByPartId[part.partId] = verifyStepId
        }

        return TaskPlan(
            title = multiPartPlan.title.ifBlank { project.projectName },
            objective = multiPartPlan.objective,
            acceptanceCriteria = multiPartPlan.parts.flatMap { it.acceptanceCriteria }.distinct().take(12),
            steps = steps,
        )
    }

    fun persistPlan(
        store: OrqenTaskStore,
        projectId: String,
        plan: TaskPlan,
        budget: BudgetConfiguration = BudgetConfiguration(),
        planId: String? = null,
        planVersion: Int = 1,
    ): TaskEntity {
        val validation = PlanValidator.validate(plan)
        require(validation.valid) { "Invalid task plan: ${validation.errors.joinToString("; ")}" }

        val task = TaskEntity(
            projectId = projectId,
            title = SecretSanitizer.sanitize(plan.title),
            description = SecretSanitizer.sanitize(plan.objective),
            status = PersistentTaskStatus.READY,
            budgetConfiguration = budget,
            completionCriteria = TaskCompletionCriteria(acceptanceChecks = plan.acceptanceCriteria),
            planId = planId,
            planVersion = planVersion,
            currentPartId = plan.steps.firstOrNull()?.partId,
        )
        store.runInTransaction {
            store.upsertTask(task)
            plan.steps.forEach { p ->
                store.upsertStep(
                    TaskStepEntity(
                        stepId = p.stepId,
                        taskId = task.taskId,
                        sequenceNumber = p.sequenceNumber,
                        title = SecretSanitizer.sanitize(p.title),
                        description = SecretSanitizer.sanitize(p.description),
                        assignedAgentId = p.assignedAgentId,
                        status = if (p.dependencies.isEmpty()) StepStatus.READY else StepStatus.PENDING,
                        dependencies = p.dependencies,
                        inputContext = p.expectedOutput,
                        targetFiles = p.targetFiles,
                        requiresReview = p.requiresReview,
                        idempotencyKey = p.idempotencyKey,
                        partId = p.partId,
                        testCommand = p.testCommand,
                    ),
                )
            }
            store.insertTaskEvent(
                TaskEventEntity(
                    taskId = task.taskId,
                    eventType = "UNIFIED_PLAN_CREATED",
                    eventPayload = """{"stepCount":${plan.steps.size},"planId":"${planId.orEmpty()}","planVersion":$planVersion,"title":"${task.title.replace("\"", "'")}"}""",
                ),
            )
        }
        return task
    }
}

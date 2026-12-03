package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.collab.AgentCommunicationManager
import com.jarves.mh.multiagent.collab.AgentReviewEntity
import com.jarves.mh.multiagent.persistence.*

/**
 * Targeted context assembler for Multi-Agent Step Execution.
 *
 * Includes ONLY authorized, task-scoped information:
 * 1. Project-level memory/constraints
 * 2. Original task objective & acceptance criteria
 * 3. Compact task plan overview & dependencies
 * 4. Concise summaries of relevant completed dependency steps
 * 5. Latest valid checkpoint metadata & target file references
 * 6. Relevant review feedback for this step/agent
 * 7. Isolated task-scoped agent messages (direct to this agent + task broadcasts)
 * 8. Current step instructions
 */
object TaskContextBuilder {
    fun buildStepContext(
        project: ProjectEntity,
        task: TaskEntity,
        step: TaskStepEntity,
        allSteps: List<TaskStepEntity>,
        latestCheckpoint: CheckpointEntity?,
        recentMessages: List<AgentMessageEntity> = emptyList(),
        reviewFeedback: List<AgentReviewEntity> = emptyList(),
        maxChars: Int = 16_000,
        memoryManager: com.jarves.mh.multiagent.session.HierarchicalMemoryManager? = null,
        intelligenceCoordinator: com.jarves.mh.multiagent.intelligence.DeveloperIntelligenceCoordinator? = null,
        ownerId: String = com.jarves.mh.multiagent.intelligence.DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    ): String {
        require(task.projectId == project.projectId) {
            "Cross-project context violation: task ${task.taskId} belongs to ${task.projectId}, not ${project.projectId}"
        }
        val relevantIds = step.dependencies.toSet()
        val relevantCompleted = allSteps.filter {
            it.status == StepStatus.COMPLETED &&
                (it.stepId in relevantIds || it.sequenceNumber >= (step.sequenceNumber - 3))
        }.takeLast(5)

        val relevantMsgs = recentMessages.filter { msg ->
            msg.taskId == task.taskId && (
                msg.toAgentId == step.assignedAgentId ||
                    msg.toAgentId == AgentCommunicationManager.BROADCAST_TARGET ||
                    msg.fromAgentId == step.assignedAgentId
                )
        }.takeLast(8)

        val relevantReviews = reviewFeedback.filter { rev ->
            rev.taskId == task.taskId &&
                (rev.reviewedStepId == step.stepId || rev.implementingAgentId == step.assignedAgentId || rev.reviewedStepId in relevantIds)
        }.takeLast(4)

        val workspaceDir = project.workspacePath.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
        val multiPartPlan = workspaceDir?.let { MultiPartPlanManager.loadPlan(it) }
        val matchedPart = multiPartPlan?.parts?.firstOrNull { p ->
            step.stepId.contains(p.partId, ignoreCase = true) ||
                step.title.contains("Part ${p.partNumber}", ignoreCase = true) ||
                step.description.contains(p.specRelativePath, ignoreCase = true)
        } ?: multiPartPlan?.let { MultiPartPlanManager.selectNextEligiblePart(it) }
        val partSpecContent = if (workspaceDir != null && matchedPart != null) {
            MultiPartPlanManager.readPartSpecification(workspaceDir, matchedPart)
        } else ""
        val overviewContent = if (workspaceDir != null) {
            val f = java.io.File(workspaceDir, MultiPartPlanManager.OVERVIEW_REL_PATH)
            if (f.isFile) runCatching { f.readText().take(900) }.getOrDefault("") else ""
        } else ""

        // The plan compiler already embeds the Part specification inside `step.description`, and the
        // old assembly then re-appended it as envelope section 3 AND again inside `current_scope`.
        // A worker request therefore carried the same 2–4 KB specification three times, and the
        // silent `.take(maxChars)` at the end of the builder could still cut the step instructions
        // off before the agent ever saw them. Inject it once, and keep the pointer instead.
        val specMarker = partSpecContent.lineSequence()
            .map(String::trim)
            .firstOrNull { it.length in 24..120 }
            .orEmpty()
        val specAlreadyInDescription = specMarker.isNotBlank() && step.description.contains(specMarker)
        val specificationContent = if (specAlreadyInDescription) "" else partSpecContent
        val specificationNote = if (specAlreadyInDescription && matchedPart != null) {
            "The exact Part requirements are already included verbatim in the Current Step instructions below; re-read `${matchedPart.specRelativePath}` only if you need the original wording."
        } else ""
        val scopePreview = if (step.description.length > 320) {
            step.description.take(320).trimEnd() + " …"
        } else {
            step.description
        }

        val envelope = TaskAssignmentEnvelope(
            taskId = task.taskId,
            planId = multiPartPlan?.planId ?: "plan-${task.taskId}",
            planVersion = multiPartPlan?.version ?: 1,
            partId = matchedPart?.partId ?: "part-1",
            stepId = step.stepId,
            assignedAgentId = step.assignedAgentId,
            specificationPath = matchedPart?.specRelativePath ?: MultiPartPlanManager.OVERVIEW_REL_PATH,
            specificationContent = specificationContent,
            specificationNote = specificationNote,
            immutableUserGoal = "${task.title}: ${task.description.take(500)}",
            overallPlanOverview = overviewContent,
            currentScope = "${step.title} — $scopePreview",
            expectedDeliverables = matchedPart?.deliverables?.ifEmpty { listOf(step.inputContext).filter(String::isNotBlank) }
                ?: listOf(step.inputContext).filter(String::isNotBlank),
            acceptanceCriteria = matchedPart?.acceptanceCriteria?.ifEmpty { task.completionCriteria.acceptanceChecks }
                ?: task.completionCriteria.acceptanceChecks,
            dependencies = step.dependencies,
            relevantPreviousResults = relevantCompleted.map {
                buildString {
                    append("#${it.sequenceNumber} ${it.title}")
                    if (it.targetFiles.isNotEmpty()) append(" | files: ${it.targetFiles.take(4).joinToString(",")}")
                    if (it.outputSummary.isNotBlank()) append(" | ${it.outputSummary.take(200)}")
                }
            },
        )

        val sections = mutableListOf<ContextSection>()

        sections += ContextSection(
            name = "Task assignment",
            priority = ContextSection.PRIORITY_ESSENTIAL,
            content = envelope.renderEnvelopeText(),
        )

        sections += ContextSection(
            name = "Teamwork protocol",
            priority = ContextSection.PRIORITY_ESSENTIAL,
            content = buildString {
                appendLine("## Autonomous Goal-Driven Teamwork Protocol (Shared Blackboard)")
                appendLine("- IMMUTABLE GOAL ANCHOR: Every architectural decision, code change, and review MUST directly advance the Owner's goal (`${task.title}`).")
                appendLine("- INDEPENDENT CRITICAL THINKING: Think independently as a senior specialist. Inspect real workspace files before assuming anything, flag edge cases or design flaws early, and never blindly approve broken or incomplete work.")
                appendLine("- BLACKBOARD DISCIPLINE: Coordinate through verified artifacts, file paths, and concise summaries rather than redundant chatter. Respect file locks and teammate deliverables.")
                appendLine("- TWO-TIER SELF-CHECK: Verify both deterministic correctness (compiles, tests/checks pass) and semantic quality (matches user intent, clean architecture, zero regressions) before marking your step complete.")
                appendLine()
            },
        )

        if (project.projectMemory.isNotBlank()) {
            sections += ContextSection(
                name = "Project memory",
                priority = ContextSection.PRIORITY_MEMORY,
                content = buildString {
                    appendLine("## Project Memory (${project.projectName})")
                    appendLine(project.projectMemory.take(800))
                    appendLine()
                },
                retrievalHint = "project memory can be re-read with `list_dir`/`read_file` on the project notes",
            )
        }

        val relevantMemBlock = memoryManager?.buildRelevantMemoryPromptBlock(
            projectId = project.projectId,
            query = "${step.title} ${step.description.take(300)} ${step.targetFiles.joinToString(" ")}",
            requestingAgentId = step.assignedAgentId,
            isManagerOrLead = step.assignedAgentId == "agent-01",
            limit = 5,
        ).orEmpty()
        if (relevantMemBlock.isNotBlank()) {
            sections += ContextSection(
                name = "Relevant memory",
                priority = ContextSection.PRIORITY_MEMORY,
                content = buildString {
                    appendLine(relevantMemBlock)
                    appendLine()
                },
                retrievalHint = "ask the team for the missing decision in one `[MSG to=<agentId>]` line instead of guessing",
            )
        }

        if (intelligenceCoordinator != null) {
            val role = intelligenceCoordinator.roleForAgentId(step.assignedAgentId, step.requiresReview)
            val (intelBlock, _) = intelligenceCoordinator.retrievalEngine.buildRoleFilteredContextBlock(
                query = com.jarves.mh.multiagent.intelligence.CrossProjectSearchQuery(
                    ownerId = ownerId,
                    targetProjectId = project.projectId,
                    targetTaskId = task.taskId,
                    requestingAgentId = step.assignedAgentId,
                    role = role,
                    queryText = "${task.title} ${step.title} ${step.description.take(300)}",
                    targetEnvironment = com.jarves.mh.multiagent.intelligence.EnvironmentFingerprint(
                        framework = project.projectType,
                    ),
                    limit = 4,
                ),
                maxChars = (maxChars / 6).coerceIn(800, 2_400),
            )
            if (intelBlock.isNotBlank()) {
                sections += ContextSection(
                    name = "Retrieved intelligence",
                    priority = ContextSection.PRIORITY_OPTIONAL,
                    content = buildString {
                        appendLine(intelBlock)
                        appendLine()
                    },
                    retrievalHint = "re-query the project search index when you need this evidence",
                )
            }
        }

        if (allSteps.size > 1) {
            sections += ContextSection(
                name = "Task plan overview",
                priority = ContextSection.PRIORITY_MEMORY,
                content = buildString {
                    appendLine("## Task Plan Overview (${allSteps.count { it.status == StepStatus.COMPLETED }}/${allSteps.size} completed)")
                    allSteps.take(12).forEach { s ->
                        val deps = if (s.dependencies.isEmpty()) "" else " [deps: ${s.dependencies.joinToString(",")}]"
                        appendLine("- #${s.sequenceNumber} [${s.status}] ${s.title} (${s.assignedAgentId})$deps")
                    }
                    val peerCoders = allSteps.filter {
                        !it.requiresReview &&
                            it.stepId != step.stepId &&
                            it.assignedAgentId != step.assignedAgentId &&
                            it.status in setOf(StepStatus.READY, StepStatus.RUNNING, StepStatus.PENDING)
                    }
                    if (!step.requiresReview && peerCoders.isNotEmpty()) {
                        appendLine()
                        appendLine("## Parallel Multi-Coder Collaboration Protocol (FAST SWARM)")
                        appendLine("- Multiple AI agents are building this project simultaneously on disjoint modules:")
                        peerCoders.take(4).forEach { peer ->
                            appendLine("  - ${peer.assignedAgentId} owns #${peer.sequenceNumber} '${peer.title}'")
                        }
                        appendLine("- STRICT CONTRACT & OWNERSHIP RULES:")
                        appendLine("  1. Stay strictly within your assigned module/files so you NEVER overwrite a teammate's files.")
                        appendLine("  2. Inspect existing workspace packages, models, and interfaces first so all imports, class names, and function signatures match cleanly.")
                        appendLine("  3. If you expose a class/function for another module, keep its signature clean and broadcast it via `[MSG to=<agentId>]`.")
                        appendLine("  4. If you are on the final Integration/Verification step, wire all modules together, fix any import/signature mismatch, and run build/tests until 100% green.")
                    }
                    appendLine()
                },
                retrievalHint = "the full dependency graph is persisted in the task store",
            )
        }

        if (latestCheckpoint != null && latestCheckpoint.isValid) {
            sections += ContextSection(
                name = "Latest checkpoint",
                priority = ContextSection.PRIORITY_OPTIONAL,
                content = buildString {
                    appendLine("## Latest Valid Checkpoint (${latestCheckpoint.checkpointId})")
                    if (latestCheckpoint.modifiedFiles.isNotEmpty()) {
                        appendLine("Modified files: ${latestCheckpoint.modifiedFiles.take(15).joinToString(", ")}")
                    }
                    if (latestCheckpoint.contextSummary.isNotBlank()) {
                        appendLine("Summary: ${latestCheckpoint.contextSummary.take(250)}")
                    }
                    appendLine()
                },
                retrievalHint = "git status / git diff show the same information live",
            )
        }

        if (relevantReviews.isNotEmpty()) {
            sections += ContextSection(
                name = "Review feedback",
                priority = ContextSection.PRIORITY_RECENT,
                content = buildString {
                    appendLine("## Review Feedback")
                    relevantReviews.forEach { r ->
                        val details = (r.findings + r.requiredChanges).joinToString("; ").ifBlank { r.outcome.name }
                        appendLine("- [${r.outcome}] by ${r.reviewerAgentId}: ${details.take(220)}")
                    }
                    appendLine()
                },
            )
        }

        if (relevantMsgs.isNotEmpty()) {
            sections += ContextSection(
                name = "Internal agent messages",
                priority = ContextSection.PRIORITY_RECENT,
                content = buildString {
                    appendLine("## Relevant Internal Agent Messages")
                    relevantMsgs.forEach { m ->
                        appendLine("- [${m.messageType}] ${m.fromAgentId} -> ${m.toAgentId}: ${m.content.take(200)}")
                    }
                    appendLine()
                },
            )
        }

        sections += ContextSection(
            name = "Current step",
            priority = ContextSection.PRIORITY_ESSENTIAL,
            content = buildString {
                appendLine("## Current Step (#${step.sequenceNumber} / ${step.stepId})")
                appendLine("Title: ${step.title}")
                appendLine("Assigned Agent: ${step.assignedAgentId}")
                appendLine("Instructions: ${step.description}")
                if (step.targetFiles.isNotEmpty()) {
                    appendLine("Target Files: ${step.targetFiles.joinToString(", ")}")
                }
                val attachedPaths = TaskAttachmentCodec.decodePaths(task.taskMemory)
                if (attachedPaths.isNotEmpty()) {
                    appendLine("Attached Files: ${attachedPaths.joinToString(", ")}")
                }
                if (step.inputContext.isNotBlank()) {
                    appendLine("Expected Output: ${step.inputContext}")
                }
                if (step.requiresReview) {
                    appendLine()
                    appendLine("## Required Review & Verification Output Format")
                    appendLine("- Inspect the actual workspace files and verify acceptance criteria.")
                    appendLine("- If all requirements and tests pass, include `REVIEW_APPROVED` and `TESTS_PASSED` in your response.")
                    appendLine("- If defects or missing work remain, include `REVIEW_REJECTED: <specific actionable feedback>` in your response.")
                }
            },
        )

        return assembleContextSections(sections, maxChars)
    }

    /**
     * Assembles context sections under a *soft* budget.
     *
     * Essential sections (the assignment, the protocol, and the current step with its real
     * instructions) are always included in full: a budget must never silently delete the task. Only
     * optional sections are eligible for elision, and every elision is explicit — the agent is told
     * what was omitted, how big it was, and how to retrieve it. That replaces the old
     * `.take(maxChars)` tail cut, which could truncate the instructions mid-sentence and said
     * nothing about it.
     */
    private fun assembleContextSections(sections: List<ContextSection>, maxChars: Int): String {
        val essentialChars = sections.filter { it.isEssential }.sumOf { it.content.length }
        var remaining = (maxChars - essentialChars).coerceAtLeast(0)
        val included = HashSet<ContextSection>()
        val elided = HashSet<ContextSection>()
        // Fill with the most valuable optional material first, but emit in authoring order so the
        // stable static prefix stays stable across steps (prompt caching depends on it).
        sections.filter { !it.isEssential }
            .sortedBy { it.priority }
            .forEach { section ->
                if (section.content.isBlank()) return@forEach
                if (section.content.length <= remaining) {
                    included += section
                    remaining -= section.content.length
                } else {
                    elided += section
                }
            }
        val out = StringBuilder(minOf(maxChars + 2_000, 64_000))
        sections.forEach { section ->
            when {
                section.content.isBlank() -> Unit
                section.isEssential || section in included -> out.append(section.content)
                section in elided -> {
                    out.appendLine("## ${section.name} — omitted for this request to stay within the task context budget")
                    out.appendLine(
                        "…[${section.content.length} chars elided" +
                            (section.retrievalHint.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "") + "]…",
                    )
                    out.appendLine()
                }
            }
        }
        return out.toString()
    }


    /**
     * Strictly isolated context builder using [AgentCommunicationManager.getIsolatedContextMessages]
     * to guarantee zero cross-project, cross-task, or unrelated-agent message leakage.
     */
    fun buildAgentStepContext(
        project: ProjectEntity,
        task: TaskEntity,
        step: TaskStepEntity,
        allSteps: List<TaskStepEntity>,
        latestCheckpoint: CheckpointEntity?,
        communicationManager: AgentCommunicationManager,
        reviewFeedback: List<AgentReviewEntity> = emptyList(),
        maxChars: Int = 16_000,
        memoryManager: com.jarves.mh.multiagent.session.HierarchicalMemoryManager? = null,
        intelligenceCoordinator: com.jarves.mh.multiagent.intelligence.DeveloperIntelligenceCoordinator? = null,
        ownerId: String = com.jarves.mh.multiagent.intelligence.DeveloperPreferenceEntity.DEFAULT_OWNER_ID,
    ): String {
        val isolatedMessages = communicationManager.getIsolatedContextMessages(
            projectId = project.projectId,
            taskId = task.taskId,
            agentId = step.assignedAgentId,
        )
        return buildStepContext(
            project = project,
            task = task,
            step = step,
            allSteps = allSteps,
            latestCheckpoint = latestCheckpoint,
            recentMessages = isolatedMessages,
            reviewFeedback = reviewFeedback,
            maxChars = maxChars,
            memoryManager = memoryManager,
            intelligenceCoordinator = intelligenceCoordinator,
            ownerId = ownerId,
        )
    }
}

/**
 * One block of task context with an explicit priority.
 *
 * Priority decides only what may be *elided* when a request exceeds its budget; it never reorders
 * the emitted text, so the stable static prefix of a request stays byte-identical across steps.
 */
internal class ContextSection(
    val name: String,
    val priority: Int,
    val content: String,
    /** How the agent can retrieve this block if it turns out to be necessary. */
    val retrievalHint: String = "",
) {
    val isEssential: Boolean get() = priority == PRIORITY_ESSENTIAL

    companion object {
        /** Task assignment, protocol and current step: never elided, never truncated. */
        const val PRIORITY_ESSENTIAL = 0
        /** Review feedback and internal messages: recent, usually decisive. */
        const val PRIORITY_RECENT = 1
        /** Project memory, plan overview, retrieved memories. */
        const val PRIORITY_MEMORY = 2
        /** Cross-project intelligence and checkpoints: useful, never load-bearing. */
        const val PRIORITY_OPTIONAL = 3
    }
}

package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.collab.AgentProfileEntity

/**
 * Formats SPV's Owner-facing planning reply into concrete work items, queue order, and team
 * responsibilities — instead of leaking internal 6-step pipeline boilerplate
 * (`วางแผนงานเสร็จแล้ว (6 ขั้นตอน): • #1 Part 1: Core Logic & Domain Models → Dev ...`).
 *
 * The underlying multi-part / 6-step execution DAG stays intact internally for agents,
 * while the Owner sees a concise, actionable breakdown of WHAT will be built and WHO owns it.
 */
object SpvPlanResponseFormatter {

    data class AgentAssignmentSummary(
        val agentId: String,
        val displayName: String,
        val responsibilities: List<String>,
    )

    data class OwnerPlanBrief(
        val workQueueItems: List<String>,
        val assignments: List<AgentAssignmentSummary>,
        val parallelExecutionEnabled: Boolean,
    ) {
        fun renderForOwner(): String = buildString {
            appendLine("รับทราบแผนงานแล้ว — จัดคิวและกระจายงานให้ทีมดังนี้:")
            appendLine()
            appendLine("คิวงานที่ต้องทำ (${workQueueItems.size} รายการ):")
            workQueueItems.forEachIndexed { idx, item ->
                appendLine("${idx + 1}. $item")
            }
            if (assignments.isNotEmpty()) {
                appendLine()
                appendLine(
                    if (parallelExecutionEnabled) {
                        "การมอบหมายทีม (ทำงานขนานพร้อมกันเพื่อความเร็วสูงสุด):"
                    } else {
                        "การมอบหมายทีม:"
                    },
                )
                assignments.forEach { a ->
                    val tasksText = a.responsibilities.joinToString(" / ")
                    appendLine("- ${a.displayName}: $tasksText")
                }
            }
        }.trim()
    }

    fun formatOwnerPlanBrief(
        objective: String,
        assignedSteps: List<PlannedStep>,
        candidates: List<AgentProfileEntity>,
        requestedSubtasks: List<String> = emptyList(),
        parallelSwarmEnabled: Boolean = false,
    ): String {
        return buildBrief(
            objective = objective,
            assignedSteps = assignedSteps,
            candidates = candidates,
            requestedSubtasks = requestedSubtasks,
            parallelSwarmEnabled = parallelSwarmEnabled,
        ).renderForOwner()
    }

    fun buildBrief(
        objective: String,
        assignedSteps: List<PlannedStep>,
        candidates: List<AgentProfileEntity>,
        requestedSubtasks: List<String> = emptyList(),
        parallelSwarmEnabled: Boolean = false,
    ): OwnerPlanBrief {
        val workQueue = extractConcreteWorkItems(objective, requestedSubtasks)
        val agentById = candidates.associateBy { it.agentId }

        val groupedByAgent = linkedMapOf<String, MutableList<String>>()
        for (step in assignedSteps) {
            val agentId = step.assignedAgentId
            val list = groupedByAgent.getOrPut(agentId) { mutableListOf() }
            val humanRole = describeStepResponsibility(step)
            if (humanRole.isNotBlank() && list.none { it.equals(humanRole, ignoreCase = true) }) {
                list += humanRole
            }
        }

        val assignments = groupedByAgent.map { (agentId, responsibilities) ->
            val profile = agentById[agentId]
            AgentAssignmentSummary(
                agentId = agentId,
                displayName = profile?.displayName?.ifBlank { agentId } ?: agentId,
                responsibilities = responsibilities,
            )
        }

        return OwnerPlanBrief(
            workQueueItems = workQueue,
            assignments = assignments,
            parallelExecutionEnabled = parallelSwarmEnabled && assignments.size >= 2,
        )
    }

    /**
     * Extracts clean, human-readable work items from the Owner's objective or requested subtasks,
     * filtering out internal prompt headers (`## Normalized Task Brief`, `### Final Agreed...`)
     * and raw 6-step boilerplate lines.
     */
    fun extractConcreteWorkItems(
        objective: String,
        requestedSubtasks: List<String> = emptyList(),
        maxItems: Int = 8,
    ): List<String> {
        if (requestedSubtasks.isNotEmpty()) {
            return requestedSubtasks
                .map { sanitizeLine(it) }
                .filter { it.isNotBlank() }
                .distinct()
                .take(maxItems)
        }

        val items = linkedSetOf<String>()
        var inRejectedSection = false
        var inConversationTranscript = false
        for (rawLine in objective.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("### Rejected", ignoreCase = true)) {
                inRejectedSection = true
                continue
            }
            if (trimmed.startsWith("### Full Conversation", ignoreCase = true)) {
                inConversationTranscript = true
                continue
            }
            if (trimmed.startsWith("###")) {
                inRejectedSection = false
                inConversationTranscript = false
                continue
            }
            if (inRejectedSection || inConversationTranscript) continue
            if (trimmed.startsWith("## Normalized Task Brief", ignoreCase = true)) continue
            if (isInternalSixStepBoilerplate(trimmed)) continue

            val cleaned = sanitizeLine(trimmed)
            if (cleaned.length >= 6) {
                items += cleaned.take(120)
                if (items.size >= maxItems) break
            }
        }

        if (items.isEmpty()) {
            val fallback = sanitizeLine(objective).take(120).ifBlank { "ดำเนินการตามคำสั่งล่าสุดให้ครบถ้วน" }
            return listOf(fallback)
        }
        return items.toList()
    }

    private fun describeStepResponsibility(step: PlannedStep): String {
        val title = step.title.trim()
        return when {
            step.requiresReview || title.contains("Review", ignoreCase = true) || title.contains("QA", ignoreCase = true) ->
                "ตรวจสอบโค้ดและคุณภาพงานก่อนปิดงาน"
            title.contains("Core Logic", ignoreCase = true) || title.contains("Domain", ignoreCase = true) ->
                "พัฒนาโลจิกหลัก โมเดลข้อมูล และระบบหลังบ้าน"
            title.contains("UI", ignoreCase = true) || title.contains("Screen", ignoreCase = true) ->
                "ปรับปรุงหน้าจอ คอมโพเนนต์ และประสบการณ์ผู้ใช้"
            title.contains("Integration", ignoreCase = true) || title.contains("APK", ignoreCase = true) ->
                "เชื่อมระบบทั้งหมด รันชุดทดสอบ และตรวจสอบการบิ้ว APK"
            else -> title
                .replace(Regex("""^Part\s+\d+:\s*""", RegexOption.IGNORE_CASE), "")
                .take(80)
                .ifBlank { "ดำเนินการงานที่ได้รับมอบหมาย" }
        }
    }

    private fun isInternalSixStepBoilerplate(line: String): Boolean {
        val lower = line.lowercase()
        return lower.startsWith("วางแผนงานเสร็จแล้ว") ||
            lower.contains("part 1: core logic") ||
            lower.contains("part 1 review & qa") ||
            lower.contains("part 2: ui components") ||
            lower.contains("part 2 review & qa") ||
            lower.contains("part 3: integration") ||
            lower.contains("part 3 review & qa")
    }

    private fun sanitizeLine(line: String): String = line
        .removePrefix("**Primary Objective:**")
        .removePrefix("Primary Objective:")
        .removePrefix("-")
        .removePrefix("•")
        .removePrefix("*")
        .replace("**", "")
        .trim()
}

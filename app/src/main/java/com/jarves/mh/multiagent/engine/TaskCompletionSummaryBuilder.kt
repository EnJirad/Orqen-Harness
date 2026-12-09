package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.persistence.VerificationEvidenceEntity
import java.io.File

data class SummaryTopicSection(
    val heading: String,
    val bullets: List<String>,
)

data class StructuredCompletionSummary(
    val taskId: String,
    val headline: String,
    val topics: List<SummaryTopicSection>,
    val modifiedFilePaths: List<String>,
    val verificationSummary: String = "",
    val completedAtMs: Long = System.currentTimeMillis(),
) {
    /**
     * Renders clean, scannable Markdown compatible with `parseCompletionSummary(...)` in UI:
     * - Top-level `#` headline
     * - Categorized `##` topic headings with `-` bullet items
     * - Explicit `## ไฟล์ที่แก้ไข/เพิ่มทั้งหมด` section listing every relative `folder/folder/file` path
     */
    fun renderMarkdown(): String = buildString {
        appendLine("# $headline")
        appendLine()
        topics.forEach { topic ->
            appendLine("## ${topic.heading}")
            if (topic.bullets.isEmpty()) {
                appendLine("- ดำเนินการเสร็จสมบูรณ์")
            } else {
                topic.bullets.forEach { bullet ->
                    appendLine("- $bullet")
                }
            }
            appendLine()
        }
        if (verificationSummary.isNotBlank()) {
            appendLine("## ผลการตรวจสอบและทดสอบ")
            appendLine("- $verificationSummary")
            appendLine()
        }
        appendLine("## ไฟล์ที่แก้ไข/เพิ่มทั้งหมด (${modifiedFilePaths.size} ไฟล์)")
        if (modifiedFilePaths.isEmpty()) {
            appendLine("- ไม่มีการเปลี่ยนแปลงไฟล์โค้ดเพิ่มเติม")
        } else {
            modifiedFilePaths.forEach { relPath ->
                appendLine("- `$relPath`")
            }
        }
    }.trim()
}

/**
 * Pure unit-testable builder that generates an automatic, structured topic-grouped completion
 * report with full `folder/folder/file` relative paths after a task finishes 100%.
 */
object TaskCompletionSummaryBuilder {

    private val INTERNAL_TRANSIENT_PREFIXES = listOf(
        ".orqen/state/",
        ".orqen/plan/history/",
    )

    private val INTERNAL_TRANSIENT_EXACT = setOf(
        ".orqen_chat.json",
        ".orqen/verification-ledger.tsv",
        ".orqen/last-build.tsv",
    )

    fun build(
        task: TaskEntity,
        steps: List<TaskStepEntity>,
        evidence: List<VerificationEvidenceEntity> = emptyList(),
        extraModifiedFiles: List<String> = emptyList(),
        workspaceRoot: File? = null,
        includeInternalStateFiles: Boolean = false,
        completedAtMs: Long = System.currentTimeMillis(),
    ): StructuredCompletionSummary {
        val completedSteps = steps
            .filter { it.status == StepStatus.COMPLETED }
            .sortedBy { it.sequenceNumber }

        val topics = buildTopicsFromSteps(completedSteps, task)

        val collectedPaths = linkedSetOf<String>()
        evidence.forEach { ev ->
            ev.changedFiles.forEach { raw ->
                normalizeRelativePath(raw, workspaceRoot, includeInternalStateFiles)?.let { collectedPaths += it }
            }
        }
        completedSteps.forEach { step ->
            step.targetFiles.forEach { raw ->
                normalizeRelativePath(raw, workspaceRoot, includeInternalStateFiles)?.let { collectedPaths += it }
            }
        }
        extraModifiedFiles.forEach { raw ->
            normalizeRelativePath(raw, workspaceRoot, includeInternalStateFiles)?.let { collectedPaths += it }
        }

        val sortedPaths = collectedPaths.toList().sorted()
        val testEvidences = evidence.filter { it.evidenceType in setOf("TEST", "CI_TEST", "CI_BUILD_TEST", "BUILD") }
        val reviewEvidences = evidence.filter { it.evidenceType == "REVIEW" }
        val verificationSummary = buildVerificationLine(completedSteps.size, steps.size, testEvidences, reviewEvidences)

        return StructuredCompletionSummary(
            taskId = task.taskId,
            headline = "สรุปผลการดำเนินงานทั้งหมด (${task.taskId})",
            topics = topics,
            modifiedFilePaths = sortedPaths,
            verificationSummary = verificationSummary,
            completedAtMs = completedAtMs,
        )
    }

    /**
     * Normalizes an absolute or relative path into clean `folder/folder/file` form.
     * Returns null for blank paths, path traversals (`..`), or transient internal state files
     * when [includeInternalStateFiles] is false.
     */
    fun normalizeRelativePath(
        rawPath: String,
        workspaceRoot: File? = null,
        includeInternalStateFiles: Boolean = false,
    ): String? {
        var cleaned = rawPath.trim().replace('\\', '/')
        if (cleaned.isBlank()) return null

        if (workspaceRoot != null) {
            val rootPrefix = runCatching { workspaceRoot.canonicalPath.replace('\\', '/') }
                .getOrDefault(workspaceRoot.absolutePath.replace('\\', '/'))
                .trimEnd('/') + "/"
            if (cleaned.startsWith(rootPrefix)) {
                cleaned = cleaned.removePrefix(rootPrefix)
            }
        }
        cleaned = cleaned.removePrefix("./").trimStart('/')
        if (cleaned.isBlank() || cleaned.contains("..")) return null
        if (!includeInternalStateFiles) {
            if (cleaned in INTERNAL_TRANSIENT_EXACT) return null
            if (INTERNAL_TRANSIENT_PREFIXES.any { cleaned.startsWith(it) }) return null
        }
        return cleaned
    }

    private fun buildTopicsFromSteps(
        completedSteps: List<TaskStepEntity>,
        task: TaskEntity,
    ): List<SummaryTopicSection> {
        if (completedSteps.isEmpty()) {
            val cleanTitle = cleanTaskHeading(task.title.ifBlank { task.description })
            return listOf(
                SummaryTopicSection(
                    heading = cleanTitle.ifBlank { "งานที่ดำเนินการเสร็จสมบูรณ์" },
                    bullets = listOf("ดำเนินการตามคำสั่งเสร็จครบถ้วนแล้ว"),
                ),
            )
        }

        // Group implementation + review steps by logical module/topic so the user sees clear topics
        val grouped = linkedMapOf<String, MutableList<String>>()
        for (step in completedSteps) {
            val topicHeading = deriveTopicHeading(step)
            val bullets = grouped.getOrPut(topicHeading) { mutableListOf() }
            val summaryText = extractCleanStepBullet(step)
            if (summaryText.isNotBlank() && bullets.none { it.equals(summaryText, ignoreCase = true) }) {
                bullets += summaryText
            }
        }
        return grouped.map { (heading, bullets) ->
            SummaryTopicSection(heading = heading, bullets = bullets.toList())
        }
    }

    private fun deriveTopicHeading(step: TaskStepEntity): String {
        val raw = step.title.trim()
        val normalized = raw
            .removePrefix("Fix review feedback:")
            .removePrefix("Re-verify:")
            .replace(Regex("""^Part\s+\d+\s*(Review\s*&\s*QA)?:\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
        return when {
            normalized.contains("Core Logic", ignoreCase = true) ||
                normalized.contains("Domain", ignoreCase = true) -> "ระบบหลักและโดเมนโมเดล (Core Logic & Models)"
            normalized.contains("UI", ignoreCase = true) ||
                normalized.contains("Screen", ignoreCase = true) -> "หน้าจอและส่วนติดต่อผู้ใช้ (UI & UX)"
            normalized.contains("Integration", ignoreCase = true) ||
                normalized.contains("APK", ignoreCase = true) ||
                normalized.contains("Build", ignoreCase = true) -> "การเชื่อมระบบ ทดสอบ และบิ้ว APK (Integration & CI)"
            normalized.isNotBlank() -> normalized.take(80)
            else -> "ขั้นตอน #${step.sequenceNumber}"
        }
    }

    private fun extractCleanStepBullet(step: TaskStepEntity): String {
        val rawSummary = step.outputSummary
            .lineSequence()
            .map { it.trim().removePrefix("-").removePrefix("•").trim() }
            .firstOrNull { line ->
                line.isNotBlank() &&
                    !line.startsWith("REVIEW_APPROVED", ignoreCase = true) &&
                    !line.startsWith("TESTS_PASSED", ignoreCase = true) &&
                    !line.startsWith("#")
            }
            .orEmpty()
        return when {
            rawSummary.isNotBlank() -> "${step.title}: ${rawSummary.take(180)}"
            step.requiresReview -> "ตรวจสอบคุณภาพและยืนยันความถูกต้องของ ${step.title} ผ่านแล้ว"
            else -> "ดำเนินการ ${step.title} เสร็จสมบูรณ์"
        }
    }

    private fun buildVerificationLine(
        completedCount: Int,
        totalCount: Int,
        testEvidences: List<VerificationEvidenceEntity>,
        reviewEvidences: List<VerificationEvidenceEntity>,
    ): String = buildString {
        append("ทำงานครบ $completedCount/$totalCount ขั้นตอน")
        val passedTests = testEvidences.count { it.exitCode == 0 }
        if (testEvidences.isNotEmpty()) {
            append(" · ทดสอบ/บิ้วผ่าน $passedTests/${testEvidences.size} รอบ")
        }
        val approvedReviews = reviewEvidences.count { it.reviewVerdict.equals("REVIEW_APPROVED", ignoreCase = true) }
        if (reviewEvidences.isNotEmpty()) {
            append(" · ตรวจสอบคุณภาพผ่าน $approvedReviews/${reviewEvidences.size} รอบ")
        }
    }

    private fun cleanTaskHeading(raw: String): String = raw
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { line ->
            line.isNotBlank() &&
                !line.startsWith("## Normalized Task Brief", ignoreCase = true) &&
                !line.startsWith("###")
        }
        ?.removePrefix("**Primary Objective:**")
        ?.trim()
        ?.take(80)
        .orEmpty()
}

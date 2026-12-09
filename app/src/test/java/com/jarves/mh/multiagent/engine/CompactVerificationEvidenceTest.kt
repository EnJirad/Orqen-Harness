package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.persistence.VerificationEvidenceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CompactVerificationEvidenceTest {

    private fun tempWorkspace(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private val head = "a".repeat(40)
    private val digest = "sha256:" + "b".repeat(64)
    private val command = "./gradlew testOnlineDebugUnitTest"
    private val row = CompactEvidenceRecord("step-1", "REVIEW_APPROVED", head, "48330643017", 0, digest)
    private val metadata = CiVerificationMetadata(
        row.runId, head, "success", "success", "$command --stacktrace --console=plain", setOf(digest),
    )

    @Test
    fun compactEvidenceRequiresTrustedMetadataAndMatchingScope() {
        assertEquals(row, CompactEvidenceParser.parseOneLine(row.formatOneLine()))
        assertTrue(CompactEvidenceParser.verify(row, row.step, head, command, metadata))
        assertFalse(CompactEvidenceParser.verify(row, "other-step", head, command, metadata))
        assertFalse(CompactEvidenceParser.verify(row, row.step, head, "$command --tests Example", metadata))
        assertFalse(CompactEvidenceParser.verify(row, row.step, head, command, metadata.copy(conclusion = "failure")))
        assertFalse(CompactEvidenceParser.verify(row, row.step, head, command, metadata.copy(unitTestConclusion = "skipped")))
        assertFalse(CompactEvidenceParser.verify(row, row.step, head, command, metadata.copy(artifactDigests = emptySet())))
        assertFalse(CompactEvidenceParser.verify(row.copy(exitCode = 1), row.step, head, command, metadata))
        assertFalse(CompactEvidenceParser.verify(row.copy(headSha = head.take(12)), row.step, head, command, metadata))
        assertFalse(CompactEvidenceParser.verify(row.copy(headSha = ""), row.step, head, command, metadata))
        assertFalse(CompactEvidenceParser.verify(row.copy(artifactSha = digest.take(20)), row.step, head, command, metadata))
        assertFalse(CompactEvidenceParser.verify(row.copy(verdict = "NOT REVIEW_APPROVED"), row.step, head, command, metadata))
    }

    @Test
    fun reportCandidatesRequireMatchingPartAndRejectExplicitFailure() {
        val ws = tempWorkspace("orqen-ci-report")
        val reports = File(ws, ".orqen/reports").apply { mkdirs() }
        val report = File(reports, "part_2_verify_round3.md")
        report.writeText("- `" + row.formatOneLine() + "`")
        assertEquals(listOf(row), CompactEvidenceParser.reportCandidates(ws, "part-2", row.step, head).toList())
        assertTrue(CompactEvidenceParser.reportCandidates(ws, "part-1", row.step, head).none())
        report.appendText("\nTest exitCode=1")
        assertTrue(CompactEvidenceParser.reportCandidates(ws, "part-2", row.step, head).none())
    }

    @Test
    fun plannerEmbedsDefaultTestCommandAndPartVerificationAcceptsPreVerifiedGreenCi() {
        val ws = tempWorkspace("orqen-plan-ci-")
        val wfDir = File(ws, ".github/workflows").apply { mkdirs() }
        File(wfDir, "android-build.yml").writeText(
            """
            jobs:
              build:
                steps:
                  - name: Unit tests
                    run: ./gradlew testOnlineDebugUnitTest --stacktrace --console=plain
            """.trimIndent(),
        )

        val resolvedCmd = MultiPartPlanManager.resolveDefaultTestCommand(ws, isAndroidProject = true)
        assertEquals("./gradlew testOnlineDebugUnitTest", resolvedCmd)

        val plan = MultiPartPlanManager.createPlan(
            projectId = "proj-1",
            taskId = "T-1",
            projectName = "Orqen-Harness",
            objective = "Fix verification loop and compact ledger",
            workspaceDir = ws,
            isAndroidProject = true,
        )
        assertTrue(MultiPartPlanManager.persistPlan(ws, plan).valid)
        val reloaded = MultiPartPlanManager.loadPlan(ws)
        assertNotNull(reloaded)
        assertEquals("./gradlew testOnlineDebugUnitTest", reloaded!!.parts.first().testCommand)

        val specMarkdown = File(ws, reloaded.parts.first().specRelativePath).readText()
        assertTrue(
            "part spec must carry canonical test command from the start",
            specMarkdown.contains("./gradlew testOnlineDebugUnitTest"),
        )

        val executing = MultiPartPlanManager.beginPartExecution(ws, reloaded, "part-1")!!
        val result = MultiPartPlanManager.recordPartVerificationAndReport(
            workspaceDir = ws,
            plan = executing,
            partId = "part-1",
            verification = PartVerificationInput(
                modifiedFiles = listOf("app/src/main/Test.kt"),
                reviewerApproved = true,
                reviewerNotes = "REVIEW_APPROVED",
                testExitCode = 0,
                testSummary = "No test command recorded",
                testCommand = "./gradlew testOnlineDebugUnitTest",
                ciRunId = "48346040548",
                headCommitSha = head,
                artifactSha = digest,
                preVerifiedCiEvidence = true,
            ),
        )
        assertTrue("pre-verified green CI evidence must pass part verification", result.passed)
        assertEquals(0, result.updatedPart.testExitCode)
        assertEquals(true, result.updatedPart.buildVerified)
        assertEquals("./gradlew testOnlineDebugUnitTest", result.updatedPart.testCommand)
        val reportText = result.reportFile.readText()
        assertTrue(reportText.contains("./gradlew testOnlineDebugUnitTest"))
        assertTrue(reportText.contains("part-1 | REVIEW_APPROVED | $head | 48346040548 | 0 | $digest"))

        // Explicit build failure must still fail closed even when preVerifiedCiEvidence is set.
        val failedBuild = MultiPartPlanManager.recordPartVerificationAndReport(
            workspaceDir = ws,
            plan = executing,
            partId = "part-1",
            verification = PartVerificationInput(
                modifiedFiles = listOf("app/src/main/Test.kt"),
                reviewerApproved = true,
                reviewerNotes = "REVIEW_APPROVED",
                testExitCode = 0,
                testSummary = "Passed",
                buildPassed = false,
                ciRunId = "48346040548",
                headCommitSha = head,
                artifactSha = digest,
                preVerifiedCiEvidence = true,
            ),
        )
        assertFalse("explicit buildPassed=false must never be bypassed", failedBuild.passed)
    }

    @Test
    fun syncUnifiedReportsWritesOneLineEvidenceAndCapsChangedFilesList() {
        val ws = tempWorkspace("orqen-sync-reports-")
        val task = TaskEntity(
            taskId = "T-sync",
            projectId = "P-sync",
            title = "Compact Reports",
            description = "Test report compaction",
        )
        val step = TaskStepEntity(
            stepId = "step-1",
            taskId = task.taskId,
            sequenceNumber = 1,
            title = "Verify",
            description = "Verify",
            assignedAgentId = "agent-01",
            status = StepStatus.COMPLETED,
        )
        val manyFiles = (1..45).map { "file_$it.xml" }
        val reviewEv = VerificationEvidenceEntity(
            taskId = task.taskId,
            stepId = step.stepId,
            evidenceType = "REVIEW",
            reviewVerdict = "REVIEW_APPROVED",
            sourceRevision = head,
            runId = row.runId,
            exitCode = 0,
            artifactPath = digest,
            changedFiles = manyFiles,
        )
        MultiPartPlanManager.syncUnifiedReports(ws, task, listOf(step), listOf(reviewEv))
        val reviewReport = File(ws, MultiPartPlanManager.REVIEW_REPORT_REL_PATH).readText()
        assertTrue(reviewReport.contains("step-1 | REVIEW_APPROVED | $head | ${row.runId} | 0 | $digest"))
        assertTrue("huge changed-file lists must be capped", reviewReport.contains("(+25 more)"))
    }
}

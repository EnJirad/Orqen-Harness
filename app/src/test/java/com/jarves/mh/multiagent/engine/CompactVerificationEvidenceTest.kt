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

    @Test
    fun oneLineRecordFormatsAndRoundTripsCleanly() {
        val record = CompactEvidenceRecord(
            step = "step-1726dce7",
            verdict = "REVIEW_APPROVED",
            headSha = "e69b92320cbd",
            runId = "48346040548",
            exitCode = 0,
            artifactSha = "sha256:56d7272d803a",
        )
        val line = record.formatOneLine()
        assertEquals(
            "step-1726dce7 | REVIEW_APPROVED | e69b92320cbd | 48346040548 | 0 | sha256:56d7272d803a",
            line,
        )
        val parsed = CompactEvidenceParser.parseOneLine(line)
        assertNotNull(parsed)
        assertEquals(record.copy(testCommand = ""), parsed)
        assertTrue(parsed!!.isGreenCiApproval)
        assertTrue(parsed.matchesHead("e69b92320cbd4a1cb35b78dfed6337cb9cf65ebb"))
        assertFalse(parsed.matchesHead("deadbeef1234567890"))
    }

    @Test
    fun extractsGreenCiEvidenceFromVerificationReportAndRejectsStaleHead() {
        val report = """
            # Part 2 — Independent Review & Verification (Round 3)
            - **Verdict:** REVIEW_APPROVED — TESTS_PASSED
            - **Verification HEAD:** `a30891e6054eefde98b6b01dd7295b15b621d480`
            - Workflow run **48330643017** (`android-build`, event=push) -> status=completed, conclusion=success
            - Command: `./gradlew testOnlineDebugUnitTest --stacktrace`
            - `unit-test-reports` digest `sha256:23a621df49e5b9518a`
        """.trimIndent()

        val matched = CompactEvidenceParser.extractGreenCiEvidence(
            text = report,
            expectedHeadSha = "a30891e6054eefde98b6b01dd7295b15b621d480",
            defaultStepId = "step-39a46c50",
        )
        assertNotNull("green CI report matching HEAD must be accepted", matched)
        assertEquals("48330643017", matched!!.runId)
        assertEquals(0, matched.exitCode)
        assertTrue(matched.artifactSha.startsWith("sha256:23a621df49e5"))
        assertTrue(matched.testCommand.contains("./gradlew testOnlineDebugUnitTest"))

        val stale = CompactEvidenceParser.extractGreenCiEvidence(
            text = report,
            expectedHeadSha = "ffffffff00000000111111112222222233333333",
        )
        assertNull("stale report from a different HEAD must fail closed", stale)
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
                testExitCode = null,
                testSummary = "No test command recorded",
                testCommand = "./gradlew testOnlineDebugUnitTest",
                ciRunId = "48346040548",
                headCommitSha = "e69b92320cbd",
                artifactSha = "sha256:56d7272d803a",
                preVerifiedCiEvidence = true,
            ),
        )
        assertTrue("pre-verified green CI evidence must pass part verification", result.passed)
        assertEquals(0, result.updatedPart.testExitCode)
        assertEquals(true, result.updatedPart.buildVerified)
        assertEquals("./gradlew testOnlineDebugUnitTest", result.updatedPart.testCommand)
        val reportText = result.reportFile.readText()
        assertTrue(reportText.contains("./gradlew testOnlineDebugUnitTest"))
        assertTrue(reportText.contains("part-1 | REVIEW_APPROVED | e69b92320cbd | 48346040548 | 0 | sha256:56d7272d803a"))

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
                headCommitSha = "e69b92320cbd",
                artifactSha = "sha256:56d7272d803a",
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
            stdout = "step-1 | REVIEW_APPROVED | e69b92320cbd | 48346040548 | 0 | sha256:56d7272d803a",
            changedFiles = manyFiles,
        )
        MultiPartPlanManager.syncUnifiedReports(ws, task, listOf(step), listOf(reviewEv))
        val reviewReport = File(ws, MultiPartPlanManager.REVIEW_REPORT_REL_PATH).readText()
        assertTrue(reviewReport.contains("step-1 | REVIEW_APPROVED | e69b92320cbd | 48346040548 | 0 | sha256:56d7272d803a"))
        assertTrue("huge changed-file lists must be capped", reviewReport.contains("(+25 more)"))
    }
}

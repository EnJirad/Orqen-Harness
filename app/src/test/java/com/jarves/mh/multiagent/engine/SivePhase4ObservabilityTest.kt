package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SIVE Phase 4.4 — observability reporting and Phase 4.3 adaptive strategy.
 *
 * The contract under test is honesty: the report may only state things that were actually
 * recorded, and adaptive hints may only be derived from measured history.
 */
class SivePhase4ObservabilityTest {

    @Test
    fun reportNeverFabricatesProgressWhenNoPlanIsKnown() {
        val report = VerificationStatusReport(taskId = "t1")
        // No milestones known -> progress is unknown, not 0%, and not 100%.
        assertNull("an unknown plan must not claim a percentage", report.milestoneProgress)
        assertFalse(report.allMilestonesSettled)
        assertTrue(report.headline().contains("Idle"))
    }

    @Test
    fun reportProgressTracksOnlyRealMilestones() {
        val report = VerificationStatusReport(
            taskId = "t1",
            stage = "testing",
            completedMilestones = listOf("compile", "unit-tests"),
            pendingMilestones = listOf("verify-apk"),
        )
        assertEquals(2f / 3f, report.milestoneProgress!!, 0.0001f)
        assertFalse("a pending milestone means the cycle is not settled", report.allMilestonesSettled)
        assertTrue(report.headline().contains("steps 2/3"))
    }

    @Test
    fun reportSettlesOnlyWhenEveryMilestoneCompleted() {
        val report = VerificationStatusReport(
            taskId = "t1",
            completedMilestones = listOf("compile", "unit-tests"),
            pendingMilestones = emptyList(),
        )
        assertTrue(report.allMilestonesSettled)
        assertEquals(1f, report.milestoneProgress!!, 0.0001f)
    }

    @Test
    fun headlineSurfacesUnverifiedArtifactAndIncompleteEvidence() {
        val report = VerificationStatusReport(
            taskId = "t1",
            stage = "packaging",
            reviewStatus = ReviewStatus.NEEDS_INFO,
            evidenceComplete = false,
            artifactStatus = StampedArtifactVerifier.Result(
                status = ArtifactStatus.VERIFIED,
                sha256 = "abc123",
                sizeBytes = 1024L,
                reason = "matches stamp",
            ),
        )
        val line = report.headline()
        assertTrue(line.contains("review: NEEDS_INFO"))
        assertTrue(line.contains("evidence: incomplete"))
        assertTrue(line.contains("artifact: VERIFIED"))
    }

    @Test
    fun headlineDoesNotClaimEvidenceCompleteByDefault() {
        val report = VerificationStatusReport(taskId = "t1", stage = "reviewing")
        assertTrue(report.headline().contains("evidence: incomplete"))
        assertFalse(report.evidenceComplete)
    }

    @Test
    fun activeOperationsCarryTheirRealState() {
        val operation = ActiveOperation(
            executionId = "exec-1",
            label = "assembleDebug",
            state = ExecutionState.RUNNING,
            startedAtMillis = 1_000L,
            lastHeartbeatMillis = 2_000L,
            stalled = false,
        )
        val report = VerificationStatusReport(taskId = "t1", activeOperations = listOf(operation))
        assertTrue(report.headline().contains("active: 1"))
        assertEquals(ExecutionState.RUNNING, report.activeOperations.single().state)
    }

    @Test
    fun adaptiveStrategyRefusesToGuessFromTooFewSamples() {
        val hint = VerificationStrategyAdvisor.recommend(
            completedCycles = 2,
            repairRoundsTotal = 2,
            previousLevel = VerificationLevel.STANDARD,
            riskRequiresFull = false,
        )
        assertNull("thin history must not change strategy", hint.suggestedLevel)
        assertFalse(hint.measured)
        assertTrue(hint.rationale.contains("need ${VerificationStrategyAdvisor.MIN_SAMPLES}"))
    }

    @Test
    fun adaptiveStrategyRaisesLevelWhenReworkIsHigh() {
        val hint = VerificationStrategyAdvisor.recommend(
            completedCycles = 10,
            repairRoundsTotal = 7,
            previousLevel = VerificationLevel.FAST,
            riskRequiresFull = false,
        )
        assertEquals(VerificationLevel.FULL, hint.suggestedLevel)
        assertTrue(hint.measured)
        assertEquals(10, hint.basedOnSamples)
    }

    @Test
    fun adaptiveStrategyMayLowerLevelWhenHistoryIsClean() {
        val hint = VerificationStrategyAdvisor.recommend(
            completedCycles = 10,
            repairRoundsTotal = 0,
            previousLevel = VerificationLevel.STANDARD,
            riskRequiresFull = false,
        )
        assertEquals(VerificationLevel.FAST, hint.suggestedLevel)
        assertTrue(hint.rationale.contains("previous: STANDARD"))
    }

    @Test
    fun adaptiveStrategyCanNeverLowerMandatoryFullVerification() {
        val hint = VerificationStrategyAdvisor.recommend(
            completedCycles = 50,
            repairRoundsTotal = 0,
            previousLevel = VerificationLevel.FAST,
            riskRequiresFull = true,
        )
        assertEquals(
            "risk must always win over adaptation",
            VerificationLevel.FULL,
            hint.suggestedLevel,
        )
    }
}

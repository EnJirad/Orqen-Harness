package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SIVE Phase 1 acceptance gates.
 *
 * These tests are executed for real by `scripts/run-sive-unit-tests.sh` (fast JVM path) and by
 * `./gradlew testDebugUnitTest` (authoritative Android gate). Every assertion below corresponds to
 * a correctness property from the directive, not to an implementation detail.
 */
class SivePhase1GateTest {

    // ---------------------------------------------------------------------------------------
    // 1.1 / 1.2 — no malformed or incomplete review may become an approval
    // ---------------------------------------------------------------------------------------

    @Test
    fun malformedStructuredBlockNeverApproves() {
        val parsed = ReviewProtocol.parse("""{"status": "APPROVED""")
        assertFalse("a truncated JSON block must not approve", parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun incompleteReviewNeverApproves() {
        val parsed = ReviewProtocol.parse("I looked at the files. They seem fine to me.")
        assertFalse(parsed.approved)
        assertTrue(parsed.blocked)
        assertTrue(parsed.reason.orEmpty().isNotBlank())
    }

    @Test
    fun truncatedStreamCarryingOnlyThePromptNeverApproves() {
        val truncated = """
            SYSTEM INSTRUCTIONS
            Review the change and reply with REVIEW_APPROVED if it is correct.
        """.trimIndent()
        assertFalse(ReviewProtocol.parse(truncated).approved)
    }

    @Test
    fun structuredErrorNeverApprovesEvenWhenProseSaysApproved() {
        val parsed = ReviewProtocol.parse("""REVIEW_APPROVED but status is bad {"status":"ERROR"}""")
        assertFalse(parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun approvalRequiresAllMandatoryConditions() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED")
        val approved = ReviewEvidenceGate.evaluate(
            parsed = parsed,
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew testDebugUnitTest", "build:exit=0"),
            requiredEvidenceCount = 2,
        )
        assertTrue(approved.approved)

        val missingOne = ReviewEvidenceGate.evaluate(
            parsed = parsed,
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew testDebugUnitTest"),
            requiredEvidenceCount = 2,
        )
        assertFalse("insufficient evidence must not approve", missingOne.approved)
    }

    @Test
    fun buildSuccessAndReviewApprovalAreSeparateOutcomes() {
        // A successful build is not a review approval: the gate has no build input at all.
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("Build succeeded."),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = null,
            expectedCommitSha = null,
            evidenceReferences = listOf("build:exit=0"),
        )
        assertFalse(decision.approved)
    }

    // ---------------------------------------------------------------------------------------
    // 1.4 — retry controller
    // ---------------------------------------------------------------------------------------

    @Test
    fun retryLimitIsEnforced() {
        val policy = RetryPolicy(maxAttempts = 3)
        val first = RetryController.decide(FailureKind.TRANSIENT, 1, policy)
        val second = RetryController.decide(FailureKind.TRANSIENT, 2, policy)
        val third = RetryController.decide(FailureKind.TRANSIENT, 3, policy)

        assertTrue(first.shouldRetry)
        assertTrue(second.shouldRetry)
        assertFalse("attempt 3 of 3 must stop", third.shouldRetry)
        assertTrue(third.escalate)
        assertTrue(third.reason.contains("Retry limit"))
    }

    @Test
    fun deterministicFailureIsNotRetried() {
        val decision = RetryController.decide(FailureKind.DETERMINISTIC, 1)
        assertFalse(decision.shouldRetry)
        assertTrue(decision.escalate)
    }

    @Test
    fun deterministicFailureIsRetriedOnlyWhenInputsChanged() {
        val decision = RetryController.decide(FailureKind.DETERMINISTIC, 1, inputChanged = true)
        assertTrue(decision.shouldRetry)
    }

    @Test
    fun cancelledOperationIsNeverRetried() {
        val decision = RetryController.decide(FailureKind.CANCELLED, 1)
        assertFalse(decision.shouldRetry)
        assertFalse("cancellation is not an escalation", decision.escalate)
    }

    @Test
    fun backoffIsExponentialAndBounded() {
        val policy = RetryPolicy(baseDelayMs = 1_000, maxDelayMs = 8_000, backoffMultiplier = 2.0)
        val noJitter: (Double) -> Double = { 0.0 }
        assertEquals(1_000L, RetryController.backoffDelayMs(1, policy, noJitter))
        assertEquals(2_000L, RetryController.backoffDelayMs(2, policy, noJitter))
        assertEquals(4_000L, RetryController.backoffDelayMs(3, policy, noJitter))
        assertEquals("must clamp to the maximum", 8_000L, RetryController.backoffDelayMs(10, policy, noJitter))
    }

    @Test
    fun backoffJitterStaysInsideBounds() {
        val policy = RetryPolicy(baseDelayMs = 10_000, maxDelayMs = 10_000, jitterFraction = 0.25)
        val minJitter: (Double) -> Double = { -it }
        val maxJitter: (Double) -> Double = { it }
        assertTrue(RetryController.backoffDelayMs(1, policy, minJitter) in 0..10_000)
        assertTrue(RetryController.backoffDelayMs(1, policy, maxJitter) in 0..10_000)
        assertTrue("jitter must not exceed the cap", RetryController.backoffDelayMs(1, policy, maxJitter) <= 10_000)
    }

    @Test
    fun timeoutIsClassifiedAsRetryableTimeout() {
        val kind = RetryController.classify("request timed out after 30s", timedOut = true)
        assertEquals(FailureKind.TIMEOUT, kind)
        assertTrue(kind.isRetryable)
    }

    @Test
    fun compileErrorIsDeterministicEvenWhenTheLogMentionsTimeout() {
        val kind = RetryController.classify(
            "e: Foo.kt:12:5 Unresolved reference: bar (previous connection timeout)",
        )
        assertEquals(FailureKind.DETERMINISTIC, kind)
        assertFalse(kind.isRetryable)
    }

    @Test
    fun duplicateRetryExecutionIsPrevented() {
        val gate = RetryGate()
        assertTrue(gate.tryClaim("ws|task|step"))
        assertFalse("a second concurrent retry must be refused", gate.tryClaim("ws|task|step"))
        gate.release("ws|task|step")
        assertTrue("after release the claim is free again", gate.tryClaim("ws|task|step"))
    }

    @Test
    fun staleRetryClaimIsReclaimed() {
        val gate = RetryGate()
        val now = 10_000_000L
        assertTrue(gate.tryClaim("k", nowMillis = now))
        assertFalse(gate.tryClaim("k", nowMillis = now + 1_000))
        assertTrue(gate.tryClaim("k", nowMillis = now + RetryGate.staleAfterMillis + 1))
    }

    // ---------------------------------------------------------------------------------------
    // 1.5 — bounded review loop
    // ---------------------------------------------------------------------------------------

    private fun rejection(vararg findings: ActionableFinding) = findings.toList()

    @Test
    fun defaultBudgetAllowsTwoRepairRoundsThenEscalates() {
        assertEquals(2, VerificationBudget().maxRepairRounds)
        val cycle = VerificationCycleBudget()

        cycle.beginReview()
        cycle.recordReview(false, rejection(ActionableFinding("Fix null check", "A.kt", 10)))
        assertTrue(cycle.beginRepair().allowed)

        cycle.beginReview()
        cycle.recordReview(false, rejection(ActionableFinding("Fix leak", "B.kt", 20)))
        assertTrue(cycle.beginRepair().allowed)

        cycle.beginReview()
        cycle.recordReview(false, rejection(ActionableFinding("Fix race", "C.kt", 30)))
        val third = cycle.beginRepair()
        assertFalse("a third repair round must be refused", third.allowed)
        assertTrue(third.reason.contains("Repair round limit"))
    }

    @Test
    fun reviewAttemptsAreBounded() {
        val cycle = VerificationCycleBudget(VerificationBudget(maxReviewAttempts = 2))
        assertTrue(cycle.beginReview().allowed)
        assertTrue(cycle.beginReview().allowed)
        val third = cycle.beginReview()
        assertFalse(third.allowed)
        assertTrue(third.reason.contains("Review attempt limit"))
    }

    @Test
    fun rejectionWithoutActionableFindingsEscalates() {
        val cycle = VerificationCycleBudget()
        cycle.beginReview()
        val decision = cycle.recordReview(false, emptyList())
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("without any actionable finding"))
    }

    @Test
    fun aStillUnresolvedFindingGetsAnotherRoundButTheRoundBudgetStillApplies() {
        val cycle = VerificationCycleBudget()
        val finding = ActionableFinding("Fix null check", "A.kt", 10)

        cycle.beginReview()
        cycle.recordReview(false, rejection(finding))
        assertTrue(cycle.beginRepair().allowed)

        // The reviewer reporting the same finding again means the first fix did not work. That is
        // a legitimate second round; the *round budget* is what bounds it, not a blacklist.
        cycle.beginReview()
        cycle.recordReview(false, rejection(finding))
        val again = cycle.beginRepair()
        assertTrue("an unresolved finding may be repaired again within the round budget", again.allowed)
        assertTrue(again.reason.contains("still unresolved"))

        cycle.beginReview()
        cycle.recordReview(false, rejection(finding))
        assertFalse("the round budget still caps the loop", cycle.beginRepair().allowed)
    }

    @Test
    fun repeatingIdenticalWorkAgainstUnchangedSourcesIsStoppedByTheRepairGuard() {
        // Round budget alone would allow another round; the repair guard is what stops blind
        // repetition, because it knows whether the sources actually changed.
        val guard = RepairLoopGuard()
        val diagnosis = FailureDiagnoser.diagnose("com.example.FooTest > bar FAILED")
        guard.recordRepair(diagnosis)
        val decision = guard.decide(diagnosis, sourceChanged = false)
        assertFalse(decision.allow)
        assertTrue(decision.escalate)
    }

    @Test
    fun taskExpansionIsBounded() {
        val cycle = VerificationCycleBudget(VerificationBudget(maxTaskExpansion = 6))
        assertTrue(cycle.checkExpansion(4).allowed)
        val tooMany = cycle.checkExpansion(3)
        assertFalse(tooMany.allowed)
        assertTrue(tooMany.reason.contains("Task expansion limit"))
    }

    @Test
    fun verificationDurationCeilingEscalates() {
        val now = 1_000_000_000L
        val cycle = VerificationCycleBudget(
            VerificationBudget(maxDurationMs = 60_000),
            startedAtMillis = now - 61_000,
        )
        val decision = cycle.canContinue(nowMillis = now)
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("ceiling"))
    }

    @Test
    fun cycleSnapshotReportsRemainingBudget() {
        val cycle = VerificationCycleBudget()
        cycle.beginReview()
        cycle.recordReview(false, rejection(ActionableFinding("Fix it", "A.kt")))
        cycle.beginRepair()
        val snapshot = cycle.snapshot()
        assertEquals(1, snapshot.repairRounds)
        assertEquals(1, snapshot.remainingRepairRounds)
        assertEquals(2, snapshot.remainingReviewAttempts)
        assertTrue(snapshot.summary().contains("repairs=1/2"))
    }

    // ---------------------------------------------------------------------------------------
    // 6 — repair loop terminates instead of spinning
    // ---------------------------------------------------------------------------------------

    @Test
    fun identicalFailureWithoutSourceChangeEscalates() {
        val guard = RepairLoopGuard()
        val diagnosis = FailureDiagnoser.diagnose(
            "com.example.FooTest > barBaz FAILED\njava.lang.AssertionError: expected 1 but was 2",
        )
        assertTrue(diagnosis.hasFailures)

        assertTrue(guard.decide(diagnosis, sourceChanged = false).allow)
        guard.recordRepair(diagnosis)
        val second = guard.decide(diagnosis, sourceChanged = false)
        assertFalse(second.allow)
        assertTrue(second.escalate)
    }

    @Test
    fun aGenuineSourceChangeReArmsTheRepairLoop() {
        val guard = RepairLoopGuard()
        val diagnosis = FailureDiagnoser.diagnose("com.example.FooTest > barBaz FAILED")
        guard.recordRepair(diagnosis)
        val afterChange = guard.decide(diagnosis, sourceChanged = true)
        assertTrue("a real change justifies another attempt", afterChange.allow)
    }

    @Test
    fun perSignatureRepairAttemptsAreCapped() {
        val guard = RepairLoopGuard(maxAttemptsPerSignature = 2)
        val diagnosis = FailureDiagnoser.diagnose("com.example.FooTest > barBaz FAILED")
        guard.recordRepair(diagnosis)
        guard.onSourceChanged()
        guard.recordRepair(diagnosis)
        guard.onSourceChanged()
        val third = guard.decide(diagnosis, sourceChanged = true)
        assertFalse(third.allow)
        assertTrue(third.escalate)
        assertEquals(2, third.attemptsForSignature)
    }

    @Test
    fun differentFailuresDoNotShareARepairBudgetEntry() {
        val guard = RepairLoopGuard()
        val first = FailureDiagnoser.diagnose("com.example.FooTest > barBaz FAILED")
        guard.recordRepair(first)
        val other = FailureDiagnoser.diagnose(
            "e: /w/Foo.kt:12:5 Unresolved reference: bar",
        )
        assertNotEquals(first.signature, other.signature)
        assertTrue(guard.decide(other, sourceChanged = false).allow)
    }

    // ---------------------------------------------------------------------------------------
    // Regression: a workspace with no git metadata must not deadlock every review
    // ---------------------------------------------------------------------------------------
    @Test
    fun aWorkspaceWithoutGitMetadataStillProducesAConcreteVerificationTarget() {
        // Observed defect: readHeadCommit() returned null for a non-git workspace, so every review
        // was rejected for "missing commit" and the repair loop spun to its limit. A content-derived
        // identity keeps the guarantee (a concrete revision) without inventing a fake commit.
        val dir = kotlin.io.path.createTempDirectory("orqen-wt").toFile()
        try {
            assertNull("a real git workspace resolves to HEAD", GitRevision.readHeadCommit(dir))
            val sha = GitRevision.resolveVerificationTarget(dir, "App.kt:10:1000")
            assertTrue("a non-git workspace must still resolve to a target", sha != null && sha.isNotBlank())
            assertEquals(
                "the same content must resolve to the same identity",
                sha,
                GitRevision.resolveVerificationTarget(dir, "App.kt:10:1000"),
            )
            assertNotEquals(
                "a content change must change the identity",
                sha,
                GitRevision.resolveVerificationTarget(dir, "App.kt:11:2000"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aMissingVerificationTargetIsNotRepairableByDeveloperRework() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = null,
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew test"),
        )
        assertFalse(decision.approved)
        assertFalse(
            "no amount of developer rework can supply a missing revision; the loop must escalate instead",
            decision.repairable,
        )
    }

    @Test
    fun aGenuineRejectionStaysRepairable() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_REJECTED: missing null check"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew test"),
        )
        assertFalse(decision.approved)
        assertTrue("a real finding is exactly what a repair round exists for", decision.repairable)
    }

    // ---------------------------------------------------------------------------------------
    // 1.5 — "approved without evidence" is bounded, and is not charged as a repair round
    // ---------------------------------------------------------------------------------------
    @Test
    fun evidenceRechecksAreBoundedAndDoNotConsumeRepairRounds() {
        val cycle = VerificationCycleBudget(VerificationBudget(maxEvidenceRechecks = 1))
        val first = cycle.beginEvidenceRecheck()
        assertTrue("the first re-check must be allowed", first.allowed)
        assertEquals("a re-check must not be charged as a developer repair round", 0, cycle.snapshot().repairRounds)
        val second = cycle.beginEvidenceRecheck()
        assertFalse("the re-check limit must be enforced", second.allowed)
        assertTrue(second.reason.contains("re-check limit"))
    }

    // ---------------------------------------------------------------------------------------
    // Timeout classification (Phase 1.3). A run killed by its own deadline never completed, so
    // it can never contribute passing evidence — even if its captured exit code is 0.
    // ---------------------------------------------------------------------------------------

    @Test
    fun aTimedOutTestRunIsNeverCountedAsPassingEvidence() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED")
        val decision = ReviewEvidenceGate.evaluate(
            parsed = parsed,
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc123",
            expectedCommitSha = "abc123",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence(
                    taskId = "t1",
                    stepId = "tests",
                    command = "./gradlew test",
                    exitCode = 0,
                    timedOut = true,
                ),
            ),
        )
        assertFalse(
            "evidence from a deadline-killed run must never approve a review",
            decision.approved,
        )
    }

    @Test
    fun aTimeoutOnTheReviewRunItselfOutranksAnyEvidence() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED")
        val decision = ReviewEvidenceGate.evaluate(
            parsed = parsed,
            executionSucceeded = true,
            timedOut = true,
            reviewedCommitSha = "abc123",
            expectedCommitSha = "abc123",
            evidenceReferences = listOf("test:./gradlew test"),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("t1", "tests", "./gradlew test", exitCode = 0),
            ),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.TIMEOUT, decision.status)
    }

    @Test
    fun aPassingUntimedTestRunIsStillCredited() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED")
        val decision = ReviewEvidenceGate.evaluate(
            parsed = parsed,
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc123",
            expectedCommitSha = "abc123",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("t1", "tests", "./gradlew test", exitCode = 0, timedOut = false),
            ),
        )
        assertTrue("a real passing run must still approve", decision.approved)
    }
}

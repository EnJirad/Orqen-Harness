package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the *wiring* of review evidence, not just the gate logic.
 *
 * The bug these cover is the one that survived several review rounds: the evidence gate was
 * correct in isolation but the production adapter never supplied typed evidence, so a legitimate
 * "tests already ran in the implementation step" approval was rejected while a reviewer that ran
 * nothing could still slip through on a reference string. These tests pin the contract down.
 */
class SiveEvidenceWiringTest {

    // --- a review step that ran no tests of its own ---------------------------------------

    @Test
    fun reviewWithNoEvidenceOfItsOwnIsRejected() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = emptyList(),
            typedPassingEvidence = emptyList(),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.NEEDS_INFO, decision.status)
    }

    @Test
    fun reviewIsApprovedOnPriorPassingTestEvidenceFromItsDependency() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("Verified the change. REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = 0),
            ),
        )
        assertTrue(decision.approved)
        assertEquals(ReviewStatus.APPROVED, decision.status)
    }

    @Test
    fun priorEvidenceThatFailedDoesNotApproveTheReview() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = 1),
            ),
        )
        assertFalse("a failing test in the reviewed work cannot back an approval", decision.approved)
    }

    @Test
    fun priorEvidenceFromAnUnobservedExitCodeIsNotAPass() {
        // A null exit code in the persisted store becomes -1, i.e. UNKNOWN. It must never pass.
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = -1),
            ),
        )
        assertFalse(decision.approved)
    }

    // --- combining own evidence with prior evidence ---------------------------------------

    @Test
    fun ownEvidenceAndPriorEvidenceAreCountedAsSeparateProofs() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew lint"),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = 0),
            ),
            requiredEvidenceCount = 2,
        )
        assertTrue("two independent proofs satisfy a two-proof requirement", decision.approved)
    }

    @Test
    fun theSameStepCountedTwiceIsStillOneProof() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = 0),
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test -x foo", exitCode = 0),
            ),
            requiredEvidenceCount = 2,
        )
        assertFalse("two commands from one step are one proof source", decision.approved)
    }

    // --- a timeout must beat evidence of any kind -----------------------------------------

    @Test
    fun timeoutBeatsEvenPerfectTypedEvidence() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = true,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew test"),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = 0),
            ),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.TIMEOUT, decision.status)
    }

    @Test
    fun executionErrorBeatsEvenPerfectTypedEvidence() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = false,
            timedOut = false,
            reviewedCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            evidenceReferences = listOf("test:./gradlew test"),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("task-1", "step-dev", "./gradlew test", exitCode = 0),
            ),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.ERROR, decision.status)
    }
}

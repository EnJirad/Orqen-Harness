package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SIVE Phase 1 regression tests: no timeout, error, malformed or evidence-free review may ever
 * become an approval.
 *
 * Executed for real by `scripts/run-sive-unit-tests.sh` (fast JVM path) and by
 * `./gradlew testDebugUnitTest` (authoritative Android gate). Do not report these as passing unless
 * the runner actually executed them and exited 0.
 */
class ReviewProtocolTest {

    @Test
    fun standaloneVerdictLineIsAnApproval() {
        val parsed = ReviewProtocol.parse("Checked App.kt and Main.kt.\n\nREVIEW_APPROVED\n")
        assertTrue(parsed.approved)
        assertFalse(parsed.blocked)
    }

    @Test
    fun verdictWithTrailingNoteIsAnApproval() {
        assertTrue(ReviewProtocol.parse("REVIEW_APPROVED: looks correct").approved)
    }

    @Test
    fun instructionEchoIsNotAnApproval() {
        val echo = """
            ## REQUIRED OUTPUT FORMAT
            Finish your answer with REVIEW_APPROVED if the work is correct.
            (Model output begins)
            I could not read the files.
        """.trimIndent()
        val parsed = ReviewProtocol.parse(echo)
        assertFalse("an echoed instruction must never approve", parsed.approved)
    }

    @Test
    fun proseMentionIsNotAnApproval() {
        val parsed = ReviewProtocol.parse("The reviewer said REVIEW_APPROVED would be needed.")
        assertFalse(parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun fencedCodeIsIgnored() {
        val parsed = ReviewProtocol.parse("Example output:\n```\nREVIEW_APPROVED\n```\nDone.")
        assertFalse(parsed.approved)
    }

    @Test
    fun rejectionWinsOverApproval() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED\nREVIEW_REJECTED: missing null check")
        assertFalse(parsed.approved)
        assertTrue(parsed.reason.orEmpty().contains("missing null check"))
    }

    @Test
    fun emptyOutputIsBlocked() {
        val parsed = ReviewProtocol.parse("   ")
        assertFalse(parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun structuredStatusApproves() {
        val parsed = ReviewProtocol.parse("""{"status":"APPROVED","findings":[]}""")
        assertTrue(parsed.approved)
        assertTrue(parsed.structured)
    }

    @Test
    fun structuredTimeoutNeverApproves() {
        val parsed = ReviewProtocol.parse("""{"status":"TIMEOUT"}""")
        assertFalse(parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun timeoutGateRejectsEvenWithApprovalText() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = true,
            reviewedCommitSha = null,
            expectedCommitSha = null,
            evidenceReferences = listOf("test:gradlew testDebugUnitTest"),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.TIMEOUT, decision.status)
    }

    @Test
    fun failedExecutionGateRejects() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = false,
            timedOut = false,
            reviewedCommitSha = null,
            expectedCommitSha = null,
            evidenceReferences = listOf("test:x"),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.ERROR, decision.status)
    }

    @Test
    fun missingEvidenceBlocksApproval() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = null,
            expectedCommitSha = null,
            evidenceReferences = emptyList(),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.NEEDS_INFO, decision.status)
    }

    @Test
    fun wrongCommitBlocksApproval() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "bbbb2222",
            evidenceReferences = listOf("test:x"),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.NEEDS_INFO, decision.status)
    }

    @Test
    fun validApprovalPasses() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "aaaa1111",
            evidenceReferences = listOf("test:gradlew testDebugUnitTest"),
        )
        assertTrue(decision.approved)
        assertEquals(ReviewStatus.APPROVED, decision.status)
    }
}

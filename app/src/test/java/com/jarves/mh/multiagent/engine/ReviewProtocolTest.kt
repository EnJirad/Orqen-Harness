package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun proseAndInlineCodeRejectionMentionsDoNotOverrideStandaloneApproval() {
        val summary = """
            Verified commit 071bf0c on GitHub Actions CI run 46996080004 (success):
            - Failed parallel review calls now route to recovery instead of creating false `CHANGES_REQUESTED` rework loops.
            - `persistStepVerificationEvidence` no longer records fake `REVIEW_REJECTED` entries on HTTP 402.
            `CHANGES_REQUESTED` rework loops are eliminated by guarding `out.success &&`.

            REVIEW_APPROVED
        """.trimIndent()
        val parsed = ReviewProtocol.parse(summary)
        assertTrue("prose/inline-code mentions of rejection tokens must not falsify approval", parsed.approved)
        assertFalse(parsed.blocked)
    }

    @Test
    fun explicitVerdictPositionRejectionsStillRejectAcrossFormats() {
        val labeled = ReviewProtocol.parse("- **Verdict**: `REVIEW_REJECTED`\nREVIEW_APPROVED")
        assertFalse("labeled verdict rejection must still win", labeled.approved)
        assertFalse(labeled.blocked)

        val inlineSentence = ReviewProtocol.parse("Checked Foo.kt. REVIEW_REJECTED: missing null check in MainViewModel.kt. Please guard state.")
        assertFalse(inlineSentence.approved)
        assertEquals("missing null check in MainViewModel.kt. Please guard state.", inlineSentence.reason)

        val multiline = ReviewProtocol.parse("CHANGES_REQUESTED:\n- Add regression test for null payload")
        assertFalse(multiline.approved)
        assertEquals("- Add regression test for null payload", multiline.reason)

        val severityTagged = ReviewProtocol.parse("CHANGES_REQUESTED (HIGH): broken import in Bar.kt")
        assertFalse(severityTagged.approved)
        assertTrue(severityTagged.reason.orEmpty().contains("broken import"))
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

    // --- Real reviewer phrasing: the verdict must start a sentence, not merely appear in prose ---

    @Test
    fun verdictAfterASummarySentenceIsAnApproval() {
        val parsed = ReviewProtocol.parse("Verified Calculator.kt logic and tests. REVIEW_APPROVED TESTS_PASSED")
        assertTrue("a sentence-initial verdict is a real approval", parsed.approved)
        assertFalse(parsed.blocked)
    }

    @Test
    fun verdictOnItsOwnLineWithExtraTokenIsAnApproval() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED\nTESTS_PASSED")
        assertTrue(parsed.approved)
    }

    @Test
    fun verdictComposedAfterStatusTokensIsAnApproval() {
        val outputs = listOf(
            "TESTS_PASSED — REVIEW_APPROVED",
            "BUILD_OK: REVIEW_APPROVED",
            "PASS REVIEW_APPROVED",
            "TESTS_PASSED — BUILD_OK — REVIEW_APPROVED",
        )
        for (output in outputs) {
            val parsed = ReviewProtocol.parse(output)
            assertTrue("a composed closing line is still the verdict:\n$output", parsed.approved)
            assertFalse("a composed closing line must not stay blocked:\n$output", parsed.blocked)
            assertNull("a clean approval carries no rejection reason:\n$output", parsed.reason)
        }
    }

    @Test
    fun failingStatusTokenBeforeTheVerdictIsNotAnApproval() {
        val parsed = ReviewProtocol.parse("TESTS_FAILED — REVIEW_APPROVED")
        assertFalse("a self-contradicting status line must not approve", parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun proseMentionAfterStatusTokensIsNotAnApproval() {
        val parsed = ReviewProtocol.parse(
            "TESTS_PASSED but the reviewer said REVIEW_APPROVED would be needed.",
        )
        assertFalse("a prose mention after a status token is not a standalone verdict", parsed.approved)
    }

    @Test
    fun verdictInsideASentenceIsStillNotAnApproval() {
        val parsed = ReviewProtocol.parse("The reviewer said REVIEW_APPROVED would be needed later.")
        assertFalse(parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun sentenceInitialVerdictFollowedByAConditionalIsNotAnApproval() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED is not needed because the tests fail.")
        assertFalse("a conditional tail must not approve", parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun tokenPrefixDoesNotCountAsTheVerdict() {
        val parsed = ReviewProtocol.parse("REVIEW_APPROVED_PENDING")
        assertFalse("REVIEW_APPROVED_PENDING is not the verdict token", parsed.approved)
        assertTrue(parsed.blocked)
    }

    @Test
    fun verdictInTheEchoedPromptIsStillNotAnApproval() {
        val echo = """
            ## REQUIRED OUTPUT FORMAT
            Finish your answer with REVIEW_APPROVED if the work is correct.
            (Model output begins)
            REVIEW_APPROVED
        """.trimIndent()
        assertFalse("the echoed prompt section is stripped before scanning", ReviewProtocol.parse(echo).approved)
    }

    @Test
    fun labelledVerdictLineIsAnApproval() {
        val outputs = listOf(
            "Checked the formatter and the suite.\n\n**Verdict**: `REVIEW_APPROVED`\n",
            "Verdict: REVIEW_APPROVED\n",
            "Final verdict: REVIEW_APPROVED\n",
            "Review status — REVIEW_APPROVED\n",
            "## Verdict\nStatus: **REVIEW_APPROVED**\n",
        )
        for (output in outputs) {
            val parsed = ReviewProtocol.parse(output)
            assertTrue("a labelled verdict is the verdict:\n$output", parsed.approved)
            assertFalse("a labelled verdict must not stay blocked:\n$output", parsed.blocked)
            assertNull("a clean approval carries no rejection reason:\n$output", parsed.reason)
        }
    }

    @Test
    fun verdictInAMarkdownTableCellIsAnApproval() {
        val output = """
            | Check | Result |
            | --- | --- |
            | Build | PASS |
            | Verdict | `REVIEW_APPROVED` |
        """.trimIndent()
        val parsed = ReviewProtocol.parse(output)
        assertTrue("a table cell is a verdict position", parsed.approved)
        assertNull(parsed.reason)
    }

    @Test
    fun verdictWithADecoratedClosingLineIsAnApproval() {
        assertTrue(ReviewProtocol.parse("Verdict: REVIEW_APPROVED — 13/13 tests green").approved)
        assertTrue(ReviewProtocol.parse("REVIEW_APPROVED (Part 1 scope)").approved)
    }

    @Test
    fun conditionalOrNegatedTailStillBlocks() {
        assertFalse(
            "a parenthetical condition is not an approval",
            ReviewProtocol.parse("Verdict: REVIEW_APPROVED (pending CI)").approved,
        )
        assertFalse(
            "a negated annotation is not an approval",
            ReviewProtocol.parse("Status — REVIEW_APPROVED (not verified on device)").approved,
        )
    }

    @Test
    fun labelledRejectionStillBeatsLabelledApproval() {
        val parsed = ReviewProtocol.parse(
            """
            Verdict: REVIEW_APPROVED
            Verdict: REVIEW_REJECTED: the copy engine drops the fence language tag
            """.trimIndent(),
        )
        assertFalse("an explicit rejection wins over a labelled approval", parsed.approved)
        assertFalse(parsed.blocked)
        assertEquals("the copy engine drops the fence language tag", parsed.reason)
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
    // --- Typed evidence: prose cannot fabricate a passing test ---

    @Test
    fun typedPassingEvidenceSatisfiesTheGate() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "aaaa1111",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("t1", "s-dev", "gradlew test", exitCode = 0),
            ),
        )
        assertTrue("a real passing test record is valid evidence", decision.approved)
    }

    @Test
    fun typedFailingEvidenceIsNotEvidence() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "aaaa1111",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("t1", "s-dev", "gradlew test", exitCode = 1),
            ),
        )
        assertFalse("a non-zero exit code is never evidence of a pass", decision.approved)
        assertEquals(ReviewStatus.NEEDS_INFO, decision.status)
    }

    @Test
    fun typedTimedOutEvidenceIsNotEvidence() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "aaaa1111",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("t1", "s-dev", "gradlew test", exitCode = 0, timedOut = true),
            ),
        )
        assertFalse("an evidence record that timed out is not a pass", decision.approved)
    }

    @Test
    fun duplicateReferenceStringsCountOnce() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "aaaa1111",
            evidenceReferences = listOf("test:x", "test:x"),
            requiredEvidenceCount = 2,
        )
        assertFalse("the same reference listed twice is still one proof", decision.approved)
    }

    @Test
    fun missingCommitIdentityFailsClosed() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = false,
            reviewedCommitSha = null,
            expectedCommitSha = "aaaa1111",
            evidenceReferences = listOf("test:x"),
        )
        assertFalse("an approval that cannot be tied to a revision is not evidence", decision.approved)
        assertEquals(ReviewStatus.NEEDS_INFO, decision.status)
    }

    @Test
    fun timeoutStillWinsOverTypedEvidence() {
        val decision = ReviewEvidenceGate.evaluate(
            parsed = ReviewProtocol.parse("REVIEW_APPROVED"),
            executionSucceeded = true,
            timedOut = true,
            reviewedCommitSha = "aaaa1111",
            expectedCommitSha = "aaaa1111",
            evidenceReferences = emptyList(),
            typedPassingEvidence = listOf(
                ReviewTestEvidence("t1", "s-dev", "gradlew test", exitCode = 0),
            ),
        )
        assertFalse(decision.approved)
        assertEquals(ReviewStatus.TIMEOUT, decision.status)
    }

    @Test
    fun compactOneLinePipeVerdictRowsApproveAndFailClosedOnFailures() {
        val canonical = "step-1726dce7 | REVIEW_APPROVED | e69b9232 | 48346040548 | 0 | sha256:56d7272d803a2940"
        assertTrue("canonical 1-line pipe verdict must approve", ReviewProtocol.parse(canonical).approved)

        val round6Backticked = "`e69b9232…|step-1726dce7 round6 independent review: run 48346040548 exit=0 tests=1051/0F/0E utr=sha256:56d7272d...f193 apk=sha256:690148c7...e5b6|PASSED|0|REVIEW_APPROVED|TESTS_PASSED`"
        assertTrue("round6 pipe-delimited ledger line must approve", ReviewProtocol.parse(round6Backticked).approved)

        val nonZeroExit = "step-1726dce7 | REVIEW_APPROVED | e69b9232 | 48346040548 | 1 | sha256:56d7272d803a2940"
        assertFalse("non-zero exit code in 1-line row must fail closed", ReviewProtocol.parse(nonZeroExit).approved)

        val failedStatus = "step-1726dce7 | FAILED | e69b9232 | 48346040548 | 0 | REVIEW_APPROVED"
        assertFalse("FAILED cell in pipe row must fail closed", ReviewProtocol.parse(failedStatus).approved)

        val pipeRejection = "step-1726dce7 | REVIEW_REJECTED | e69b9232 | 48346040548 | 1 | sha256:56d7272d\nREVIEW_APPROVED"
        assertFalse("pipe-delimited REVIEW_REJECTED must beat approval", ReviewProtocol.parse(pipeRejection).approved)

        val pipeProse = "notes | the reviewer said REVIEW_APPROVED would be needed | end"
        assertFalse("prose mention inside pipe row must not approve", ReviewProtocol.parse(pipeProse).approved)
    }
}

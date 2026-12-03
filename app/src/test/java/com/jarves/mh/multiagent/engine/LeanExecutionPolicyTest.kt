package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the execution-shape policy.
 *
 * These are the guarantees that stop ORQEN from paying for a team to do one person's job:
 * a small request stays one Part, parallel fan-out requires a genuinely complex task, and
 * verification is never dropped for anything that is not trivial.
 */
class LeanExecutionPolicyTest {

    @Test
    fun `focused bug fix is simple`() {
        assertEquals(
            LeanTaskTier.SIMPLE,
            LeanExecutionPolicy.classify("Fix the null pointer crash when the user taps Save"),
        )
        assertEquals(
            LeanTaskTier.SIMPLE,
            LeanExecutionPolicy.classify("Fix typo in README"),
        )
    }

    @Test
    fun `multi-subsystem request is complex`() {
        val tier = LeanExecutionPolicy.classify(
            "Build a full Android e-commerce app with authentication, database, cart, checkout UI, and unit tests",
        )
        assertTrue("expected COMPLEX or above, got $tier", tier.ordinal >= LeanTaskTier.COMPLEX.ordinal)
    }

    @Test
    fun `explicit subtasks drive the tier`() {
        assertEquals(LeanTaskTier.STANDARD, LeanExecutionPolicy.classify("Do the work", listOf("a", "b")))
        assertEquals(LeanTaskTier.COMPLEX, LeanExecutionPolicy.classify("Do the work", listOf("a", "b", "c")))
        assertEquals(
            LeanTaskTier.EXCEPTIONAL,
            LeanExecutionPolicy.classify("Do the work", listOf("a", "b", "c", "d")),
        )
    }

    @Test
    fun `parallel swarm does not fan out a simple task`() {
        assertFalse(
            "a one-line fix must not be split across three agents just because the switch is on",
            LeanExecutionPolicy.shouldFanOut(
                requestedParallel = true,
                enabledCoderCount = 3,
                tier = LeanTaskTier.SIMPLE,
            ),
        )
        assertFalse(
            LeanExecutionPolicy.shouldFanOut(true, 3, LeanTaskTier.STANDARD),
        )
        assertTrue(LeanExecutionPolicy.shouldFanOut(true, 3, LeanTaskTier.COMPLEX))
        assertTrue(LeanExecutionPolicy.shouldFanOut(true, 4, LeanTaskTier.EXCEPTIONAL))
    }

    @Test
    fun `fan out still requires the owner switch and two coders`() {
        assertFalse(LeanExecutionPolicy.shouldFanOut(false, 4, LeanTaskTier.EXCEPTIONAL))
        assertFalse(LeanExecutionPolicy.shouldFanOut(true, 1, LeanTaskTier.EXCEPTIONAL))
    }

    @Test
    fun `shape caps parts by tier and by available agents`() {
        val simple = LeanExecutionPolicy.shape(
            objective = "Fix typo in README",
            requestedParallel = true,
            enabledCoderCount = 4,
        )
        assertEquals(LeanTaskTier.SIMPLE, simple.tier)
        assertEquals(1, simple.maxParts)
        assertFalse(simple.allowParallelFanOut)

        val complex = LeanExecutionPolicy.shape(
            objective = "Build backend API with database, authentication, sync, dashboard and unit tests",
            requestedParallel = true,
            enabledCoderCount = 4,
        )
        assertTrue(complex.maxParts in 2..4)
        assertTrue(complex.allowParallelFanOut)

        val twoAgents = LeanExecutionPolicy.shape(
            objective = "Build backend API with database, authentication, sync, dashboard and unit tests",
            requestedParallel = true,
            enabledCoderCount = 2,
        )
        assertEquals(2, twoAgents.maxParts)
    }

    @Test
    fun `independent review is only dropped for simple tasks`() {
        assertFalse(LeanExecutionPolicy.requiresIndependentReview(LeanTaskTier.SIMPLE))
        assertTrue(LeanExecutionPolicy.requiresIndependentReview(LeanTaskTier.STANDARD))
        assertTrue(LeanExecutionPolicy.requiresIndependentReview(LeanTaskTier.COMPLEX))
        assertTrue(LeanExecutionPolicy.requiresIndependentReview(LeanTaskTier.EXCEPTIONAL))
    }

    @Test
    fun `economic targets grow with tier and stay inside the documented ranges`() {
        val config = LeanExecutionConfig()
        assertEquals(4_000, config.inputTokenRange(LeanTaskTier.SIMPLE).last)
        assertEquals(10_000, config.inputTokenRange(LeanTaskTier.STANDARD).last)
        assertEquals(20_000, config.inputTokenRange(LeanTaskTier.COMPLEX).last)
        assertEquals(40_000, config.inputTokenRange(LeanTaskTier.EXCEPTIONAL).last)

        val shapeSimple = LeanExecutionPolicy.shape("Fix typo in README")
        val shapeComplex = LeanExecutionPolicy.shape(
            "Build backend API with database, authentication, sync, dashboard and unit tests",
        )
        assertTrue(shapeSimple.inputTokenTarget < shapeComplex.inputTokenTarget)
        assertTrue(shapeSimple.inputTokenTarget in 2_000..4_000)
        assertTrue(shapeComplex.inputTokenTarget in 10_000..20_000)
    }

    @Test
    fun `escalation is monotonic and bounded`() {
        var tier = LeanTaskTier.SIMPLE
        tier = LeanExecutionPolicy.escalate(tier, LeanExecutionPolicy.EscalationReason.FAILED_VERIFICATION)
        assertEquals(LeanTaskTier.STANDARD, tier)
        tier = LeanExecutionPolicy.escalate(tier, LeanExecutionPolicy.EscalationReason.REPEATED_ERROR)
        assertEquals(LeanTaskTier.EXCEPTIONAL, tier)
        tier = LeanExecutionPolicy.escalate(tier, LeanExecutionPolicy.EscalationReason.REPEATED_ERROR)
        assertEquals("escalation must never exceed EXCEPTIONAL", LeanTaskTier.EXCEPTIONAL, tier)
        assertEquals(
            LeanTaskTier.STANDARD,
            LeanExecutionPolicy.escalate(LeanTaskTier.STANDARD, LeanExecutionPolicy.EscalationReason.NONE),
        )
    }

    @Test
    fun `escalation reason is derived from observed facts only`() {
        assertEquals(
            LeanExecutionPolicy.EscalationReason.NONE,
            LeanExecutionPolicy.escalationReason(failedToolCalls = 0, failingTestRuns = 0, turnsWithoutNewInformation = 0),
        )
        assertEquals(
            LeanExecutionPolicy.EscalationReason.FAILED_VERIFICATION,
            LeanExecutionPolicy.escalationReason(0, 1, 0),
        )
        assertEquals(
            LeanExecutionPolicy.EscalationReason.REPEATED_ERROR,
            LeanExecutionPolicy.escalationReason(0, 2, 0),
        )
        assertEquals(
            LeanExecutionPolicy.EscalationReason.MISSING_INFORMATION,
            LeanExecutionPolicy.escalationReason(5, 0, 0),
        )
    }
}

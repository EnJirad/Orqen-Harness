package com.jarves.mh.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the economic context budget.
 *
 * A model's context window is a capability, not a spending target. These tests prove that the
 * budget is derived from the task, that it never exceeds (or replaces) the model limit, that
 * escalation is bounded, and that a smaller model can never be handed a larger budget than it
 * physically accepts.
 */
class EconomicBudgetTest {

    private fun policy(config: ContextBudgetConfig = ContextBudgetConfig()) = AdaptiveContextBudget(config)

    @Test
    fun `economic target scales with measured complexity`() {
        val p = policy()
        assertEquals(4_000, p.economicTargetFor(0.10))
        assertEquals(10_000, p.economicTargetFor(0.40))
        assertEquals(20_000, p.economicTargetFor(0.60))
        assertEquals(40_000, p.economicTargetFor(0.90))
    }

    @Test
    fun `simple task is capped below the window even on a huge model`() {
        val budget = policy().forRequest(
            modelId = "gemini-2.5-pro",
            systemInstruction = "system",
            tools = emptyList(),
            complexity = TaskComplexityInput(stepDescriptionChars = 400),
            economicTargetTokens = 4_000,
        )
        assertNotNull(budget.economicTargetTokens)
        assertTrue(
            "a simple task must not use a million-token window just because it exists",
            budget.messageBudgetTokens < 20_000,
        )
        assertTrue(budget.messageBudgetTokens < budget.contextWindowTokens)
    }

    @Test
    fun `economic target never overrides a small model window`() {
        val budget = policy().forRequest(
            modelId = "gpt-3.5",
            systemInstruction = "system",
            tools = emptyList(),
            complexity = TaskComplexityInput(stepDescriptionChars = 24_000),
            economicTargetTokens = 40_000,
        )
        assertTrue(
            "the economic target must never exceed what the model can accept",
            budget.messageBudgetTokens <= budget.contextWindowTokens,
        )
        assertTrue(budget.messageBudgetTokens > 0)
    }

    @Test
    fun `economic budget can be disabled without changing the window calculation`() {
        val windowed = policy(ContextBudgetConfig(economicBudgetEnabled = false)).forRequest(
            modelId = "gpt-4o",
            systemInstruction = "",
            tools = emptyList(),
            economicTargetTokens = 2_000,
        )
        assertNull(windowed.economicTargetTokens)
        val enabled = policy().forRequest(
            modelId = "gpt-4o",
            systemInstruction = "",
            tools = emptyList(),
            economicTargetTokens = 2_000,
        )
        assertTrue(enabled.messageBudgetTokens <= windowed.messageBudgetTokens)
    }

    @Test
    fun `escalation expands the target but stays bounded`() {
        val p = policy(ContextBudgetConfig(economicEscalationFactor = 0.5, economicMaxEscalations = 2))
        assertEquals(4_000, p.escalatedTarget(4_000, 0))
        assertEquals(6_000, p.escalatedTarget(4_000, 1))
        assertEquals(9_000, p.escalatedTarget(4_000, 2))
        assertEquals("beyond the configured maximum nothing changes", 9_000, p.escalatedTarget(4_000, 10))
    }

    @Test
    fun `session budget escalates only after observed failure and is capped`() {
        val manager = AgentContextManager(budgetPolicy = policy(ContextBudgetConfig(economicMaxEscalations = 2)))
        val session = manager.session(
            identity = ContextIdentity(agentId = "agent-02", conversationId = "conv-1", taskId = "T1"),
            mode = ContextMode.TASK,
            modelId = "gpt-4o",
            providerId = "p",
            systemInstruction = "sys",
            complexity = TaskComplexityInput(stepDescriptionChars = 200),
        )
        val initial = session.budget().economicTargetTokens
        assertNotNull(initial)

        assertTrue("a clean turn must not expand the budget", !session.escalateContext(0, 0, 0))
        assertTrue("a failed verification justifies expansion", session.escalateContext(0, 1, 0))
        val escalated = session.budget().economicTargetTokens!!
        assertTrue("escalation must actually grow the target", escalated > initial!!)

        repeat(5) { session.escalateContext(0, 3, 0) }
        val capped = session.budget().economicTargetTokens!!
        assertEquals("escalation is bounded by the configured maximum", 2, session.budget().escalations)
        assertTrue(capped < 100_000)
    }

    @Test
    fun `a new step resets escalation but a retry keeps it`() {
        val manager = AgentContextManager(budgetPolicy = policy(ContextBudgetConfig(economicMaxEscalations = 2)))
        val session = manager.session(
            identity = ContextIdentity(agentId = "agent-02", conversationId = "conv-2", taskId = "T2"),
            mode = ContextMode.TASK,
            modelId = "gpt-4o",
            providerId = "p",
            systemInstruction = "sys",
            complexity = TaskComplexityInput(stepDescriptionChars = 200),
        )
        session.enterStep("step-1")
        session.escalateContext(0, 1, 0)
        val afterEscalation = session.budget().economicTargetTokens!!

        // Retrying the same step keeps the expansion: the context was already proven too small.
        session.enterStep("step-1")
        assertEquals(afterEscalation, session.budget().economicTargetTokens)

        // A different step starts from its own tier again.
        session.enterStep("step-2")
        assertTrue(session.budget().economicTargetTokens!! < afterEscalation)
    }
}

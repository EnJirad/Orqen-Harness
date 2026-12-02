package com.jarves.mh.runtime

import com.jarves.mh.provider.core.ApiProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Capability must not depend on which provider an agent happens to be bound to.
 *
 * Before [CoreAgentPolicy] the turn budget was hard-coded in four places and had drifted: the Claude
 * CLI got 25 turns, an API team agent got 18, and the loop's own default was 10. The same agent with
 * the same role silently gave up earlier on one transport than on another.
 */
class CoreAgentPolicyTest {

    @Test
    fun `every provider path resolves to the same turn budget`() {
        val fromApiLane = CoreAgentPolicy.turns(CoreAgentPolicy.MAX_TURNS)
        val fromDefault = CoreAgentPolicy.turns()
        val fromCli = CoreAgentPolicy.MAX_TURNS
        assertEquals(fromApiLane, fromCli)
        assertEquals(fromDefault, fromCli)
        assertTrue("a step must allow real multi-step work", CoreAgentPolicy.MAX_TURNS >= 20)
    }

    @Test
    fun `a caller cannot request an unbounded loop`() {
        assertEquals(CoreAgentPolicy.MAX_TURNS_HARD_CAP, CoreAgentPolicy.turns(1_000))
        assertEquals(1, CoreAgentPolicy.turns(0))
        assertEquals(1, CoreAgentPolicy.turns(-5))
    }

    @Test
    fun `a single stalled request is bounded but the step is not`() {
        // The per-request ceiling must be smaller than the step ceiling, otherwise one slow response
        // could consume the whole step and the distinction would be meaningless.
        assertTrue(CoreAgentPolicy.PER_TURN_TIMEOUT_MS < CoreAgentPolicy.STEP_BUDGET_MS)
        assertTrue(
            "the step budget must allow many turns of the per-turn budget",
            CoreAgentPolicy.STEP_BUDGET_MS / CoreAgentPolicy.PER_TURN_TIMEOUT_MS >= 3,
        )
    }

    @Test
    fun `native tools are offered wherever the protocol supports them`() {
        assertTrue(CoreAgentPolicy.supportsNativeTools(ApiProtocol.OPENAI_CHAT))
        assertTrue(CoreAgentPolicy.supportsNativeTools(ApiProtocol.ANTHROPIC_MESSAGES))
        assertTrue(CoreAgentPolicy.supportsNativeTools(ApiProtocol.GEMINI_DEV_API))
        // OAuth CLI routing executes tools itself; it must not be sent schemas it ignores.
        assertFalse(CoreAgentPolicy.supportsNativeTools(ApiProtocol.ANTIGRAVITY_OAUTH))
    }

    @Test
    fun `session identity is per agent and per project, not per provider`() {
        val a = CoreAgentPolicy.sessionIdFor("agent-1", "shop-app")
        val b = CoreAgentPolicy.sessionIdFor("agent-2", "shop-app")
        val c = CoreAgentPolicy.sessionIdFor("agent-1", "blog-app")

        assertNotEquals("two agents must not share a remote session", a, b)
        assertNotEquals("two projects must not share a remote session", a, c)
        assertEquals("the same agent in the same project keeps its session", a, CoreAgentPolicy.sessionIdFor("agent-1", "shop-app"))
        assertTrue(a.startsWith("orqen-"))
    }

    @Test
    fun `session identity stays header safe`() {
        val id = CoreAgentPolicy.sessionIdFor("agent slot/1 ", "my project:beta")
        assertFalse(id.contains(" "))
        assertFalse(id.contains("/"))
        assertFalse(id.contains(":"))
        assertTrue(id.length <= 90)
    }

    @Test
    fun `antigravity execution protocol covers all 6 phases and respects githubOnly mode`() {
        assertTrue(CoreAgentPolicy.MAX_TURNS >= 32)
        assertTrue(CoreAgentPolicy.MAX_CONTEXT_MESSAGES >= 24)
        assertTrue(CoreAgentPolicy.MAX_TOOL_RESULT_CHARS >= 16_000)
        assertTrue(CoreAgentPolicy.MAX_TOOL_CALLS_PER_TURN >= 8)

        val localProto = CoreAgentPolicy.antigravityExecutionProtocol(readOnly = false, githubOnlyCi = false)
        assertTrue(localProto.contains("DISCOVER BEFORE EDITING"))
        assertTrue(localProto.contains("SURGICAL EDITS"))
        assertTrue(localProto.contains("SELF-CORRECT ON ERRORS"))
        assertTrue(localProto.contains("VERIFY WITH REAL EXECUTION"))

        val ghProto = CoreAgentPolicy.antigravityExecutionProtocol(readOnly = false, githubOnlyCi = true)
        assertTrue(ghProto.contains("VERIFY VIA GITHUB ACTIONS"))
        assertTrue(ghProto.contains("never run local"))

        val roProto = CoreAgentPolicy.antigravityExecutionProtocol(readOnly = true, githubOnlyCi = false)
        assertTrue(roProto.contains("DISCOVER FIRST"))
        assertFalse(roProto.contains("SURGICAL EDITS"))
    }
}

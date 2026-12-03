package com.jarves.mh.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the two properties that make provider prompt caching work at all.
 *
 * 1. The static prefix (protocol + tool instructions + tool schemas) must be byte-identical between
 *    requests, in the same order. Any accidental ordering by hash map iteration, or any embedded
 *    timestamp, silently turns every request into a cache miss.
 * 2. The conversation identity must be stable for one (agent, project) pair and different for every
 *    other pair, so the provider can route to the same cache without mixing unrelated work.
 */
class PromptCacheStabilityTest {

    @Test
    fun `protocol text is byte identical across calls`() {
        assertEquals(
            CoreAgentPolicy.antigravityExecutionProtocol(githubOnlyCi = false),
            CoreAgentPolicy.antigravityExecutionProtocol(githubOnlyCi = false),
        )
        assertEquals(
            CoreAgentPolicy.antigravityExecutionProtocol(readOnly = true, githubOnlyCi = true),
            CoreAgentPolicy.antigravityExecutionProtocol(readOnly = true, githubOnlyCi = true),
        )
    }

    @Test
    fun `tool instructions and schemas are ordered deterministically`() {
        val first = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = true)
        val second = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = true)
        assertEquals("unstable tool instructions defeat prefix caching", first, second)

        val specsA = WorkspaceToolExecutor.toolSpecs(allowShell = true, webEnabled = true, mcpEnabled = true)
            .map { it.name }
        val specsB = WorkspaceToolExecutor.toolSpecs(allowShell = true, webEnabled = true, mcpEnabled = true)
            .map { it.name }
        assertEquals("tool schema order must be stable — dynamic content belongs last", specsA, specsB)
    }

    @Test
    fun `dynamic content is not embedded in the static prefix`() {
        val protocol = CoreAgentPolicy.antigravityExecutionProtocol(githubOnlyCi = false)
        // A date/time inside the system block would invalidate the cache on every single request.
        assertTrue(
            "protocol must not embed a clock timestamp",
            !protocol.contains(Regex("""\b\d{2}:\d{2}:\d{2}\b""")),
        )
        val instructions = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = true)
        assertTrue(
            "tool instructions must not embed a per-run random id",
            !instructions.contains(Regex("""[0-9a-f]{8}-[0-9a-f]{4}-""")),
        )
    }

    @Test
    fun `session identity is stable per agent and project and unique across them`() {
        val a = CoreAgentPolicy.sessionIdFor("agent-02", "notes-app")
        assertEquals("the same agent on the same project must reuse its cache route", a, CoreAgentPolicy.sessionIdFor("agent-02", "notes-app"))
        assertNotEquals("different agents must not share a provider cache", a, CoreAgentPolicy.sessionIdFor("agent-03", "notes-app"))
        assertNotEquals("different projects must not share a provider cache", a, CoreAgentPolicy.sessionIdFor("agent-02", "shop-app"))
        assertTrue(a.isNotBlank())
        assertTrue("session ids must be header safe", a.none { it.isWhitespace() })
    }
}

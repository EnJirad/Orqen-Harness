package com.jarves.mh.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks in audit RC12: the tool prompt must only advertise tools that exist in this session.
 *
 * When the prompt listed `web_*` and `mcp_call` unconditionally, an agent with no web engine and no
 * MCP server would still call them. Every call came back as an error, the model retried a different
 * variant, and the task stalled on a capability that was never going to work.
 */
class ToolPromptCapabilityTest {

    @Test
    fun webToolsAreOmittedWhenNoWebEngineIsAvailable() {
        val prompt = WorkspaceToolExecutor.toolPromptInstructions(webEnabled = false, mcpEnabled = false)
        assertFalse("web tools must not be advertised without an engine", prompt.contains("web_read_page"))
        assertFalse("web tools must not be advertised without an engine", prompt.contains("web_search"))
        assertFalse("mcp_call must not be advertised without a server", prompt.contains("mcp_call"))
    }

    @Test
    fun webToolsArePresentWhenTheEngineIsAvailable() {
        val prompt = WorkspaceToolExecutor.toolPromptInstructions(webEnabled = true, mcpEnabled = true)
        assertTrue(prompt.contains("web_read_page"))
        assertTrue(prompt.contains("mcp_call"))
    }

    @Test
    fun shellToolsAreOmittedWhenThereIsNoLinuxRuntime() {
        val prompt = WorkspaceToolExecutor.toolPromptInstructions(allowShell = false)
        assertFalse(
            "run_command must not be listed as an available tool without a runtime",
            prompt.contains("- run_command:"),
        )
        assertTrue("the model must be told the shell is unavailable", prompt.contains("no shell in this session"))
    }

    @Test
    fun readOnlySessionsDoNotAdvertiseWrites() {
        val prompt = WorkspaceToolExecutor.toolPromptInstructions(readOnly = true)
        assertFalse(prompt.contains("- write_file:"))
        assertFalse(prompt.contains("- delete_file:"))
        assertTrue(prompt.contains("read_file"))
    }
}

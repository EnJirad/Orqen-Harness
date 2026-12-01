package com.jarves.mh.runtime

import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.AiStreamChunk
import com.jarves.mh.provider.core.ApiProtocol
import com.jarves.mh.provider.core.ConnectionTestResult
import com.jarves.mh.provider.core.ModelInfo
import com.jarves.mh.provider.core.OfficialQuota
import com.jarves.mh.provider.core.ProviderAdapter
import com.jarves.mh.provider.core.ProviderConfig
import com.jarves.mh.provider.core.ProviderRequestOptions
import com.jarves.mh.provider.core.ProviderType
import com.jarves.mh.provider.core.ToolCallDelta
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The loop must actually *do* work through the provider's native tool channel, not merely describe
 * it. These tests drive the real [AgenticToolLoop] against a scripted adapter and assert on the
 * resulting files and on the exact messages the model would receive back.
 */
class NativeToolCallingLoopTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun config() = ProviderConfig(
        id = "p-openai",
        name = "OpenAI",
        type = ProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.openai.com",
        selectedModelId = "gpt-4o",
    )

    @Test
    fun `a native tool call executes the real tool and its result is returned as a tool message`() = runBlocking {
        val workspace = tempFolder.newFolder("ws")
        File(workspace, "src/Calc.kt").apply {
            parentFile?.mkdirs()
            writeText("fun add(a: Int, b: Int) = a - b\n")
        }

        val seenMessages = mutableListOf<List<AiMessage>>()
        val receivedOptions = mutableListOf<ProviderRequestOptions>()
        var turn = 0

        val adapter = object : ProviderAdapter {
            override val type = ProviderType.OPENAI_COMPATIBLE
            override val protocol = ApiProtocol.OPENAI_CHAT
            override suspend fun discoverModels(config: ProviderConfig, apiKey: String) = listOf(ModelInfo("gpt-4o"))
            override suspend fun testConnection(config: ProviderConfig, apiKey: String) = ConnectionTestResult(true, 1L, "ok")
            override suspend fun fetchOfficialQuota(config: ProviderConfig, apiKey: String) = OfficialQuota(providerId = config.id)
            override suspend fun sendChatCompletion(
                config: ProviderConfig,
                apiKey: String,
                messages: List<AiMessage>,
                systemInstruction: String,
                modelId: String,
                temperature: Double,
                maxTokens: Int,
                options: ProviderRequestOptions,
            ): Flow<AiStreamChunk> = flow {
                turn++
                seenMessages.add(messages.toList())
                receivedOptions.add(options)
                if (turn == 1) {
                    // The provider streams the name first and the arguments as fragments.
                    emit(AiStreamChunk(deltaText = "", toolCallDelta = ToolCallDelta(0, "call_1", "read_file", """{"pa""")))
                    emit(AiStreamChunk(deltaText = "", toolCallDelta = ToolCallDelta(0, argumentsFragment = """th":"src/Calc.kt"}""")))
                    emit(AiStreamChunk(deltaText = "", isFinished = true, finishReason = "tool_calls"))
                } else {
                    emit(AiStreamChunk(deltaText = "Found the bug: a - b should be a + b.", isFinished = true))
                }
            }
        }

        val executor = WorkspaceToolExecutor(workspaceDir = workspace, projectSlug = "ws")
        val result = AgenticToolLoop.run(
            adapter = adapter,
            config = config(),
            apiKey = "k",
            modelId = "gpt-4o",
            systemInstruction = "sys",
            initialPrompt = "Inspect src/Calc.kt",
            imageAttachments = emptyList(),
            temperature = 0.2,
            maxTokens = 1024,
            maxResponseBytes = 64_000,
            executor = executor,
            workspaceDir = workspace,
            extractFencedFiles = { _, _ -> emptyList() },
            tools = listOf(
                com.jarves.mh.provider.core.ToolSpec(
                    name = "read_file",
                    description = "read",
                    parameters = org.json.JSONObject("""{"type":"object","properties":{"path":{"type":"string"}}}"""),
                ),
            ),
            sessionId = "orqen-ws-agent1",
        )

        assertEquals(2, result.turnsExecuted)
        assertEquals(1, result.toolEvidence.size)
        assertTrue("the tool must really run", result.toolEvidence[0].success)
        assertTrue(result.toolEvidence[0].stdout.contains("a - b"))

        // Turn 2 must receive the assistant tool call + the tool result as protocol messages.
        val second = seenMessages[1]
        val assistantCall = second.first { it.role == "assistant" && it.toolCalls.isNotEmpty() }
        assertEquals("call_1", assistantCall.toolCalls[0].id)
        val toolResult = second.first { it.role == "tool" }
        assertEquals("call_1", toolResult.toolCallId)
        assertEquals("read_file", toolResult.name)
        assertTrue("the real file content must reach the model", toolResult.content.contains("a - b"))

        // And the schemas and session identity must be on every request.
        assertTrue(receivedOptions.all { it.tools.isNotEmpty() })
        assertTrue(receivedOptions.all { it.sessionId == "orqen-ws-agent1" })
    }

    @Test
    fun `a provider without native tool calls still acts through the text protocol fallback`() = runBlocking {
        val workspace = tempFolder.newFolder("ws2")
        File(workspace, "hello.txt").writeText("hi there\n")

        var turn = 0
        val adapter = object : ProviderAdapter {
            override val type = ProviderType.OPENAI_COMPATIBLE
            override val protocol = ApiProtocol.OPENAI_CHAT
            override suspend fun discoverModels(config: ProviderConfig, apiKey: String) = emptyList<ModelInfo>()
            override suspend fun testConnection(config: ProviderConfig, apiKey: String) = ConnectionTestResult(true, 1L, "ok")
            override suspend fun fetchOfficialQuota(config: ProviderConfig, apiKey: String) = OfficialQuota(providerId = config.id)
            override suspend fun sendChatCompletion(
                config: ProviderConfig,
                apiKey: String,
                messages: List<AiMessage>,
                systemInstruction: String,
                modelId: String,
                temperature: Double,
                maxTokens: Int,
                options: ProviderRequestOptions,
            ): Flow<AiStreamChunk> = flow {
                turn++
                val text = if (turn == 1) {
                    """[TOOL_CALL name="read_file" args={"path":"hello.txt"}]"""
                } else {
                    "Read hello.txt successfully."
                }
                emit(AiStreamChunk(deltaText = text, isFinished = true))
            }
        }

        val result = AgenticToolLoop.run(
            adapter = adapter,
            config = config(),
            apiKey = "k",
            modelId = "gpt-4o",
            systemInstruction = "sys",
            initialPrompt = "Read hello.txt",
            imageAttachments = emptyList(),
            temperature = 0.2,
            maxTokens = 1024,
            maxResponseBytes = 64_000,
            executor = WorkspaceToolExecutor(workspaceDir = workspace, projectSlug = "ws2"),
            workspaceDir = workspace,
            extractFencedFiles = { _, _ -> emptyList() },
            tools = emptyList(),
        )

        assertEquals(2, result.turnsExecuted)
        assertTrue(result.toolEvidence.single().stdout.contains("hi there"))
        assertEquals("Read hello.txt successfully.", result.finalText)
    }

    @Test
    fun `advertised tool schemas match exactly what the session can execute`() {
        val readOnly = WorkspaceToolExecutor.toolSpecs(readOnly = true)
        val names = readOnly.map { it.name }.toSet()
        assertTrue(names.contains("read_file"))
        assertFalse("a read-only session must not offer writes", names.contains("write_file"))
        assertFalse(names.contains("edit_file"))
        assertFalse(names.contains("delete_file"))

        val noShell = WorkspaceToolExecutor.toolSpecs(allowShell = false)
        assertFalse(noShell.any { it.name == "run_command" })

        val noWeb = WorkspaceToolExecutor.toolSpecs(webEnabled = false, mcpEnabled = false)
        assertFalse(noWeb.any { it.name == "web_search" })
        assertFalse(noWeb.any { it.name == "mcp_call" })

        val full = WorkspaceToolExecutor.toolSpecs()
        assertTrue(full.any { it.name == "run_command" })
        assertTrue(full.any { it.name == "edit_file" })
        // Every advertised tool must be a real one: the schema list is the model's menu, so a typo
        // here turns into a failed call the model will retry.
        val known = setOf(
            "read_file", "write_file", "edit_file", "delete_file", "list_dir", "search_files",
            "run_command", "verify_apk", "mcp_call", "web_read_page", "web_extract_links",
            "web_get_page_metadata", "web_search",
        )
        assertTrue(full.all { it.name in known })
    }

    @Test
    fun `the native prompt stops asking for text tool syntax`() {
        val native = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = true)
        assertFalse("no text syntax when real tool calls are available", native.contains("""[TOOL_CALL name="<tool_name>"""))
        assertTrue(native.contains("Call the provided tools directly"))

        val text = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = false)
        assertTrue(text.contains("""[TOOL_CALL name="<tool_name>"""))
    }
}

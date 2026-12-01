package com.jarves.mh.provider

import com.jarves.mh.provider.adapters.AnthropicAdapter
import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.AiStreamChunk
import com.jarves.mh.provider.core.ProviderConfig
import com.jarves.mh.provider.core.ProviderRequestOptions
import com.jarves.mh.provider.core.ProviderType
import com.jarves.mh.provider.core.StreamToolCallAccumulator
import com.jarves.mh.provider.core.ToolCallInfo
import com.jarves.mh.provider.core.ToolSpec
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Anthropic is the one provider where ORQEN's own message merging can break the request: the agent
 * loop emits one `tool` message per result, and Anthropic expects `tool_result` blocks inside a
 * single user turn. A parallel batch rendered as consecutive user messages is rejected by the API,
 * which would make every multi-tool turn fail while single-tool turns kept working.
 */
class AnthropicToolCallingAdapterTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private val running = AtomicBoolean(false)
    private lateinit var baseUrl: String
    private val bodies = mutableListOf<String>()

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        running.set(true)
        baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        serverThread = Thread({
            while (running.get()) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                Thread { serve(client) }.start()
            }
        }, "anthropic-adapter-test-server").apply {
            isDaemon = true
            start()
        }
    }

    @After
    fun tearDown() {
        running.set(false)
        runCatching { serverSocket.close() }
        runCatching { serverThread.join(1000) }
    }

    private fun serve(socket: Socket) {
        socket.use { sock ->
            val input = BufferedInputStream(sock.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var a = 0
            var b = 0
            var c = 0
            while (true) {
                val read = input.read()
                if (read == -1) return
                headerBytes.write(read)
                if (a == '\r'.code && b == '\n'.code && c == '\r'.code && read == '\n'.code) break
                a = b
                b = c
                c = read
            }
            val lines = headerBytes.toString("UTF-8").split("\r\n").filter { it.isNotEmpty() }
            val headers = mutableMapOf<String, String>()
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = ByteArray(length)
            var total = 0
            while (total < length) {
                val n = input.read(body, total, length - total)
                if (n <= 0) break
                total += n
            }
            synchronized(bodies) { bodies.add(String(body, 0, total, Charsets.UTF_8)) }

            val sse = buildString {
                append("data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_5\",\"name\":\"read_file\",\"input\":{}}}\n\n")
                append("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"pat\"}}\n\n")
                append("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"h\\\":\\\"a.kt\\\"}\"}}\n\n")
                append("data: {\"type\":\"message_stop\"}\n\n")
            }
            val out = sock.getOutputStream()
            out.write(
                buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/event-stream\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.UTF_8),
            )
            out.write(sse.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun config() = ProviderConfig(
        id = "anthropic-1",
        name = "Anthropic",
        type = ProviderType.ANTHROPIC,
        baseUrl = baseUrl,
        selectedModelId = "claude-sonnet-4-6",
    )

    @Test
    fun `tool_use blocks stream back and tools use input_schema`() = runBlocking {
        val chunks = mutableListOf<AiStreamChunk>()
        AnthropicAdapter().sendChatCompletion(
            config = config(),
            apiKey = "k",
            messages = listOf(AiMessage(role = "user", content = "read a.kt")),
            systemInstruction = "sys",
            modelId = "claude-sonnet-4-6",
            temperature = 0.2,
            maxTokens = 100,
            options = ProviderRequestOptions(
                tools = listOf(
                    ToolSpec(
                        name = "read_file",
                        description = "read",
                        parameters = JSONObject("""{"type":"object","properties":{"path":{"type":"string"}}}"""),
                    ),
                ),
            ),
        ).collect { chunks.add(it) }

        val request = JSONObject(bodies.single())
        val tool = request.getJSONArray("tools").getJSONObject(0)
        assertTrue("Anthropic requires input_schema", tool.has("input_schema"))
        assertFalse(tool.has("parameters"))
        assertTrue(request.getBoolean("stream"))

        val acc = StreamToolCallAccumulator()
        chunks.mapNotNull { it.toolCallDelta }.forEach { acc.accept(it) }
        val call = acc.finish().single()
        assertEquals("toolu_5", call.id)
        assertEquals("read_file", call.name)
        assertEquals("a.kt", JSONObject(call.argumentsJson).getString("path"))
    }

    @Test
    fun `parallel tool results are merged into one user turn`() = runBlocking {
        AnthropicAdapter().sendChatCompletion(
            config = config(),
            apiKey = "k",
            messages = listOf(
                AiMessage(role = "user", content = "go"),
                AiMessage(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(
                        ToolCallInfo(id = "t1", name = "read_file", argumentsJson = """{"path":"a"}"""),
                        ToolCallInfo(id = "t2", name = "list_dir", argumentsJson = """{"path":""}"""),
                    ),
                ),
                AiMessage(role = "tool", content = "body-a", toolCallId = "t1", name = "read_file"),
                AiMessage(role = "tool", content = "body-b", toolCallId = "t2", name = "list_dir"),
            ),
            systemInstruction = "",
            modelId = "claude-sonnet-4-6",
            temperature = 0.0,
            maxTokens = 50,
        ).collect { }

        val messages = JSONObject(bodies.single()).getJSONArray("messages")
        // user(go), assistant(tool_use x2), user(tool_result x2) — never two users in a row.
        assertEquals(3, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals("assistant", messages.getJSONObject(1).getString("role"))
        val last = messages.getJSONObject(2)
        assertEquals("user", last.getString("role"))
        val blocks = last.getJSONArray("content")
        assertEquals("both results must share one user turn", 2, blocks.length())
        assertEquals("tool_result", blocks.getJSONObject(0).getString("type"))
        assertEquals("t1", blocks.getJSONObject(0).getString("tool_use_id"))
        assertEquals("t2", blocks.getJSONObject(1).getString("tool_use_id"))

        val assistantBlocks = messages.getJSONObject(1).getJSONArray("content")
        assertEquals("tool_use", assistantBlocks.getJSONObject(0).getString("type"))
        assertEquals("tool_use", assistantBlocks.getJSONObject(1).getString("type"))
    }
}

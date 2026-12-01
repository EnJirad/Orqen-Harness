package com.jarves.mh.provider

import com.jarves.mh.provider.adapters.OpenAiCompatibleAdapter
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
import org.junit.Assert.assertNotNull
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
 * End-to-end proof over a real socket.
 *
 * The pure protocol tests check the pieces; this checks that the *adapter* actually puts them on the
 * wire — the request really contains `tools`/`tool_choice`, the streamed fragments really come back
 * through [AiStreamChunk.toolCallDelta], the tool-result message really uses `tool_call_id`, and the
 * session header really is the caller's identity rather than the provider's.
 *
 * A bug here is invisible in unit tests but fatal in production: the model would simply never act.
 */
class OpenAiToolCallingAdapterTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private val running = AtomicBoolean(false)
    private lateinit var baseUrl: String

    private val capturedBodies = mutableListOf<String>()
    private val capturedHeaders = mutableListOf<Map<String, String>>()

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
        }, "openai-adapter-test-server").apply {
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
            synchronized(capturedBodies) {
                capturedBodies.add(String(body, 0, total, Charsets.UTF_8))
                capturedHeaders.add(headers)
            }

            val sse = buildString {
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_77\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"\"}}]}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"pat\"}}]}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"h\\\":\\\"src/Main.kt\\\"}\"}}]}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n")
                append("data: [DONE]\n\n")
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

    private fun config(name: String = "Local OpenAI") = ProviderConfig(
        id = "provider-xyz",
        name = name,
        type = ProviderType.OPENAI_COMPATIBLE,
        baseUrl = baseUrl,
        selectedModelId = "gpt-4o",
    )

    @Test
    fun `tools reach the wire and streamed fragments reconstruct the call`() = runBlocking {
        val spec = ToolSpec(
            name = "read_file",
            description = "Read a file",
            parameters = JSONObject("""{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""),
        )
        val chunks = mutableListOf<AiStreamChunk>()
        OpenAiCompatibleAdapter().sendChatCompletion(
            config = config(),
            apiKey = "k",
            messages = listOf(AiMessage(role = "user", content = "read src/Main.kt")),
            systemInstruction = "sys",
            modelId = "gpt-4o",
            temperature = 0.2,
            maxTokens = 100,
            options = ProviderRequestOptions(
                tools = listOf(spec),
                sessionId = "orqen-proj-agent1",
            ),
        ).collect { chunks.add(it) }

        val request = JSONObject(capturedBodies.single())
        assertTrue("the request must carry the tool schemas", request.has("tools"))
        assertEquals("auto", request.getString("tool_choice"))
        val fn = request.getJSONArray("tools").getJSONObject(0).getJSONObject("function")
        assertEquals("read_file", fn.getString("name"))
        assertTrue(request.getBoolean("stream"))

        val acc = StreamToolCallAccumulator()
        chunks.mapNotNull { it.toolCallDelta }.forEach { acc.accept(it) }
        val calls: List<ToolCallInfo> = acc.finish()
        assertEquals(1, calls.size)
        assertEquals("call_77", calls[0].id)
        assertEquals("read_file", calls[0].name)
        assertEquals("src/Main.kt", JSONObject(calls[0].argumentsJson).getString("path"))
    }

    @Test
    fun `assistant tool calls and tool results are rendered in the openai wire shape`() = runBlocking {
        OpenAiCompatibleAdapter().sendChatCompletion(
            config = config(),
            apiKey = "k",
            messages = listOf(
                AiMessage(role = "user", content = "go"),
                AiMessage(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(ToolCallInfo(id = "call_9", name = "read_file", argumentsJson = """{"path":"a.kt"}""")),
                ),
                AiMessage(role = "tool", content = "file body", toolCallId = "call_9", name = "read_file"),
            ),
            systemInstruction = "",
            modelId = "gpt-4o",
            temperature = 0.0,
            maxTokens = 50,
        ).collect { }

        val messages = JSONObject(capturedBodies.single()).getJSONArray("messages")
        val assistant = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .first { it.optJSONArray("tool_calls") != null }
        assertEquals("call_9", assistant.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertEquals(
            "read_file",
            assistant.getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("name"),
        )

        val toolMsg = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .first { it.optString("role") == "tool" }
        assertEquals("call_9", toolMsg.getString("tool_call_id"))
        assertEquals("file body", toolMsg.getString("content"))
    }

    @Test
    fun `a session routed provider receives the caller identity not the provider id`() = runBlocking {
        OpenAiCompatibleAdapter().sendChatCompletion(
            config = config(name = "OpenCode Zen"),
            apiKey = "k",
            messages = listOf(AiMessage(role = "user", content = "hi")),
            systemInstruction = "",
            modelId = "gpt-4o",
            temperature = 0.0,
            maxTokens = 10,
            options = ProviderRequestOptions(sessionId = "orqen-shop-app-agent-2"),
        ).collect { }

        val headers = capturedHeaders.single()
        assertNotNull(headers["x-opencode-session"])
        assertEquals(
            "the header must be the per-conversation identity, not a shared provider id",
            "orqen-shop-app-agent-2",
            headers["x-opencode-session"],
        )
    }
}

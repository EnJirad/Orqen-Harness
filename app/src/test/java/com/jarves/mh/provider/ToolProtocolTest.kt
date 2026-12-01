package com.jarves.mh.provider

import com.jarves.mh.provider.core.AiMessage
import com.jarves.mh.provider.core.StreamToolCallAccumulator
import com.jarves.mh.provider.core.ToolCallDelta
import com.jarves.mh.provider.core.ToolCallInfo
import com.jarves.mh.provider.core.ToolMessageRenderer
import com.jarves.mh.provider.core.ToolSchemaRenderer
import com.jarves.mh.provider.core.ToolSpec
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Native tool calling is the difference between an agent that describes work and one that does it.
 *
 * These tests pin the parts that are easy to get subtly wrong and impossible to notice in
 * production until an agent stalls: fragmented argument reassembly, parallel call ordering, schema
 * shapes per provider, and tool-result message rendering.
 */
class ToolProtocolTest {

    private fun spec(name: String = "read_file") = ToolSpec(
        name = name,
        description = "Read a file",
        parameters = JSONObject(
            """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}""",
        ),
    )

    // ---------- streaming accumulation ----------

    @Test
    fun `openai fragments are reassembled into one complete call`() {
        val acc = StreamToolCallAccumulator()
        acc.accept(ToolCallDelta(index = 0, id = "call_a", name = "read_file", argumentsFragment = """{"pa"""))
        acc.accept(ToolCallDelta(index = 0, argumentsFragment = """th":"src/"""))
        acc.accept(ToolCallDelta(index = 0, argumentsFragment = """Main.kt"}"""))

        val calls = acc.finish()
        assertEquals(1, calls.size)
        assertEquals("read_file", calls[0].name)
        assertEquals("call_a", calls[0].id)
        assertEquals("src/Main.kt", JSONObject(calls[0].argumentsJson).getString("path"))
    }

    @Test
    fun `parallel calls keep the order the model emitted them`() {
        val acc = StreamToolCallAccumulator()
        acc.accept(ToolCallDelta(index = 0, id = "c0", name = "read_file", argumentsFragment = """{"path":"a.kt"}"""))
        acc.accept(ToolCallDelta(index = 1, id = "c1", name = "list_dir", argumentsFragment = """{"path":""}"""))
        acc.accept(ToolCallDelta(index = 2, id = "c2", name = "search_files", argumentsFragment = """{"query":"x"}"""))

        val calls = acc.finish()
        assertEquals(listOf("read_file", "list_dir", "search_files"), calls.map { it.name })
        assertEquals(listOf("c0", "c1", "c2"), calls.map { it.id })
    }

    @Test
    fun `anthropic style block start then json fragments produces the same result`() {
        val acc = StreamToolCallAccumulator()
        // content_block_start carries id + name; the arguments arrive later on the same block index.
        acc.accept(ToolCallDelta(index = 1, id = "toolu_9", name = "run_command"))
        acc.accept(ToolCallDelta(index = 1, argumentsFragment = "{\"command\":\""))
        acc.accept(ToolCallDelta(index = 1, argumentsFragment = "./gradlew test\"}"))

        val calls = acc.finish()
        assertEquals(1, calls.size)
        assertEquals("run_command", calls[0].name)
        assertEquals("./gradlew test", JSONObject(calls[0].argumentsJson).getString("command"))
    }

    @Test
    fun `gemini delivers whole arguments in a single fragment`() {
        val acc = StreamToolCallAccumulator()
        acc.accept(ToolCallDelta(index = 0, name = "write_file", argumentsFragment = """{"path":"a.txt","content":"hi"}"""))

        val calls = acc.finish()
        assertEquals("write_file", calls[0].name)
        assertEquals("a.txt", JSONObject(calls[0].argumentsJson).getString("path"))
    }

    @Test
    fun `an overflowing argument buffer degrades to an empty object instead of a mangled one`() {
        val acc = StreamToolCallAccumulator(maxArgumentChars = 32)
        acc.accept(ToolCallDelta(index = 0, id = "c", name = "write_file", argumentsFragment = """{"path":"a"}"""))
        acc.accept(ToolCallDelta(index = 0, argumentsFragment = "x".repeat(200)))

        val calls = acc.finish()
        assertEquals(1, calls.size)
        // Valid JSON, so the executor fails on the missing required field rather than acting on junk.
        assertEquals("{}", calls[0].argumentsJson)
    }

    @Test
    fun `a call with no arguments is still a call`() {
        val acc = StreamToolCallAccumulator()
        acc.accept(ToolCallDelta(index = 0, id = "c", name = "verify_apk"))
        assertTrue(acc.hasPending())
        val calls = acc.finish()
        assertEquals("verify_apk", calls.single().name)
        assertEquals("{}", calls.single().argumentsJson)
    }

    // ---------- schema rendering ----------

    @Test
    fun `openai schemas are wrapped in type function`() {
        val arr = ToolSchemaRenderer.openAi(listOf(spec()))
        val fn = arr.getJSONObject(0)
        assertEquals("function", fn.getString("type"))
        assertEquals("read_file", fn.getJSONObject("function").getString("name"))
        assertEquals(
            "object",
            fn.getJSONObject("function").getJSONObject("parameters").getString("type"),
        )
    }

    @Test
    fun `anthropic schemas use input_schema and no openai only keys`() {
        val arr = ToolSchemaRenderer.anthropic(listOf(spec()))
        val tool = arr.getJSONObject(0)
        assertEquals("read_file", tool.getString("name"))
        assertTrue(tool.has("input_schema"))
        assertFalse("Anthropic rejects the OpenAI 'parameters' key", tool.has("parameters"))
        assertFalse(tool.has("type"))
    }

    @Test
    fun `gemini schemas nest function declarations under tools`() {
        val arr = ToolSchemaRenderer.gemini(listOf(spec()))
        assertEquals(1, arr.length())
        val declarations = arr.getJSONObject(0).getJSONArray("functionDeclarations")
        assertEquals(1, declarations.length())
        assertEquals("read_file", declarations.getJSONObject(0).getString("name"))
    }

    // ---------- message rendering ----------

    @Test
    fun `openai assistant tool calls and tool results use the protocol fields`() {
        val assistant = ToolMessageRenderer.openAiMessage(
            AiMessage(
                role = "assistant",
                content = "checking",
                toolCalls = listOf(ToolCallInfo(id = "c1", name = "read_file", argumentsJson = """{"path":"a"}""")),
            ),
        )
        assertEquals("assistant", assistant.getString("role"))
        val call = assistant.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("function", call.getString("type"))
        assertEquals("c1", call.getString("id"))
        assertEquals("read_file", call.getJSONObject("function").getString("name"))

        val result = ToolMessageRenderer.openAiMessage(
            AiMessage(role = "tool", content = "ok", toolCallId = "c1", name = "read_file"),
        )
        assertEquals("tool", result.getString("role"))
        assertEquals("c1", result.getString("tool_call_id"))
    }

    @Test
    fun `anthropic renders tool_use and tool_result blocks`() {
        val blocks = ToolMessageRenderer.anthropicContentBlocks(
            AiMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallInfo(id = "tu1", name = "read_file", argumentsJson = """{"path":"a"}""")),
            ),
        )
        assertEquals(1, blocks.length())
        assertEquals("tool_use", blocks.getJSONObject(0).getString("type"))
        assertEquals("tu1", blocks.getJSONObject(0).getString("id"))
        assertEquals("a", blocks.getJSONObject(0).getJSONObject("input").getString("path"))

        val result = ToolMessageRenderer.anthropicContentBlocks(
            AiMessage(role = "tool", content = "file body", toolCallId = "tu1"),
        )
        assertEquals("tool_result", result.getJSONObject(0).getString("type"))
        assertEquals("tu1", result.getJSONObject(0).getString("tool_use_id"))
    }

    @Test
    fun `gemini renders functionCall and functionResponse parts`() {
        val parts = ToolMessageRenderer.geminiParts(
            AiMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallInfo(id = "x", name = "read_file", argumentsJson = """{"path":"a"}""")),
            ),
        )
        val call = parts.getJSONObject(0).getJSONObject("functionCall")
        assertEquals("read_file", call.getString("name"))
        assertEquals("a", call.getJSONObject("args").getString("path"))

        val result = ToolMessageRenderer.geminiParts(
            AiMessage(role = "tool", content = "body", name = "read_file", toolCallId = "x"),
        )
        val response = result.getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("read_file", response.getString("name"))
        assertEquals("body", response.getJSONObject("response").getString("content"))
    }

    @Test
    fun `malformed arguments never crash rendering`() {
        val broken = AiMessage(
            role = "assistant",
            content = "",
            toolCalls = listOf(ToolCallInfo(id = "b", name = "read_file", argumentsJson = """{"path":""")),
        )
        // Rendered as an empty object; the provider call still succeeds and the tool fails loudly.
        assertEquals("{}", ToolMessageRenderer.anthropicContentBlocks(broken).getJSONObject(0).getJSONObject("input").toString())
        assertEquals("{}", ToolMessageRenderer.geminiParts(broken).getJSONObject(0).getJSONObject("functionCall").getJSONObject("args").toString())
    }
}

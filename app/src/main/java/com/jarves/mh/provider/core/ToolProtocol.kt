package com.jarves.mh.provider.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Provider-native tool calling.
 *
 * ORQEN's agent loop used to speak only a bespoke text protocol
 * (`[TOOL_CALL name="..." args={...}]`) that ORQEN itself parsed out of the model's prose. That
 * worked for every model but it is strictly weaker than the protocol the providers actually
 * implement: arguments are untyped, malformed JSON silently loses a whole action, several calls in
 * one reply have to be inferred from text, and the model is never told a call failed in the way its
 * own runtime understands.
 *
 * This file is the protocol layer only — no I/O, no Android, no provider HTTP. The adapters render
 * canonical [AiMessage]s into their own wire format; these helpers are pure so they can be unit
 * tested without a network or a device.
 */

/** A tool the model is allowed to call, in the provider-neutral shape every adapter can render. */
data class ToolSpec(
    val name: String,
    val description: String,
    /** JSON Schema object: `{"type":"object","properties":{...},"required":[...]}`. */
    val parameters: JSONObject,
)

/** Per-request options that are not part of the conversation itself. */
data class ProviderRequestOptions(
    /** Non-empty enables native function calling on providers that support it. */
    val tools: List<ToolSpec> = emptyList(),
    /**
     * Session identity for providers that route by header (e.g. OpenCode's `x-opencode-session`).
     * Must be stable per agent conversation, never per provider: a provider-level id makes every
     * agent in every project share one remote session, which mixes their contexts.
     */
    val sessionId: String? = null,
    /** Deep-copies nothing; adapters may use it to disable streaming when the caller wants a body. */
    val forceNonStreaming: Boolean = false,
)

/**
 * Accumulates the incremental tool-call fragments that streaming protocols emit.
 *
 * The three wire formats disagree on almost everything:
 * - **OpenAI** streams `delta.tool_calls[]` keyed by `index`; `function.arguments` arrives as a
 *   sequence of string fragments that only become valid JSON after the last one.
 * - **Anthropic** opens a `content_block_start` with type `tool_use`, then streams
 *   `input_json_delta.partial_json` fragments for that block index.
 * - **Gemini** delivers a complete `functionCall` object in one part; there are no fragments.
 *
 * Callers feed whatever their protocol produced and read the completed calls with [finish].
 */
class StreamToolCallAccumulator(
    /** Hard per-call cap. A runaway stream must not be able to grow a call buffer without limit. */
    private val maxArgumentChars: Int = 256 * 1024,
) {
    private data class Partial(
        var id: String? = null,
        var name: String = "",
        val arguments: StringBuilder = StringBuilder(),
        var overflowed: Boolean = false,
    )

    private val parts = sortedMapOf<Int, Partial>()

    private fun part(index: Int): Partial = parts.getOrPut(index) { Partial() }

    /**
     * Feeds one streamed fragment. All three wire formats reduce to the same five fields, so the
     * adapters only have to translate their own syntax into [ToolCallDelta].
     */
    fun accept(delta: ToolCallDelta) {
        val p = part(delta.index)
        if (!delta.id.isNullOrBlank()) p.id = delta.id
        if (!delta.name.isNullOrBlank()) p.name = delta.name
        appendArgs(p, delta.argumentsFragment)
    }

    private fun appendArgs(p: Partial, fragment: String?) {
        if (fragment.isNullOrEmpty() || p.overflowed) return
        if (p.arguments.length + fragment.length > maxArgumentChars) {
            p.overflowed = true
            return
        }
        p.arguments.append(fragment)
    }

    fun hasPending(): Boolean = parts.values.any { it.name.isNotBlank() }

    /**
     * Returns the completed calls in the order the model emitted them.
     *
     * An overflowed or truncated argument buffer is surfaced as `{}` rather than as a mangled
     * fragment: the executor then fails loudly on the missing required field instead of silently
     * acting on a half-written path.
     */
    fun finish(): List<ToolCallInfo> = parts.entries
        .filter { it.value.name.isNotBlank() }
        .map { (index, p) ->
            val raw = p.arguments.toString().trim()
            val json = when {
                p.overflowed -> "{}"
                raw.isEmpty() -> "{}"
                else -> raw
            }
            ToolCallInfo(
                id = p.id?.takeIf { it.isNotBlank() } ?: "call_${index}_${p.name}",
                name = p.name,
                argumentsJson = json,
            )
        }

    fun reset() {
        parts.clear()
    }
}

/**
 * Renders [ToolSpec]s into each provider's request shape.
 *
 * Kept separate from the adapters so the schema mapping can be asserted directly, including the
 * details that are easy to get wrong: Anthropic rejects unknown keys, Gemini needs
 * `functionDeclarations` nested under `tools[0]`, and OpenAI wraps everything in `type:function`.
 */
object ToolSchemaRenderer {

    fun openAi(tools: List<ToolSpec>): JSONArray {
        val arr = JSONArray()
        tools.forEach { spec ->
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", spec.name)
                            .put("description", spec.description)
                            .put("parameters", spec.parameters),
                    ),
            )
        }
        return arr
    }

    fun anthropic(tools: List<ToolSpec>): JSONArray {
        val arr = JSONArray()
        tools.forEach { spec ->
            arr.put(
                JSONObject()
                    .put("name", spec.name)
                    .put("description", spec.description)
                    .put("input_schema", spec.parameters),
            )
        }
        return arr
    }

    fun gemini(tools: List<ToolSpec>): JSONArray {
        val declarations = JSONArray()
        tools.forEach { spec ->
            declarations.put(
                JSONObject()
                    .put("name", spec.name)
                    .put("description", spec.description)
                    .put("parameters", spec.parameters),
            )
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }
}

/**
 * Canonical rendering of tool-aware messages.
 *
 * The loop emits provider-neutral messages (`assistant` with [AiMessage.toolCalls], then
 * `role="tool"` with [AiMessage.toolCallId]); each adapter calls the matching helper to obtain the
 * wire objects its API accepts. Merging matters: Anthropic and Gemini both reject or mishandle a
 * run of consecutive same-role messages, and parallel tool results are exactly that run.
 */
object ToolMessageRenderer {

    /** OpenAI: `assistant.tool_calls[]` and `role:"tool"` messages. */
    fun openAiMessage(message: AiMessage): JSONObject {
        val obj = JSONObject()
        if (message.role == "tool") {
            obj.put("role", "tool")
            obj.put("tool_call_id", message.toolCallId.orEmpty())
            obj.put("content", message.content)
            return obj
        }
        obj.put("role", message.role)
        if (message.toolCalls.isEmpty()) {
            obj.put("content", message.content)
            return obj
        }
        val calls = JSONArray()
        message.toolCalls.forEach { call ->
            calls.put(
                JSONObject()
                    .put("id", call.id)
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", call.name)
                            .put("arguments", call.argumentsJson.ifBlank { "{}" }),
                    ),
            )
        }
        obj.put("tool_calls", calls)
        // OpenAI accepts content:null alongside tool_calls; an empty string is also valid and keeps
        // the intent clear for proxies that are strict about types.
        obj.put("content", message.content.ifBlank { JSONObject.NULL })
        return obj
    }

    /** Anthropic: `tool_use` blocks in an assistant message, `tool_result` blocks in a user message. */
    fun anthropicContentBlocks(message: AiMessage): JSONArray {
        val blocks = JSONArray()
        if (message.role == "tool") {
            blocks.put(
                JSONObject()
                    .put("type", "tool_result")
                    .put("tool_use_id", message.toolCallId.orEmpty())
                    .put("content", message.content),
            )
            return blocks
        }
        if (message.content.isNotBlank()) {
            blocks.put(JSONObject().put("type", "text").put("text", message.content))
        }
        message.toolCalls.forEach { call ->
            blocks.put(
                JSONObject()
                    .put("type", "tool_use")
                    .put("id", call.id)
                    .put("name", call.name)
                    .put("input", parseObjectOrEmpty(call.argumentsJson)),
            )
        }
        return blocks
    }

    /** Gemini: a `functionCall` part in a model message, a `functionResponse` part in a user message. */
    fun geminiParts(message: AiMessage): JSONArray {
        val parts = JSONArray()
        if (message.role == "tool") {
            parts.put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject()
                        .put("name", message.name.orEmpty().ifBlank { "tool" })
                        .put(
                            "response",
                            JSONObject().put("content", message.content),
                        ),
                ),
            )
            return parts
        }
        message.toolCalls.forEach { call ->
            parts.put(
                JSONObject().put(
                    "functionCall",
                    JSONObject()
                        .put("name", call.name)
                        .put("args", parseObjectOrEmpty(call.argumentsJson)),
                ),
            )
        }
        if (message.content.isNotBlank()) {
            parts.put(JSONObject().put("text", message.content))
        }
        return parts
    }

    fun parseObjectOrEmpty(raw: String): JSONObject = try {
        if (raw.isBlank()) JSONObject() else JSONObject(raw)
    } catch (_: Exception) {
        JSONObject()
    }
}

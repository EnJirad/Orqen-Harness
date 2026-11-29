package com.jarves.mh.voice

import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON wire protocol for the Gemini Live API (BidiGenerateContent WebSocket).
 * Verified against the official message schema: `setup` → `setupComplete`, client
 * `realtimeInput.audio` (audio/pcm;rate=16000), server `serverContent` with
 * `modelTurn.parts[].inlineData` (PCM16 24 kHz), `interrupted`, `turnComplete`,
 * `inputTranscription` / `outputTranscription`, `toolCall.functionCalls` answered by
 * `toolResponse.functionResponses`, plus `goAway` and `sessionResumptionUpdate`.
 */
object GeminiLiveProtocol {
    const val INPUT_SAMPLE_RATE = 16_000
    const val OUTPUT_SAMPLE_RATE = 24_000
    const val DEFAULT_HOST = "generativelanguage.googleapis.com"

    fun endpoint(apiKey: String, baseUrl: String = ""): String {
        val host = baseUrl.trim()
            .removePrefix("https://").removePrefix("http://").removePrefix("wss://")
            .substringBefore('/')
            .ifBlank { DEFAULT_HOST }
        val key = java.net.URLEncoder.encode(apiKey, "UTF-8")
        return "wss://$host/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$key"
    }

    fun setupMessage(
        model: String,
        systemInstruction: String,
        voiceName: String? = null,
        resumptionHandle: String? = null,
    ): String {
        val modelName = if (model.startsWith("models/")) model else "models/$model"
        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
        if (!voiceName.isNullOrBlank()) {
            generationConfig.put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)),
                ),
            )
        }
        val setup = JSONObject()
            .put("model", modelName)
            .put("generationConfig", generationConfig)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations())))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put(
                "realtimeInputConfig",
                JSONObject().put(
                    "automaticActivityDetection",
                    JSONObject()
                        .put("disabled", false)
                        .put("prefixPaddingMs", 120)
                        .put("silenceDurationMs", 700),
                ).put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS"),
            )
            .put("sessionResumption", JSONObject().apply { if (!resumptionHandle.isNullOrBlank()) put("handle", resumptionHandle) })
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        return JSONObject().put("setup", setup).toString()
    }

    fun audioMessage(base64Pcm: String): String =
        "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=$INPUT_SAMPLE_RATE\",\"data\":\"$base64Pcm\"}}}"

    fun textMessage(text: String): String =
        JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString()

    fun toolResponse(id: String, name: String, result: String): String {
        val response = JSONObject().put("result", result)
        val fr = JSONObject().put("name", name).put("response", response)
        if (id.isNotBlank()) fr.put("id", id)
        return JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(fr))).toString()
    }

    const val TOOL_TEAM_STATUS = "get_team_status"
    const val TOOL_SEND_TO_MANAGER = "send_instruction_to_manager"
    const val TOOL_STOP_TEAM = "stop_team_work"

    private fun toolDeclarations(): JSONArray = JSONArray()
        .put(
            JSONObject()
                .put("name", TOOL_TEAM_STATUS)
                .put("description", "Returns the REAL current state of the ORQEN AI team: each agent's activity and errors, persisted tasks with status, and the Manager's latest messages. Call this before answering any question about team progress, agents, tasks, errors or completion.")
                .put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject())),
        )
        .put(
            JSONObject()
                .put("name", TOOL_SEND_TO_MANAGER)
                .put("description", "Forwards the owner's request to the existing ORQEN AI Team Manager, which decides how to plan and delegate work to the agents. Use as_task=true for development work (build, create, fix, implement, change code). Use as_task=false for questions or discussion the Manager should answer in team chat.")
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "OBJECT")
                        .put(
                            "properties",
                            JSONObject()
                                .put("instruction", JSONObject().put("type", "STRING").put("description", "The owner's full request, faithfully restated in the owner's language."))
                                .put("as_task", JSONObject().put("type", "BOOLEAN").put("description", "true = development task for the team, false = chat/consultation only.")),
                        )
                        .put("required", JSONArray().put("instruction").put("as_task")),
                ),
        )
        .put(
            JSONObject()
                .put("name", TOOL_STOP_TEAM)
                .put("description", "Stops the team's running work through the existing task engine. ONLY call when the owner explicitly and clearly asks to stop or cancel the team's work. NEVER call because the owner interrupted you, said 'stop talking', 'wait' or 'enough' — those only refer to your speech.")
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", JSONObject().put("owner_confirmed", JSONObject().put("type", "BOOLEAN").put("description", "true only if the owner explicitly asked to stop the team's work.")))
                        .put("required", JSONArray().put("owner_confirmed")),
                ),
        )

    sealed interface ServerEvent {
        data object SetupComplete : ServerEvent
        data class Audio(val base64: String, val mimeType: String) : ServerEvent
        data class InputTranscript(val text: String) : ServerEvent
        data class OutputTranscript(val text: String) : ServerEvent
        data object Interrupted : ServerEvent
        data object TurnComplete : ServerEvent
        data object GenerationComplete : ServerEvent
        data class ToolCall(val id: String, val name: String, val args: JSONObject) : ServerEvent
        data class ToolCallCancellation(val ids: List<String>) : ServerEvent
        data class GoAway(val timeLeft: String) : ServerEvent
        data class ResumptionHandle(val handle: String) : ServerEvent
        data class Error(val message: String) : ServerEvent
    }

    /** Parses one server message into zero or more events (order preserved). */
    fun parse(text: String): List<ServerEvent> {
        val root = runCatching { JSONObject(text) }.getOrElse { return emptyList() }
        val events = ArrayList<ServerEvent>(4)
        if (root.has("setupComplete")) events += ServerEvent.SetupComplete
        root.optJSONObject("serverContent")?.let { sc ->
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                events += ServerEvent.InputTranscript(it)
            }
            if (sc.optBoolean("interrupted", false)) events += ServerEvent.Interrupted
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val mime = inline.optString("mimeType")
                    val data = inline.optString("data")
                    if (data.isNotEmpty() && mime.startsWith("audio/")) events += ServerEvent.Audio(data, mime)
                }
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                events += ServerEvent.OutputTranscript(it)
            }
            if (sc.optBoolean("generationComplete", false)) events += ServerEvent.GenerationComplete
            if (sc.optBoolean("turnComplete", false)) events += ServerEvent.TurnComplete
        }
        root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val c = calls.optJSONObject(i) ?: continue
                events += ServerEvent.ToolCall(c.optString("id"), c.optString("name"), c.optJSONObject("args") ?: JSONObject())
            }
        }
        root.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            events += ServerEvent.ToolCallCancellation((0 until ids.length()).map { ids.optString(it) })
        }
        root.optJSONObject("goAway")?.let { events += ServerEvent.GoAway(it.optString("timeLeft")) }
        root.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            val handle = upd.optString("newHandle")
            if (upd.optBoolean("resumable", true) && handle.isNotBlank()) events += ServerEvent.ResumptionHandle(handle)
        }
        root.optJSONObject("error")?.let { events += ServerEvent.Error(it.optString("message", it.toString())) }
        return events
    }

    /** Picks the best Live-capable model from a `GET /v1beta/models` response body. */
    fun pickLiveModel(modelsJson: String): String? {
        val arr = runCatching { JSONObject(modelsJson).optJSONArray("models") }.getOrNull() ?: return null
        val candidates = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val methods = m.optJSONArray("supportedGenerationMethods") ?: continue
            val supportsBidi = (0 until methods.length()).any { methods.optString(it) == "bidiGenerateContent" }
            if (supportsBidi) candidates += m.optString("name").removePrefix("models/")
        }
        if (candidates.isEmpty()) return null
        fun score(name: String): Int {
            var s = 0
            if (name.contains("native-audio")) s += 40
            if (name.contains("live")) s += 30
            if (name.contains("flash")) s += 10
            if (name.contains("preview") || name.contains("exp")) s -= 3
            return s
        }
        return candidates.maxWithOrNull(compareBy<String> { score(it) }.thenBy { it })
    }
}

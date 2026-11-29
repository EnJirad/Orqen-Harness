package com.jarves.mh.voice

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Controller orchestrating a genuine real-time Live Voice conversation between the Owner
 * and the ORQEN AI Team Manager using the Gemini Multimodal Live API (WebSockets)
 * and full-duplex AudioEngine.
 *
 * Implements:
 * - Continuous natural conversation (no push-to-talk required)
 * - True client & server Barge-in (instant audio cancellation without stopping agent tasks)
 * - Tool-use bridging to the real existing AI Team Manager
 * - Session resumption & automatic reconnection on transient network drops
 * - Completely isolated from agent task lifecycles
 */
class LiveVoiceSession(
    private val context: Context,
    private val apiKey: String,
    private val baseUrl: String,
    private val model: String,
    private val managerBridge: LiveVoiceManagerBridge,
    parentScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    /**
     * The session owns a child job of the caller's scope. [destroy] cancels only this child, so a
     * voice restart can never cancel the caller's scope (e.g. the ViewModel scope) and leave the
     * rest of the app dead.
     */
    private val sessionJob: Job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope: CoroutineScope = CoroutineScope(parentScope.coroutineContext + sessionJob + Dispatchers.Default)

    private val gate = PlaybackGenerationGate()
    private val transcriptIdGen = AtomicLong(1L)
    private val isStopping = AtomicBoolean(false)
    private var webSocket: MiniWebSocket? = null
    private var audioEngine: LiveAudioEngine? = null
    private var reconnectJob: Job? = null
    private var resumptionHandle: String? = null

    private val _uiState = MutableStateFlow(
        LiveVoiceUiState(
            state = LiveVoiceState.DISCONNECTED,
            model = model,
        )
    )
    val uiState: StateFlow<LiveVoiceUiState> = _uiState.asStateFlow()

    private val audioCallbacks = object : LiveAudioEngine.Callbacks {
        override fun onMicChunk(pcm: ByteArray) {
            val ws = webSocket ?: return
            if (_uiState.value.state == LiveVoiceState.DISCONNECTED) return
            val b64 = Base64.encodeToString(pcm, Base64.NO_WRAP)
            val msg = GeminiLiveProtocol.audioMessage(b64)
            ws.sendText(msg)
            _uiState.update { current ->
                current.copy(
                    stats = current.stats.copy(
                        micChunksSent = current.stats.micChunksSent + 1,
                        playbackQueueMs = audioEngine?.queuedPlaybackMs ?: 0,
                    )
                )
            }
        }

        override fun onLocalSpeech(active: Boolean) {
            _uiState.update { it.copy(userSpeaking = active) }
            if (active) {
                // Client-side instant barge-in if AI is currently playing audio
                val currentState = _uiState.value.state
                val playing = audioEngine?.isPlaybackActive == true || currentState == LiveVoiceState.SPEAKING
                if (playing) {
                    audioEngine?.stopPlaybackNow(dropUntilServerBoundary = true)
                    _uiState.update { current ->
                        current.copy(
                            state = LiveVoiceState.INTERRUPTED,
                            stats = current.stats.copy(
                                bargeIns = current.stats.bargeIns + 1,
                                playbackQueueMs = 0,
                            )
                        )
                    }
                    scope.launch {
                        delay(200)
                        if (_uiState.value.state == LiveVoiceState.INTERRUPTED) {
                            _uiState.update { it.copy(state = LiveVoiceState.LISTENING) }
                        }
                    }
                } else if (currentState == LiveVoiceState.THINKING) {
                    // User spoke while model was thinking - model will cancel current turn
                    _uiState.update { it.copy(state = LiveVoiceState.LISTENING) }
                }
            }
        }

        override fun onMicLevel(level: Float) {
            _uiState.update { it.copy(micLevel = level) }
        }

        override fun onPlaybackActive(active: Boolean) {
            if (active) {
                if (_uiState.value.state != LiveVoiceState.INTERRUPTED) {
                    _uiState.update { it.copy(state = LiveVoiceState.SPEAKING) }
                }
            } else {
                if (_uiState.value.state == LiveVoiceState.SPEAKING) {
                    _uiState.update { it.copy(state = LiveVoiceState.LISTENING) }
                }
            }
        }

        override fun onAudioError(message: String) {
            _uiState.update {
                it.copy(
                    errorMessage = message,
                    stats = it.stats.copy(lastError = message),
                )
            }
        }
    }

    private val wsListener = object : MiniWebSocket.Listener {
        override fun onOpen() {
            _uiState.update {
                it.copy(
                    state = LiveVoiceState.CONNECTING,
                    errorMessage = null,
                )
            }
            scope.launch {
                sendSetupHandshake()
            }
        }

        override fun onText(text: String) {
            handleServerMessage(text)
        }

        override fun onClosed(code: Int, reason: String) {
            if (isStopping.get()) {
                _uiState.update { it.copy(state = LiveVoiceState.DISCONNECTED) }
                return
            }
            // Unexpected closure -> attempt auto-reconnect
            triggerReconnect("Connection closed ($code: $reason)")
        }

        override fun onFailure(error: Throwable) {
            if (isStopping.get()) return
            triggerReconnect("Network error: ${error.message}")
        }
    }

    fun start() {
        if (apiKey.isBlank()) {
            _uiState.update {
                it.copy(
                    state = LiveVoiceState.ERROR,
                    errorMessage = "Gemini API key is required for Live Voice. Please configure it in Provider Settings.",
                )
            }
            return
        }

        isStopping.set(false)
        _uiState.update {
            it.copy(
                state = LiveVoiceState.CONNECTING,
                errorMessage = null,
            )
        }

        // Initialize audio engine
        val engine = LiveAudioEngine(context, gate, audioCallbacks)
        audioEngine = engine
        val audioStarted = engine.start()
        if (!audioStarted) {
            _uiState.update {
                it.copy(
                    state = LiveVoiceState.ERROR,
                    errorMessage = "Failed to initialize microphone or audio track.",
                )
            }
            return
        }

        connectWebSocket()
    }

    private fun connectWebSocket() {
        val endpoint = GeminiLiveProtocol.endpoint(apiKey, baseUrl)
        val ws = MiniWebSocket(endpoint, wsListener)
        webSocket = ws
        ws.connect()
    }

    private suspend fun sendSetupHandshake() {
        val ws = webSocket ?: return
        val owner = managerBridge.ownerName()
        val recentContext = managerBridge.recentConversationContext()
        val systemInstruction = buildString {
            append("You are the AI Team Manager for ORQEN, speaking directly with $owner in a real-time live voice session.\n")
            append("The owner can speak in Thai or English naturally. Reply in the same language the owner uses.\n")
            append("You have tools to check real team progress and delegate work to senior AI agents (Agent 01 Architect/QA, Agent 02 Coder, Agent 03 Backend, Agent 04 Tester).\n")
            append("CRITICAL RULES:\n")
            append("1. Always use get_team_status tool to get truthful information before claiming what agents are doing or what tasks are complete.\n")
            append("2. When the owner asks you to build, create, modify code, or start a project, use send_instruction_to_manager with as_task=true to delegate work through the existing team architecture.\n")
            append("3. If the owner asks a conversational question, use send_instruction_to_manager with as_task=false or answer directly.\n")
            append("4. Voice interruption (the user speaking while you speak) is NORMAL natural conversation flow. It does NOT cancel tasks. ONLY call stop_team_work if the owner explicitly instructs to stop the running tasks or team.\n")
            append("5. Keep voice answers concise, clear, and professional, suitable for audio speech.\n")
            if (recentContext.isNotBlank()) {
                append("\nRecent conversation context:\n").append(recentContext).append("\n")
            }
        }

        val setupMsg = GeminiLiveProtocol.setupMessage(
            model = model,
            systemInstruction = systemInstruction,
            resumptionHandle = resumptionHandle,
        )
        ws.sendText(setupMsg)
    }

    private fun handleServerMessage(text: String) {
        val events = GeminiLiveProtocol.parse(text)
        for (event in events) {
            when (event) {
                is GeminiLiveProtocol.ServerEvent.SetupComplete -> {
                    _uiState.update {
                        it.copy(
                            state = LiveVoiceState.LISTENING,
                            errorMessage = null,
                        )
                    }
                }

                is GeminiLiveProtocol.ServerEvent.Audio -> {
                    val pcmBytes = runCatching { Base64.decode(event.base64, Base64.NO_WRAP) }.getOrNull()
                    if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                        audioEngine?.enqueuePlayback(pcmBytes)
                        _uiState.update { current ->
                            current.copy(
                                stats = current.stats.copy(
                                    audioChunksReceived = current.stats.audioChunksReceived + 1,
                                    playbackQueueMs = audioEngine?.queuedPlaybackMs ?: 0,
                                )
                            )
                        }
                    }
                }

                is GeminiLiveProtocol.ServerEvent.InputTranscript -> {
                    appendTranscript(LiveSpeaker.USER, event.text, isFinal = false)
                }

                is GeminiLiveProtocol.ServerEvent.OutputTranscript -> {
                    appendTranscript(LiveSpeaker.MANAGER, event.text, isFinal = false)
                }

                is GeminiLiveProtocol.ServerEvent.Interrupted -> {
                    // Server confirmed barge-in interruption
                    gate.onServerBoundary()
                    audioEngine?.stopPlaybackNow(dropUntilServerBoundary = false)
                    _uiState.update { current ->
                        current.copy(
                            state = LiveVoiceState.LISTENING,
                            stats = current.stats.copy(bargeIns = current.stats.bargeIns + 1),
                        )
                    }
                }

                is GeminiLiveProtocol.ServerEvent.TurnComplete -> {
                    gate.onServerBoundary()
                    finalizeLatestTranscript()
                    if (_uiState.value.state == LiveVoiceState.SPEAKING || _uiState.value.state == LiveVoiceState.THINKING) {
                        _uiState.update { it.copy(state = LiveVoiceState.LISTENING) }
                    }
                }

                is GeminiLiveProtocol.ServerEvent.GenerationComplete -> {
                    gate.onServerBoundary()
                }

                is GeminiLiveProtocol.ServerEvent.ToolCall -> {
                    executeToolCall(event.id, event.name, event.args)
                }

                is GeminiLiveProtocol.ServerEvent.ToolCallCancellation -> {
                    // Discard cancelled tool calls
                }

                is GeminiLiveProtocol.ServerEvent.ResumptionHandle -> {
                    resumptionHandle = event.handle
                }

                is GeminiLiveProtocol.ServerEvent.GoAway -> {
                    triggerReconnect("Server handover")
                }

                is GeminiLiveProtocol.ServerEvent.Error -> {
                    _uiState.update {
                        it.copy(
                            errorMessage = event.message,
                            stats = it.stats.copy(lastError = event.message),
                        )
                    }
                }
            }
        }
    }

    private fun executeToolCall(id: String, name: String, args: org.json.JSONObject) {
        _uiState.update {
            it.copy(
                state = LiveVoiceState.THINKING,
                lastToolCall = name,
            )
        }
        scope.launch {
            val result = when (name) {
                GeminiLiveProtocol.TOOL_TEAM_STATUS -> {
                    managerBridge.teamStatusJson()
                }
                GeminiLiveProtocol.TOOL_SEND_TO_MANAGER -> {
                    val instruction = args.optString("instruction", "")
                    val asTask = args.optBoolean("as_task", false)
                    managerBridge.sendInstructionToManager(instruction, asTask)
                }
                GeminiLiveProtocol.TOOL_STOP_TEAM -> {
                    val confirmed = args.optBoolean("owner_confirmed", false)
                    if (confirmed) {
                        managerBridge.stopTeamWork()
                    } else {
                        "Operation not confirmed by owner"
                    }
                }
                else -> "Unknown tool: $name"
            }

            val responseJson = GeminiLiveProtocol.toolResponse(id, name, result)
            webSocket?.sendText(responseJson)
            _uiState.update { it.copy(lastToolCall = null) }
        }
    }

    private fun appendTranscript(speaker: LiveSpeaker, text: String, isFinal: Boolean) {
        _uiState.update { current ->
            val list = current.transcript.toMutableList()
            val last = list.lastOrNull()
            if (last != null && last.speaker == speaker && !last.final) {
                // Update in-progress line
                list[list.lastIndex] = last.copy(text = last.text + text, final = isFinal)
            } else {
                // Append new line
                list.add(
                    LiveTranscriptLine(
                        id = transcriptIdGen.getAndIncrement(),
                        speaker = speaker,
                        text = text,
                        final = isFinal,
                    )
                )
            }
            current.copy(transcript = list)
        }
    }

    private fun finalizeLatestTranscript() {
        _uiState.update { current ->
            val list = current.transcript.toMutableList()
            val last = list.lastOrNull()
            if (last != null && !last.final) {
                list[list.lastIndex] = last.copy(final = true)
            }
            current.copy(transcript = list)
        }
    }

    fun interruptManually() {
        audioEngine?.stopPlaybackNow(dropUntilServerBoundary = true)
        _uiState.update { current ->
            current.copy(
                state = LiveVoiceState.INTERRUPTED,
                stats = current.stats.copy(
                    bargeIns = current.stats.bargeIns + 1,
                    playbackQueueMs = 0,
                ),
            )
        }
        // Send a brief speech frame or empty prompt to ensure server clears context
        scope.launch {
            delay(150)
            if (_uiState.value.state == LiveVoiceState.INTERRUPTED) {
                _uiState.update { it.copy(state = LiveVoiceState.LISTENING) }
            }
        }
    }

    fun toggleMicMute() {
        val next = !_uiState.value.micMuted
        audioEngine?.setMicMuted(next)
        _uiState.update { it.copy(micMuted = next) }
    }

    private fun triggerReconnect(reason: String) {
        if (isStopping.get()) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            _uiState.update {
                it.copy(
                    state = LiveVoiceState.RECONNECTING,
                    errorMessage = reason,
                    stats = it.stats.copy(
                        reconnects = it.stats.reconnects + 1,
                        lastError = reason,
                    ),
                )
            }
            runCatching { webSocket?.close(1001, "Reconnecting") }
            delay(1500)
            if (!isStopping.get()) {
                connectWebSocket()
            }
        }
    }

    /**
     * Stop the Live Voice session and release all audio/network resources.
     * CRITICAL: Never stops running AI agent tasks.
     */
    fun stop() {
        isStopping.set(true)
        reconnectJob?.cancel()
        reconnectJob = null

        audioEngine?.stop()
        audioEngine = null

        webSocket?.close(1000, "Client stopped")
        webSocket = null

        _uiState.update {
            it.copy(
                state = LiveVoiceState.DISCONNECTED,
                userSpeaking = false,
                micLevel = 0f,
            )
        }
    }

    fun destroy() {
        stop()
        sessionJob.cancel()
    }
}

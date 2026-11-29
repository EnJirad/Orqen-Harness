package com.jarves.mh.voice

/** Real connection/audio states of a Live Voice session. Never simulated by the UI. */
enum class LiveVoiceState {
    DISCONNECTED,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
    INTERRUPTED,
    RECONNECTING,
    ERROR,
}

enum class LiveSpeaker { USER, MANAGER, SYSTEM }

data class LiveTranscriptLine(
    val id: Long,
    val speaker: LiveSpeaker,
    val text: String,
    val final: Boolean,
)

/** Audio / network pipeline health counters (diagnostics). */
data class LiveAudioStats(
    val micChunksSent: Long = 0,
    val audioChunksReceived: Long = 0,
    val audioChunksDropped: Long = 0,
    val playbackQueueMs: Int = 0,
    val bargeIns: Int = 0,
    val reconnects: Int = 0,
    val lastError: String? = null,
)

data class LiveVoiceUiState(
    val state: LiveVoiceState = LiveVoiceState.DISCONNECTED,
    val micMuted: Boolean = false,
    val userSpeaking: Boolean = false,
    val micLevel: Float = 0f,
    val model: String = "",
    val transcript: List<LiveTranscriptLine> = emptyList(),
    val errorMessage: String? = null,
    val stats: LiveAudioStats = LiveAudioStats(),
    val lastToolCall: String? = null,
)

/**
 * Bridge to the EXISTING AI Team Manager. The Live Voice session never plans or executes
 * work itself; it only reads real team state and forwards instructions to the Manager.
 */
interface LiveVoiceManagerBridge {
    /** Real snapshot of the team: agents, persisted tasks, recent Manager messages (JSON text). */
    suspend fun teamStatusJson(): String

    /** Forwards the owner's instruction to the existing Manager via the team chat pipeline. */
    suspend fun sendInstructionToManager(instruction: String, asTask: Boolean): String

    /** Explicit owner-requested stop through the existing task engine. */
    suspend fun stopTeamWork(): String

    /** Recent text conversation so voice continues the same context. */
    suspend fun recentConversationContext(): String

    fun ownerName(): String
}

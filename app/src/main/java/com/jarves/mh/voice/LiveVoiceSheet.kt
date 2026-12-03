package com.jarves.mh.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dedicated Live Voice UI for genuine real-time conversation between User and AI Team Manager.
 *
 * Provides:
 * - Unambiguous visual indicators for all 8 states (Listening, Speaking, Thinking, Interrupted, etc.)
 * - Reactive mic visualizer & waveform animations
 * - Instant Barge-in button (user can also just speak to interrupt)
 * - Live real-time transcript
 * - Clean, distraction-free modern interface with zero ANR or main-thread overhead
 */
@Composable
fun LiveVoiceSheet(
    uiState: LiveVoiceUiState,
    onInterrupt: () -> Unit,
    onToggleMute: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.transcript.size) {
        if (uiState.transcript.isNotEmpty()) {
            listState.animateScrollToItem(uiState.transcript.lastIndex)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Header bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(stateColor(uiState.state)),
                    )
                    Column {
                        Text(
                            text = "Live Voice · AI Team Manager",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = uiState.model.ifBlank { "Gemini Multimodal Live" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                IconButton(
                    onClick = onDisconnect,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Live Voice",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // State Badge
            StateBadge(state = uiState.state, toolCall = uiState.lastToolCall)

            Spacer(Modifier.height(20.dp))

            // Center Visualizer / Waveform
            VoiceVisualizer(
                state = uiState.state,
                micLevel = uiState.micLevel,
                userSpeaking = uiState.userSpeaking,
                micMuted = uiState.micMuted,
                onInterrupt = onInterrupt,
            )

            Spacer(Modifier.height(12.dp))

            // State Description / Subtitle
            Text(
                text = stateDescription(uiState.state, uiState.micMuted, uiState.lastToolCall),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )

            if (uiState.errorMessage != null && uiState.state == LiveVoiceState.ERROR) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = uiState.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onReconnect,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Retry Connection")
                }
            }

            Spacer(Modifier.height(16.dp))

            // Real-time Transcript Area
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                if (uiState.transcript.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Speech transcript will appear here.\nYou can talk to the Team Manager naturally in Thai or English.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(uiState.transcript, key = { it.id }) { line ->
                            TranscriptBubble(line)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Bottom Action Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Mic Mute Toggle
                OutlinedButton(
                    onClick = onToggleMute,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.size(54.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Icon(
                        imageVector = if (uiState.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = if (uiState.micMuted) "Unmute Mic" else "Mute Mic",
                        tint = if (uiState.micMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }

                // Barge-in (Interrupt AI) Button - Highlighted when AI is speaking
                val canInterrupt = uiState.state == LiveVoiceState.SPEAKING || uiState.state == LiveVoiceState.THINKING
                Button(
                    onClick = onInterrupt,
                    enabled = canInterrupt,
                    shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (canInterrupt) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (canInterrupt) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    modifier = Modifier.height(54.dp),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Interrupt", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Interrupt AI",
                        fontWeight = FontWeight.Bold,
                    )
                }

                // End Call Button
                Button(
                    onClick = onDisconnect,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.size(54.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "End Call",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun VoiceVisualizer(
    state: LiveVoiceState,
    micLevel: Float,
    userSpeaking: Boolean,
    micMuted: Boolean,
    onInterrupt: () -> Unit,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseScale",
    )

    val scale = when {
        state == LiveVoiceState.SPEAKING -> pulseScale
        userSpeaking -> 1f + (micLevel * 0.4f).coerceIn(0f, 0.5f)
        state == LiveVoiceState.THINKING -> pulseScale * 0.95f
        else -> 1f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(140.dp)
            .clickable(enabled = state == LiveVoiceState.SPEAKING, onClick = onInterrupt),
    ) {
        // Outer glow ripple
        Box(
            modifier = Modifier
                .size(130.dp)
                .scale(scale)
                .clip(RoundedCornerShape(30.dp))
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            stateColor(state).copy(alpha = 0.35f),
                            Color.Transparent,
                        )
                    )
                ),
        )

        // Center orb
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(90.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(stateColor(state))
                .border(2.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(24.dp)),
        ) {
            when (state) {
                LiveVoiceState.SPEAKING -> {
                    Icon(
                        imageVector = Icons.Default.VolumeUp,
                        contentDescription = "AI Speaking",
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                }
                LiveVoiceState.THINKING -> {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.size(36.dp),
                        strokeWidth = 3.dp,
                    )
                }
                LiveVoiceState.INTERRUPTED -> {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Interrupted",
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                }
                else -> {
                    Icon(
                        imageVector = if (micMuted) Icons.Default.MicOff else Icons.Default.GraphicEq,
                        contentDescription = "Mic",
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StateBadge(state: LiveVoiceState, toolCall: String?) {
    val text = when (state) {
        LiveVoiceState.DISCONNECTED -> "DISCONNECTED"
        LiveVoiceState.CONNECTING -> "CONNECTING"
        LiveVoiceState.LISTENING -> "LISTENING"
        LiveVoiceState.THINKING -> if (toolCall != null) "EXECUTING $toolCall" else "THINKING"
        LiveVoiceState.SPEAKING -> "SPEAKING"
        LiveVoiceState.INTERRUPTED -> "INTERRUPTED"
        LiveVoiceState.RECONNECTING -> "RECONNECTING"
        LiveVoiceState.ERROR -> "ERROR"
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = stateColor(state).copy(alpha = 0.15f),
        border = androidx.compose.foundation.BorderStroke(1.dp, stateColor(state).copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(stateColor(state)),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = stateColor(state),
            )
        }
    }
}

@Composable
private fun TranscriptBubble(line: LiveTranscriptLine) {
    val isUser = line.speaker == LiveSpeaker.USER
    val alignment = if (isUser) Alignment.End else Alignment.Start
    val bg = if (isUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (isUser) "You" else "Team Manager",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
            if (!line.final) {
                Text(
                    text = "…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = bg,
        ) {
            Text(
                text = line.text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

private fun stateColor(state: LiveVoiceState): Color = when (state) {
    LiveVoiceState.DISCONNECTED -> Color(0xFF9E9E9E)
    LiveVoiceState.CONNECTING -> Color(0xFFFFB300)
    LiveVoiceState.LISTENING -> Color(0xFF00C853)
    LiveVoiceState.THINKING -> Color(0xFF2979FF)
    LiveVoiceState.SPEAKING -> Color(0xFF7C4DFF)
    LiveVoiceState.INTERRUPTED -> Color(0xFFFF5252)
    LiveVoiceState.RECONNECTING -> Color(0xFFFF9100)
    LiveVoiceState.ERROR -> Color(0xFFD50000)
}

private fun stateDescription(state: LiveVoiceState, micMuted: Boolean, toolCall: String?): String = when {
    micMuted -> "Microphone is muted. Tap the mic button to unmute."
    state == LiveVoiceState.LISTENING -> "Listening... You can speak naturally in Thai or English."
    state == LiveVoiceState.SPEAKING -> "AI Manager is speaking. Tap anywhere or simply speak to interrupt (Barge-in)."
    state == LiveVoiceState.THINKING -> if (toolCall != null) "Manager is calling tool '$toolCall'..." else "Manager is thinking..."
    state == LiveVoiceState.INTERRUPTED -> "Interrupted obsolete speech. Listening to you now..."
    state == LiveVoiceState.CONNECTING -> "Connecting to Gemini Multimodal Live API..."
    state == LiveVoiceState.RECONNECTING -> "Connection interrupted. Reconnecting automatically..."
    state == LiveVoiceState.ERROR -> "Connection error occurred."
    else -> "Ready to converse."
}

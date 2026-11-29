package com.jarves.mh.voice

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Lightweight energy-based Voice Activity Detector with an adaptive noise floor and
 * attack/hangover smoothing. Runs on the capture thread (O(n) per 20 ms frame, no allocations).
 *
 * Used locally for instant barge-in (stop playback before the server round-trip) and for UI
 * state. The Gemini Live server performs its own authoritative VAD on the same audio stream.
 */
class VoiceActivityDetector(
    private val frameMs: Int = 20,
    private val attackMs: Int = 160,
    private val hangoverMs: Int = 600,
    private val minRms: Double = 450.0,
    private val snrFactor: Double = 3.0,
) {
    private var noiseFloor = 200.0
    private var speechRunMs = 0
    private var silenceRunMs = 0
    var isSpeech: Boolean = false
        private set
    var lastRms: Double = 0.0
        private set

    /** Raises the decision threshold while the AI is speaking, to ignore residual echo. */
    var echoGuard: Boolean = false

    fun reset() {
        noiseFloor = 200.0
        speechRunMs = 0
        silenceRunMs = 0
        isSpeech = false
        lastRms = 0.0
    }

    /** Feed one PCM16 little-endian mono frame. Returns the current speech decision. */
    fun process(pcm: ByteArray, offset: Int = 0, length: Int = pcm.size): Boolean {
        val rms = rms(pcm, offset, length)
        lastRms = rms
        val factor = if (echoGuard) snrFactor * 1.8 else snrFactor
        val threshold = max(minRms * (if (echoGuard) 1.6 else 1.0), noiseFloor * factor)
        val voiced = rms > threshold
        if (!voiced) {
            // Track the noise floor only during non-speech frames (slow rise, fast fall).
            noiseFloor = if (rms < noiseFloor) noiseFloor * 0.90 + rms * 0.10 else noiseFloor * 0.995 + rms * 0.005
            noiseFloor = noiseFloor.coerceIn(50.0, 4000.0)
        }
        if (voiced) {
            speechRunMs += frameMs
            silenceRunMs = 0
            if (!isSpeech && speechRunMs >= attackMs) isSpeech = true
        } else {
            silenceRunMs += frameMs
            if (speechRunMs > 0 && !isSpeech) speechRunMs = max(0, speechRunMs - frameMs)
            if (isSpeech && silenceRunMs >= hangoverMs) {
                isSpeech = false
                speechRunMs = 0
            }
        }
        return isSpeech
    }

    companion object {
        fun rms(pcm: ByteArray, offset: Int = 0, length: Int = pcm.size): Double {
            val samples = length / 2
            if (samples == 0) return 0.0
            var sum = 0.0
            var i = offset
            val end = offset + samples * 2
            while (i < end) {
                val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
                sum += s * s
                i += 2
            }
            return sqrt(sum / samples)
        }
    }
}

/**
 * Playback generation gate. Every AI response is tagged with the generation that was current
 * when its audio arrived. Barge-in calls [invalidate], which bumps the generation so any queued
 * or late-arriving chunks of the obsolete response are discarded and can never restart playback.
 *
 * After a local barge-in the gate also enters "drop until boundary" mode: server audio is
 * discarded until the server confirms the turn ended ([onServerBoundary], triggered by
 * `interrupted` or `turnComplete`), so late packets of the cancelled turn cannot slip through.
 */
class PlaybackGenerationGate {
    @Volatile
    var generation: Long = 0L
        private set

    @Volatile
    var droppingUntilBoundary: Boolean = false
        private set

    @Synchronized
    fun invalidate(dropUntilServerBoundary: Boolean): Long {
        generation += 1
        if (dropUntilServerBoundary) droppingUntilBoundary = true
        return generation
    }

    @Synchronized
    fun onServerBoundary() {
        droppingUntilBoundary = false
    }

    /** Returns the generation to tag an incoming chunk with, or null when it must be dropped. */
    fun admit(): Long? = if (droppingUntilBoundary) null else generation

    fun isCurrent(tag: Long): Boolean = tag == generation && !droppingUntilBoundary
}

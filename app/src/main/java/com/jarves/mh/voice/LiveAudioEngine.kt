package com.jarves.mh.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full-duplex audio engine for Live Voice.
 *
 * - Capture: AudioRecord, VOICE_COMMUNICATION source (platform AEC/AGC), 16 kHz PCM16 mono,
 *   20 ms frames on a dedicated urgent-audio thread. Frames are batched into 100 ms chunks.
 * - Playback: AudioTrack streaming, 24 kHz PCM16 mono, fed from a BOUNDED queue on its own
 *   thread. Every chunk carries a generation tag; [stopPlaybackNow] invalidates the generation,
 *   clears the queue and flushes the track so obsolete audio stops within one write period.
 *
 * Nothing here touches the main thread.
 */
class LiveAudioEngine(
    context: Context,
    private val gate: PlaybackGenerationGate,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        /** 100 ms of 16 kHz PCM16 mic audio ready to stream. */
        fun onMicChunk(pcm: ByteArray)
        /** Local VAD speech start/stop transitions (capture thread). */
        fun onLocalSpeech(active: Boolean)
        fun onMicLevel(level: Float)
        /** Playback became audible (true) or drained/stopped (false). */
        fun onPlaybackActive(active: Boolean)
        fun onAudioError(message: String)
    }

    private class Chunk(val generation: Long, val pcm: ByteArray)

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vad = VoiceActivityDetector()
    private val running = AtomicBoolean(false)
    private val micMuted = AtomicBoolean(false)
    private val playbackActive = AtomicBoolean(false)
    // ~6 s of 24 kHz PCM16 audio at typical 40 ms server chunks; overflow drops the oldest.
    private val playQueue = ArrayBlockingQueue<Chunk>(MAX_QUEUED_CHUNKS)
    private val queuedBytes = AtomicInteger(0)
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private var focusRequest: AudioFocusRequest? = null
    @Volatile var droppedChunks: Long = 0
        private set

    val queuedPlaybackMs: Int get() = queuedBytes.get() * 1000 / (GeminiLiveProtocol.OUTPUT_SAMPLE_RATE * 2)
    val isPlaybackActive: Boolean get() = playbackActive.get()

    fun setMicMuted(muted: Boolean) = micMuted.set(muted)

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            requestFocus()
            val minRec = AudioRecord.getMinBufferSize(
                GeminiLiveProtocol.INPUT_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                GeminiLiveProtocol.INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minRec, FRAME_BYTES * 10),
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                throw IllegalStateException("Microphone unavailable")
            }
            record = rec
            if (AcousticEchoCanceler.isAvailable()) aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            if (NoiseSuppressor.isAvailable()) ns = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()

            val minPlay = AudioTrack.getMinBufferSize(
                GeminiLiveProtocol.OUTPUT_SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            val tr = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(GeminiLiveProtocol.OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                // Small device buffer keeps barge-in latency low (obsolete audio already handed
                // to the HAL is at most ~1 buffer long and is flushed on interruption).
                .setBufferSizeInBytes(maxOf(minPlay, OUTPUT_SAMPLE_BYTES_PER_MS * 120))
                .setSessionId(rec.audioSessionId)
                .build()
            track = tr
            tr.play()
            rec.startRecording()
            captureThread = Thread({ captureLoop() }, "orqen-live-capture").apply { isDaemon = true; start() }
            playbackThread = Thread({ playbackLoop() }, "orqen-live-playback").apply { isDaemon = true; start() }
            true
        } catch (err: Throwable) {
            callbacks.onAudioError(err.message ?: err.javaClass.simpleName)
            stop()
            false
        }
    }

    /** Enqueue decoded 24 kHz PCM for playback (network thread). */
    fun enqueuePlayback(pcm: ByteArray) {
        val tag = gate.admit()
        if (tag == null || !running.get()) {
            droppedChunks++
            return
        }
        val chunk = Chunk(tag, pcm)
        while (!playQueue.offer(chunk)) {
            // Bounded: drop the oldest chunk rather than growing memory during long sessions.
            playQueue.poll()?.let { queuedBytes.addAndGet(-it.pcm.size) }
            droppedChunks++
        }
        queuedBytes.addAndGet(pcm.size)
    }

    /**
     * Barge-in: stop obsolete audio immediately. Invalidates the generation so late packets are
     * discarded, clears queued chunks and flushes data already written to the AudioTrack.
     */
    fun stopPlaybackNow(dropUntilServerBoundary: Boolean) {
        gate.invalidate(dropUntilServerBoundary)
        playQueue.clear()
        queuedBytes.set(0)
        track?.let { t ->
            runCatching {
                t.pause()
                t.flush()
                t.play()
            }
        }
        setPlaybackActive(false)
    }

    fun stop() {
        running.set(false)
        playQueue.clear()
        queuedBytes.set(0)
        captureThread?.let { runCatching { it.join(400) } }
        playbackThread?.let { it.interrupt(); runCatching { it.join(400) } }
        captureThread = null
        playbackThread = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        aec = null
        ns = null
        runCatching { track?.pause(); track?.flush(); track?.stop() }
        runCatching { track?.release() }
        track = null
        abandonFocus()
        setPlaybackActive(false)
        vad.reset()
    }

    private fun captureLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frame = ByteArray(FRAME_BYTES)
        val batch = ByteArray(FRAME_BYTES * FRAMES_PER_CHUNK)
        var batchFill = 0
        var lastSpeech = false
        var levelCounter = 0
        while (running.get()) {
            val rec = record ?: break
            var read = 0
            while (read < FRAME_BYTES && running.get()) {
                val n = rec.read(frame, read, FRAME_BYTES - read)
                if (n < 0) {
                    callbacks.onAudioError("Microphone read failed ($n)")
                    return
                }
                read += n
            }
            if (!running.get()) break
            if (micMuted.get()) java.util.Arrays.fill(frame, 0)
            vad.echoGuard = playbackActive.get()
            val speech = vad.process(frame)
            if (speech != lastSpeech) {
                lastSpeech = speech
                callbacks.onLocalSpeech(speech)
            }
            if (++levelCounter >= 5) { // ~10 Hz UI level updates
                levelCounter = 0
                callbacks.onMicLevel((vad.lastRms / 6000.0).coerceIn(0.0, 1.0).toFloat())
            }
            System.arraycopy(frame, 0, batch, batchFill, FRAME_BYTES)
            batchFill += FRAME_BYTES
            if (batchFill == batch.size) {
                callbacks.onMicChunk(batch.copyOf())
                batchFill = 0
            }
        }
    }

    private fun playbackLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        while (running.get()) {
            val chunk = try {
                playQueue.poll(120, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            }
            if (chunk == null) {
                if (playbackActive.get() && playQueue.isEmpty()) setPlaybackActive(false)
                continue
            }
            queuedBytes.addAndGet(-chunk.pcm.size)
            if (!gate.isCurrent(chunk.generation)) {
                droppedChunks++
                continue
            }
            setPlaybackActive(true)
            val t = track ?: break
            // Write in ~20 ms slices so an interruption is honoured between slices.
            var off = 0
            val slice = OUTPUT_SAMPLE_BYTES_PER_MS * 20
            while (off < chunk.pcm.size && running.get()) {
                if (!gate.isCurrent(chunk.generation)) break
                val len = minOf(slice, chunk.pcm.size - off)
                val w = t.write(chunk.pcm, off, len)
                if (w < 0) {
                    callbacks.onAudioError("Audio playback failed ($w)")
                    break
                }
                off += w
            }
        }
    }

    private fun setPlaybackActive(active: Boolean) {
        if (playbackActive.getAndSet(active) != active) callbacks.onPlaybackActive(active)
    }

    private fun requestFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    // Another app (e.g. a phone call) took audio focus: silence our output.
                    stopPlaybackNow(dropUntilServerBoundary = true)
                }
            }
            .build()
        focusRequest = req
        audioManager.requestAudioFocus(req)
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    companion object {
        private const val FRAME_MS = 20
        const val FRAME_BYTES = GeminiLiveProtocol.INPUT_SAMPLE_RATE / 1000 * FRAME_MS * 2 // 640
        const val FRAMES_PER_CHUNK = 5 // 100 ms per network message
        private const val OUTPUT_SAMPLE_BYTES_PER_MS = GeminiLiveProtocol.OUTPUT_SAMPLE_RATE / 1000 * 2 // 48
        private const val MAX_QUEUED_CHUNKS = 160
    }
}

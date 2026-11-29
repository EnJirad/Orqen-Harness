package com.jarves.mh.voice

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal, dependency-free RFC 6455 WebSocket client (text + binary frames, ping/pong,
 * fragmentation, close handshake). Used by the Live Voice session so the APK does not need
 * an extra networking stack. All I/O happens on a dedicated reader thread; [sendText] is
 * thread-safe and must never be called from the main thread (it performs socket writes).
 */
class MiniWebSocket(
    private val url: String,
    private val listener: Listener,
    private val connectTimeoutMs: Int = 15_000,
    private val maxMessageBytes: Int = 8 * 1024 * 1024,
) {
    interface Listener {
        fun onOpen()
        fun onText(text: String)
        fun onClosed(code: Int, reason: String)
        fun onFailure(error: Throwable)
    }

    private val random = SecureRandom()
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)
    private var socket: Socket? = null
    private var output: OutputStream? = null
    private var readerThread: Thread? = null

    /** Opens the connection on a background thread. Callbacks are delivered on that thread. */
    fun connect() {
        val t = Thread({ runConnection() }, "orqen-live-ws")
        t.isDaemon = true
        readerThread = t
        t.start()
    }

    fun sendText(text: String): Boolean {
        if (closed.get()) return false
        return runCatching {
            writeFrame(OP_TEXT, text.toByteArray(Charsets.UTF_8))
            true
        }.getOrElse { err ->
            fail(err)
            false
        }
    }

    fun close(code: Int = 1000, reason: String = "") {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            val reasonBytes = reason.toByteArray(Charsets.UTF_8).take(120).toByteArray()
            val payload = ByteArray(2 + reasonBytes.size)
            payload[0] = (code shr 8).toByte()
            payload[1] = code.toByte()
            System.arraycopy(reasonBytes, 0, payload, 2, reasonBytes.size)
            writeFrame(OP_CLOSE, payload)
        }
        runCatching { socket?.close() }
    }

    private fun runConnection() {
        try {
            val uri = URI(url)
            val secure = uri.scheme.equals("wss", ignoreCase = true)
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            val host = uri.host ?: throw IOException("Invalid WebSocket host")
            val raw = Socket()
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
            val s: Socket = if (secure) {
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, host, port, true) as SSLSocket
                runCatching {
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName(host))
                    params.endpointIdentificationAlgorithm = "HTTPS"
                    ssl.sslParameters = params
                }
                ssl.startHandshake()
                ssl
            } else raw
            socket = s
            // Read timeout doubles as a dead-connection detector; the server streams
            // continuously while a session is active and we send audio every 100 ms.
            s.soTimeout = 45_000
            val out = s.getOutputStream()
            output = out
            val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
            handshake(uri, host, port, secure, out, input)
            if (closed.get()) return
            listener.onOpen()
            readLoop(input)
        } catch (err: Throwable) {
            fail(err)
        }
    }

    private fun handshake(uri: URI, host: String, port: Int, secure: Boolean, out: OutputStream, input: InputStream) {
        val keyBytes = ByteArray(16).also(random::nextBytes)
        val key = Base64.getEncoder().encodeToString(keyBytes)
        val path = buildString {
            append(uri.rawPath.ifBlank { "/" })
            if (!uri.rawQuery.isNullOrBlank()) append('?').append(uri.rawQuery)
        }
        val defaultPort = (secure && port == 443) || (!secure && port == 80)
        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append(if (defaultPort) "" else ":$port").append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("User-Agent: ORQEN-LiveVoice/1.0\r\n")
            append("\r\n")
        }
        synchronized(writeLock) {
            out.write(request.toByteArray(Charsets.US_ASCII))
            out.flush()
        }
        val statusLine = readHttpLine(input)
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readHttpLine(input)
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        if (!statusLine.contains(" 101")) {
            throw IOException("WebSocket upgrade rejected: $statusLine")
        }
        val expected = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + WS_GUID).toByteArray(Charsets.US_ASCII)),
        )
        if (headers["sec-websocket-accept"] != expected) {
            throw IOException("WebSocket accept key mismatch")
        }
    }

    private fun readHttpLine(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Connection closed during handshake")
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) throw IOException("Handshake header too long")
        }
        return sb.toString()
    }

    private fun readLoop(input: InputStream) {
        val message = ByteArrayOutputStream()
        var messageOpcode = -1
        while (!closed.get()) {
            val b0 = input.read()
            if (b0 < 0) throw IOException("Connection closed by peer")
            val b1 = readByte(input)
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                len = ((readByte(input) shl 8) or readByte(input)).toLong()
            } else if (len == 127L) {
                len = 0L
                repeat(8) { len = (len shl 8) or readByte(input).toLong() }
            }
            if (len < 0 || len > maxMessageBytes) throw IOException("WebSocket frame too large: $len")
            val mask = if (masked) ByteArray(4).also { readFully(input, it) } else null
            val payload = ByteArray(len.toInt())
            readFully(input, payload)
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()

            when (opcode) {
                OP_CONT, OP_TEXT, OP_BINARY -> {
                    if (opcode != OP_CONT) {
                        message.reset()
                        messageOpcode = opcode
                    }
                    if (message.size() + payload.size > maxMessageBytes) throw IOException("WebSocket message too large")
                    message.write(payload)
                    if (fin) {
                        // Gemini Live sends JSON as text, but some deployments deliver the same
                        // JSON in binary frames. Both are decoded as UTF-8 JSON text.
                        val bytes = message.toByteArray()
                        message.reset()
                        if (messageOpcode == OP_TEXT || messageOpcode == OP_BINARY) {
                            listener.onText(String(bytes, Charsets.UTF_8))
                        }
                        messageOpcode = -1
                    }
                }
                OP_PING -> runCatching { writeFrame(OP_PONG, payload) }
                OP_PONG -> Unit
                OP_CLOSE -> {
                    val code = if (payload.size >= 2) ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF) else 1005
                    val reason = if (payload.size > 2) String(payload, 2, payload.size - 2, Charsets.UTF_8) else ""
                    if (closed.compareAndSet(false, true)) {
                        runCatching { writeFrame(OP_CLOSE, payload.copyOf(minOf(payload.size, 2))) }
                    }
                    runCatching { socket?.close() }
                    listener.onClosed(code, reason)
                    return
                }
            }
        }
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw IOException("Connection closed by peer")
        return b
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw IOException("Connection closed by peer")
            off += n
        }
    }

    private fun writeFrame(opcode: Int, payload: ByteArray) {
        val out = output ?: throw IOException("WebSocket not connected")
        val header = ByteArrayOutputStream(14)
        header.write(0x80 or opcode)
        val len = payload.size
        when {
            len < 126 -> header.write(0x80 or len)
            len <= 0xFFFF -> {
                header.write(0x80 or 126)
                header.write(len shr 8)
                header.write(len)
            }
            else -> {
                header.write(0x80 or 127)
                for (i in 7 downTo 0) header.write(((len.toLong() shr (8 * i)) and 0xFF).toInt())
            }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        header.write(mask)
        val masked = ByteArray(len)
        for (i in 0 until len) masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        synchronized(writeLock) {
            out.write(header.toByteArray())
            out.write(masked)
            out.flush()
        }
    }

    private fun fail(err: Throwable) {
        val wasOpen = closed.compareAndSet(false, true)
        runCatching { socket?.close() }
        if (wasOpen) listener.onFailure(err)
    }

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val OP_CONT = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
    }
}

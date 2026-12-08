package com.jarves.mh.runtime

import java.io.File
import java.util.UUID
import org.json.JSONObject

/**
 * Stable native-session identity for one conversation.
 *
 * The agent CLIs keep their own transcript and server-side prompt cache. Re-spawning the CLI with
 * the whole chat history inlined on every turn throws that away: the provider has to re-prefill up
 * to [com.jarves.mh.runtime.ClaudeRuntimeBridge]'s history budget each time, and the prompt cache
 * never warms. Using one session id per conversation lets the second and later turns send only the
 * new message.
 *
 * The store is deliberately storage-only (a JSON file in a directory) so it can be unit tested on
 * the JVM without an Android [android.content.Context].
 */
class NativeSessionStore(private val directory: File) {

    /** A conversation's native session id plus how many completed turns it has served. */
    data class Record(val sessionId: String, val turns: Int, val updatedAtMillis: Long)

    /**
     * The id to launch with and whether the CLI already holds a transcript we can resume.
     *
     * [resume] is true only when a previous turn completed *and* [hasTranscript] confirms the CLI
     * actually persisted that session; otherwise the caller must start a fresh native session and
     * fall back to replaying history, so a missing transcript can never lose the conversation.
     */
    data class Resolution(val sessionId: String, val resume: Boolean)

    private val file: File = File(directory, FILE_NAME)

    fun resolve(key: String, hasTranscript: (String) -> Boolean): Resolution {
        val existing = read()[key]
        if (existing != null && existing.turns > 0 &&
            runCatching { hasTranscript(existing.sessionId) }.getOrDefault(false)
        ) {
            return Resolution(existing.sessionId, resume = true)
        }
        // A recorded id with zero completed turns means the previous attempt never produced a
        // transcript; reuse it so a retry of the first turn does not leak session ids per attempt.
        val id = if (existing != null && existing.turns == 0) existing.sessionId else UUID.randomUUID().toString()
        return Resolution(id, resume = false)
    }

    /** Records that the session completed a turn, which makes it resumable next time. */
    fun recordTurn(key: String, sessionId: String, nowMillis: Long = System.currentTimeMillis()) {
        val entries = read()
        val previous = entries[key]
        val turns = if (previous?.sessionId == sessionId) previous.turns + 1 else 1
        entries[key] = Record(sessionId, turns, nowMillis)
        write(entries)
    }

    /** Drops a conversation so the next turn starts a fresh native session. */
    fun invalidate(key: String) {
        val entries = read()
        if (entries.remove(key) != null) write(entries)
    }

    fun peek(key: String): Record? = read()[key]

    private fun read(): MutableMap<String, Record> {
        val text = runCatching { file.takeIf(File::isFile)?.readText() }.getOrNull().orEmpty()
        if (text.isBlank()) return mutableMapOf()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return mutableMapOf()
        val result = mutableMapOf<String, Record>()
        root.keys().forEach { key ->
            val value = root.optJSONObject(key) ?: return@forEach
            val id = value.optString("sessionId").takeIf { it.isNotBlank() } ?: return@forEach
            result[key] = Record(
                sessionId = id,
                turns = value.optInt("turns", 0),
                updatedAtMillis = value.optLong("updatedAt", 0L),
            )
        }
        return result
    }

    private fun write(entries: Map<String, Record>) {
        runCatching {
            directory.mkdirs()
            val root = JSONObject()
            entries.forEach { (key, record) ->
                root.put(
                    key,
                    JSONObject()
                        .put("sessionId", record.sessionId)
                        .put("turns", record.turns)
                        .put("updatedAt", record.updatedAtMillis),
                )
            }
            file.writeText(root.toString())
        }
    }

    private companion object {
        const val FILE_NAME = "native-sessions.json"
    }
}

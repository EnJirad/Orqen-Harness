package com.jarves.mh.voice

import com.jarves.mh.data.ChatDraftStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LiveVoiceAndStabilityTest {

    @Test
    fun testGeminiLiveProtocolEndpoint() {
        val endpoint = GeminiLiveProtocol.endpoint("test-api-key", "https://generativelanguage.googleapis.com")
        assertTrue(endpoint.startsWith("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"))
        assertTrue(endpoint.contains("key=test-api-key"))
    }

    @Test
    fun testGeminiLiveProtocolSetupMessage() {
        val msg = GeminiLiveProtocol.setupMessage(
            model = "gemini-2.5-flash",
            systemInstruction = "You are ORQEN Team Manager",
            voiceName = "Aoede",
        )
        val json = JSONObject(msg)
        val setup = json.getJSONObject("setup")
        assertEquals("models/gemini-2.5-flash", setup.getString("model"))
        val tools = setup.getJSONArray("tools")
        assertTrue(tools.length() > 0)
        val decls = tools.getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }
        assertTrue(names.contains(GeminiLiveProtocol.TOOL_TEAM_STATUS))
        assertTrue(names.contains(GeminiLiveProtocol.TOOL_SEND_TO_MANAGER))
        assertTrue(names.contains(GeminiLiveProtocol.TOOL_STOP_TEAM))
    }

    @Test
    fun testGeminiLiveProtocolParseEvents() {
        // 1. Setup complete
        val setupEvents = GeminiLiveProtocol.parse("""{"setupComplete":{}}""")
        assertEquals(1, setupEvents.size)
        assertTrue(setupEvents[0] is GeminiLiveProtocol.ServerEvent.SetupComplete)

        // 2. Server audio and transcripts
        val serverJson = """{
            "serverContent": {
                "modelTurn": {
                    "parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "AQIDBA=="}}]
                },
                "outputTranscription": {"text": "Hello owner"},
                "turnComplete": true
            }
        }"""
        val events = GeminiLiveProtocol.parse(serverJson)
        assertEquals(3, events.size)
        assertTrue(events[0] is GeminiLiveProtocol.ServerEvent.Audio)
        assertEquals("AQIDBA==", (events[0] as GeminiLiveProtocol.ServerEvent.Audio).base64)
        assertTrue(events[1] is GeminiLiveProtocol.ServerEvent.OutputTranscript)
        assertEquals("Hello owner", (events[1] as GeminiLiveProtocol.ServerEvent.OutputTranscript).text)
        assertTrue(events[2] is GeminiLiveProtocol.ServerEvent.TurnComplete)

        // 3. Interrupted
        val interruptedEvents = GeminiLiveProtocol.parse("""{"serverContent": {"interrupted": true}}""")
        assertEquals(1, interruptedEvents.size)
        assertTrue(interruptedEvents[0] is GeminiLiveProtocol.ServerEvent.Interrupted)

        // 4. Tool call
        val toolCallJson = """{
            "toolCall": {
                "functionCalls": [{
                    "id": "call-1",
                    "name": "get_team_status",
                    "args": {}
                }]
            }
        }"""
        val toolEvents = GeminiLiveProtocol.parse(toolCallJson)
        assertEquals(1, toolEvents.size)
        val tc = toolEvents[0] as GeminiLiveProtocol.ServerEvent.ToolCall
        assertEquals("call-1", tc.id)
        assertEquals("get_team_status", tc.name)
    }

    @Test
    fun testPickLiveModel() {
        val modelsJson = """{
            "models": [
                {"name": "models/gemini-1.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-live-001", "supportedGenerationMethods": ["generateContent", "bidiGenerateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio", "supportedGenerationMethods": ["generateContent", "bidiGenerateContent"]}
            ]
        }"""
        val picked = GeminiLiveProtocol.pickLiveModel(modelsJson)
        assertNotNull(picked)
        assertEquals("gemini-2.5-flash-native-audio", picked)
    }

    @Test
    fun testVoiceActivityDetector() {
        val vad = VoiceActivityDetector(attackMs = 40, hangoverMs = 100, minRms = 100.0)
        // Feed silence (zeros)
        val silence = ByteArray(640)
        assertFalse(vad.process(silence))

        // Feed strong sine/sound wave samples
        val tone = ByteArray(640)
        for (i in 0 until 320) {
            val sample = if (i % 2 == 0) 4000.toShort() else (-4000).toShort()
            tone[i * 2] = (sample.toInt() and 0xFF).toByte()
            tone[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
        // Advance frames past attackMs
        vad.process(tone)
        vad.process(tone)
        val voiced = vad.process(tone)
        assertTrue("Tone should be detected as voice", voiced)
    }

    @Test
    fun testPlaybackGenerationGateBargeIn() {
        val gate = PlaybackGenerationGate()
        val gen0 = gate.admit()
        assertEquals(0L, gen0)
        assertTrue(gate.isCurrent(0L))

        // User speaks: barge-in invalidates generation and drops incoming chunks until server boundary
        gate.invalidate(dropUntilServerBoundary = true)
        assertFalse("Old chunk must be invalid after barge-in", gate.isCurrent(0L))
        assertNull("Gate must drop incoming audio packets while waiting for server boundary", gate.admit())

        // Server boundary (interrupted confirmation) arrives
        gate.onServerBoundary()
        val nextGen = gate.admit()
        assertNotNull(nextGen)
        assertEquals(1L, nextGen)
        assertTrue(gate.isCurrent(1L))
    }

    @Test
    fun testChatDraftStoreAsyncPersistence() {
        val tempFile = File.createTempFile("orqen_draft_test", ".json")
        tempFile.deleteOnExit()
        val store = ChatDraftStore(
            storageFile = tempFile,
            taskStore = null,
            asyncPersistence = true,
        )

        // Save draft on main-thread simulation
        store.saveDraft("single:test-proj:chat-1", "Test draft text", cursorPosition = 15)
        assertEquals("Test draft text", store.getDraftText("single:test-proj:chat-1"))

        // Flush ensures durable disk write
        store.flush()
        assertTrue(tempFile.exists())
        val diskContent = tempFile.readText()
        assertTrue(diskContent.contains("Test draft text"))

        // Update draft
        store.saveDraft("single:test-proj:chat-1", "Updated draft text", cursorPosition = 18)
        assertEquals("Updated draft text", store.getDraftText("single:test-proj:chat-1"))
        store.flush()
        assertTrue(tempFile.readText().contains("Updated draft text"))

        // Clear draft
        store.clearDraft("single:test-proj:chat-1")
        assertEquals("", store.getDraftText("single:test-proj:chat-1"))
        store.flush()
        assertFalse(tempFile.readText().contains("Updated draft text"))
    }
}

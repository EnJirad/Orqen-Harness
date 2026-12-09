package com.jarves.mh.multiagent.chat

import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatHistoryCancellationTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun cancellingWithinLargeMessagePreservesTranscriptAndAllowsAnotherRead() {
        val transcript = temporary.newFile("messages.json")
        val original = """[{"id":"large","senderName":"Owner","text":"${"a".repeat(256_000)}"},{"id":"latest","senderName":"Owner","text":"ล่าสุด"}]"""
        transcript.writeText(original)

        var checks = 0
        assertThrows(CancellationException::class.java) {
            ChatHistoryStorageGuard.streamParseMessagesFile(transcript) {
                if (++checks == 2) throw CancellationException()
            }
        }

        assertEquals(original, transcript.readText())
        assertEquals(listOf("large", "latest"),
            ChatHistoryStorageGuard.streamParseMessagesFile(transcript).messages.map { it.id })
    }

    @Test
    fun cancellingColdChatSwitchKeepsPreviouslySelectedChat() {
        val root = temporary.newFolder()
        fun store() = ProjectChatSessionStore(root, legacyChatFileProvider = { File(root, "missing.json") })
        val writer = store()
        val older = writer.createNewChat("project", "Older")
        writer.appendMessage("project", older.activeChatId, GroupChatMessage(senderSlot = null, senderName = "Owner", text = "Older message"))
        val latest = writer.createNewChat("project", "Latest")
        writer.appendMessage("project", latest.activeChatId, GroupChatMessage(senderSlot = null, senderName = "Owner", text = "Latest message"))

        val reader = store()
        assertEquals(latest.activeChatId, reader.ensureInitialized("project").activeChatId)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            reader.switchChat("project", older.activeChatId) {
                if (++checks == 3) throw CancellationException()
            }
        }
        assertEquals(latest.activeChatId, reader.peekCachedSnapshot("project")?.activeChatId)
        assertEquals(latest.activeChatId, store().ensureInitialized("project").activeChatId)
        assertEquals("Older message", reader.switchChat("project", older.activeChatId)?.activeMessages?.single()?.text)
    }
}

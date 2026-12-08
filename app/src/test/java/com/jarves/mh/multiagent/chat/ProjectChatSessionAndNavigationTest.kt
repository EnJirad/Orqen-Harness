package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.ui.TeamWorkspaceTab
import com.jarves.mh.multiagent.ui.WorkspaceNavState
import com.jarves.mh.multiagent.ui.WorkspaceNavigationBackStack
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectChatSessionAndNavigationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testSupervisorAgent(): AgentState = AgentState(
        config = AgentConfig(
            slot = AgentSlot.AGENT_1,
            name = "SPV",
            role = AgentRole(
                type = AgentRoleType.TEAM_LEADER,
                systemInstructions = "Supervise the project cleanly.",
                responsibilities = listOf("Plan", "Review"),
            ),
        ),
    )

    @Test
    fun newChatStartsFreshAndFirstAiPromptContainsZeroOldChatMessages() {
        val root = tempFolder.newFolder("sessions_isolation")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val projectId = "proj-alpha"

        val initial = store.ensureInitialized(projectId, nowMillis = 1_000L)
        val chat1Id = initial.activeChatId

        // Populate Chat 1 with sensitive / long discussion history
        store.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "msg-old-1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "OLD_CHAT_SECRET_SPEC: build legacy billing engine v1",
                timestamp = 1_100L,
            ),
        )
        store.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "msg-old-2",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "OLD_CHAT_REPLY: legacy billing plan confirmed",
                timestamp = 1_200L,
            ),
        )

        // Create a New Chat to save context
        val chat2Snap = store.createNewChat(projectId = projectId, title = "แชทใหม่", nowMillis = 2_000L)
        val chat2Id = chat2Snap.activeChatId
        assertNotEquals(chat1Id, chat2Id)
        assertTrue(chat2Snap.activeMessages.isEmpty())
        assertEquals(2, chat2Snap.sessions.size)

        // Send the first user message in Chat 2
        val firstNewMsg = GroupChatMessage(
            id = "msg-new-1",
            senderSlot = null,
            senderName = "En",
            isUser = true,
            text = "Help me design the onboarding screen",
            timestamp = 2_100L,
        )
        store.appendMessage(projectId, chat2Id, firstNewMsg)

        val chat2Messages = store.getMessages(projectId, chat2Id)
        val spv = testSupervisorAgent()
        val prompt = ProjectChatContextAssembler.buildChatConsultationPrompt(
            projectId = projectId,
            chatId = chat2Id,
            responder = spv,
            enabledAgents = listOf(spv),
            ownerName = "En",
            userMessage = firstNewMsg.text,
            chatMessages = chat2Messages,
            currentUserMessageId = firstNewMsg.id,
            settingsContext = "Project settings: autoPush=false",
            workspaceFilesSummary = "- MainActivity.kt",
        )

        // Verify ZERO messages from Chat 1 leak into Chat 2's first AI request
        assertFalse(prompt.contains("OLD_CHAT_SECRET_SPEC"))
        assertFalse(prompt.contains("OLD_CHAT_REPLY"))
        assertFalse(prompt.contains("Recent discussion context:"))

        // Verify project-level context is preserved in the new chat
        assertTrue(prompt.contains("PROJECT CHAT SCOPE: project=$projectId | chat=$chat2Id"))
        assertTrue(prompt.contains("Project settings: autoPush=false"))
        assertTrue(prompt.contains("- MainActivity.kt"))
        assertTrue(prompt.contains("Help me design the onboarding screen"))

        // Verify AI session IDs are strictly isolated per (projectId, chatId, agentId)
        val session1 = ProjectChatContextAssembler.buildIsolatedAiSessionId(projectId, chat1Id, AgentSlot.AGENT_1.id)
        val session2 = ProjectChatContextAssembler.buildIsolatedAiSessionId(projectId, chat2Id, AgentSlot.AGENT_1.id)
        assertNotEquals(session1, session2)
    }

    @Test
    fun switchingBackRestoresPreviousChatHistoryAndSurvivesAppRestart() {
        val root = tempFolder.newFolder("sessions_restart")
        val storeBeforeRestart = ProjectChatSessionStore(sessionsRootDir = root)
        val projectId = "proj-persist"

        val initSnap = storeBeforeRestart.ensureInitialized(projectId, nowMillis = 1_000L)
        val chat1Id = initSnap.activeChatId
        storeBeforeRestart.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "m1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "First topic in chat 1",
                timestamp = 1_100L,
            ),
        )
        storeBeforeRestart.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "m2",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "Answer in chat 1",
                timestamp = 1_200L,
            ),
        )

        // Create Chat 2 and send a message there
        val chat2Snap = storeBeforeRestart.createNewChat(projectId, nowMillis = 2_000L)
        val chat2Id = chat2Snap.activeChatId
        storeBeforeRestart.appendMessage(
            projectId = projectId,
            chatId = chat2Id,
            message = GroupChatMessage(
                id = "m3",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Second topic in chat 2",
                timestamp = 2_100L,
            ),
        )

        // Simulate full app restart by instantiating a brand new store over the same directory
        val storeAfterRestart = ProjectChatSessionStore(sessionsRootDir = root)
        val restoredActive = storeAfterRestart.ensureInitialized(projectId)
        assertEquals(chat2Id, restoredActive.activeChatId)
        assertEquals(listOf("Second topic in chat 2"), restoredActive.activeMessages.map { it.text })
        assertEquals(2, restoredActive.sessions.size)

        // Re-open Chat 1 after restart: all history must be intact
        val switchedToChat1 = storeAfterRestart.switchChat(projectId, chat1Id)
        assertEquals(chat1Id, switchedToChat1?.activeChatId)
        assertEquals(
            listOf("First topic in chat 1", "Answer in chat 1"),
            switchedToChat1?.activeMessages?.map { it.text },
        )
        // Auto-title was derived from the first user message
        val chat1Meta = switchedToChat1?.sessions?.first { it.chatId == chat1Id }
        assertEquals("First topic in chat 1", chat1Meta?.title)
        assertEquals(2, chat1Meta?.messageCount)
    }

    @Test
    fun delayedAiReplyWritesStrictlyToOriginatingChatAfterUserSwitchesAway() {
        val root = tempFolder.newFolder("sessions_late_reply")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val projectId = "proj-delayed"

        val chat1Id = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        store.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "u1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Question in chat 1 awaiting slow reply",
                timestamp = 1_100L,
            ),
        )

        // User immediately creates Chat 2 before Chat 1's AI reply comes back
        val chat2Id = store.createNewChat(projectId, nowMillis = 2_000L).activeChatId

        // Delayed AI reply for Chat 1 finishes while Chat 2 is active on screen
        val lateReplyResult = store.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "ai-late-1",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "Late reply strictly for chat 1",
                timestamp = 3_000L,
            ),
        )

        // Must NOT claim to belong to currently active Chat 2
        assertFalse(lateReplyResult.belongsToActiveChat)
        assertEquals(chat2Id, lateReplyResult.activeChatId)

        // Chat 2 remains completely clean (no leaked reply)
        assertTrue(store.getMessages(projectId, chat2Id).isEmpty())

        // Chat 1 has both the question and the delayed reply persisted on disk
        val reloadedStore = ProjectChatSessionStore(sessionsRootDir = root)
        val chat1AfterReload = reloadedStore.getMessages(projectId, chat1Id)
        assertEquals(
            listOf("Question in chat 1 awaiting slow reply", "Late reply strictly for chat 1"),
            chat1AfterReload.map { it.text },
        )
    }

    @Test
    fun typingTrackerIsolatesInFlightIndicatorsPerProjectAndChat() {
        val tracker = ProjectChatTypingTracker()
        val chat1Target = ProjectChatTurnTarget("proj-1", "chat-1", AgentSlot.AGENT_1)
        val chat2Target = ProjectChatTurnTarget("proj-1", "chat-2", AgentSlot.AGENT_2)

        tracker.markTyping(chat1Target, "SPV")
        tracker.updateStreaming(chat1Target, "SPV", "Partial reply for chat 1")

        // Viewing Chat 2 must not show Chat 1's typing or streaming
        val snapChat2Before = tracker.snapshotFor("proj-1", "chat-2")
        assertTrue(snapChat2Before.typingAgents.isEmpty())
        assertNull(snapChat2Before.typingAgentSlot)
        assertEquals("", snapChat2Before.streamingText)

        // Starting a concurrent reply in Chat 2 does not interfere with Chat 1
        tracker.markTyping(chat2Target, "Dev")
        val snapChat1 = tracker.snapshotFor("proj-1", "chat-1")
        assertEquals(mapOf(AgentSlot.AGENT_1 to "SPV"), snapChat1.typingAgents)
        assertEquals("Partial reply for chat 1", snapChat1.streamingText)

        val snapChat2 = tracker.snapshotFor("proj-1", "chat-2")
        assertEquals(mapOf(AgentSlot.AGENT_2 to "Dev"), snapChat2.typingAgents)

        // Clearing Chat 1 leaves Chat 2 active
        tracker.clearTyping(chat1Target)
        assertTrue(tracker.snapshotFor("proj-1", "chat-1").typingAgents.isEmpty())
        assertEquals(mapOf(AgentSlot.AGENT_2 to "Dev"), tracker.snapshotFor("proj-1", "chat-2").typingAgents)
    }

    @Test
    fun legacyOrqenChatJsonIsMigratedWithoutLosingHistory() {
        val root = tempFolder.newFolder("sessions_legacy")
        val legacyFile = File(tempFolder.newFolder("legacy_ws"), ".orqen_chat.json")
        val legacyArray = JSONArray().apply {
            put(
                JSONObject()
                    .put("id", "leg-1")
                    .put("senderSlot", "")
                    .put("senderName", "En")
                    .put("text", "Legacy prompt from before multi-chat")
                    .put("timestamp", 5_000L)
                    .put("messageType", GroupMessageType.NORMAL.name),
            )
            put(
                JSONObject()
                    .put("id", "leg-2")
                    .put("senderSlot", AgentSlot.AGENT_1.id)
                    .put("senderName", "SPV")
                    .put("text", "Legacy response preserved")
                    .put("timestamp", 5_500L)
                    .put("messageType", GroupMessageType.NORMAL.name),
            )
        }
        legacyFile.writeText(legacyArray.toString())

        val store = ProjectChatSessionStore(
            sessionsRootDir = root,
            legacyChatFileProvider = { legacyFile },
        )
        val snap = store.ensureInitialized("proj-legacy")
        assertEquals(ProjectChatSession.LEGACY_CHAT_ID, snap.activeChatId)
        assertEquals(2, snap.activeMessages.size)
        assertEquals("Legacy prompt from before multi-chat", snap.activeMessages[0].text)
        assertEquals("Legacy response preserved", snap.activeMessages[1].text)

        // Creating a new chat afterward preserves the migrated chat in history
        val freshSnap = store.createNewChat("proj-legacy")
        assertTrue(freshSnap.activeMessages.isEmpty())
        assertEquals(2, freshSnap.sessions.size)
        val reopenedLegacy = store.switchChat("proj-legacy", ProjectChatSession.LEGACY_CHAT_ID)
        assertEquals(2, reopenedLegacy?.activeMessages?.size)
    }

    @Test
    fun clearChatOnlyClearsSelectedChatAndEnforcesCrossProjectIsolation() {
        val root = tempFolder.newFolder("sessions_clear_and_security")
        val store = ProjectChatSessionStore(sessionsRootDir = root)

        val chatA = store.ensureInitialized("proj-A", nowMillis = 1_000L).activeChatId
        store.appendMessage(
            "proj-A",
            chatA,
            GroupChatMessage(senderSlot = null, senderName = "En", text = "Keep me in chat A", timestamp = 1_100L),
        )
        val chatB = store.createNewChat("proj-A", nowMillis = 2_000L).activeChatId
        store.appendMessage(
            "proj-A",
            chatB,
            GroupChatMessage(senderSlot = null, senderName = "En", text = "Clear me in chat B", timestamp = 2_100L),
        )

        // Clearing Chat B must leave Chat A untouched
        val cleared = store.clearChat("proj-A", chatB)
        assertTrue(cleared.activeMessages.isEmpty())
        assertEquals(listOf("Keep me in chat A"), store.getMessages("proj-A", chatA).map { it.text })

        // Cross-project chat switch must be rejected
        store.ensureInitialized("proj-B")
        assertNull(store.switchChat("proj-B", chatA))
        assertTrue(store.getMessages("proj-B", chatA).isEmpty())

        // Path traversal attempts stay strictly confined under sessionsRootDir
        val traversalProject = "../../outside-escape"
        val safeSnap = store.ensureInitialized(traversalProject)
        val expectedRoot = root.canonicalPath
        val actualFiles = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue(actualFiles.isNotEmpty())
        assertTrue(actualFiles.all { it.canonicalPath.startsWith(expectedRoot + File.separator) })
        assertTrue(safeSnap.activeChatId.isNotBlank())
    }

    @Test
    fun topLeftBackArrowExitsProjectDirectlyWhileAndroidBackPopsWorkspaceHistory() {
        // User navigates: CHAT -> FILES -> TERMINAL -> CHAT inside the project
        val backStack = WorkspaceNavigationBackStack(WorkspaceNavState(tab = TeamWorkspaceTab.CHAT))
        backStack.navigateTo(WorkspaceNavState(tab = TeamWorkspaceTab.FILES))
        backStack.navigateTo(WorkspaceNavState(tab = TeamWorkspaceTab.TERMINAL))
        backStack.navigateTo(WorkspaceNavState(tab = TeamWorkspaceTab.CHAT))
        assertEquals(3, backStack.depth())

        // Top-left arrow in Project Chat (no overlay open) exits directly out of the project to Home
        assertEquals(
            ProjectBackNavigationAction.EXIT_PROJECT_TO_HOME,
            ProjectWorkspaceNavigationPolicy.resolveTopLeftArrowAction(
                liveLogsOpen = false,
                mcpSettingsOpen = false,
            ),
        )

        // When Live Logs or MCP overlay is open, top-left arrow closes the overlay first
        assertEquals(
            ProjectBackNavigationAction.POP_WORKSPACE_BACK_STACK,
            ProjectWorkspaceNavigationPolicy.resolveTopLeftArrowAction(
                liveLogsOpen = true,
                mcpSettingsOpen = false,
            ),
        )
        assertEquals(
            ProjectBackNavigationAction.POP_WORKSPACE_BACK_STACK,
            ProjectWorkspaceNavigationPolicy.resolveTopLeftArrowAction(
                liveLogsOpen = false,
                mcpSettingsOpen = true,
            ),
        )

        // Android system Back preserves step-by-step workspace history
        assertEquals(
            ProjectBackNavigationAction.POP_WORKSPACE_BACK_STACK,
            ProjectWorkspaceNavigationPolicy.resolveAndroidBackAction(),
        )
        assertEquals(TeamWorkspaceTab.TERMINAL, backStack.popBack()?.tab)
        assertEquals(TeamWorkspaceTab.FILES, backStack.popBack()?.tab)
        assertEquals(TeamWorkspaceTab.CHAT, backStack.popBack()?.tab)
        assertNull(backStack.popBack())
    }

    @Test
    fun sessionTitlesAndKeysContainZeroEmojis() {
        val key = ProjectChatSessionKey("proj-123", "chat-abc")
        val candidates = listOf(
            ProjectChatSession.DEFAULT_CHAT_TITLE,
            ProjectChatSession.LEGACY_CHAT_TITLE,
            ProjectChatSession.deriveTitleFromUserMessage("Refactor navigation and chat history"),
            key.toStorageKey(),
            key.toDraftConversationId(),
            key.toAiSessionId("agent-01"),
        )
        candidates.forEach { text ->
            val hasEmoji = text.codePoints().anyMatch { cp ->
                (cp in 0x1F300..0x1FAFF) || (cp in 0x2600..0x27BF)
            }
            assertFalse("Must not contain emojis: $text", hasEmoji)
        }
    }
}

package com.jarves.mh.multiagent.chat

import com.jarves.mh.data.ChatDraftStore
import com.jarves.mh.data.DraftChatMode
import com.jarves.mh.multiagent.collab.SpvModePolicy
import com.jarves.mh.multiagent.collab.TeamGroupChatRouter
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.ui.TeamWorkspaceTab
import com.jarves.mh.multiagent.ui.WorkspaceNavState
import com.jarves.mh.multiagent.ui.WorkspaceNavigationBackStack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

    @Test
    fun perChatDraftsStayStrictlyIsolatedAcrossChatsAndRestartsWithoutDelimiterCollision() {
        val draftFile = File(tempFolder.newFolder("per_chat_drafts"), "orqen_chat_drafts.json")
        val store = ChatDraftStore(storageFile = draftFile)
        val projectId = "proj-drafts"

        val chat1KeyObj = ProjectChatSessionKey(projectId, "chat-111111")
        val chat2KeyObj = ProjectChatSessionKey(projectId, "chat-222222")
        val conv1 = chat1KeyObj.toDraftConversationId()
        val conv2 = chat2KeyObj.toDraftConversationId()
        assertFalse("Draft conversation ID must not contain ':' delimiter", conv1.contains(':'))
        assertFalse("Draft conversation ID must not contain ':' delimiter", conv2.contains(':'))

        val key1 = store.teamProjectKey(projectId, conv1)
        val key2 = store.teamProjectKey(projectId, conv2)
        assertNotEquals(key1, key2)

        assertTrue(
            store.saveDraft(
                conversationKey = key1,
                text = "Unsent draft belonging strictly to chat 1",
                projectId = projectId,
                conversationId = conv1,
                mode = DraftChatMode.TEAM_CHAT,
            ),
        )
        assertTrue(
            store.saveDraft(
                conversationKey = key2,
                text = "Unsent draft belonging strictly to chat 2",
                projectId = projectId,
                conversationId = conv2,
                mode = DraftChatMode.TEAM_CHAT,
            ),
        )

        // Simulate app restart and confirm both per-chat drafts reload with clean metadata
        val reloaded = ChatDraftStore(storageFile = draftFile)
        val rec1 = reloaded.getDraft(key1)
        val rec2 = reloaded.getDraft(key2)
        assertEquals("Unsent draft belonging strictly to chat 1", rec1?.text)
        assertEquals(projectId, rec1?.projectId)
        assertEquals(conv1, rec1?.conversationId)
        assertEquals(DraftChatMode.TEAM_CHAT.name, rec1?.mode)

        assertEquals("Unsent draft belonging strictly to chat 2", rec2?.text)
        assertEquals(projectId, rec2?.projectId)
        assertEquals(conv2, rec2?.conversationId)
        assertEquals(DraftChatMode.TEAM_CHAT.name, rec2?.mode)

        // Sending in Chat 2 clears ONLY Chat 2's draft; Chat 1's draft remains intact
        reloaded.clearDraft(key2)
        assertEquals("", reloaded.getDraftText(key2))
        assertEquals("Unsent draft belonging strictly to chat 1", reloaded.getDraftText(key1))
    }

    @Test
    fun subsequentTurnsInNewChatIncludeOnlyNewChatHistoryAndTaskSynthesisStaysScoped() {
        val root = tempFolder.newFolder("sessions_multi_turn")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val projectId = "proj-scope"

        val chat1Id = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        store.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "c1-u1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "CHAT1_ONLY_FEATURE: payments webhook retry",
                timestamp = 1_100L,
            ),
        )
        store.appendMessage(
            projectId = projectId,
            chatId = chat1Id,
            message = GroupChatMessage(
                id = "c1-a1",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "CHAT1_ONLY_PLAN: add exponential backoff for webhooks",
                timestamp = 1_200L,
            ),
        )

        // Start a brand-new chat and exchange 2 turns
        val chat2Id = store.createNewChat(projectId, nowMillis = 2_000L).activeChatId
        store.appendMessage(
            projectId = projectId,
            chatId = chat2Id,
            message = GroupChatMessage(
                id = "c2-u1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "CHAT2_FEATURE: add dark mode toggle",
                timestamp = 2_100L,
            ),
        )
        store.appendMessage(
            projectId = projectId,
            chatId = chat2Id,
            message = GroupChatMessage(
                id = "c2-a1",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "CHAT2_PLAN: persist theme mode in preferences",
                timestamp = 2_200L,
            ),
        )
        val secondUserMsg = GroupChatMessage(
            id = "c2-u2",
            senderSlot = null,
            senderName = "En",
            isUser = true,
            text = "Also support system default theme",
            timestamp = 2_300L,
        )
        store.appendMessage(projectId, chat2Id, secondUserMsg)

        val spv = testSupervisorAgent()
        val chat2Msgs = store.getMessages(projectId, chat2Id)
        val turn2Prompt = ProjectChatContextAssembler.buildChatConsultationPrompt(
            projectId = projectId,
            chatId = chat2Id,
            responder = spv,
            enabledAgents = listOf(spv),
            ownerName = "En",
            userMessage = secondUserMsg.text,
            chatMessages = chat2Msgs,
            currentUserMessageId = secondUserMsg.id,
        )
        assertTrue(turn2Prompt.contains("CHAT2_FEATURE: add dark mode toggle"))
        assertTrue(turn2Prompt.contains("CHAT2_PLAN: persist theme mode in preferences"))
        assertFalse(turn2Prompt.contains("CHAT1_ONLY_FEATURE"))
        assertFalse(turn2Prompt.contains("CHAT1_ONLY_PLAN"))

        // Synthesizing an autonomous task objective from Chat 2 also contains zero Chat 1 messages
        val objective = SpvModePolicy.buildObjectiveFromDiscussion(
            recentMessages = chat2Msgs,
            explicitInstruction = "Start building this based on our finalized discussion.",
        )
        assertTrue(objective.contains("CHAT2_FEATURE"))
        assertFalse(objective.contains("CHAT1_ONLY_FEATURE"))
        assertFalse(objective.contains("CHAT1_ONLY_PLAN"))
    }

    @Test
    fun bothProjectChatEntryPointsWireConversationSelectionDraftsAndScopedSends() {
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
        if (repoRoot == null) return

        val pocketDevApp = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/PocketDevApp.kt").readText()
        val groupChatScreen = File(repoRoot, "app/src/main/java/com/jarves/mh/multiagent/ui/CentralGroupChatScreen.kt").readText()

        // Both TeamScreenMode.DASHBOARD (TeamWorkspaceScreen) and TeamScreenMode.GROUP_CHAT (CentralGroupChatScreen)
        // must wire session list, active chat ID, New Chat, Chat History switch, per-chat drafts, and chatId-scoped sends.
        assertTrue(pocketDevApp.contains("chatSessions = state.teamChatSessions"))
        assertTrue(pocketDevApp.contains("onNewChat = viewModel::createNewTeamChat"))
        assertTrue(pocketDevApp.contains("onSelectChat = viewModel::switchTeamChat"))
        assertEquals(
            "Both TeamWorkspaceScreen and standalone CentralGroupChatScreen must wire onNewChat",
            2,
            Regex("onNewChat\\s*=\\s*viewModel::createNewTeamChat").findAll(pocketDevApp).count(),
        )
        assertEquals(
            "Both TeamWorkspaceScreen and standalone CentralGroupChatScreen must wire onSelectChat",
            2,
            Regex("onSelectChat\\s*=\\s*viewModel::switchTeamChat").findAll(pocketDevApp).count(),
        )
        assertTrue(pocketDevApp.contains("chatId = standaloneChatId"))
        assertTrue(pocketDevApp.contains("chatId = state.activeTeamChatId"))

        // CentralGroupChatScreen exposes New Chat + Chat History UI and isolates draft flush per conversation key
        val historySheet = groupChatScreen.substringAfter("if (showChatHistorySheet &&")
            .substringBefore("val timeFmt")
        assertTrue(historySheet.contains("onNewChat()"))
        assertTrue(historySheet.contains("R.string.project_chat_history_empty"))
        assertTrue(groupChatScreen.contains("IconButton(onClick = { showChatHistorySheet = true })"))
        assertFalse(groupChatScreen.contains("IconButton(onClick = onNewChat)"))
        val messageControls = groupChatScreen.substringAfter("val visibleRawText")
            .substringBefore("// 1-tap")
        assertEquals(1, "messageExpanded = !messageExpanded".toRegex().findAll(messageControls).count())
        assertFalse(messageControls.contains("messageExpanded = false"))
        assertTrue(messageControls.contains("if (isLongMessage) {\n                    IconButton("))
        assertTrue(messageControls.contains("R.string.project_chat_collapse_message"))
        assertTrue(groupChatScreen.contains("conversationDraftTextRef"))
    }

    @Test
    fun delayedStartAiTeamInspectionAndConfirmationStayPinnedToOriginChat() {
        val root = tempFolder.newFolder("sessions_start_team_delayed")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val router = ProjectTeamChatRouter()
        val projectId = "proj-start-team"

        // User starts in Chat 1 and taps "Start AI Team" -> originChatId is captured synchronously
        val chat1Id = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        val capturedOriginChatId = chat1Id
        router.bindProjectTaskChat(projectId, capturedOriginChatId)

        // Before the delayed Start AI Team inspection finishes, user creates Chat 2 (a fresh New Chat)
        val chat2Id = store.createNewChat(projectId, nowMillis = 2_000L).activeChatId
        assertNotEquals(chat1Id, chat2Id)

        // Delayed Start AI Team inspection finishes and posts confirmation prompt to capturedOriginChatId
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = capturedOriginChatId,
                proactiveObjective = "Continue project implementation",
                hasRecoverableTasks = true,
            ),
        )
        val delayedPromptResult = store.appendMessage(
            projectId = projectId,
            chatId = capturedOriginChatId,
            message = GroupChatMessage(
                id = "spv-start-inspect-1",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "Found 1 unfinished task. Confirm to continue.",
                timestamp = 3_000L,
                suggestedTaskPrompt = "OK continue",
            ),
        )

        // Delayed Start AI Team response must NOT leak into currently visible Chat 2
        assertFalse(delayedPromptResult.belongsToActiveChat)
        assertEquals(chat2Id, delayedPromptResult.activeChatId)
        assertTrue(store.getMessages(projectId, chat2Id).isEmpty())
        assertEquals(1, store.getMessages(projectId, chat1Id).size)

        // Confirmation banner & state must NOT activate while viewing Chat 2
        assertFalse(router.isAwaitingStartConfirmation(projectId, chat2Id))
        assertFalse(ProjectTeamChatRouter.isViewingChat(projectId, chat2Id, projectId, capturedOriginChatId))

        // Switching back to Chat 1 restores the confirmation state and exact Start AI Team report
        val backToChat1 = store.switchChat(projectId, chat1Id)
        assertEquals(1, backToChat1?.activeMessages?.size)
        assertTrue(router.isAwaitingStartConfirmation(projectId, chat1Id))
        assertTrue(ProjectTeamChatRouter.isViewingChat(projectId, chat1Id, projectId, capturedOriginChatId))

        // Confirming pending work resolves strictly to pending.chatId (Chat 1) and pins taskId -> Chat 1
        val pending = router.getPendingStartConfirmation(projectId)
        assertEquals(chat1Id, pending?.chatId)
        router.bindTaskChat(projectId, "task-999", pending!!.chatId)
        router.clearPendingStartConfirmation(projectId, pending.chatId)
        assertFalse(router.isAwaitingStartConfirmation(projectId, chat1Id))

        // User switches away to Chat 2 again while task-999 runs; delayed step/resume updates still resolve to Chat 1
        store.switchChat(projectId, chat2Id)
        assertEquals(chat1Id, router.resolveTaskChatId(projectId, taskId = "task-999"))
        assertEquals(chat1Id, router.resolveTaskChatId(projectId, taskId = "task-999", fallbackChatId = chat2Id))
    }

    @Test
    fun queuedTeamDirectivesStayIsolatedPerProjectAndOriginChat() {
        val router = ProjectTeamChatRouter()

        router.enqueueDirective("proj-A", "chat-A1", "Implement payments in A1")
        router.enqueueDirective("proj-B", "chat-B1", "Implement profile in B1")
        router.enqueueDirective("proj-A", "chat-A2", "Implement dark mode in A2")

        assertEquals(2, router.pendingDirectiveCount("proj-A"))
        assertEquals(1, router.pendingDirectiveCount("proj-B"))

        // Starting team from chat-A2 prefers chat-A2's directive and preserves its origin chatId
        val firstA = router.pollNextDirective("proj-A", preferredChatId = "chat-A2")
        assertEquals("chat-A2", firstA?.chatId)
        assertEquals("Implement dark mode in A2", firstA?.objective)

        // Starting team again in proj-A from chat-A2 polls remaining proj-A directive (from chat-A1)
        // while PRESERVING chat-A1 as originChatId so responses land in chat-A1, never chat-A2
        val secondA = router.pollNextDirective("proj-A", preferredChatId = "chat-A2")
        assertEquals("chat-A1", secondA?.chatId)
        assertEquals("Implement payments in A1", secondA?.objective)

        // Polling proj-A again must NEVER return proj-B's directive
        assertNull(router.pollNextDirective("proj-A", preferredChatId = "chat-A2"))
        assertEquals(1, router.pendingDirectiveCount("proj-B"))

        // Clearing proj-B drops its directives and task bindings without affecting proj-A
        router.bindTaskChat("proj-A", "task-A", "chat-A1")
        router.bindTaskChat("proj-B", "task-B", "chat-B1")
        router.clearProject("proj-B")
        assertEquals(0, router.pendingDirectiveCount("proj-B"))
        assertNull(router.resolveTaskChatId("proj-B", taskId = "task-B"))
        assertEquals("chat-A1", router.resolveTaskChatId("proj-A", taskId = "task-A"))
    }

    @Test
    fun mainViewModelStartAndResumeCaptureOriginChatSynchronouslyBeforeAsyncLaunch() {
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
        if (repoRoot == null) return

        val mainVm = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/MainViewModel.kt").readText()
        val pocketDevApp = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/PocketDevApp.kt").readText()

        // startTeamWork captures capturedOriginChatId BEFORE launching its chat-scoped inspection coroutine
        // and must NOT cancel or overwrite the shared teamCycleJob so starting AI Team in chat B never
        // cancels chat A's in-flight inspection before chat A saves its confirmation and report.
        val startFnStart = mainVm.indexOf("fun startTeamWork(originChatId: String?)")
        val startFnEnd = mainVm.indexOf("private fun confirmAndStartPendingTeamWork(", startIndex = startFnStart)
        val startFnLaunch = mainVm.indexOf("projectTeamChatRouter.launchStartInspection(", startIndex = startFnStart)
        assertTrue("startTeamWork(originChatId) must exist", startFnStart > 0 && startFnEnd > startFnStart)
        assertTrue(
            "startTeamWork must launch its inspection via projectTeamChatRouter.launchStartInspection",
            startFnLaunch in (startFnStart + 1) until startFnEnd,
        )
        val startPreLaunch = mainVm.substring(startFnStart, startFnLaunch)
        val startFnBody = mainVm.substring(startFnStart, startFnEnd)
        assertTrue(
            "startTeamWork must capture originChatId synchronously before launchStartInspection",
            startPreLaunch.contains("val capturedOriginChatId = resolveTargetTeamChatId(activeProj.id, originChatId)"),
        )
        assertTrue(
            "startTeamWork must pass directive.chatId to submitAutonomousTeamObjective",
            startPreLaunch.contains("originChatId = nextDirective.chatId"),
        )
        assertFalse(
            "startTeamWork must NOT cancel shared teamCycleJob when starting a chat-scoped inspection",
            startFnBody.contains("teamCycleJob?.cancel()"),
        )
        assertFalse(
            "startTeamWork must NOT overwrite shared teamCycleJob with an inspection coroutine",
            startFnBody.contains("teamCycleJob ="),
        )

        // confirmAndStartPendingTeamWork must atomically claim & launch confirmed start via
        // projectTeamChatRouter.tryLaunchConfirmedStart, NEVER cancel an active teamCycleJob,
        // and synchronously mark teamIsRunning + runningTeamProjectId BEFORE delay(240L) and IO profile sync.
        val confirmFnStart = mainVm.indexOf("private fun confirmAndStartPendingTeamWork(")
        val confirmFnEnd = mainVm.indexOf("private fun isThaiUiLanguage(): Boolean", startIndex = confirmFnStart)
        assertTrue("confirmAndStartPendingTeamWork must exist", confirmFnStart > 0 && confirmFnEnd > confirmFnStart)
        val confirmFnBody = mainVm.substring(confirmFnStart, confirmFnEnd)
        assertTrue(
            "confirmAndStartPendingTeamWork must use projectTeamChatRouter.tryLaunchConfirmedStart",
            confirmFnBody.contains("projectTeamChatRouter.tryLaunchConfirmedStart("),
        )
        assertFalse(
            "confirmAndStartPendingTeamWork must NOT cancel shared teamCycleJob",
            confirmFnBody.contains("teamCycleJob?.cancel()"),
        )
        val confirmRunningMarkIdx = confirmFnBody.indexOf("teamIsRunning = true")
        val confirmDelayIdx = confirmFnBody.indexOf("delay(240L)")
        val confirmSyncIdx = confirmFnBody.indexOf("syncTeamProfilesForProject(activeProj)")
        assertTrue(
            "confirmAndStartPendingTeamWork must set teamIsRunning = true BEFORE delay(240L) and syncTeamProfilesForProject",
            confirmRunningMarkIdx in 1 until confirmDelayIdx && confirmDelayIdx < confirmSyncIdx,
        )
        val confirmRunningProjectIdx = confirmFnBody.indexOf("runningTeamProjectId = activeProj.id")
        assertTrue(
            "confirmAndStartPendingTeamWork must set runningTeamProjectId synchronously BEFORE delay(240L)",
            confirmRunningProjectIdx in 1 until confirmDelayIdx,
        )

        // submitAutonomousTeamObjective must also set teamIsRunning + runningTeamProjectId synchronously BEFORE IO sync
        val submitFnStart = mainVm.indexOf("fun submitAutonomousTeamObjective(")
        val submitFnLaunch = mainVm.indexOf("syncTeamProfilesForProject(activeProj)", startIndex = submitFnStart)
        assertTrue("submitAutonomousTeamObjective must exist", submitFnStart > 0 && submitFnLaunch > submitFnStart)
        val submitPreSync = mainVm.substring(submitFnStart, submitFnLaunch)
        assertTrue(
            "submitAutonomousTeamObjective must mark teamIsRunning = true synchronously before syncTeamProfilesForProject",
            submitPreSync.contains("teamIsRunning = true") && submitPreSync.contains("runningTeamProjectId = activeProj.id"),
        )

        // resumeTeamWork captures targetChatId synchronously, preserves an existing task's originating
        // chat via tryLaunchTeamExecution(preserveExistingTaskChat = true), NEVER cancels an active
        // teamCycleJob, and marks teamIsRunning = true synchronously in onClaimed.
        val resumeFnStart = mainVm.indexOf("fun resumeTeamWork(originChatId: String?)")
        val resumeFnEnd = mainVm.indexOf("private fun maybeScheduleAutoResumeForProject(", startIndex = resumeFnStart)
        val resumeFnLaunch = mainVm.indexOf("projectTeamChatRouter.tryLaunchTeamExecution(", startIndex = resumeFnStart)
        assertTrue("resumeTeamWork(originChatId) must exist", resumeFnStart > 0 && resumeFnEnd > resumeFnStart)
        assertTrue(
            "resumeTeamWork must claim execution via projectTeamChatRouter.tryLaunchTeamExecution",
            resumeFnLaunch in (resumeFnStart + 1) until resumeFnEnd,
        )
        val resumePreLaunch = mainVm.substring(resumeFnStart, resumeFnLaunch)
        val resumeFnBody = mainVm.substring(resumeFnStart, resumeFnEnd)
        assertTrue(
            "resumeTeamWork must capture targetChatId synchronously before tryLaunchTeamExecution",
            resumePreLaunch.contains("val targetChatId = resolveTaskChatIdOrActive("),
        )
        assertTrue(
            "resumeTeamWork must preserve existing task chat binding via explicitChatId = null and fallbackChatId = originChatId",
            resumePreLaunch.contains("explicitChatId = null") && resumePreLaunch.contains("fallbackChatId = originChatId"),
        )
        assertTrue(
            "resumeTeamWork must set preserveExistingTaskChat = true",
            resumeFnBody.contains("preserveExistingTaskChat = true"),
        )
        assertTrue(
            "resumeTeamWork must set teamIsRunning = true and runningTeamProjectId synchronously in onClaimed",
            resumeFnBody.contains("teamIsRunning = true") && resumeFnBody.contains("runningTeamProjectId = activeProj.id"),
        )
        assertFalse(
            "resumeTeamWork must NEVER cancel an active teamCycleJob",
            resumeFnBody.contains("teamCycleJob?.cancel()"),
        )

        // PocketDevApp wires explicit activeTeamChatId into Start and Resume callbacks
        assertTrue(pocketDevApp.contains("onStartTeam = { viewModel.startTeamWork(originChatId = state.activeTeamChatId) }"))
        assertTrue(pocketDevApp.contains("onResumeTeam = { viewModel.resumeTeamWork(originChatId = state.activeTeamChatId) }"))

        // Chat-scoped confirmation wiring: clearTeamChat and postTeamChatMessage -> tryConfirmPendingStartTeamWork -> confirmAndStartPendingTeamWork
        assertTrue(mainVm.contains("projectTeamChatRouter.clearPendingStartConfirmation(projectId, chatId)"))
        assertTrue(mainVm.contains("projectTeamChatRouter.matchStartConfirmation("))
        assertTrue(mainVm.contains("confirmAndStartPendingTeamWork(originProjectId, originChatId = originChatId)"))

        val postFnStart = mainVm.indexOf("fun postTeamChatMessage(")
        val confirmHelperCall = mainVm.indexOf("if (tryConfirmPendingStartTeamWork(projectId, targetChatId, text, type, ownerName))", startIndex = postFnStart)
        val normalBranchStart = mainVm.indexOf("if (type == GroupMessageType.NORMAL || ownerRoute == null || !ownerRoute.shouldCreateTask)", startIndex = postFnStart)
        val clearPendingInPost = mainVm.indexOf("projectTeamChatRouter.clearPendingStartConfirmation(projectId, targetChatId)", startIndex = postFnStart)
        assertTrue("postTeamChatMessage must exist", postFnStart > 0)
        assertTrue("postTeamChatMessage must check tryConfirmPendingStartTeamWork", confirmHelperCall > postFnStart)
        assertTrue(
            "postTeamChatMessage must clear pending confirmation strictly for (projectId, targetChatId)",
            clearPendingInPost > postFnStart,
        )
        assertFalse(
            "postTeamChatMessage must NOT clear pending confirmation by projectId alone",
            mainVm.substring(postFnStart, clearPendingInPost + 120).contains("clearPendingStartConfirmation(it)"),
        )
        assertTrue(
            "tryConfirmPendingStartTeamWork must run before the Chat Mode early return so typing โอเค/ทำต่อ in the originating chat confirms Start AI Team",
            confirmHelperCall < normalBranchStart,
        )
        assertTrue(
            "tryConfirmPendingStartTeamWork must run before generic task send clears pending confirmation",
            confirmHelperCall < clearPendingInPost,
        )

        // postTeamChatMessageWithImages must also clear pending confirmation strictly for (projectId, targetChatId)
        val postImgFnStart = mainVm.indexOf("fun postTeamChatMessageWithImages(")
        val postImgFnEnd = mainVm.indexOf("private fun isActionableTaskIntent(", startIndex = postImgFnStart)
        assertTrue("postTeamChatMessageWithImages must exist", postImgFnStart > 0 && postImgFnEnd > postImgFnStart)
        val postImgBody = mainVm.substring(postImgFnStart, postImgFnEnd)
        assertTrue(
            "postTeamChatMessageWithImages must clear pending confirmation strictly for (projectId, targetChatId)",
            postImgBody.contains("projectTeamChatRouter.clearPendingStartConfirmation(projectId, targetChatId)"),
        )
        assertFalse(
            "postTeamChatMessageWithImages must NOT clear pending confirmation by projectId alone",
            postImgBody.contains("clearPendingStartConfirmation(projectId)"),
        )

        // startTeamWork (queued directive) and submitAutonomousTeamObjective (completion) must also scope clears by chat
        assertTrue(
            "startTeamWork queued directive branch must clear confirmation only for the dispatched directive's chat",
            startPreLaunch.contains("projectTeamChatRouter.clearPendingStartConfirmation(activeProj.id, nextDirective.chatId)"),
        )
        assertFalse(
            "startTeamWork queued directive branch must NOT clear capturedOriginChatId confirmation when dispatching another chat's fallback directive",
            startPreLaunch.contains("clearPendingStartConfirmation(activeProj.id, capturedOriginChatId)"),
        )
        assertFalse(
            "startTeamWork queued directive branch must NOT clear confirmation by projectId alone",
            startPreLaunch.contains("clearPendingStartConfirmation(activeProj.id)"),
        )
        assertTrue(
            "submitAutonomousTeamObjective completion must clear confirmation scoped by targetChatId",
            mainVm.contains("projectTeamChatRouter.clearPendingStartConfirmation(activeProj.id, targetChatId)"),
        )
    }

    @Test
    fun pendingStartConfirmationIsIsolatedPerProjectAndPerChat() {
        val router = ProjectTeamChatRouter()

        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-A",
                chatId = "chat-A1",
                proactiveObjective = "Continue proj-A work",
                hasRecoverableTasks = true,
            ),
        )
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-B",
                chatId = "chat-B1",
                proactiveObjective = "Continue proj-B work",
                hasRecoverableTasks = false,
            ),
        )

        // Confirmations are strictly isolated by (projectId, chatId)
        assertTrue(router.isAwaitingStartConfirmation("proj-A", "chat-A1"))
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-A2"))
        assertTrue(router.isAwaitingStartConfirmation("proj-B", "chat-B1"))
        assertFalse(router.isAwaitingStartConfirmation("proj-B", "chat-A1"))

        // Querying with a mismatched chatId returns null so chat-A2 cannot confirm chat-A1's prompt
        assertNull(router.getPendingStartConfirmation("proj-A", "chat-A2"))
        assertEquals("Continue proj-A work", router.getPendingStartConfirmation("proj-A", "chat-A1")?.proactiveObjective)

        // matchStartConfirmation confirms strictly in originating (projectId, chatId) when idle
        val matched = router.matchStartConfirmation(
            projectId = "proj-A",
            chatId = "chat-A1",
            replyText = "โอเค ทำต่อเลย",
            teamIsRunning = false,
            runningProjectId = null,
        )
        assertEquals("chat-A1", matched?.chatId)
        assertEquals("Continue proj-A work", matched?.proactiveObjective)

        // Mismatched chat, running team, another running project, or non-confirmation reply must NOT confirm
        assertNull(
            router.matchStartConfirmation("proj-A", "chat-A2", "โอเค ทำต่อเลย", teamIsRunning = false, runningProjectId = null),
        )
        assertNull(
            router.matchStartConfirmation("proj-A", "chat-A1", "โอเค ทำต่อเลย", teamIsRunning = true, runningProjectId = "proj-A"),
        )
        assertNull(
            router.matchStartConfirmation("proj-A", "chat-A1", "โอเค ทำต่อเลย", teamIsRunning = false, runningProjectId = "proj-B"),
        )
        assertNull(
            router.matchStartConfirmation(
                "proj-A",
                "chat-A1",
                "Start building this based on our finalized discussion.",
                teamIsRunning = false,
                runningProjectId = null,
            ),
        )

        // Clearing chat-A2 (e.g. a new text or image task submitted in chat B) leaves chat-A1 and proj-B untouched,
        // so returning to chat-A1 and replying with confirmation still succeeds
        router.clearPendingStartConfirmation("proj-A", "chat-A2")
        assertTrue(router.isAwaitingStartConfirmation("proj-A", "chat-A1"))
        assertTrue(router.isAwaitingStartConfirmation("proj-B", "chat-B1"))
        val stillConfirmableAfterChatBTask = router.matchStartConfirmation(
            projectId = "proj-A",
            chatId = "chat-A1",
            replyText = "โอเค ทำต่อเลย",
            teamIsRunning = false,
            runningProjectId = null,
        )
        assertEquals("chat-A1", stillConfirmableAfterChatBTask?.chatId)
        assertEquals("Continue proj-A work", stillConfirmableAfterChatBTask?.proactiveObjective)

        // Clearing chat-A1 removes only proj-A's confirmation
        router.clearPendingStartConfirmation("proj-A", "chat-A1")
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-A1"))
        assertNull(
            router.matchStartConfirmation("proj-A", "chat-A1", "โอเค ทำต่อเลย", teamIsRunning = false, runningProjectId = null),
        )
        assertTrue(router.isAwaitingStartConfirmation("proj-B", "chat-B1"))

        // Confirmation reply matching recognizes concise Thai/English confirmations
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("โอเค ทำต่อเลย"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("ทำต่อ"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("ทำต่อครับ"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("โอเคครับ ทำต่อเลย"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("ยืนยัน"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("ok"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("ok, continue!"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("yes, go ahead"))
        assertTrue(ProjectTeamChatRouter.isStartConfirmationReply("continue"))

        // Rejects questions, negations, standalone polite particles, and new task/discussion-build commands
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("Start building this based on our finalized discussion."))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("Start a new calculator app"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("ไม่ทำต่อแล้ว"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("don't continue"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("no, cancel"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("ทำต่อหรือยัง?"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("continue?"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("ครับ"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("please"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("Implement OAuth2 login screen with biometric fallback and full unit tests"))
        assertFalse(ProjectTeamChatRouter.isStartConfirmationReply("Build a calculator screen"))
    }

    @Test
    fun queuedFallbackDirectiveDispatchPreservesOriginChatConfirmation() {
        val router = ProjectTeamChatRouter()

        // Chat A has a pending Start AI Team confirmation; Chat B has a queued directive (Chat A has none)
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-A",
                chatId = "chat-A",
                proactiveObjective = "Continue proj-A work from chat A",
                hasRecoverableTasks = true,
            ),
        )
        router.enqueueDirective("proj-A", "chat-B", "Fix billing bug in chat B")

        // Tapping Start in chat A prefers chat A's queue, falls back to chat B's directive
        val fallbackDirective = router.pollNextDirective("proj-A", preferredChatId = "chat-A")
        assertEquals("chat-B", fallbackDirective?.chatId)
        assertEquals("Fix billing bug in chat B", fallbackDirective?.objective)

        // Clearing ONLY the dispatched directive's chat (chat-B) preserves chat-A's confirmation
        router.clearPendingStartConfirmation("proj-A", fallbackDirective!!.chatId)
        assertTrue(router.isAwaitingStartConfirmation("proj-A", "chat-A"))
        assertEquals(
            "Continue proj-A work from chat A",
            router.getPendingStartConfirmation("proj-A", "chat-A")?.proactiveObjective,
        )
        val stillConfirmableInChatA = router.matchStartConfirmation(
            projectId = "proj-A",
            chatId = "chat-A",
            replyText = "โอเค ทำต่อเลย",
            teamIsRunning = false,
            runningProjectId = null,
        )
        assertEquals("chat-A", stillConfirmableInChatA?.chatId)

        // When chat A itself has a queued directive, tapping Start in chat A dispatches chat A's directive
        // and clearing nextDirective.chatId clears chat A's confirmation
        router.enqueueDirective("proj-A", "chat-A", "Implement chat A feature")
        val ownDirective = router.pollNextDirective("proj-A", preferredChatId = "chat-A")
        assertEquals("chat-A", ownDirective?.chatId)
        router.clearPendingStartConfirmation("proj-A", ownDirective!!.chatId)
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-A"))
        assertNull(router.getPendingStartConfirmation("proj-A", "chat-A"))
    }

    @Test
    fun startingAiTeamInSecondChatPreservesFirstChatPendingConfirmation() {
        val router = ProjectTeamChatRouter()

        // Chat A starts AI Team in proj-A and receives a pending confirmation
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-A",
                chatId = "chat-A",
                proactiveObjective = "Continue proj-A work from chat A",
                hasRecoverableTasks = true,
            ),
        )
        // Another project also has a pending confirmation to ensure cross-project isolation
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-B",
                chatId = "chat-B-other",
                proactiveObjective = "Continue proj-B work",
                hasRecoverableTasks = false,
            ),
        )

        // Starting AI Team in chat B of the SAME project proj-A must NOT overwrite chat A's pending confirmation
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-A",
                chatId = "chat-B",
                proactiveObjective = "Continue proj-A work from chat B",
                hasRecoverableTasks = false,
            ),
        )

        // Both chat A and chat B retain their own independent pending confirmations; chat C has none
        assertTrue(router.isAwaitingStartConfirmation("proj-A", "chat-A"))
        assertTrue(router.isAwaitingStartConfirmation("proj-A", "chat-B"))
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-C"))

        val pendingA = router.getPendingStartConfirmation("proj-A", "chat-A")
        val pendingB = router.getPendingStartConfirmation("proj-A", "chat-B")
        assertEquals("chat-A", pendingA?.chatId)
        assertEquals("Continue proj-A work from chat A", pendingA?.proactiveObjective)
        assertEquals(true, pendingA?.hasRecoverableTasks)
        assertEquals("chat-B", pendingB?.chatId)
        assertEquals("Continue proj-A work from chat B", pendingB?.proactiveObjective)
        assertEquals(false, pendingB?.hasRecoverableTasks)

        // Returning to chat A and confirming still matches chat A's confirmation strictly
        val matchedA = router.matchStartConfirmation(
            projectId = "proj-A",
            chatId = "chat-A",
            replyText = "โอเค ทำต่อเลย",
            teamIsRunning = false,
            runningProjectId = null,
        )
        assertEquals("chat-A", matchedA?.chatId)
        assertEquals("Continue proj-A work from chat A", matchedA?.proactiveObjective)

        // Confirming or clearing chat B clears ONLY chat B and leaves chat A intact
        router.clearPendingStartConfirmation("proj-A", "chat-B")
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-B"))
        assertNull(router.getPendingStartConfirmation("proj-A", "chat-B"))
        assertTrue(router.isAwaitingStartConfirmation("proj-A", "chat-A"))
        assertEquals(
            "Continue proj-A work from chat A",
            router.getPendingStartConfirmation("proj-A", "chat-A")?.proactiveObjective,
        )

        // Re-adding chat B and clearing proj-A (project-wide stop/delete) removes both chats in proj-A, leaving proj-B intact
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = "proj-A",
                chatId = "chat-B",
                proactiveObjective = "Second chat B confirmation",
                hasRecoverableTasks = true,
            ),
        )
        router.clearProject("proj-A")
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-A"))
        assertFalse(router.isAwaitingStartConfirmation("proj-A", "chat-B"))
        assertNull(router.getPendingStartConfirmation("proj-A", "chat-A"))
        assertNull(router.getPendingStartConfirmation("proj-A", "chat-B"))
        assertTrue(router.isAwaitingStartConfirmation("proj-B", "chat-B-other"))
    }

    @Test
    fun concurrentStartAiTeamInspectionsInDifferentChatsDoNotCancelEachOther() = runBlocking {
        val root = tempFolder.newFolder("sessions_concurrent_start_inspections")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val router = ProjectTeamChatRouter()
        val typingTracker = ProjectChatTypingTracker()
        val projectId = "proj-A"

        val chatAId = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        val chatBId = store.createNewChat(projectId, nowMillis = 2_000L).activeChatId
        val targetA = ProjectChatTurnTarget(projectId, chatAId, AgentSlot.AGENT_1)
        val targetB = ProjectChatTurnTarget(projectId, chatBId, AgentSlot.AGENT_1)

        val chatAStarted = CompletableDeferred<Unit>()
        val releaseChatA = CompletableDeferred<Unit>()
        val chatBStarted = CompletableDeferred<Unit>()
        val releaseChatB = CompletableDeferred<Unit>()

        // 1. Chat A starts AI Team inspection and suspends mid-flight (simulating workspace scan + 280ms delay)
        val jobA = router.launchStartInspection(this, projectId, chatAId) {
            typingTracker.markTyping(targetA, "SPV")
            try {
                chatAStarted.complete(Unit)
                releaseChatA.await()
                router.setPendingStartConfirmation(
                    PendingStartConfirmation(
                        projectId = projectId,
                        chatId = chatAId,
                        proactiveObjective = "Continue proj-A from chat A",
                        hasRecoverableTasks = true,
                    ),
                )
                store.appendMessage(
                    projectId = projectId,
                    chatId = chatAId,
                    message = GroupChatMessage(
                        id = "inspect-a",
                        senderSlot = AgentSlot.AGENT_1,
                        senderName = "SPV",
                        isUser = false,
                        text = "Chat A inspection report",
                        timestamp = 3_000L,
                        suggestedTaskPrompt = "โอเค ทำต่อเลย",
                    ),
                )
            } finally {
                if (!router.hasOtherActiveStartInspection(projectId, chatAId, coroutineContext[Job])) {
                    typingTracker.clearTyping(targetA)
                }
            }
        }
        chatAStarted.await()
        assertTrue(router.hasActiveStartInspection(projectId, chatAId))

        // 2. While Chat A is still suspended, Chat B in the SAME project starts AI Team inspection
        val jobB = router.launchStartInspection(this, projectId, chatBId) {
            typingTracker.markTyping(targetB, "SPV")
            try {
                chatBStarted.complete(Unit)
                releaseChatB.await()
                router.setPendingStartConfirmation(
                    PendingStartConfirmation(
                        projectId = projectId,
                        chatId = chatBId,
                        proactiveObjective = "Continue proj-A from chat B",
                        hasRecoverableTasks = true,
                    ),
                )
                store.appendMessage(
                    projectId = projectId,
                    chatId = chatBId,
                    message = GroupChatMessage(
                        id = "inspect-b",
                        senderSlot = AgentSlot.AGENT_1,
                        senderName = "SPV",
                        isUser = false,
                        text = "Chat B inspection report",
                        timestamp = 3_100L,
                        suggestedTaskPrompt = "โอเค ทำต่อเลย",
                    ),
                )
            } finally {
                if (!router.hasOtherActiveStartInspection(projectId, chatBId, coroutineContext[Job])) {
                    typingTracker.clearTyping(targetB)
                }
            }
        }
        chatBStarted.await()

        // Chat A must NOT have been cancelled by starting Chat B!
        assertFalse("Starting AI Team in chat B must NOT cancel chat A's in-flight inspection", jobA.isCancelled)
        assertTrue(router.hasActiveStartInspection(projectId, chatAId))
        assertTrue(router.hasActiveStartInspection(projectId, chatBId))

        // 3. Chat B finishes first, then Chat A finishes — both confirmations and reports are preserved!
        releaseChatB.complete(Unit)
        jobB.join()
        assertFalse(jobB.isCancelled)
        assertFalse(jobA.isCancelled)
        assertTrue(router.isAwaitingStartConfirmation(projectId, chatBId))

        releaseChatA.complete(Unit)
        jobA.join()
        assertFalse(jobA.isCancelled)
        assertTrue(router.isAwaitingStartConfirmation(projectId, chatAId))
        assertTrue(router.isAwaitingStartConfirmation(projectId, chatBId))
        assertEquals("Continue proj-A from chat A", router.getPendingStartConfirmation(projectId, chatAId)?.proactiveObjective)
        assertEquals("Continue proj-A from chat B", router.getPendingStartConfirmation(projectId, chatBId)?.proactiveObjective)
        assertEquals(listOf("Chat A inspection report"), store.getMessages(projectId, chatAId).map { it.text })
        assertEquals(listOf("Chat B inspection report"), store.getMessages(projectId, chatBId).map { it.text })
        assertFalse(router.hasActiveStartInspection(projectId, chatAId))
        assertFalse(router.hasActiveStartInspection(projectId, chatBId))
        assertFalse(typingTracker.hasAnyActiveTyping())

        // 4. Starting a replacement inspection in the SAME chat A cancels ONLY chat A's prior job,
        // preserves chat A's replacement typing indicator, and leaves chat B's in-flight inspection intact!
        val chatAFirstStarted = CompletableDeferred<Unit>()
        val chatAFirstHold = CompletableDeferred<Unit>()
        val chatBHoldStarted = CompletableDeferred<Unit>()
        val chatBHold = CompletableDeferred<Unit>()
        val otherProjectStarted = CompletableDeferred<Unit>()
        val otherProjectHold = CompletableDeferred<Unit>()

        val jobAFirst = router.launchStartInspection(this, projectId, chatAId) {
            typingTracker.markTyping(targetA, "SPV")
            try {
                chatAFirstStarted.complete(Unit)
                chatAFirstHold.await()
            } finally {
                if (!router.hasOtherActiveStartInspection(projectId, chatAId, coroutineContext[Job])) {
                    typingTracker.clearTyping(targetA)
                }
            }
        }
        val jobBHold = router.launchStartInspection(this, projectId, chatBId) {
            chatBHoldStarted.complete(Unit)
            chatBHold.await()
        }
        val jobOtherProject = router.launchStartInspection(this, "proj-B", "chat-other") {
            otherProjectStarted.complete(Unit)
            otherProjectHold.await()
        }
        chatAFirstStarted.await()
        chatBHoldStarted.await()
        otherProjectStarted.await()

        val chatASecondStarted = CompletableDeferred<Unit>()
        val chatASecondHold = CompletableDeferred<Unit>()
        val jobASecond = router.launchStartInspection(this, projectId, chatAId) {
            typingTracker.markTyping(targetA, "SPV")
            try {
                chatASecondStarted.complete(Unit)
                chatASecondHold.await()
            } finally {
                if (!router.hasOtherActiveStartInspection(projectId, chatAId, coroutineContext[Job])) {
                    typingTracker.clearTyping(targetA)
                }
            }
        }
        jobAFirst.join()
        chatASecondStarted.await()

        assertTrue("Re-starting in the same chat A must cancel superseded chat A job", jobAFirst.isCancelled)
        assertFalse("Replacement chat A job must stay active", jobASecond.isCancelled)
        assertFalse("Re-starting in chat A must NOT cancel chat B", jobBHold.isCancelled)
        assertEquals(
            "Superseded chat A finally block must NOT clear replacement chat A typing indicator",
            "SPV",
            typingTracker.snapshotFor(projectId, chatAId).typingAgentName,
        )

        // 5. Cancelling chat B leaves chat A active; cancelling proj-A leaves proj-B active!
        router.cancelStartInspection(projectId, chatBId)
        jobBHold.join()
        assertTrue(jobBHold.isCancelled)
        assertFalse(jobASecond.isCancelled)

        router.cancelStartInspectionsForProject(projectId)
        jobASecond.join()
        assertTrue(jobASecond.isCancelled)
        assertFalse("Cancelling proj-A inspections must NOT cancel proj-B", jobOtherProject.isCancelled)
        assertFalse(typingTracker.hasAnyActiveTyping())

        otherProjectHold.complete(Unit)
        jobOtherProject.join()
        assertFalse(jobOtherProject.isCancelled)
    }

    @Test
    fun confirmingStartAiTeamInChatBDuringChatAStartupWindowDoesNotCancelChatA() = runBlocking {
        val root = tempFolder.newFolder("sessions_confirmed_start_exclusivity")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val router = ProjectTeamChatRouter()
        val projectId = "proj-A"

        val chatAId = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        val chatBId = store.createNewChat(projectId, nowMillis = 2_000L).activeChatId

        // Both Chat A and Chat B have pending Start AI Team confirmations in the same project
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatAId,
                proactiveObjective = "Continue proj-A from chat A",
                hasRecoverableTasks = true,
            ),
        )
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                proactiveObjective = "Continue proj-A from chat B",
                hasRecoverableTasks = true,
            ),
        )

        var teamIsRunning = false
        var runningProjectId: String? = null
        var sharedTeamCycleJob: Job? = null

        val chatAEnteredStartupWindow = CompletableDeferred<Unit>()
        val releaseChatAStartupWindow = CompletableDeferred<Unit>()
        var chatACompleted = false

        // 1. Owner confirms Chat A: onClaimed synchronously marks teamIsRunning = true BEFORE delay/IO startup window
        val claimedA = router.tryLaunchConfirmedStart(
            scope = this,
            projectId = projectId,
            chatId = chatAId,
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            externalActiveJob = sharedTeamCycleJob,
            onClaimed = { _, claimedJob ->
                sharedTeamCycleJob = claimedJob
                teamIsRunning = true
                runningProjectId = projectId
            },
        ) { pending ->
            try {
                // Simulates the 240 ms confirmation delay + syncTeamProfilesForProject IO window
                chatAEnteredStartupWindow.complete(Unit)
                releaseChatAStartupWindow.await()
                store.appendMessage(
                    projectId = projectId,
                    chatId = pending.chatId,
                    message = GroupChatMessage(
                        id = "confirm-a-started",
                        senderSlot = AgentSlot.AGENT_1,
                        senderName = "SPV",
                        isUser = false,
                        text = "Chat A confirmed start executed",
                        timestamp = 3_000L,
                        messageType = GroupMessageType.TASK_ASSIGNMENT,
                    ),
                )
                chatACompleted = true
            } finally {
                if (sharedTeamCycleJob === coroutineContext[Job]) {
                    sharedTeamCycleJob = null
                    teamIsRunning = false
                    runningProjectId = null
                }
            }
        }

        assertTrue("Chat A confirmation must be claimed", claimedA != null)
        // Synchronous invariants immediately upon return (even before delay/IO finishes):
        assertTrue("teamIsRunning must be set synchronously on claim", teamIsRunning)
        assertEquals(projectId, runningProjectId)
        assertTrue(router.hasActiveConfirmedStart(projectId))
        assertFalse("Chat A pending confirmation must be consumed on claim", router.isAwaitingStartConfirmation(projectId, chatAId))
        assertTrue("Chat B pending confirmation must remain untouched", router.isAwaitingStartConfirmation(projectId, chatBId))

        chatAEnteredStartupWindow.await()

        // 2. During Chat A's startup window, Owner attempts to confirm Chat B (even if caller passed stale teamIsRunning = false!)
        assertNull(
            "matchStartConfirmation must reject Chat B while Chat A's confirmed start is active (even with stale flags)",
            router.matchStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                replyText = "โอเค ทำต่อเลย",
                teamIsRunning = false,
                runningProjectId = null,
            ),
        )
        assertNull(
            "matchStartConfirmation must reject Chat B when teamIsRunning is true",
            router.matchStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                replyText = "โอเค ทำต่อเลย",
                teamIsRunning = teamIsRunning,
                runningProjectId = runningProjectId,
                activeTeamCycleJob = sharedTeamCycleJob,
            ),
        )

        var chatBBodyRan = false
        val claimedBWhileARunning = router.tryLaunchConfirmedStart(
            scope = this,
            projectId = projectId,
            chatId = chatBId,
            teamIsRunning = false, // even with stale false, activeConfirmedStartJob + externalActiveJob block it!
            runningProjectId = null,
            externalActiveJob = sharedTeamCycleJob,
        ) {
            chatBBodyRan = true
        }

        assertNull("Confirming Chat B during Chat A's startup window must be rejected", claimedBWhileARunning)
        assertFalse("Chat B execution body must NOT run while Chat A is starting", chatBBodyRan)
        assertFalse("Chat A's accepted start job must NOT be cancelled by Chat B", claimedA!!.job.isCancelled)
        assertTrue("Chat B's pending confirmation must remain intact after rejection", router.isAwaitingStartConfirmation(projectId, chatBId))
        assertEquals(chatAId, router.resolveTaskChatId(projectId))

        // 3. Release Chat A's startup window and confirm Chat A completes cleanly in Chat A
        releaseChatAStartupWindow.complete(Unit)
        claimedA.job.join()

        assertFalse(claimedA.job.isCancelled)
        assertTrue("Chat A confirmed execution must finish cleanly", chatACompleted)
        assertFalse("teamIsRunning must clear after Chat A finishes", teamIsRunning)
        assertNull(runningProjectId)
        assertFalse(router.hasActiveConfirmedStart(projectId))
        assertEquals(listOf("Chat A confirmed start executed"), store.getMessages(projectId, chatAId).map { it.text })
        assertTrue("Chat B must have zero leaked messages from Chat A", store.getMessages(projectId, chatBId).isEmpty())

        // 4. Once Chat A has finished and team is idle again, Chat B's preserved confirmation can now succeed!
        val matchedBAfterIdle = router.matchStartConfirmation(
            projectId = projectId,
            chatId = chatBId,
            replyText = "โอเค ทำต่อเลย",
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            activeTeamCycleJob = sharedTeamCycleJob,
        )
        assertEquals(chatBId, matchedBAfterIdle?.chatId)

        var chatBExecutedAfterIdle = false
        val claimedBAfterIdle = router.tryLaunchConfirmedStart(
            scope = this,
            projectId = projectId,
            chatId = chatBId,
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            externalActiveJob = sharedTeamCycleJob,
            onClaimed = { _, claimedJob ->
                sharedTeamCycleJob = claimedJob
                teamIsRunning = true
                runningProjectId = projectId
            },
        ) { pending ->
            try {
                store.appendMessage(
                    projectId = projectId,
                    chatId = pending.chatId,
                    message = GroupChatMessage(
                        id = "confirm-b-started",
                        senderSlot = AgentSlot.AGENT_1,
                        senderName = "SPV",
                        isUser = false,
                        text = "Chat B confirmed start executed",
                        timestamp = 4_000L,
                        messageType = GroupMessageType.TASK_ASSIGNMENT,
                    ),
                )
                chatBExecutedAfterIdle = true
            } finally {
                if (sharedTeamCycleJob === coroutineContext[Job]) {
                    sharedTeamCycleJob = null
                    teamIsRunning = false
                    runningProjectId = null
                }
            }
        }
        assertTrue("Chat B must succeed once Chat A has completed", claimedBAfterIdle != null)
        claimedBAfterIdle!!.job.join()
        assertTrue(chatBExecutedAfterIdle)
        assertFalse(router.isAwaitingStartConfirmation(projectId, chatBId))
        assertEquals(listOf("Chat B confirmed start executed"), store.getMessages(projectId, chatBId).map { it.text })
    }

    @Test
    fun automaticRecoveryAfterIoSuspensionDoesNotCancelAcceptedStartAiTeamRun() = runBlocking {
        val root = tempFolder.newFolder("sessions_auto_recovery_vs_confirmed_start")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val router = ProjectTeamChatRouter()
        val projectId = "proj-A"

        val oldChatId = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        val chatAId = store.createNewChat(projectId, nowMillis = 2_000L).activeChatId
        val chatBId = store.createNewChat(projectId, nowMillis = 3_000L).activeChatId

        // Bind a prior recoverable task to oldChatId, and give Chat A & Chat B pending Start AI Team confirmations
        router.bindTaskChat(projectId, "task-old-recoverable", oldChatId)
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatAId,
                proactiveObjective = "Continue proj-A from chat A",
                hasRecoverableTasks = true,
            ),
        )
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                proactiveObjective = "Continue proj-A from chat B",
                hasRecoverableTasks = true,
            ),
        )

        var teamIsRunning = false
        var runningProjectId: String? = null
        var sharedTeamCycleJob: Job? = null
        var activeSupervisedTaskId: String? = null

        val recoveryEnteredIo = CompletableDeferred<Unit>()
        val releaseRecoveryIo = CompletableDeferred<Unit>()
        val chatAStarted = CompletableDeferred<Unit>()
        val releaseChatA = CompletableDeferred<Unit>()
        var recoveryClaimedDuringChatA = false
        var recoveryBodyRanDuringChatA = false
        var chatACompleted = false

        // 1. Network recovery sees the team is idle, then suspends on IO to find a recoverable task
        val networkRecoveryTask = launch {
            assertFalse(teamIsRunning)
            assertFalse(router.hasActiveTeamExecution())
            recoveryEnteredIo.complete(Unit)
            releaseRecoveryIo.await()
            val recoverableTaskId = "task-old-recoverable"

            // When IO returns, Chat A has ALREADY confirmed Start AI Team!
            // Even if the caller passed stale teamIsRunning = false, router mutual exclusion rejects it.
            val launchedWithStaleFlags = router.tryLaunchAutomaticRecovery(
                scope = this@runBlocking,
                projectId = projectId,
                chatId = oldChatId,
                taskId = recoverableTaskId,
                teamIsRunning = false,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
                onClaimed = { job ->
                    recoveryClaimedDuringChatA = true
                    activeSupervisedTaskId = recoverableTaskId
                    sharedTeamCycleJob = job
                },
            ) {
                recoveryBodyRanDuringChatA = true
            }
            assertNull("Automatic recovery must be rejected while Chat A's confirmed start is active (even with stale flags)", launchedWithStaleFlags)

            val launchedWithLiveState = router.tryLaunchAutomaticRecovery(
                scope = this@runBlocking,
                projectId = projectId,
                chatId = oldChatId,
                taskId = recoverableTaskId,
                teamIsRunning = teamIsRunning,
                runningProjectId = runningProjectId,
                externalActiveJob = sharedTeamCycleJob,
                onClaimed = { job ->
                    recoveryClaimedDuringChatA = true
                    activeSupervisedTaskId = recoverableTaskId
                    sharedTeamCycleJob = job
                },
            ) {
                recoveryBodyRanDuringChatA = true
            }
            assertNull("Automatic recovery must be rejected while teamIsRunning is true", launchedWithLiveState)
        }
        recoveryEnteredIo.await()

        // 2. During network recovery's IO suspension, Chat A confirms Start AI Team
        val claimedA = router.tryLaunchConfirmedStart(
            scope = this,
            projectId = projectId,
            chatId = chatAId,
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            externalActiveJob = sharedTeamCycleJob,
            onClaimed = { _, claimedJob ->
                sharedTeamCycleJob = claimedJob
                teamIsRunning = true
                runningProjectId = projectId
            },
        ) { pending ->
            try {
                chatAStarted.complete(Unit)
                releaseChatA.await()
                activeSupervisedTaskId = "task-chat-A"
                store.appendMessage(
                    projectId = projectId,
                    chatId = pending.chatId,
                    message = GroupChatMessage(
                        id = "chat-a-accepted-run",
                        senderSlot = AgentSlot.AGENT_1,
                        senderName = "SPV",
                        isUser = false,
                        text = "Chat A accepted Start AI Team completed",
                        timestamp = 4_000L,
                        messageType = GroupMessageType.COMPLETION_REPORT,
                    ),
                )
                chatACompleted = true
            } finally {
                if (sharedTeamCycleJob === coroutineContext[Job]) {
                    sharedTeamCycleJob = null
                    teamIsRunning = false
                    runningProjectId = null
                }
            }
        }
        assertTrue("Chat A confirmation must succeed while team is idle", claimedA != null)
        chatAStarted.await()

        // 3. Release network recovery IO while Chat A is still in its startup window
        releaseRecoveryIo.complete(Unit)
        networkRecoveryTask.join()

        assertFalse("Automatic recovery must NOT invoke onClaimed when rejected", recoveryClaimedDuringChatA)
        assertFalse("Automatic recovery body must NOT execute when rejected", recoveryBodyRanDuringChatA)
        assertNull("Automatic recovery must NOT overwrite activeSupervisedTaskId during Chat A startup", activeSupervisedTaskId)
        assertFalse("Automatic recovery must NOT cancel Chat A's accepted Start AI Team job", claimedA!!.job.isCancelled)
        assertEquals(
            "Automatic recovery must NOT overwrite project task chat binding from Chat A back to oldChatId",
            chatAId,
            router.resolveTaskChatId(projectId),
        )

        // 4. Release Chat A and verify it finishes cleanly in Chat A with zero leakage
        releaseChatA.complete(Unit)
        claimedA.job.join()
        assertTrue(chatACompleted)
        assertEquals("task-chat-A", activeSupervisedTaskId)
        assertFalse(teamIsRunning)
        assertFalse(router.hasActiveTeamExecution())
        assertEquals(listOf("Chat A accepted Start AI Team completed"), store.getMessages(projectId, chatAId).map { it.text })
        assertTrue(store.getMessages(projectId, oldChatId).isEmpty())

        // 5. Reverse race: once idle, automatic recovery CAN claim the exclusive execution slot,
        // and while recovery is active, neither Chat B confirmation nor a duplicate recovery can cancel it
        val recoveryStarted = CompletableDeferred<Unit>()
        val releaseRecoveryRun = CompletableDeferred<Unit>()
        var recoveryRunCompleted = false

        val recoveryJob = router.tryLaunchAutomaticRecovery(
            scope = this,
            projectId = projectId,
            chatId = oldChatId,
            taskId = "task-old-recoverable",
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            externalActiveJob = sharedTeamCycleJob,
            onClaimed = { claimedJob ->
                activeSupervisedTaskId = "task-old-recoverable"
                sharedTeamCycleJob = claimedJob
                teamIsRunning = true
                runningProjectId = projectId
            },
        ) {
            try {
                recoveryStarted.complete(Unit)
                releaseRecoveryRun.await()
                recoveryRunCompleted = true
            } finally {
                if (sharedTeamCycleJob === coroutineContext[Job]) {
                    sharedTeamCycleJob = null
                    teamIsRunning = false
                    runningProjectId = null
                }
            }
        }
        assertTrue("Automatic recovery must succeed when team is idle", recoveryJob != null)
        assertTrue(router.hasActiveAutoRecovery(projectId))
        assertTrue(router.hasActiveTeamExecution(projectId))
        recoveryStarted.await()

        // While automatic recovery is active, Chat B confirmation and a second recovery must both be rejected
        assertNull(
            "matchStartConfirmation must reject Chat B while automatic recovery is active",
            router.matchStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                replyText = "โอเค ทำต่อเลย",
                teamIsRunning = false,
                runningProjectId = null,
            ),
        )
        assertNull(
            "tryLaunchConfirmedStart must reject Chat B while automatic recovery is active",
            router.tryLaunchConfirmedStart(
                scope = this,
                projectId = projectId,
                chatId = chatBId,
                teamIsRunning = false,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
            ) {},
        )
        assertNull(
            "Duplicate automatic recovery must be rejected while first recovery is active",
            router.tryLaunchAutomaticRecovery(
                scope = this,
                projectId = projectId,
                chatId = oldChatId,
                taskId = "task-duplicate",
                teamIsRunning = false,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
            ) {},
        )
        assertTrue("Chat B's pending confirmation must remain preserved while recovery runs", router.isAwaitingStartConfirmation(projectId, chatBId))
        assertFalse("Active recovery job must NOT be cancelled", recoveryJob!!.isCancelled)

        // Release recovery -> state clears cleanly and Chat B can now confirm
        releaseRecoveryRun.complete(Unit)
        recoveryJob.join()
        assertTrue(recoveryRunCompleted)
        assertFalse(router.hasActiveAutoRecovery(projectId))
        assertFalse(router.hasActiveTeamExecution(projectId))
        assertEquals(
            chatBId,
            router.matchStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                replyText = "โอเค ทำต่อเลย",
                teamIsRunning = teamIsRunning,
                runningProjectId = runningProjectId,
                activeTeamCycleJob = sharedTeamCycleJob,
            )?.chatId,
        )
    }

    @Test
    fun automaticRecoveryPathsUseNonPreemptiveRouterClaimWithoutCancellingActiveRuns() {
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
        if (repoRoot == null) return

        val mainVm = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/MainViewModel.kt").readText()

        fun extractFunction(signature: String, nextAnchor: String): String {
            val start = mainVm.indexOf(signature)
            val end = mainVm.indexOf(nextAnchor, startIndex = start)
            assertTrue("Missing function $signature", start > 0 && end > start)
            return mainVm.substring(start, end)
        }

        // 1. Network recovery must recheck/claim atomically via tryAutoResumeTeamWork after IO suspension,
        // NEVER setting activeSupervisedTaskId directly or calling preemptive resumeTeamWork().
        val networkRecoveryBody = extractFunction(
            "private fun resumeAfterNetworkReturned()",
            "fun setAutoInstallMissingTools(",
        )
        assertTrue(
            "resumeAfterNetworkReturned must delegate to tryAutoResumeTeamWork",
            networkRecoveryBody.contains("tryAutoResumeTeamWork("),
        )
        assertFalse(
            "resumeAfterNetworkReturned must NOT directly overwrite activeSupervisedTaskId before claiming",
            networkRecoveryBody.contains("activeSupervisedTaskId ="),
        )
        assertFalse(
            "resumeAfterNetworkReturned must NOT call preemptive resumeTeamWork()",
            networkRecoveryBody.contains("resumeTeamWork("),
        )

        // 2. Opened-project auto-resume must delegate to tryAutoResumeTeamWork without mutating
        // activeSupervisedTaskId or calling preemptive resumeTeamWork().
        val openedProjectRecoveryBody = extractFunction(
            "private fun maybeAutoResumeOpenedProject(",
            "fun createTeamProject(",
        )
        assertTrue(
            "maybeAutoResumeOpenedProject must delegate to tryAutoResumeTeamWork",
            openedProjectRecoveryBody.contains("tryAutoResumeTeamWork("),
        )
        assertFalse(
            "maybeAutoResumeOpenedProject must NOT directly overwrite activeSupervisedTaskId before claiming",
            openedProjectRecoveryBody.contains("activeSupervisedTaskId ="),
        )
        assertFalse(
            "maybeAutoResumeOpenedProject must NOT call preemptive resumeTeamWork()",
            openedProjectRecoveryBody.contains("resumeTeamWork("),
        )

        // 3. Cooldown auto-resume must delegate to tryAutoResumeTeamWork without mutating
        // activeSupervisedTaskId or calling preemptive resumeTeamWork().
        val scheduledRecoveryBody = extractFunction(
            "private fun maybeScheduleAutoResumeForProject(",
            "fun stopTeamWork()",
        )
        assertTrue(
            "maybeScheduleAutoResumeForProject must delegate to tryAutoResumeTeamWork",
            scheduledRecoveryBody.contains("tryAutoResumeTeamWork("),
        )
        assertFalse(
            "maybeScheduleAutoResumeForProject must NOT directly overwrite activeSupervisedTaskId before claiming",
            scheduledRecoveryBody.contains("activeSupervisedTaskId ="),
        )
        assertFalse(
            "maybeScheduleAutoResumeForProject must NOT call preemptive resumeTeamWork()",
            scheduledRecoveryBody.contains("resumeTeamWork("),
        )

        // 4. Model-verification auto-resume must also delegate to tryAutoResumeTeamWork without
        // overwriting activeSupervisedTaskId or calling preemptive resumeTeamWork().
        val modelVerifiedBody = extractFunction(
            "private fun onAgentModelVerifiedUsable(",
            "fun toggleAgentEnabled(",
        )
        assertTrue(
            "onAgentModelVerifiedUsable must delegate to tryAutoResumeTeamWork",
            modelVerifiedBody.contains("tryAutoResumeTeamWork("),
        )
        assertFalse(
            "onAgentModelVerifiedUsable must NOT directly overwrite activeSupervisedTaskId before claiming",
            modelVerifiedBody.contains("activeSupervisedTaskId ="),
        )
        assertFalse(
            "onAgentModelVerifiedUsable must NOT call preemptive resumeTeamWork()",
            modelVerifiedBody.contains("resumeTeamWork("),
        )

        // 5. tryAutoResumeTeamWork itself must use projectTeamChatRouter.tryLaunchAutomaticRecovery,
        // NEVER cancel teamCycleJob, and only assign activeSupervisedTaskId inside onClaimed.
        val tryAutoResumeBody = extractFunction(
            "private fun tryAutoResumeTeamWork(",
            "private suspend fun executeResumedTaskCycle(",
        )
        assertTrue(
            "tryAutoResumeTeamWork must claim exclusively via projectTeamChatRouter.tryLaunchAutomaticRecovery",
            tryAutoResumeBody.contains("projectTeamChatRouter.tryLaunchAutomaticRecovery("),
        )
        assertTrue(
            "tryAutoResumeTeamWork must recheck isTeamExecutionBusy(state)",
            tryAutoResumeBody.contains("isTeamExecutionBusy(state)"),
        )
        assertFalse(
            "tryAutoResumeTeamWork must NEVER cancel an active teamCycleJob",
            tryAutoResumeBody.contains("teamCycleJob?.cancel()"),
        )
        val onClaimedIdx = tryAutoResumeBody.indexOf("onClaimed = {")
        val setActiveTaskIdx = tryAutoResumeBody.indexOf("activeSupervisedTaskId = taskId")
        assertTrue(
            "tryAutoResumeTeamWork must assign activeSupervisedTaskId ONLY inside onClaimed",
            onClaimedIdx > 0 && setActiveTaskIdx > onClaimedIdx,
        )
    }

    @Test
    fun liveRoleHandoverCannotCancelAcceptedStartAiTeamRunOrRerouteTaskToAnotherChat() = runBlocking {
        val projectId = "proj-handover-race"
        val store = ProjectChatSessionStore(sessionsRootDir = tempFolder.newFolder("handover_race_sessions"))
        val chatAId = store.ensureInitialized(projectId).activeChatId
        val chatBId = store.createNewChat(projectId, title = "Chat B").activeChatId
        val router = ProjectTeamChatRouter()

        // Seed an existing task owned by Chat A plus Chat A's pending Start AI Team confirmation
        router.bindTaskChat(projectId, "task-chat-A-existing", chatAId)
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatAId,
                proactiveObjective = "Execute accepted Start AI Team run for Chat A",
                hasRecoverableTasks = true,
            ),
        )

        var sharedTeamCycleJob: Job? = null
        var teamIsRunning = false
        var runningProjectId: String? = null
        var activeSupervisedTaskId: String? = null

        val handoverEnteredIo = CompletableDeferred<Unit>()
        val releaseHandoverIo = CompletableDeferred<Unit>()
        val chatAStarted = CompletableDeferred<Unit>()
        val releaseChatA = CompletableDeferred<Unit>()
        var handoverResumeClaimedDuringChatA = false
        var handoverSubmitClaimedDuringChatA = false
        var handoverBodyRanDuringChatA = false
        var chatACompleted = false

        // 1. Live role handover triggered from Chat B starts IO while team appears idle
        val handoverCoroutine = launch {
            assertFalse(teamIsRunning)
            handoverEnteredIo.complete(Unit)
            releaseHandoverIo.await()

            // When IO returns, Chat A has ALREADY confirmed Start AI Team!
            // Attempt A: handover tries to resume an existing active task from Chat B (even with stale flags)
            val resumeRejected = router.tryLaunchAutomaticRecovery(
                scope = this@runBlocking,
                projectId = projectId,
                chatId = chatBId,
                taskId = "task-chat-A-existing",
                preserveExistingTaskChat = true,
                teamIsRunning = false,
                teamIsPaused = false,
                allowWhenPaused = true,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
                onClaimed = { job ->
                    handoverResumeClaimedDuringChatA = true
                    sharedTeamCycleJob = job
                },
            ) {
                handoverBodyRanDuringChatA = true
            }
            assertNull("Live handover resume must be rejected while Chat A's accepted Start AI Team run is active", resumeRejected)

            // Attempt B: handover tries to submit a fresh handover objective from Chat B (no active DB task yet)
            val submitRejected = router.tryLaunchTeamExecution(
                scope = this@runBlocking,
                projectId = projectId,
                chatId = chatBId,
                preserveExistingTaskChat = false,
                teamIsRunning = false,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
                onClaimed = { _, job ->
                    handoverSubmitClaimedDuringChatA = true
                    sharedTeamCycleJob = job
                },
            ) {
                handoverBodyRanDuringChatA = true
            }
            assertNull("Live handover submit must be rejected while Chat A's accepted Start AI Team run is active", submitRejected)
        }
        handoverEnteredIo.await()

        // 2. While Chat B's handover is in IO, Chat A confirms Start AI Team
        val claimedA = router.tryLaunchConfirmedStart(
            scope = this,
            projectId = projectId,
            chatId = chatAId,
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            externalActiveJob = sharedTeamCycleJob,
            onClaimed = { _, claimedJob ->
                sharedTeamCycleJob = claimedJob
                teamIsRunning = true
                runningProjectId = projectId
            },
        ) { pending ->
            try {
                chatAStarted.complete(Unit)
                releaseChatA.await()
                activeSupervisedTaskId = "task-chat-A-accepted"
                router.bindTaskChat(projectId, "task-chat-A-accepted", pending.chatId)
                store.appendMessage(
                    projectId = projectId,
                    chatId = pending.chatId,
                    message = GroupChatMessage(
                        id = "msg-chat-a-accepted-done",
                        senderSlot = AgentSlot.AGENT_1,
                        senderName = "SPV",
                        isUser = false,
                        text = "Chat A accepted Start AI Team finished",
                        timestamp = 5_000L,
                        messageType = GroupMessageType.COMPLETION_REPORT,
                    ),
                )
                chatACompleted = true
            } finally {
                if (sharedTeamCycleJob === coroutineContext[Job]) {
                    sharedTeamCycleJob = null
                    teamIsRunning = false
                    runningProjectId = null
                }
            }
        }
        assertTrue("Chat A confirmation must succeed while idle", claimedA != null)
        chatAStarted.await()

        // 3. Release Chat B's handover IO while Chat A is still active in its startup window
        releaseHandoverIo.complete(Unit)
        handoverCoroutine.join()

        assertFalse("Handover resume must NOT invoke onClaimed when rejected", handoverResumeClaimedDuringChatA)
        assertFalse("Handover submit must NOT invoke onClaimed when rejected", handoverSubmitClaimedDuringChatA)
        assertFalse("Handover body must NOT execute when rejected", handoverBodyRanDuringChatA)
        assertFalse("Live role handover must NOT cancel Chat A's accepted Start AI Team job", claimedA!!.job.isCancelled)
        assertEquals(
            "Live role handover from Chat B must NOT reroute project task chat away from Chat A",
            chatAId,
            router.resolveTaskChatId(projectId),
        )
        assertEquals(
            "Live role handover from Chat B must NOT reroute Chat A's existing task away from Chat A",
            chatAId,
            router.resolveTaskChatId(projectId, taskId = "task-chat-A-existing"),
        )

        // 4. Release Chat A and verify it completes cleanly in Chat A with zero leakage to Chat B
        releaseChatA.complete(Unit)
        claimedA.job.join()
        assertTrue(chatACompleted)
        assertEquals("task-chat-A-accepted", activeSupervisedTaskId)
        assertFalse(teamIsRunning)
        assertFalse(router.hasActiveTeamExecution(projectId))
        assertEquals(listOf("Chat A accepted Start AI Team finished"), store.getMessages(projectId, chatAId).map { it.text })
        assertTrue(store.getMessages(projectId, chatBId).isEmpty())

        // 5. Once idle, resuming Chat A's task via handover or Resume button from Chat B MUST preserve Chat A
        // (never rerouting the task to Chat B), and while that execution is active, Start confirmations are blocked.
        val resumeStarted = CompletableDeferred<Unit>()
        val releaseResume = CompletableDeferred<Unit>()
        var resolvedResumeChat: String? = null
        val resumedJob = router.tryLaunchTeamExecution(
            scope = this,
            projectId = projectId,
            chatId = chatBId,
            taskId = "task-chat-A-existing",
            preserveExistingTaskChat = true,
            teamIsRunning = teamIsRunning,
            runningProjectId = runningProjectId,
            externalActiveJob = sharedTeamCycleJob,
            onClaimed = { effectiveChat, job ->
                resolvedResumeChat = effectiveChat
                sharedTeamCycleJob = job
                teamIsRunning = true
                runningProjectId = projectId
            },
        ) { effectiveChat ->
            try {
                assertEquals("Preserved resume must run in Chat A, not Chat B", chatAId, effectiveChat)
                resumeStarted.complete(Unit)
                releaseResume.await()
            } finally {
                if (sharedTeamCycleJob === coroutineContext[Job]) {
                    sharedTeamCycleJob = null
                    teamIsRunning = false
                    runningProjectId = null
                }
            }
        }
        assertTrue("Idle resume with preserveExistingTaskChat must succeed", resumedJob != null)
        assertEquals("Preserved resume must stay pinned to Chat A", chatAId, resolvedResumeChat)
        assertEquals(chatAId, router.resolveTaskChatId(projectId, taskId = "task-chat-A-existing"))
        assertTrue(router.hasActiveTeamExecution(projectId))
        resumeStarted.await()

        // While activeTeamExecutionJob is running, confirmed Start AI Team and automatic recovery are both rejected
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatBId,
                proactiveObjective = "Chat B objective",
                hasRecoverableTasks = false,
            ),
        )
        assertNull(
            "tryLaunchConfirmedStart must reject while activeTeamExecutionJob is active",
            router.tryLaunchConfirmedStart(
                scope = this,
                projectId = projectId,
                chatId = chatBId,
                teamIsRunning = false,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
            ) {},
        )
        assertNull(
            "tryLaunchAutomaticRecovery must reject while activeTeamExecutionJob is active",
            router.tryLaunchAutomaticRecovery(
                scope = this,
                projectId = projectId,
                chatId = chatBId,
                taskId = "task-chat-A-existing",
                teamIsRunning = false,
                runningProjectId = null,
                externalActiveJob = sharedTeamCycleJob,
            ) {},
        )
        assertFalse("Active team execution job must NOT be cancelled", resumedJob!!.isCancelled)

        releaseResume.complete(Unit)
        resumedJob.join()
        assertFalse(router.hasActiveTeamExecution(projectId))
    }

    @Test
    fun liveRoleHandoverAndManualLaunchPathsAreNonPreemptiveAndPreserveTaskOriginChat() {
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
        if (repoRoot == null) return

        val mainVm = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/MainViewModel.kt").readText()

        fun extractFunction(signature: String, nextAnchor: String): String {
            val start = mainVm.indexOf(signature)
            val end = mainVm.indexOf(nextAnchor, startIndex = start)
            assertTrue("Missing function $signature", start > 0 && end > start)
            return mainVm.substring(start, end)
        }

        // 1. tryHandleLiveRoleHandover must NEVER call preemptive resumeTeamWork(), must check
        // isTeamExecutionBusy before/after IO, must resume idle tasks via tryAutoResumeTeamWork
        // with originChatId = null + fallbackChatId = chatId (preserving originating chat), and
        // must pass expectedProjectId = projectId when submitting a new handover objective.
        val handoverBody = extractFunction(
            "private fun tryHandleLiveRoleHandover(",
            "private fun handleIdleAgentChatReply(",
        )
        assertFalse(
            "tryHandleLiveRoleHandover must NOT call resumeTeamWork(",
            handoverBody.contains("resumeTeamWork("),
        )
        assertFalse(
            "tryHandleLiveRoleHandover must NOT cancel shared teamCycleJob",
            handoverBody.contains("teamCycleJob?.cancel()"),
        )
        assertTrue(
            "tryHandleLiveRoleHandover must guard against active runs with isTeamExecutionBusy",
            handoverBody.contains("if (isTeamExecutionBusy(_state.value))"),
        )
        assertTrue(
            "tryHandleLiveRoleHandover must resume idle tasks via tryAutoResumeTeamWork",
            handoverBody.contains("tryAutoResumeTeamWork("),
        )
        assertTrue(
            "tryHandleLiveRoleHandover must preserve existing task origin chat (originChatId = null, fallbackChatId = chatId)",
            handoverBody.contains("originChatId = null") && handoverBody.contains("fallbackChatId = chatId"),
        )
        assertTrue(
            "tryHandleLiveRoleHandover must scope fresh handover submission by expectedProjectId = projectId",
            handoverBody.contains("expectedProjectId = projectId"),
        )
        val preCheckIdx = handoverBody.indexOf("if (!canChatPerformLiveRoleHandover(projectId, chatId))")
        val launchIdx = handoverBody.indexOf("viewModelScope.launch {")
        val ioCheckIdx = handoverBody.indexOf("if (!canChatPerformLiveRoleHandover(projectId, chatId))", startIndex = launchIdx)
        val applyHandoverIdx = handoverBody.indexOf("applyLiveRoleHandover(")
        assertTrue(
            "tryHandleLiveRoleHandover must check execution ownership synchronously BEFORE launching IO and BEFORE calling applyLiveRoleHandover",
            preCheckIdx in 1 until launchIdx && ioCheckIdx in (launchIdx + 1) until applyHandoverIdx,
        )
        assertTrue(
            "tryHandleLiveRoleHandover must pass taskFilter to applyLiveRoleHandover so another chat's task cannot be mutated",
            handoverBody.contains("taskFilter = taskOwnershipFilter"),
        )
        assertTrue(
            "tryHandleLiveRoleHandover must scope resumable task lookup by chat ownership",
            handoverBody.contains("findResumableTaskIdForProjectChat(projectId, chatId)"),
        )
        assertFalse(
            "tryHandleLiveRoleHandover must NOT use unscoped findResumableTaskIdForProject(projectId)",
            handoverBody.contains("findResumableTaskIdForProject(projectId)"),
        )

        // 2. submitAutonomousTeamObjective must claim exclusively via projectTeamChatRouter.tryLaunchTeamExecution,
        // NEVER cancel an active teamCycleJob, and NEVER overwrite projectTaskChatIds before claiming.
        val submitBody = extractFunction(
            "fun submitAutonomousTeamObjective(",
            "fun clearTeamChat()",
        )
        assertTrue(
            "submitAutonomousTeamObjective must claim via projectTeamChatRouter.tryLaunchTeamExecution",
            submitBody.contains("projectTeamChatRouter.tryLaunchTeamExecution("),
        )
        assertTrue(
            "submitAutonomousTeamObjective must check isTeamExecutionBusy before claiming",
            submitBody.contains("if (isTeamExecutionBusy(currentState)) return"),
        )
        assertFalse(
            "submitAutonomousTeamObjective must NEVER cancel an active teamCycleJob",
            submitBody.contains("teamCycleJob?.cancel()"),
        )
        val submitPreClaim = submitBody.substring(0, submitBody.indexOf("projectTeamChatRouter.tryLaunchTeamExecution("))
        assertFalse(
            "submitAutonomousTeamObjective must NOT overwrite projectTaskChatIds before claiming",
            submitPreClaim.contains("bindProjectTaskChat("),
        )

        // 3. Globally in MainViewModel.kt, ONLY pauseTeamWork() and stopTeamWork() may cancel teamCycleJob.
        val cancelPositions = Regex("teamCycleJob\\?\\.cancel\\(\\)").findAll(mainVm).map { it.range.first }.toList()
        val pauseStart = mainVm.indexOf("fun pauseTeamWork()")
        val pauseEnd = mainVm.indexOf("private fun isTeamExecutionBusy(", startIndex = pauseStart)
        val stopStart = mainVm.indexOf("fun stopTeamWork()")
        val stopEnd = mainVm.indexOf("private fun ensureSupervisorSnapshotCollector()", startIndex = stopStart)
        assertTrue("pauseTeamWork and stopTeamWork anchors must exist", pauseStart > 0 && pauseEnd > pauseStart && stopStart > 0 && stopEnd > stopStart)
        assertEquals("Only pauseTeamWork and stopTeamWork may cancel teamCycleJob", 2, cancelPositions.size)
        assertTrue(
            "Every teamCycleJob?.cancel() must be inside pauseTeamWork or stopTeamWork",
            cancelPositions.all { pos -> (pos in pauseStart until pauseEnd) || (pos in stopStart until stopEnd) },
        )
    }

    @Test
    fun liveRoleHandoverCannotMutateExecutionOrTasksOwnedByAnotherChat() = runBlocking {
        val projectId = "proj-handover-ownership"
        val otherProjectId = "proj-other-ownership"
        val chatStore = ProjectChatSessionStore(sessionsRootDir = tempFolder.newFolder("handover_ownership_sessions"))
        val chatAId = chatStore.ensureInitialized(projectId).activeChatId
        val chatBId = chatStore.createNewChat(projectId, title = "Chat B").activeChatId
        val otherProjChatId = chatStore.ensureInitialized(otherProjectId).activeChatId
        val router = ProjectTeamChatRouter()

        val taskStore = InMemoryOrqenTaskStore()
        taskStore.upsertProject(ProjectEntity(projectId = projectId, projectName = "Ownership Project", workspacePath = "/tmp/own"))
        taskStore.upsertProject(ProjectEntity(projectId = otherProjectId, projectName = "Other Project", workspacePath = "/tmp/other"))

        // Task A is currently RUNNING in proj-A (intentionally NOT yet individually bound in taskOriginChatIds,
        // simulating a reconciled or in-startup task during Chat A's accepted Start AI Team run).
        taskStore.upsertTask(
            TaskEntity(
                taskId = "T-CHAT-A",
                projectId = projectId,
                title = "Chat A Active Task",
                description = "Owned by Chat A",
                status = PersistentTaskStatus.RUNNING,
            ),
        )
        taskStore.upsertStep(TaskStepEntity("S-A1", "T-CHAT-A", 0, "Done step", "done", "agent-02", StepStatus.COMPLETED))
        taskStore.upsertStep(TaskStepEntity("S-A2", "T-CHAT-A", 1, "Running step", "run", "agent-01", StepStatus.RUNNING))

        // Task B is a separate PAUSED task explicitly owned by Chat B in the same project.
        taskStore.upsertTask(
            TaskEntity(
                taskId = "T-CHAT-B",
                projectId = projectId,
                title = "Chat B Paused Task",
                description = "Owned by Chat B",
                status = PersistentTaskStatus.PAUSED,
            ),
        )
        taskStore.upsertStep(TaskStepEntity("S-B1", "T-CHAT-B", 0, "Chat B step", "pending", "agent-01", StepStatus.PENDING))
        router.bindTaskChat(projectId, "T-CHAT-B", chatBId)

        // 1. Chat A confirms Start AI Team — Chat A now owns the active execution for projectId.
        router.setPendingStartConfirmation(
            PendingStartConfirmation(
                projectId = projectId,
                chatId = chatAId,
                proactiveObjective = "Continue Chat A execution",
                hasRecoverableTasks = true,
            ),
        )
        val chatAStarted = CompletableDeferred<Unit>()
        val releaseChatA = CompletableDeferred<Unit>()
        val claimedA = router.tryLaunchConfirmedStart(
            scope = this,
            projectId = projectId,
            chatId = chatAId,
            teamIsRunning = false,
            runningProjectId = null,
        ) {
            chatAStarted.complete(Unit)
            releaseChatA.await()
        }
        assertTrue("Chat A confirmed start must be accepted", claimedA != null)
        chatAStarted.await()
        assertEquals(ActiveTeamExecutionOwner(projectId, chatAId), router.activeExecutionOwner())

        // 2. While Chat A owns the active execution, Chat B (and another project) MUST be blocked from
        // live role handover — zero steps reassigned, S-A2 stays RUNNING on agent-01, zero handover events!
        assertFalse(
            "Chat B must NOT be allowed to apply live role handover during Chat A's active run",
            router.canApplyLiveRoleHandover(projectId, chatBId),
        )
        assertFalse(
            "Another project must NOT be allowed to apply live role handover during Chat A's active run",
            router.canApplyLiveRoleHandover(otherProjectId, otherProjChatId),
        )
        assertFalse(
            "Chat B must NOT be allowed to mutate T-CHAT-A during Chat A's active run",
            router.canChatMutateTask(projectId, chatBId, "T-CHAT-A"),
        )
        val chatBReassignedDuringChatA = TeamGroupChatRouter.applyLiveRoleHandover(
            store = taskStore,
            projectId = projectId,
            takeoverAgentId = "agent-03",
            relievedAgentId = "agent-01",
            taskFilter = { task -> router.canChatMutateTask(projectId, chatBId, task.taskId) },
        )
        assertEquals("Chat B must reassign 0 steps while Chat A owns the active run", 0, chatBReassignedDuringChatA)
        val stepA2AfterChatB = taskStore.getStep("S-A2")
        assertEquals("Chat A's running step must keep original agent", "agent-01", stepA2AfterChatB?.assignedAgentId)
        assertEquals("Chat A's running step must stay RUNNING (not reset to READY)", StepStatus.RUNNING, stepA2AfterChatB?.status)
        assertTrue(
            "Chat B must NOT insert LIVE_ROLE_HANDOVER events into Chat A's task",
            taskStore.listTaskEvents("T-CHAT-A").none { it.eventType == "LIVE_ROLE_HANDOVER" },
        )

        // 3. The OWNING chat (Chat A) IS allowed to perform live role handover on its own task (T-CHAT-A),
        // while STILL preserving Chat B's separate paused task (T-CHAT-B) untouched!
        assertTrue(
            "Owning Chat A must be allowed to apply live role handover on its active run",
            router.canApplyLiveRoleHandover(projectId, chatAId),
        )
        assertTrue(router.canChatMutateTask(projectId, chatAId, "T-CHAT-A"))
        assertFalse(
            "Owning Chat A must NOT mutate T-CHAT-B explicitly bound to Chat B",
            router.canChatMutateTask(projectId, chatAId, "T-CHAT-B"),
        )
        val chatAReassigned = TeamGroupChatRouter.applyLiveRoleHandover(
            store = taskStore,
            projectId = projectId,
            takeoverAgentId = "agent-03",
            relievedAgentId = "agent-01",
            taskFilter = { task -> router.canChatMutateTask(projectId, chatAId, task.taskId) },
        )
        assertEquals("Chat A should reassign only its own running step", 1, chatAReassigned)
        assertEquals("agent-02", taskStore.getStep("S-A1")?.assignedAgentId)
        assertEquals(StepStatus.COMPLETED, taskStore.getStep("S-A1")?.status)
        assertEquals("agent-03", taskStore.getStep("S-A2")?.assignedAgentId)
        assertEquals(StepStatus.READY, taskStore.getStep("S-A2")?.status)
        assertEquals(1, taskStore.listTaskEvents("T-CHAT-A").count { it.eventType == "LIVE_ROLE_HANDOVER" })
        // Chat B's task must remain completely untouched
        assertEquals("agent-01", taskStore.getStep("S-B1")?.assignedAgentId)
        assertEquals(StepStatus.PENDING, taskStore.getStep("S-B1")?.status)
        assertTrue(taskStore.listTaskEvents("T-CHAT-B").none { it.eventType == "LIVE_ROLE_HANDOVER" })

        // Complete Chat A's confirmed run and bind T-CHAT-A to Chat A
        releaseChatA.complete(Unit)
        claimedA!!.job.join()
        assertNull("activeExecutionOwner must clear when confirmed run finishes", router.activeExecutionOwner())
        router.bindTaskChat(projectId, "T-CHAT-A", chatAId)

        // 4. Even when the team is IDLE, Chat B still cannot mutate Chat A's bound task (T-CHAT-A),
        // and can only mutate its own task (T-CHAT-B).
        taskStore.upsertStep(TaskStepEntity("S-A2", "T-CHAT-A", 1, "Running step", "run", "agent-01", StepStatus.RUNNING))
        assertFalse(router.canChatMutateTask(projectId, chatBId, "T-CHAT-A"))
        assertTrue(router.canChatMutateTask(projectId, chatBId, "T-CHAT-B"))
        val idleChatBReassigned = TeamGroupChatRouter.applyLiveRoleHandover(
            store = taskStore,
            projectId = projectId,
            takeoverAgentId = "agent-03",
            relievedAgentId = "agent-01",
            taskFilter = { task -> router.canChatMutateTask(projectId, chatBId, task.taskId) },
        )
        assertEquals("Idle Chat B should reassign only T-CHAT-B's step, never T-CHAT-A", 1, idleChatBReassigned)
        assertEquals("agent-01", taskStore.getStep("S-A2")?.assignedAgentId)
        assertEquals(StepStatus.RUNNING, taskStore.getStep("S-A2")?.status)
        assertEquals("agent-03", taskStore.getStep("S-B1")?.assignedAgentId)
        assertEquals(StepStatus.PENDING, taskStore.getStep("S-B1")?.status)

        // 5. TOCTOU race: Chat B passes pre-check while idle, suspends before IO, Chat A claims execution
        // via tryLaunchTeamExecution / tryLaunchAutomaticRecovery, then Chat B wakes up and attempts handover.
        taskStore.upsertStep(TaskStepEntity("S-B1", "T-CHAT-B", 0, "Chat B step", "pending", "agent-01", StepStatus.PENDING))
        val chatBPreCheckPassed = router.canApplyLiveRoleHandover(projectId, chatBId)
        assertTrue("Pre-check passes while team is idle", chatBPreCheckPassed)

        val chatBWaitingForIo = CompletableDeferred<Unit>()
        val releaseChatBIo = CompletableDeferred<Unit>()
        var chatBMutatedAfterRace = -1
        val chatBCoroutine = launch {
            chatBWaitingForIo.complete(Unit)
            releaseChatBIo.await()
            chatBMutatedAfterRace = if (router.canApplyLiveRoleHandover(projectId, chatBId)) {
                TeamGroupChatRouter.applyLiveRoleHandover(
                    store = taskStore,
                    projectId = projectId,
                    takeoverAgentId = "agent-03",
                    relievedAgentId = "agent-01",
                    taskFilter = { task -> router.canChatMutateTask(projectId, chatBId, task.taskId) },
                )
            } else {
                0
            }
        }
        chatBWaitingForIo.await()

        // Chat A claims execution while Chat B is suspended before IO
        val execStarted = CompletableDeferred<Unit>()
        val releaseExec = CompletableDeferred<Unit>()
        val execJob = router.tryLaunchTeamExecution(
            scope = this,
            projectId = projectId,
            chatId = chatAId,
            taskId = "T-CHAT-A",
            teamIsRunning = false,
            runningProjectId = null,
        ) {
            execStarted.complete(Unit)
            releaseExec.await()
        }
        assertTrue(execJob != null)
        execStarted.await()
        assertEquals(ActiveTeamExecutionOwner(projectId, chatAId), router.activeExecutionOwner())

        releaseChatBIo.complete(Unit)
        chatBCoroutine.join()
        assertEquals("Re-check inside IO must block Chat B after Chat A claimed execution", 0, chatBMutatedAfterRace)
        assertEquals("agent-01", taskStore.getStep("S-A2")?.assignedAgentId)
        assertEquals(StepStatus.RUNNING, taskStore.getStep("S-A2")?.status)
        assertEquals("agent-01", taskStore.getStep("S-B1")?.assignedAgentId)

        releaseExec.complete(Unit)
        execJob!!.join()
        assertNull(router.activeExecutionOwner())

        // Verify automatic recovery slot also tracks owning chat accurately
        val recStarted = CompletableDeferred<Unit>()
        val releaseRec = CompletableDeferred<Unit>()
        val recJob = router.tryLaunchAutomaticRecovery(
            scope = this,
            projectId = projectId,
            chatId = chatAId,
            taskId = "T-CHAT-A",
            teamIsRunning = false,
            runningProjectId = null,
        ) {
            recStarted.complete(Unit)
            releaseRec.await()
        }
        assertTrue(recJob != null)
        recStarted.await()
        assertEquals(ActiveTeamExecutionOwner(projectId, chatAId), router.activeExecutionOwner())
        assertTrue(router.canApplyLiveRoleHandover(projectId, chatAId))
        assertFalse(router.canApplyLiveRoleHandover(projectId, chatBId))
        releaseRec.complete(Unit)
        recJob!!.join()
        assertNull(router.activeExecutionOwner())
    }

    @Test
    fun persistedTaskOwnershipSurvivesRestartAndBlocksCrossChatHandoverOrReconciliationHijack() {
        val root = tempFolder.newFolder("persisted_task_owner_sessions")
        val projectId = "proj-durable-owner"
        val storeBeforeRestart = ProjectChatSessionStore(sessionsRootDir = root)
        val chatAId = storeBeforeRestart.ensureInitialized(projectId).activeChatId
        val chatBId = storeBeforeRestart.createNewChat(projectId, title = "Chat B").activeChatId

        // Bind T-DURABLE-A to Chat A; subsequent non-overwriting bind from Chat B must preserve Chat A.
        assertEquals(chatAId, storeBeforeRestart.bindTaskOwner(projectId, "T-DURABLE-A", chatAId))
        assertEquals(
            "Non-overwriting bindTaskOwner must preserve existing owner Chat A",
            chatAId,
            storeBeforeRestart.bindTaskOwner(projectId, "T-DURABLE-A", chatBId, overwrite = false),
        )

        // Simulate full app restart: brand new ProjectChatSessionStore and empty in-memory ProjectTeamChatRouter
        val storeAfterRestart = ProjectChatSessionStore(sessionsRootDir = root)
        val routerAfterRestart = ProjectTeamChatRouter()
        assertEquals(chatAId, storeAfterRestart.getTaskOwnerChatId(projectId, "T-DURABLE-A"))
        assertNull(routerAfterRestart.getTaskOwnerChatId("T-DURABLE-A"))

        val linkedChats = listOfNotNull(storeAfterRestart.getTaskOwnerChatId(projectId, "T-DURABLE-A"))
        assertTrue(
            "Owning Chat A must still be allowed to mutate T-DURABLE-A after restart",
            routerAfterRestart.canChatMutateTask(
                projectId = projectId,
                chatId = chatAId,
                taskId = "T-DURABLE-A",
                linkedConversationIds = linkedChats,
            ),
        )
        assertFalse(
            "Other Chat B must be blocked from mutating T-DURABLE-A after restart even with empty in-memory router",
            routerAfterRestart.canChatMutateTask(
                projectId = projectId,
                chatId = chatBId,
                taskId = "T-DURABLE-A",
                linkedConversationIds = linkedChats,
            ),
        )

        // Source-level verification of MainViewModel + AutonomousSupervisorEngine wiring
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
        if (repoRoot != null) {
            val mainVm = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/MainViewModel.kt").readText()
            val startFnStart = mainVm.indexOf("fun startTeamWork(originChatId: String?)")
            val startFnLaunch = mainVm.indexOf("projectTeamChatRouter.launchStartInspection(", startIndex = startFnStart)
            assertTrue(startFnStart > 0 && startFnLaunch > startFnStart)
            val startPreLaunch = mainVm.substring(startFnStart, startFnLaunch)
            assertFalse(
                "Unconfirmed startTeamWork inspection must NOT overwrite projectTaskChatIds before confirmation",
                startPreLaunch.contains("bindProjectTaskChat("),
            )

            val confirmFnStart = mainVm.indexOf("private fun confirmAndStartPendingTeamWork(")
            val confirmFnEnd = mainVm.indexOf("private fun isThaiUiLanguage(): Boolean", startIndex = confirmFnStart)
            assertTrue(confirmFnStart > 0 && confirmFnEnd > confirmFnStart)
            val confirmBody = mainVm.substring(confirmFnStart, confirmFnEnd)
            assertTrue(
                "confirmAndStartPendingTeamWork must scope reconcileActiveTasksOnce by projectIdFilter = activeProj.id",
                confirmBody.contains("projectIdFilter = activeProj.id"),
            )
            assertTrue(
                "confirmAndStartPendingTeamWork must bind task ownership inside onTaskResuming before superviseTask runs",
                confirmBody.contains("onTaskResuming =") && confirmBody.contains("persistAndBindTaskOwner("),
            )

            val supervisorSrc = File(repoRoot, "app/src/main/java/com/jarves/mh/multiagent/supervisor/AutonomousSupervisorEngine.kt").readText()
            val recStart = supervisorSrc.indexOf("suspend fun reconcileActiveTasksOnce(")
            val recEnd = supervisorSrc.indexOf("fun handleWatchdogEvaluation(", startIndex = recStart)
            assertTrue(recStart > 0 && recEnd > recStart)
            val recBody = supervisorSrc.substring(recStart, recEnd)
            val onResumingIdx = recBody.indexOf("onTaskResuming?.invoke(task)")
            val superviseIdx = recBody.lastIndexOf("superviseTask(")
            assertTrue(
                "reconcileActiveTasksOnce must invoke onTaskResuming BEFORE superviseTask",
                onResumingIdx in 1 until superviseIdx,
            )
        }
    }

    @Test
    fun freshProjectStartsWithEmptyHistoryAndListingDoesNotCreateSessionsOnDisk() {
        val root = tempFolder.newFolder("sessions_fresh_empty_history")
        val store = ProjectChatSessionStore(sessionsRootDir = root)
        val projectId = "proj-brand-new"

        // 1. Listing history before initialization must return empty and write zero files.
        assertTrue(store.listSessions(projectId).isEmpty())
        assertTrue(store.getMessages(projectId, "nonexistent").isEmpty())
        assertNull(store.switchChat(projectId, "nonexistent"))
        assertNull(store.getTaskOwnerChatId(projectId, "T-NONE"))
        assertTrue(store.getTaskOwners(projectId).isEmpty())
        assertEquals(0, root.walkTopDown().filter { it.isFile }.count())

        // 2. Initializing a fresh project prepares a ready activeChatId but keeps history empty and disk clean.
        val initSnap = store.ensureInitialized(projectId, defaultTitle = "แชทใหม่", nowMillis = 1_000L)
        assertTrue(initSnap.activeChatId.isNotBlank())
        assertTrue(initSnap.sessions.isEmpty())
        assertFalse(initSnap.hasHistory)
        assertTrue(initSnap.activeMessages.isEmpty())
        assertTrue(store.listSessions(projectId).isEmpty())
        assertEquals(0, root.walkTopDown().filter { it.isFile }.count())

        // 3. Clearing an already-empty fresh project must not materialize a phantom session.
        val clearedSnap = store.clearChat(projectId, initSnap.activeChatId, nowMillis = 1_500L)
        assertTrue(clearedSnap.sessions.isEmpty())
        assertFalse(clearedSnap.hasHistory)
        assertEquals(0, root.walkTopDown().filter { it.isFile }.count())

        // 4. Restarting on a fresh project still reports empty history with zero disk files.
        val restartedStore = ProjectChatSessionStore(sessionsRootDir = root)
        val afterRestart = restartedStore.ensureInitialized(projectId, defaultTitle = "แชทใหม่", nowMillis = 2_000L)
        assertTrue(afterRestart.sessions.isEmpty())
        assertFalse(afterRestart.hasHistory)
        assertTrue(restartedStore.listSessions(projectId).isEmpty())
        assertEquals(0, root.walkTopDown().filter { it.isFile }.count())

        // 5. Evicting in-memory cache before first message still materializes activeChatId cleanly as session #1.
        val firstChatId = afterRestart.activeChatId
        restartedStore.evictInMemoryCache(keepProjectId = null, keepChatId = null)
        val firstAppend = restartedStore.appendMessage(
            projectId = projectId,
            chatId = firstChatId,
            message = GroupChatMessage(
                id = "fresh-m1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Start building chat history view",
                timestamp = 3_000L,
            ),
        )
        assertTrue(firstAppend.belongsToActiveChat)
        assertEquals(firstChatId, firstAppend.activeChatId)
        assertEquals(1, firstAppend.updatedSessions.size)
        assertEquals("Start building chat history view", firstAppend.updatedSessions.first().title)

        // 6. After restart, the first real conversation persists in history.
        val reloaded = ProjectChatSessionStore(sessionsRootDir = root)
        val reloadedSnap = reloaded.ensureInitialized(projectId)
        assertTrue(reloadedSnap.hasHistory)
        assertEquals(1, reloadedSnap.sessions.size)
        assertEquals(firstChatId, reloadedSnap.activeChatId)
        assertEquals(listOf("Start building chat history view"), reloadedSnap.activeMessages.map { it.text })
    }

    @Test
    fun explicitNewChatOnFreshProjectCreatesSingleSessionAndPreservesCrossProjectHistoryOrder() {
        val root = tempFolder.newFolder("sessions_fresh_explicit_new_chat")
        val store = ProjectChatSessionStore(sessionsRootDir = root)

        val projA = "proj-fresh-a"
        val projB = "proj-fresh-b"

        // Fresh Project A starts empty; explicitly tapping "New Chat" creates exactly 1 session (not 2).
        val initA = store.ensureInitialized(projA, defaultTitle = "แชทใหม่", nowMillis = 1_000L)
        assertTrue(initA.sessions.isEmpty())
        val createdA = store.createNewChat(projA, title = "แชทใหม่", nowMillis = 2_000L)
        assertNotEquals(initA.activeChatId, createdA.activeChatId)
        assertEquals(1, createdA.sessions.size)
        assertTrue(createdA.hasHistory)
        assertTrue(createdA.activeMessages.isEmpty())

        // Project B remains completely unaffected and still shows empty history.
        assertTrue(store.listSessions(projB).isEmpty())
        val initB = store.ensureInitialized(projB, nowMillis = 2_500L)
        assertTrue(initB.sessions.isEmpty())
        assertFalse(initB.hasHistory)

        // Adding a message to chat 1 in Project A, then creating chat 2 and messaging chat 1 again sorts most recent first.
        val chatA1 = createdA.activeChatId
        store.appendMessage(
            projectId = projA,
            chatId = chatA1,
            message = GroupChatMessage(
                id = "a1-m1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Older chat topic",
                timestamp = 3_000L,
            ),
        )
        val chatA2 = store.createNewChat(projA, title = "แชทใหม่", nowMillis = 4_000L).activeChatId
        store.appendMessage(
            projectId = projA,
            chatId = chatA2,
            message = GroupChatMessage(
                id = "a2-m1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Newer chat topic",
                timestamp = 5_000L,
            ),
        )

        val sessionsA = store.listSessions(projA)
        assertEquals(listOf(chatA2, chatA1), sessionsA.map { it.chatId })
        assertTrue(store.listSessions(projB).isEmpty())

        // Continuing an older chat moves it to the top of the project's history list.
        store.appendMessage(
            projectId = projA,
            chatId = chatA1,
            message = GroupChatMessage(
                id = "a1-m2",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Follow-up in older chat",
                timestamp = 6_000L,
            ),
        )
        assertEquals(listOf(chatA1, chatA2), store.listSessions(projA).map { it.chatId })
    }
}

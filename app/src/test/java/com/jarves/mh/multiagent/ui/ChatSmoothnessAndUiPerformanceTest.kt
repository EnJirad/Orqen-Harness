package com.jarves.mh.multiagent.ui

import androidx.compose.ui.text.AnnotatedString
import com.jarves.mh.multiagent.chat.GroupChatMessage
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentActivityState
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression & performance guard tests for smooth app launch, instant non-blocking project entry,
 * progressive chat history windowing, stable Compose formatting keys, and bounded text parsing.
 */
class ChatSmoothnessAndUiPerformanceTest {

    private fun sampleMessage(index: Int, text: String = "Message #$index"): GroupChatMessage =
        GroupChatMessage(
            id = "msg-$index",
            senderSlot = if (index % 2 == 0) null else AgentSlot.AGENT_1,
            senderName = if (index % 2 == 0) "Owner" else "SPV",
            isUser = index % 2 == 0,
            text = text,
            timestamp = 1_700_000_000_000L + index * 60_000L,
        )

    private fun sampleAgent(slot: AgentSlot, name: String, working: Boolean, startedAt: Long): AgentState =
        AgentState(
            config = AgentConfig(
                slot = slot,
                name = name,
                role = AgentRole(AgentRoleType.SOFTWARE_ENGINEER, systemInstructions = "", responsibilities = emptyList()),
                providerId = "preset-antigravity",
                modelId = "gemini-3.8-flash-high",
            ),
            activityState = AgentActivityState(
                activity = if (working) ActivityType.WRITING_CODE else ActivityType.WAITING,
                currentTask = if (working) "Editing file $startedAt" else "",
                lastAction = "tick-$startedAt",
                startedAtElapsedMs = startedAt,
            ),
            isWorking = working,
        )

    @Test
    fun computeChatMessageWindowRendersTailFirstAndStepsCleanly() {
        val empty = ChatRenderPerformance.computeChatMessageWindow(emptyList())
        assertTrue(empty.visibleMessages.isEmpty())
        assertFalse(empty.canLoadMore)
        assertEquals(0, empty.hiddenCount)

        val small = (1..15).map { sampleMessage(it) }
        val smallWin = ChatRenderPerformance.computeChatMessageWindow(small)
        assertEquals(15, smallWin.visibleMessages.size)
        assertFalse(smallWin.canLoadMore)
        assertEquals(0, smallWin.hiddenCount)
        assertEquals("msg-1", smallWin.visibleMessages.first().id)
        assertEquals("msg-15", smallWin.visibleMessages.last().id)

        val large = (1..130).map { sampleMessage(it) }
        val win1 = ChatRenderPerformance.computeChatMessageWindow(
            messages = large,
            requestedVisibleCount = ChatRenderPerformance.INITIAL_VISIBLE_MESSAGES,
            loadMoreStep = ChatRenderPerformance.LOAD_MORE_STEP,
        )
        assertEquals(40, win1.visibleMessages.size)
        assertEquals(90, win1.hiddenCount)
        assertTrue(win1.canLoadMore)
        assertEquals("msg-91", win1.visibleMessages.first().id)
        assertEquals("msg-130", win1.visibleMessages.last().id)
        assertEquals(80, win1.nextVisibleCount)

        val win2 = ChatRenderPerformance.computeChatMessageWindow(large, win1.nextVisibleCount)
        assertEquals(80, win2.visibleMessages.size)
        assertEquals(50, win2.hiddenCount)
        assertEquals("msg-51", win2.visibleMessages.first().id)
        assertEquals(120, win2.nextVisibleCount)

        val win3 = ChatRenderPerformance.computeChatMessageWindow(large, win2.nextVisibleCount)
        assertEquals(120, win3.visibleMessages.size)
        assertEquals(10, win3.hiddenCount)
        assertEquals(130, win3.nextVisibleCount)

        val win4 = ChatRenderPerformance.computeChatMessageWindow(large, win3.nextVisibleCount)
        assertEquals(130, win4.visibleMessages.size)
        assertEquals(0, win4.hiddenCount)
        assertFalse(win4.canLoadMore)
    }

    @Test
    fun agentMentionIdentitiesStayStructurallyEqualAcrossVolatileActivityTicks() {
        val tick1 = listOf(
            sampleAgent(AgentSlot.AGENT_1, "SPV", working = false, startedAt = 0L),
            sampleAgent(AgentSlot.AGENT_2, "Builder", working = true, startedAt = 100L),
        )
        val tick2 = listOf(
            sampleAgent(AgentSlot.AGENT_1, "SPV", working = true, startedAt = 500L),
            sampleAgent(AgentSlot.AGENT_2, "Builder", working = false, startedAt = 999L),
        )
        val renamed = listOf(
            sampleAgent(AgentSlot.AGENT_1, "Lead SPV", working = true, startedAt = 500L),
            sampleAgent(AgentSlot.AGENT_2, "Builder", working = false, startedAt = 999L),
        )

        val id1 = ChatRenderPerformance.agentMentionIdentities(tick1)
        val id2 = ChatRenderPerformance.agentMentionIdentities(tick2)
        val idRenamed = ChatRenderPerformance.agentMentionIdentities(renamed)

        assertEquals("Volatile agent activity changes must NOT invalidate mention identity key", id1, id2)
        assertFalse("Actual agent rename must update mention identity key", id1 == idRenamed)
    }

    @Test
    fun formattedMessageCacheHitsInO1AndEvictsOldestBeyondCapacity() {
        val cache = FormattedMessageCache(maxEntries = 3)
        val computeCount = AtomicInteger(0)
        val ids = listOf(AgentMentionIdentity(AgentSlot.AGENT_1, "SPV"))

        fun keyFor(id: String) = FormattedMessageCache.CacheKey(
            messageId = id,
            textLength = 10,
            textHash = id.hashCode(),
            isUser = false,
            accentColorArgb = 0xFF7C9CFFL,
            mentionIdentities = ids,
        )

        val first = cache.getOrPut(keyFor("m1")) {
            computeCount.incrementAndGet()
            AnnotatedString("m1")
        }
        val firstAgain = cache.getOrPut(keyFor("m1")) {
            computeCount.incrementAndGet()
            AnnotatedString("should-not-recompute")
        }
        assertEquals("m1", first.text)
        assertEquals("m1", firstAgain.text)
        assertEquals(1, computeCount.get())

        cache.getOrPut(keyFor("m2")) { computeCount.incrementAndGet(); AnnotatedString("m2") }
        cache.getOrPut(keyFor("m3")) { computeCount.incrementAndGet(); AnnotatedString("m3") }
        // Touch m1 so m2 becomes LRU
        cache.getOrPut(keyFor("m1")) { computeCount.incrementAndGet(); AnnotatedString("m1-miss") }
        // Inserting m4 evicts m2, keeping cache strictly bounded at 3
        cache.getOrPut(keyFor("m4")) { computeCount.incrementAndGet(); AnnotatedString("m4") }

        assertEquals(3, cache.size())
        assertEquals(4, computeCount.get())
    }

    @Test
    fun extractMentionedFilesAndDisplayBoundsStayFastOnHugeMessagesAndWorkDetails() {
        val massiveWorkDetails = (1..250).map { idx ->
            "Step $idx edited app/src/main/java/File$idx.kt " + "x".repeat(4_000)
        }
        val hugeText = "Check app/src/main/java/MainActivity.kt and README.md\n" + "log line ".repeat(20_000)
        val msg = GroupChatMessage(
            id = "huge-1",
            senderSlot = AgentSlot.AGENT_2,
            senderName = "Builder",
            isUser = false,
            text = hugeText,
            relatedFilePath = "app/src/main/java/Entry.kt",
            workDetails = massiveWorkDetails,
        )

        val startNanos = System.nanoTime()
        val files = ChatRenderPerformance.extractMentionedFilesBounded(msg)
        val bounded = ChatRenderPerformance.boundDisplayTextForFormatting(hugeText)
        val parsedSummary = parseCompletionSummary(hugeText, extraPaths = files)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertTrue("Extracted files must be capped at 8", files.size <= ChatRenderPerformance.MAX_EXTRACTED_FILES)
        assertTrue(files.contains("app/src/main/java/Entry.kt"))
        assertTrue(files.contains("app/src/main/java/MainActivity.kt"))
        assertTrue(bounded.length < ChatRenderPerformance.MAX_DISPLAY_MESSAGE_CHARS + 128)
        assertTrue(bounded.contains("truncated for smooth display"))
        assertTrue(parsedSummary.topics.size <= 24)
        assertTrue(parsedSummary.modifiedFilePaths.size <= 32)
        assertTrue("Formatting/parsing huge message took ${elapsedMs}ms (expected < 1000ms)", elapsedMs < 1_000L)
    }

    @Test
    fun formatChatTimeHHmmFormatsCleanly() {
        val formatted = ChatRenderPerformance.formatChatTimeHHmm(1_700_000_000_000L)
        assertTrue("Expected HH:mm format, got $formatted", Regex("""^\d{2}:\d{2}$""").matches(formatted))
    }

    @Test
    fun uiWiringAndViewModelKeepMainThreadFreeOfBlockingStartupAndProjectEntryIo() {
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
            ?: return

        val mainActivity = File(repoRoot, "app/src/main/java/com/jarves/mh/MainActivity.kt").readText()
        assertTrue(
            "MainActivity must observe narrow languageCode/themeMode flows instead of full AppUiState",
            mainActivity.contains("vm.state.map { it.languageCode }.distinctUntilChanged()"),
        )
        assertTrue(
            "MainActivity onResume must offload lazy mcpConnectionManager reconnect to Dispatchers.IO",
            mainActivity.contains("lifecycleScope.launch(Dispatchers.IO)"),
        )

        val pocketDevApp = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/PocketDevApp.kt").readText()
        assertTrue(
            "PocketDevApp must load team chat drafts asynchronously via produceState on Dispatchers.IO",
            pocketDevApp.contains("val dashboardChatDraft by produceState") &&
                pocketDevApp.contains("val standaloneChatDraft by produceState"),
        )

        val teamWorkspaceScreen = File(repoRoot, "app/src/main/java/com/jarves/mh/multiagent/ui/TeamWorkspaceScreen.kt").readText()
        assertTrue(
            "TeamWorkspaceScreen must probe provider API key presence off the Main Thread via produceState",
            teamWorkspaceScreen.contains("val resolvedApiKeyPresence by produceState") &&
                teamWorkspaceScreen.contains("fastHasProviderApiKey"),
        )
        assertFalse(
            "TeamWorkspaceScreen must not invoke CanonicalWorkspaceResolver.resolveForProject synchronously in composition",
            teamWorkspaceScreen.contains("CanonicalWorkspaceResolver.resolveForProject("),
        )

        val centralChat = File(repoRoot, "app/src/main/java/com/jarves/mh/multiagent/ui/CentralGroupChatScreen.kt").readText()
        assertTrue(
            "CentralGroupChatScreen must use progressive ChatMessageWindow + stable AgentMentionIdentity + FormattedMessageCache",
            centralChat.contains("ChatRenderPerformance.computeChatMessageWindow") &&
                centralChat.contains("ChatRenderPerformance.agentMentionIdentities") &&
                centralChat.contains("FormattedMessageCache"),
        )

        val mainVm = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/MainViewModel.kt").readText()
        assertTrue(
            "MainViewModel must use the store's lock-free project snapshot on entry",
            mainVm.contains("val warmUiSnapshot = projectChatSessionStore.peekCachedSnapshot(project.id)"),
        )
        val initMultiAgentBlock = mainVm.substringAfter("private fun initMultiAgentTeam()")
            .substringBefore("fun refreshAllQuotas(")
        assertTrue(
            "initMultiAgentTeam must run heavy initialization on Dispatchers.IO and seed defaultTasks only when empty",
            initMultiAgentBlock.contains("viewModelScope.launch(Dispatchers.IO)") &&
                initMultiAgentBlock.contains("if (taskManager.tasks.value.isEmpty())"),
        )
        val refreshQuotasBlock = mainVm.substringAfter("fun refreshAllQuotas(")
            .substringBefore("fun addTeamAgent(")
        assertTrue(
            "refreshAllQuotas must execute on Dispatchers.IO",
            refreshQuotasBlock.contains("viewModelScope.launch(Dispatchers.IO)"),
        )
    }
}

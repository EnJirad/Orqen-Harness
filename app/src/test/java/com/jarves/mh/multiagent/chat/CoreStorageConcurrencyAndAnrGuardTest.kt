package com.jarves.mh.multiagent.chat

import com.jarves.mh.data.ChatDraftStore
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.OrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentChatDraftEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Core Logic, Models & State regression tests for eliminating project-tap freezes,
 * small-project "Loading older messages" hangs, OOMs on bloated JSON histories,
 * and Main-Thread SQLite/Keystore/SharedPreferences lock contention.
 */
class CoreStorageConcurrencyAndAnrGuardTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun perProjectLockIsolationPreventsHeavyProjectLoadFromBlockingSmallProject() {
        val root = tempFolder.newFolder("per_project_lock_isolation")
        // Seed a small project on disk first so cold-loading it requires real disk I/O.
        val seed = ProjectChatSessionStore(sessionsRootDir = root)
        val smallChatId = seed.ensureInitialized("proj-small", nowMillis = 1_000L).activeChatId
        seed.appendMessage(
            projectId = "proj-small",
            chatId = smallChatId,
            message = GroupChatMessage(
                id = "small-1",
                senderSlot = null,
                senderName = "Owner",
                isUser = true,
                text = "Small project message",
                timestamp = 1_100L,
            ),
        )

        val heavyEnteredLegacyRead = CountDownLatch(1)
        val releaseHeavyProject = CountDownLatch(1)
        val heavyLegacyFile = File(tempFolder.root, "heavy_legacy.json").apply {
            writeText(
                JSONArray().put(
                    JSONObject()
                        .put("id", "heavy-1")
                        .put("senderSlot", "")
                        .put("senderName", "Owner")
                        .put("isUser", true)
                        .put("text", "Heavy legacy message")
                        .put("timestamp", 2_000L)
                        .put("messageType", GroupMessageType.NORMAL.name),
                ).toString(),
            )
        }

        val store = ProjectChatSessionStore(
            sessionsRootDir = root,
            asyncPersistence = true,
            legacyChatFileProvider = { projectId ->
                if (projectId == "proj-heavy") {
                    heavyEnteredLegacyRead.countDown()
                    releaseHeavyProject.await(5, TimeUnit.SECONDS)
                    heavyLegacyFile
                } else {
                    null
                }
            },
        )

        val heavyResult = AtomicReference<ProjectChatSnapshot?>(null)
        val heavyThread = Thread {
            heavyResult.set(store.ensureInitialized("proj-heavy"))
        }
        heavyThread.start()
        assertTrue("Heavy project should enter legacy load", heavyEnteredLegacyRead.await(2, TimeUnit.SECONDS))

        // While proj-heavy is blocked inside its per-project lock, proj-small MUST open,
        // peek, and append immediately with ZERO contention.
        val startNanos = System.nanoTime()
        val smallSnap = store.ensureInitialized("proj-small")
        val peekedSmall = store.peekCachedSnapshot("proj-small")
        store.appendMessage(
            projectId = "proj-small",
            chatId = smallSnap.activeChatId,
            message = GroupChatMessage(
                id = "small-2",
                senderSlot = AgentSlot.AGENT_1,
                senderName = "SPV",
                isUser = false,
                text = "Instant reply while heavy project loads",
                timestamp = 1_200L,
            ),
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertEquals(listOf("Small project message"), smallSnap.activeMessages.map { it.text })
        assertNotNull(peekedSmall)
        assertTrue("Small project was blocked by heavy project for ${elapsedMs}ms", elapsedMs < 500L)

        // Now release proj-heavy and verify it completes cleanly too.
        releaseHeavyProject.countDown()
        heavyThread.join(5_000L)
        assertNotNull(heavyResult.get())
        assertEquals(listOf("Heavy legacy message"), heavyResult.get()!!.activeMessages.map { it.text })
        store.flushPendingWrites()
    }

    @Test
    fun streamingParserHandlesOversizedMultiMessageFileAndAutoCompactsOnLoad() {
        val root = tempFolder.newFolder("streaming_compaction")
        val projectDir = File(root, "proj-bloated").apply { mkdirs() }
        val chatId = "chat-huge"

        // Write index.json pointing to chat-huge
        File(projectDir, "index.json").writeText(
            JSONObject()
                .put("version", 1)
                .put("projectId", "proj-bloated")
                .put("activeChatId", chatId)
                .put(
                    "sessions",
                    JSONArray().put(
                        JSONObject()
                            .put("chatId", chatId)
                            .put("projectId", "proj-bloated")
                            .put("title", "Bloated History")
                            .put("createdAtMillis", 1_000L)
                            .put("updatedAtMillis", 500_000L)
                            .put("messageCount", 120)
                            .put("lastMessagePreview", "latest"),
                    ),
                )
                .toString(),
        )

        val chatFile = File(projectDir, "chat_$chatId.json")
        val hugeLine = "A".repeat(120_000)
        val manyDetails = JSONArray().apply {
            repeat(80) { idx -> put("detail-$idx-" + "x".repeat(600)) }
        }
        val arr = JSONArray()
        for (i in 1..120) {
            val isHuge = (i == 118)
            val isThaiEscaped = (i == 120)
            arr.put(
                JSONObject().apply {
                    put("id", "m-$i")
                    put("senderSlot", if (i % 2 == 0) AgentSlot.AGENT_1.id else "")
                    put("senderName", if (i % 2 == 0) "SPV" else "Owner")
                    put("isUser", i % 2 != 0)
                    put(
                        "text",
                        when {
                            isHuge -> hugeLine
                            isThaiEscaped -> "สวัสดี \"ORQEN\" line1\nline2 \\ path/to/file.kt \u0E01"
                            else -> "Message #$i"
                        },
                    )
                    put("timestamp", 1_000L + i * 10L)
                    put("messageType", GroupMessageType.NORMAL.name)
                    put("workDetails", if (isHuge) manyDetails else JSONArray())
                    put("imagePaths", JSONArray())
                    put("unknownNestedMeta", JSONObject().put("nested", JSONArray().put(1).put(true).put("skip")))
                },
            )
        }
        chatFile.writeText(arr.toString())
        val originalSize = chatFile.length()
        assertTrue("Expected bloated test file > 150KB, was $originalSize", originalSize > 150_000L)

        val budget = ChatStorageBudget(
            maxMessagesPerChat = 25,
            maxMessageTextChars = 2_048,
            maxWorkDetailEntries = 8,
            maxWorkDetailEntryChars = 128,
            compactionTriggerBytes = 32_768L,
        )

        // Direct streaming parse assertions
        val direct = ChatHistoryStorageGuard.streamParseMessagesFile(chatFile, maxMessages = 25, budget = budget)
        assertEquals(120, direct.totalParsedCount)
        assertEquals(95, direct.droppedOldCount)
        assertEquals(25, direct.messages.size)
        assertTrue(direct.compactedMessageCount >= 1)
        assertTrue(direct.needsDiskCompaction)
        assertEquals("m-96", direct.messages.first().id)
        assertEquals("m-120", direct.messages.last().id)
        assertEquals("สวัสดี \"ORQEN\" line1\nline2 \\ path/to/file.kt ก", direct.messages.last().text)

        val hugeLoaded = direct.messages.first { it.id == "m-118" }
        assertTrue("Huge message text must be bounded", hugeLoaded.text.length <= budget.maxMessageTextChars)
        assertTrue(hugeLoaded.text.contains("truncated for smooth performance"))
        assertEquals(8, hugeLoaded.workDetails.size)
        assertTrue(hugeLoaded.workDetails.all { it.length <= budget.maxWorkDetailEntryChars })

        // Opening via ProjectChatSessionStore should automatically compact & shrink file on disk.
        val store = ProjectChatSessionStore(
            sessionsRootDir = root,
            maxMessagesPerChat = 25,
            asyncPersistence = true,
            storageBudget = budget,
        )
        val snap = store.ensureInitialized("proj-bloated")
        assertEquals(25, snap.activeMessages.size)
        store.flushPendingWrites()

        val compactedSize = chatFile.length()
        assertTrue(
            "Expected auto-compaction to shrink $originalSize bytes down to < 30KB, got $compactedSize",
            compactedSize < 30_000L,
        )
    }

    @Test
    fun streamingParserRecoversValidPrefixFromTruncatedCorruptTail() {
        val file = tempFolder.newFile("corrupt_tail.json")
        val validThree = JSONArray().apply {
            for (i in 1..3) {
                put(
                    JSONObject()
                        .put("id", "ok-$i")
                        .put("senderSlot", "")
                        .put("senderName", "Owner")
                        .put("isUser", true)
                        .put("text", "Saved message #$i")
                        .put("timestamp", 1_000L + i)
                        .put("messageType", GroupMessageType.NORMAL.name),
                )
            }
        }.toString()
        // Append a half-written 4th JSON object simulating crash/power loss mid-write.
        val corrupted = validThree.dropLast(1) + """,{"id":"broken-4","text":"unterminated string"""
        file.writeText(corrupted)

        val result = ChatHistoryStorageGuard.streamParseMessagesFile(file)
        assertEquals(listOf("ok-1", "ok-2", "ok-3"), result.messages.map { it.id })
        assertTrue("Corrupt tail should flag disk compaction", result.needsDiskCompaction)
    }

    @Test
    fun boundedLruEvictionCapsWarmProjectsWhilePreservingDiskDurability() {
        val root = tempFolder.newFolder("lru_eviction")
        val budget = ChatStorageBudget(
            maxCachedProjects = 2,
            maxCachedChats = 3,
        )
        val store = ProjectChatSessionStore(
            sessionsRootDir = root,
            asyncPersistence = false,
            storageBudget = budget,
        )

        for (i in 1..5) {
            val pid = "proj-$i"
            val snap = store.ensureInitialized(pid, nowMillis = i * 1_000L)
            store.appendMessage(
                projectId = pid,
                chatId = snap.activeChatId,
                message = GroupChatMessage(
                    id = "msg-$i",
                    senderSlot = null,
                    senderName = "Owner",
                    isUser = true,
                    text = "History for $pid",
                    timestamp = i * 1_000L + 50L,
                ),
            )
            // Re-initialize to trigger post-load LRU trim on the newest project.
            store.ensureInitialized(pid)
        }

        assertTrue(
            "Cached projects should stay bounded at <= 2, was ${store.cachedProjectCount()}",
            store.cachedProjectCount() <= 2,
        )
        assertNotNull("Most recently opened project must stay warm", store.peekCachedSnapshot("proj-5"))

        // Evicted oldest project must still reload cleanly from disk on re-entry.
        val reloadedOldest = store.ensureInitialized("proj-1")
        assertEquals(listOf("History for proj-1"), reloadedOldest.activeMessages.map { it.text })
    }

    @Test
    fun loadCoordinatorInvokesOnLoadFailedSoLoadingSpinnerNeverHangsForever() {
        runBlocking {
            val root = tempFolder.newFolder("coordinator_error_guard")
            val store = ProjectChatSessionStore(sessionsRootDir = root, asyncPersistence = true)
            val coordinator = ProjectChatLoadCoordinator(store)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val failureDelivered = CompletableDeferred<Throwable>()
                val loadingStarted = AtomicBoolean(false)

                val plan = coordinator.openProject(
                    scope = scope,
                    projectId = "proj-err",
                    currentActiveProjectId = null,
                    ioDispatcher = Dispatchers.IO,
                    mainDispatcher = Dispatchers.Unconfined,
                    loadSnapshotFromDisk = {
                        throw IllegalStateException("Simulated disk read error")
                    },
                    onSnapshotReady = { error("Should not deliver snapshot on failure") },
                    onDeferredLoadingStarted = { loadingStarted.set(true) },
                    onLoadFailed = { err -> failureDelivered.complete(err) },
                )

                assertTrue(plan is ProjectChatLoadPlan.DeferredDiskLoad)
                assertTrue(loadingStarted.get())
                val err = failureDelivered.await()
                assertTrue(err.message.orEmpty().contains("Simulated disk read error"))

                // Subsequent valid load must still succeed normally.
                val recovered = CompletableDeferred<ProjectChatSnapshot>()
                coordinator.openProject(
                    scope = scope,
                    projectId = "proj-ok",
                    currentActiveProjectId = "proj-err",
                    ioDispatcher = Dispatchers.IO,
                    mainDispatcher = Dispatchers.Unconfined,
                    loadSnapshotFromDisk = { store.ensureInitialized("proj-ok") },
                    onSnapshotReady = { snap -> recovered.complete(snap) },
                    onDeferredLoadingStarted = {},
                )
                assertEquals("proj-ok", recovered.await().projectId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun chatDraftStoreAsyncLoadNeverBlocksConstructorAndPreservesLiveEditsOverStaleDiskRows() {
        val backing = InMemoryOrqenTaskStore()
        backing.upsertChatDraft(
            PersistentChatDraftEntity(
                draftKey = "team:p1:c1",
                projectId = "p1",
                conversationId = "c1",
                mode = "TEAM_CHAT",
                draftText = "Old SQLite draft A",
                revision = 5L,
            ),
        )
        backing.upsertChatDraft(
            PersistentChatDraftEntity(
                draftKey = "team:p1:c2",
                projectId = "p1",
                conversationId = "c2",
                mode = "TEAM_CHAT",
                draftText = "Old SQLite draft B to clear",
                revision = 5L,
            ),
        )
        backing.upsertChatDraft(
            PersistentChatDraftEntity(
                draftKey = "team:p1:c3",
                projectId = "p1",
                conversationId = "c3",
                mode = "TEAM_CHAT",
                draftText = "Persisted SQLite draft C",
                revision = 5L,
            ),
        )

        val sqliteLoadStarted = CountDownLatch(1)
        val releaseSqliteLoad = CountDownLatch(1)
        val slowTaskStore = object : OrqenTaskStore by backing {
            override fun listAllChatDrafts(): List<PersistentChatDraftEntity> {
                sqliteLoadStarted.countDown()
                releaseSqliteLoad.await(5, TimeUnit.SECONDS)
                return backing.listAllChatDrafts()
            }
        }

        val draftFile = tempFolder.newFile("async_drafts.json")
        val startNanos = System.nanoTime()
        val store = ChatDraftStore(
            storageFile = draftFile,
            taskStore = slowTaskStore,
            asyncPersistence = true,
            asyncLoad = true,
        )
        val ctorElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertTrue("asyncLoad constructor blocked caller for ${ctorElapsedMs}ms", ctorElapsedMs < 250L)
        assertTrue("Background SQLite hydration should start", sqliteLoadStarted.await(2, TimeUnit.SECONDS))
        assertFalse("Store should not report loaded before SQLite latch releases", store.isLoaded())

        // User types live edit for c1 and clears c2 BEFORE async SQLite hydration finishes!
        assertTrue(store.saveDraft("team:p1:c1", "Fresh live user input"))
        store.clearDraft("team:p1:c2")

        // Release SQLite hydration and verify live mutations win while untouched c3 hydrates cleanly.
        releaseSqliteLoad.countDown()
        assertTrue(store.awaitLoaded(5_000L))
        assertTrue(store.isLoaded())
        assertEquals("Fresh live user input", store.getDraftText("team:p1:c1"))
        assertEquals("", store.getDraftText("team:p1:c2"))
        assertEquals("Persisted SQLite draft C", store.getDraftText("team:p1:c3"))
        store.flush()
    }

    @Test
    fun coreAnrGuardWiringContractsRemainIntact() {
        val repoRoot = listOf(File("."), File("..")).firstOrNull { File(it, "app/src/main/java").isDirectory }
            ?: return

        val sessionStoreSrc = File(repoRoot, "app/src/main/java/com/jarves/mh/multiagent/chat/ProjectChatSessionStore.kt").readText()
        assertTrue(
            "ProjectChatSessionStore must use per-project locks and lock-free snapshotCache",
            sessionStoreSrc.contains("private val projectLocks = ConcurrentHashMap<String, Any>()") &&
                sessionStoreSrc.contains("private val snapshotCache = ConcurrentHashMap<String, ProjectChatSnapshot>()") &&
                sessionStoreSrc.contains("ChatHistoryStorageGuard.streamParseMessagesFile"),
        )

        val vaultSrc = File(repoRoot, "app/src/main/java/com/jarves/mh/data/ApiKeyVault.kt").readText()
        assertTrue(
            "ApiKeyVault must cache key presence and opaque KeyStore SecretKey handle",
            vaultSrc.contains("private val presenceCache = ConcurrentHashMap<String, Boolean>()") &&
                vaultSrc.contains("private var cachedSecretKey: SecretKey? = null"),
        )

        val teamChatMgrSrc = File(repoRoot, "app/src/main/java/com/jarves/mh/multiagent/chat/TeamChatManager.kt").readText()
        assertTrue(
            "TeamChatManager must support non-blocking asyncPersistence",
            teamChatMgrSrc.contains("private val asyncPersistence: Boolean = false") &&
                teamChatMgrSrc.contains("ChatHistoryStorageGuard.compactMessage"),
        )

        val mainVmSrc = File(repoRoot, "app/src/main/java/com/jarves/mh/ui/MainViewModel.kt").readText()
        assertTrue(
            "MainViewModel must wire lazy async TeamChatManager, asyncLoad ChatDraftStore, and onLoadFailed guards",
            mainVmSrc.contains("TeamChatManager(getApplication(), \"default_team\", asyncPersistence = true)") &&
                mainVmSrc.contains("asyncLoad = true") &&
                mainVmSrc.contains("onLoadFailed = {"),
        )
    }
}

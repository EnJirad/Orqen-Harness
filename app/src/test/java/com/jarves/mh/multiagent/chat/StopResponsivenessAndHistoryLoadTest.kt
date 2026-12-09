package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.runtime.ManagedProcessStatus
import com.jarves.mh.runtime.ProcessLifecycleManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression suite for:
 * 1. Non-blocking Stop AI / Cancel Chat Turn / Pause execution (eliminating 5.5s process waitFor
 *    and 10s SQLite WAL busy_timeout ANRs on the Android Main Thread).
 * 2. Instant warm-cache project re-entry and two-phase cold-cache chat history loading so exiting
 *    and re-entering a project loads old messages promptly for the exact session without stale
 *    overwrites or empty-state flicker.
 */
class StopResponsivenessAndHistoryLoadTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Stub [Process] that ignores graceful [destroy] and sleeps inside [waitFor] until
     * [destroyForcibly] is invoked — reproducing the exact PRoot/CLI hang that previously
     * froze the Main Thread for up to 5.5 seconds on every Stop AI tap.
     */
    private class StubbornFakeProcess : Process() {
        private val alive = AtomicBoolean(true)
        val gracefulDestroyCalled = AtomicBoolean(false)
        val forcibleDestroyCalled = AtomicBoolean(false)

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int {
            while (alive.get()) {
                Thread.sleep(10L)
            }
            return 137
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val deadline = System.nanoTime() + unit.toNanos(timeout.coerceAtLeast(1L))
            while (alive.get() && System.nanoTime() < deadline) {
                Thread.sleep(10L)
            }
            return !alive.get()
        }

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("Still alive")
            return 137
        }

        override fun destroy() {
            gracefulDestroyCalled.set(true)
            // Intentionally stays alive to exercise the full graceMs wait + forcible kill path.
        }

        override fun destroyForcibly(): Process {
            forcibleDestroyCalled.set(true)
            alive.set(false)
            return this
        }

        override fun isAlive(): Boolean = alive.get()
    }

    @Test
    fun terminateAsyncReturnsImmediatelyWhileStubbornProcessIsKilledInBackground() {
        val mgr = ProcessLifecycleManager()
        val ws = tempFolder.newFolder("ws_async_stop")
        val proc = StubbornFakeProcess()
        val execId = "chat-req-stubborn-1"
        assertNotNull(
            mgr.registerExecution(
                process = proc,
                workspaceDir = ws,
                command = "agy --stream",
                taskId = "task-1",
                agentId = "agent-01",
                executionId = execId,
                allowSharedWorkspace = true,
            ),
        )

        val startNanos = System.nanoTime()
        val future = mgr.terminateAsync(
            executionId = execId,
            process = proc,
            reasonStatus = ManagedProcessStatus.CANCELLED,
            graceMs = 350L,
            confirmMs = 350L,
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        // Must return immediately without waiting for the 350ms grace timeout!
        assertTrue("terminateAsync blocked caller for ${elapsedMs}ms", elapsedMs < 200L)
        assertEquals(ManagedProcessStatus.TERMINATING, mgr.getRecord(execId)?.status)

        val confirmed = future.get(5, TimeUnit.SECONDS)
        assertTrue(confirmed)
        assertTrue(proc.gracefulDestroyCalled.get())
        assertTrue(proc.forcibleDestroyCalled.get())
        assertFalse(proc.isAlive)
        assertEquals(ManagedProcessStatus.CANCELLED, mgr.getRecord(execId)?.status)
    }

    @Test
    fun terminateAllForTaskAsyncCancelsOnlyMatchingTaskWithoutBlocking() {
        val mgr = ProcessLifecycleManager()
        val ws = tempFolder.newFolder("ws_task_stop")
        val procA1 = StubbornFakeProcess()
        val procA2 = StubbornFakeProcess()
        val procB1 = StubbornFakeProcess()

        mgr.registerExecution(procA1, ws, "step-1", taskId = "task-A", executionId = "exec-a1", allowSharedWorkspace = true)
        mgr.registerExecution(procA2, ws, "step-2", taskId = "task-A", executionId = "exec-a2", allowSharedWorkspace = true)
        mgr.registerExecution(procB1, ws, "other", taskId = "task-B", executionId = "exec-b1", allowSharedWorkspace = true)

        val startNanos = System.nanoTime()
        val count = mgr.terminateAllForTaskAsync("task-A", graceMs = 250L, confirmMs = 250L)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertEquals(2, count)
        assertTrue("terminateAllForTaskAsync blocked caller for ${elapsedMs}ms", elapsedMs < 200L)

        // Wait up to 3s for background workers to confirm both task-A processes are dead.
        val deadline = System.currentTimeMillis() + 3_000L
        while ((procA1.isAlive || procA2.isAlive) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
        assertFalse(procA1.isAlive)
        assertFalse(procA2.isAlive)
        // Unrelated task-B process must remain completely untouched.
        assertTrue(procB1.isAlive)
        assertEquals(ManagedProcessStatus.RUNNING, mgr.getRecord("exec-b1")?.status)
        procB1.destroyForcibly()
    }

    @Test
    fun cancelChatAgentIsNonBlockingAndOffloadsSlowRequestCancelToIo() {
        runBlocking {
        val typingTracker = ProjectChatTypingTracker()
        val router = ProjectTeamChatRouter()
        val coordinator = TeamExecutionStopCoordinator(typingTracker, router)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val target = ProjectChatTurnTarget("proj-1", "chat-1", AgentSlot.AGENT_1)
            val chatJob = scope.launch { delay(60_000L) }
            val contJob = scope.launch { delay(60_000L) }
            coordinator.registerChatJob(target, chatJob)
            coordinator.registerContinuationJob(target, contJob)
            coordinator.registerRequestId(target, "req-slow-1")
            typingTracker.markTyping(target, "SPV")
            typingTracker.updateStreaming(target, "SPV", "partial answer...")

            val callerThread = Thread.currentThread().name
            val cancelThread = AtomicReference<String?>(null)
            val cancelledReqId = AtomicReference<String?>(null)
            val uiSyncCount = AtomicInteger(0)

            val startNanos = System.nanoTime()
            val result = coordinator.cancelChatAgent(
                scope = scope,
                slot = AgentSlot.AGENT_1,
                activeProjectId = "proj-1",
                activeChatId = "chat-1",
                ioDispatcher = Dispatchers.IO,
                onCancelRequestIo = { reqId ->
                    cancelThread.set(Thread.currentThread().name)
                    cancelledReqId.set(reqId)
                    Thread.sleep(300L) // Simulate slow subprocess waitFor
                },
                onImmediateUiSync = { uiSyncCount.incrementAndGet() },
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

            // UI thread callback must return immediately without waiting for the 300ms IO teardown.
            assertTrue("cancelChatAgent blocked for ${elapsedMs}ms", elapsedMs < 150L)
            assertEquals(1, uiSyncCount.get())
            assertTrue(chatJob.isCancelled)
            assertTrue(contJob.isCancelled)
            assertFalse(coordinator.isActiveRequest(target, "req-slow-1"))
            assertFalse(coordinator.hasAnyActiveChatJobs())
            val typingSnap = typingTracker.snapshotFor("proj-1", "chat-1")
            assertTrue(typingSnap.typingAgents.isEmpty())
            assertEquals("", typingSnap.streamingText)

            result.asyncCleanupJob?.join()
            assertEquals("req-slow-1", cancelledReqId.get())
            assertNotNull(cancelThread.get())
            assertTrue(
                "Expected IO cleanup on background thread, got ${cancelThread.get()}",
                cancelThread.get() != callerThread,
            )
        } finally {
            scope.cancel()
        }
        }
    }

    @Test
    fun cancelChatAgentClearsStuckSpvInspectionAndTypingWithoutRegisteredChatJob() {
        runBlocking {
        val typingTracker = ProjectChatTypingTracker()
        val router = ProjectTeamChatRouter()
        val coordinator = TeamExecutionStopCoordinator(typingTracker, router)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val inspectionJob = router.launchStartInspection(scope, "proj-inspect", "chat-a") {
                delay(60_000L)
            }
            val inspectTarget = ProjectChatTurnTarget("proj-inspect", "chat-a", AgentSlot.AGENT_1)
            typingTracker.markTyping(inspectTarget, "SPV")
            assertTrue(router.hasActiveStartInspection("proj-inspect", "chat-a"))

            val result = coordinator.cancelChatAgent(
                scope = scope,
                slot = AgentSlot.AGENT_1,
                activeProjectId = "proj-inspect",
                activeChatId = "chat-a",
                ioDispatcher = Dispatchers.IO,
            )

            assertTrue(result.cancelledStartInspection)
            assertTrue(inspectionJob.isCancelled)
            assertFalse(router.hasActiveStartInspection("proj-inspect", "chat-a"))
            assertTrue(typingTracker.snapshotFor("proj-inspect", "chat-a").typingAgents.isEmpty())
        } finally {
            scope.cancel()
        }
        }
    }

    @Test
    fun stopTeamExecutionIsNonBlockingAndIdempotentUnderRapidRepeatedTaps() {
        runBlocking {
        val typingTracker = ProjectChatTypingTracker()
        val router = ProjectTeamChatRouter()
        val coordinator = TeamExecutionStopCoordinator(typingTracker, router)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            router.enqueueDirective("proj-stop", "chat-1", "Build feature X")
            router.setPendingStartConfirmation(
                PendingStartConfirmation("proj-stop", "chat-1", "Build feature X", hasRecoverableTasks = false),
            )
            val inspectionJob = router.launchStartInspection(scope, "proj-stop", "chat-1") {
                delay(60_000L)
            }

            val uiResetCount = AtomicInteger(0)
            val ioCleanupCount = AtomicInteger(0)
            val results = mutableListOf<StopDispatchResult>()

            val startNanos = System.nanoTime()
            repeat(3) {
                results += coordinator.dispatchNonBlockingTeamStopOrPause(
                    scope = scope,
                    activeProjectId = "proj-stop",
                    clearDirectives = true,
                    ioDispatcher = Dispatchers.IO,
                    onImmediateStateReset = { uiResetCount.incrementAndGet() },
                    onAsyncIoCleanup = {
                        Thread.sleep(250L) // Simulate slow SQLite WAL lock / MCP revocation
                        ioCleanupCount.incrementAndGet()
                    },
                )
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

            // All 3 rapid Stop presses combined must return well under 200ms (never blocked on 3 x 250ms IO).
            assertTrue("Repeated stopTeamWork blocked for ${elapsedMs}ms", elapsedMs < 200L)
            assertEquals(3, uiResetCount.get())
            assertTrue(inspectionJob.isCancelled)
            assertFalse(router.isAwaitingStartConfirmation("proj-stop", "chat-1"))
            assertEquals(0, router.pendingDirectiveCount("proj-stop"))
            assertEquals(listOf(1L, 2L, 3L), results.map { it.generation })

            results.forEach { it.asyncCleanupJob?.join() }
            assertEquals(3, ioCleanupCount.get())
        } finally {
            scope.cancel()
        }
        }
    }

    @Test
    fun asyncProjectChatStoreUpdatesMemoryImmediatelyAndPersistsDurablyAcrossRestart() {
        val root = tempFolder.newFolder("async_chat_store")
        val store = ProjectChatSessionStore(sessionsRootDir = root, asyncPersistence = true)
        val projectId = "proj-async"

        val init = store.ensureInitialized(projectId, nowMillis = 1_000L)
        val chat1 = init.activeChatId
        repeat(15) { idx ->
            store.appendMessage(
                projectId = projectId,
                chatId = chat1,
                message = GroupChatMessage(
                    id = "m-$idx",
                    senderSlot = if (idx % 2 == 0) null else AgentSlot.AGENT_1,
                    senderName = if (idx % 2 == 0) "En" else "SPV",
                    isUser = idx % 2 == 0,
                    text = "Message #$idx in chat 1",
                    timestamp = 1_100L + idx * 10L,
                ),
            )
        }

        val chat2Snap = store.createNewChat(projectId, title = "Second Chat", nowMillis = 2_000L)
        val chat2 = chat2Snap.activeChatId
        store.appendMessage(
            projectId = projectId,
            chatId = chat2,
            message = GroupChatMessage(
                id = "m-c2-1",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Hello in chat 2",
                timestamp = 2_100L,
            ),
        )

        // Warm peek must immediately return Chat 2 without touching disk.
        val peekedChat2 = store.peekCachedSnapshot(projectId)
        assertNotNull(peekedChat2)
        assertEquals(chat2, peekedChat2?.activeChatId)
        assertEquals(listOf("Hello in chat 2"), peekedChat2?.activeMessages?.map { it.text })

        // Warm cached switch back to Chat 1 must be instant and preserve all 15 messages.
        val switchedChat1 = store.peekCachedChatSnapshot(projectId, chat1)
        assertNotNull(switchedChat1)
        assertEquals(chat1, switchedChat1?.activeChatId)
        assertEquals(15, switchedChat1?.activeMessages?.size)
        assertEquals("Message #0 in chat 1", switchedChat1?.activeMessages?.first()?.text)
        assertEquals("Message #14 in chat 1", switchedChat1?.activeMessages?.last()?.text)

        // Flush async writer and verify full durability across simulated restart.
        store.flushPendingWrites()
        val restarted = ProjectChatSessionStore(sessionsRootDir = root)
        val restored = restarted.ensureInitialized(projectId)
        assertEquals(chat1, restored.activeChatId)
        assertEquals(2, restored.sessions.size)
        assertEquals(15, restored.activeMessages.size)
        assertEquals(listOf("Hello in chat 2"), restarted.getMessages(projectId, chat2).map { it.text })
    }

    @Test
    fun asyncProjectChatStoreDeleteDiscardsPendingWritesAndNeverResurrects() {
        val root = tempFolder.newFolder("async_chat_delete")
        val store = ProjectChatSessionStore(sessionsRootDir = root, asyncPersistence = true)
        val projectId = "proj-ephemeral"
        val chatId = store.ensureInitialized(projectId).activeChatId
        store.appendMessage(
            projectId = projectId,
            chatId = chatId,
            message = GroupChatMessage(
                id = "m-del",
                senderSlot = null,
                senderName = "En",
                isUser = true,
                text = "Should be deleted",
            ),
        )
        store.deleteProjectData(projectId)
        assertNull(store.peekCachedSnapshot(projectId))
        store.flushPendingWrites()

        val restarted = ProjectChatSessionStore(sessionsRootDir = root)
        assertTrue(restarted.listSessions(projectId).isEmpty())
        assertTrue(restarted.ensureInitialized(projectId).activeMessages.isEmpty())
    }

    @Test
    fun reenteringProjectUsesWarmCacheInstantSnapshotWithZeroEmptyFlash() {
        runBlocking {
        val root = tempFolder.newFolder("warm_reentry")
        val store = ProjectChatSessionStore(sessionsRootDir = root, asyncPersistence = true)
        val coordinator = ProjectChatLoadCoordinator(store)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val projectId = "proj-warm"
            val chat1 = store.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
            store.appendMessage(
                projectId,
                chat1,
                GroupChatMessage(id = "w1", senderSlot = null, senderName = "En", isUser = true, text = "Old message 1", timestamp = 1_100L),
            )
            store.appendMessage(
                projectId,
                chat1,
                GroupChatMessage(id = "w2", senderSlot = AgentSlot.AGENT_1, senderName = "SPV", isUser = false, text = "Old reply 2", timestamp = 1_200L),
            )

            // Simulate user leaving project to Home screen and re-entering the same project.
            var deferredLoadingTriggered = false
            val renderedSnapshots = mutableListOf<ProjectChatSnapshot>()
            val maintenanceCompleted = CompletableDeferred<Boolean>()

            val plan = coordinator.openProject(
                scope = scope,
                projectId = projectId,
                currentActiveProjectId = projectId,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Unconfined,
                loadSnapshotFromDisk = {
                    error("Warm cache re-entry must NOT perform cold disk load")
                },
                onSnapshotReady = { snap -> renderedSnapshots += snap },
                onDeferredLoadingStarted = { deferredLoadingTriggered = true },
                onBackgroundMaintenance = { maintenanceCompleted.complete(true) },
            )

            assertTrue(plan is ProjectChatLoadPlan.InstantSnapshot)
            assertFalse("Warm re-entry should never flash loading/empty state", deferredLoadingTriggered)
            assertEquals(1, renderedSnapshots.size)
            assertEquals(chat1, renderedSnapshots.single().activeChatId)
            assertEquals(listOf("Old message 1", "Old reply 2"), renderedSnapshots.single().activeMessages.map { it.text })
            assertTrue(maintenanceCompleted.await())
        } finally {
            scope.cancel()
        }
        }
    }

    @Test
    fun coldCacheReentryDisplaysHistoryImmediatelyWithoutWaitingForSlowMaintenance() {
        runBlocking {
        val root = tempFolder.newFolder("cold_two_phase")
        // Seed disk history with a separate store instance, then open with a cold store.
        val seedStore = ProjectChatSessionStore(sessionsRootDir = root)
        val projectId = "proj-cold"
        val chatId = seedStore.ensureInitialized(projectId, nowMillis = 1_000L).activeChatId
        seedStore.appendMessage(
            projectId,
            chatId,
            GroupChatMessage(id = "c1", senderSlot = null, senderName = "En", isUser = true, text = "Persisted history line", timestamp = 1_100L),
        )

        val coldStore = ProjectChatSessionStore(sessionsRootDir = root, asyncPersistence = true)
        val coordinator = ProjectChatLoadCoordinator(coldStore)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val historyDisplayed = CompletableDeferred<ProjectChatSnapshot>()
            val slowMaintenanceGate = CompletableDeferred<Unit>()
            val maintenanceFinished = AtomicBoolean(false)
            val loadingStarted = AtomicBoolean(false)

            val plan = coordinator.openProject(
                scope = scope,
                projectId = projectId,
                currentActiveProjectId = null,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Unconfined,
                loadSnapshotFromDisk = { coldStore.ensureInitialized(projectId) },
                onSnapshotReady = { snap -> historyDisplayed.complete(snap) },
                onDeferredLoadingStarted = { loadingStarted.set(true) },
                onBackgroundMaintenance = {
                    slowMaintenanceGate.await()
                    maintenanceFinished.set(true)
                },
            )

            assertTrue(plan is ProjectChatLoadPlan.DeferredDiskLoad)
            assertTrue(loadingStarted.get())

            // History MUST arrive while slow Git/SQLite maintenance is still blocked!
            val snap = historyDisplayed.await()
            assertEquals(chatId, snap.activeChatId)
            assertEquals(listOf("Persisted history line"), snap.activeMessages.map { it.text })
            assertFalse("History load must NOT wait for slow background maintenance", maintenanceFinished.get())

            slowMaintenanceGate.complete(Unit)
        } finally {
            scope.cancel()
        }
        }
    }

    @Test
    fun staleColdLoadNeverOverwritesNewerProjectOrChatSwitch() {
        runBlocking {
        val root = tempFolder.newFolder("stale_load_guard")
        val seedStore = ProjectChatSessionStore(sessionsRootDir = root)
        val chatA = seedStore.ensureInitialized("proj-A", nowMillis = 1_000L).activeChatId
        seedStore.appendMessage(
            "proj-A",
            chatA,
            GroupChatMessage(id = "a1", senderSlot = null, senderName = "En", isUser = true, text = "Project A old msg", timestamp = 1_100L),
        )
        val chatB = seedStore.ensureInitialized("proj-B", nowMillis = 2_000L).activeChatId
        seedStore.appendMessage(
            "proj-B",
            chatB,
            GroupChatMessage(id = "b1", senderSlot = null, senderName = "En", isUser = true, text = "Project B current msg", timestamp = 2_100L),
        )

        val coldStore = ProjectChatSessionStore(sessionsRootDir = root, asyncPersistence = true)
        val coordinator = ProjectChatLoadCoordinator(coldStore)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val slowProjAGate = CompletableDeferred<Unit>()
            val visibleProject = AtomicReference<String?>(null)
            val visibleMessages = AtomicReference<List<String>>(emptyList())
            val projBLoaded = CompletableDeferred<Unit>()

            // 1. User taps Project A (cold & slow)
            coordinator.openProject(
                scope = scope,
                projectId = "proj-A",
                currentActiveProjectId = null,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Unconfined,
                loadSnapshotFromDisk = {
                    slowProjAGate.await()
                    coldStore.ensureInitialized("proj-A")
                },
                onSnapshotReady = { snap ->
                    visibleProject.set(snap.projectId)
                    visibleMessages.set(snap.activeMessages.map { it.text })
                },
                onDeferredLoadingStarted = {},
            )

            // 2. Before Project A finishes, user backs out and enters Project B
            coordinator.openProject(
                scope = scope,
                projectId = "proj-B",
                currentActiveProjectId = "proj-A",
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Unconfined,
                loadSnapshotFromDisk = { coldStore.ensureInitialized("proj-B") },
                onSnapshotReady = { snap ->
                    visibleProject.set(snap.projectId)
                    visibleMessages.set(snap.activeMessages.map { it.text })
                    projBLoaded.complete(Unit)
                },
                onDeferredLoadingStarted = {},
            )
            projBLoaded.await()
            assertEquals("proj-B", visibleProject.get())
            assertEquals(listOf("Project B current msg"), visibleMessages.get())

            // 3. Now release slow Project A load — it must NOT overwrite Project B!
            slowProjAGate.complete(Unit)
            delay(80L)
            assertEquals("proj-B", visibleProject.get())
            assertEquals(listOf("Project B current msg"), visibleMessages.get())
        } finally {
            scope.cancel()
        }
        }
    }
}

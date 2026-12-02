package com.jarves.mh.multiagent.ui.workspace

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalWorkspaceFileWatcherTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private suspend fun awaitEventMatching(
        channel: Channel<WorkspaceWatchEvent>,
        timeoutMs: Long = 6_000L,
        predicate: (WorkspaceWatchEvent) -> Boolean,
    ): WorkspaceWatchEvent = withTimeout(timeoutMs) {
        while (true) {
            val ev = channel.receive()
            if (predicate(ev)) return@withTimeout ev
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private suspend fun awaitAccumulatedMatching(
        channel: Channel<WorkspaceWatchEvent>,
        timeoutMs: Long = 6_000L,
        predicate: (Set<String>, Set<WatchChangeKind>) -> Boolean,
    ): Pair<Set<String>, Set<WatchChangeKind>> = withTimeout(timeoutMs) {
        val allPaths = linkedSetOf<String>()
        val allKinds = linkedSetOf<WatchChangeKind>()
        while (true) {
            val ev = channel.receive()
            allPaths.addAll(ev.changedRelPaths)
            allKinds.addAll(ev.kinds)
            if (predicate(allPaths, allKinds)) {
                return@withTimeout allPaths.toSet() to allKinds.toSet()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    @Test
    fun `detects file creation, modification, rename, and deletion in real time`(): Unit = runBlocking {
        val workspace = tempFolder.newFolder("ws-crud")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(
            workspaceDir = workspace,
            debounceMs = 40L,
            maxCoalesceMs = 120L,
            reconcileIntervalMs = 60_000L,
        )
        val events = Channel<WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collector = scope.launch { watcher.events.collect { events.send(it) } }
        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }

            // 1. Create
            val target = File(workspace, "Hello.kt")
            target.writeText("val v = 1")
            val createEv = awaitEventMatching(events) {
                "Hello.kt" in it.changedRelPaths && WatchChangeKind.CREATED in it.kinds
            }
            assertEquals(WatcherTransportMode.WATCH_SERVICE_ACTIVE, createEv.transportMode)

            // 2. Modify
            target.writeText("val v = 2\n// updated")
            awaitEventMatching(events) {
                "Hello.kt" in it.changedRelPaths && WatchChangeKind.MODIFIED in it.kinds
            }

            // 3. Rename (accumulate across debounce boundaries in case delete+create arrive separately)
            val renamed = File(workspace, "HelloRenamed.kt")
            Files.move(target.toPath(), renamed.toPath())
            val (renamePaths, _) = awaitAccumulatedMatching(events) { paths, _ ->
                "Hello.kt" in paths && "HelloRenamed.kt" in paths
            }
            assertTrue("HelloRenamed.kt" in renamePaths)

            // 4. Delete
            assertTrue(renamed.delete())
            val delEv = awaitEventMatching(events) {
                "HelloRenamed.kt" in it.changedRelPaths && WatchChangeKind.DELETED in it.kinds
            }
            assertTrue(WatchChangeKind.DELETED in delEv.kinds)
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun `auto-registers newly created nested directories and deep trees beyond 7 levels`(): Unit = runBlocking {
        val workspace = tempFolder.newFolder("ws-deep")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(
            workspaceDir = workspace,
            debounceMs = 40L,
            maxCoalesceMs = 120L,
            reconcileIntervalMs = 60_000L,
        )
        val events = Channel<WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collector = scope.launch { watcher.events.collect { events.send(it) } }
        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }

            // Create 10 nested levels dynamically after watcher started
            val deepRelDir = (1..10).joinToString("/") { "lvl$it" }
            val deepDir = File(workspace, deepRelDir).apply { mkdirs() }
            val deepFileRel = "$deepRelDir/DeepTarget.kt"
            val deepFile = File(deepDir, "DeepTarget.kt")
            deepFile.writeText("package deep\nconst val DEPTH = 10")

            val (initialPaths, _) = awaitAccumulatedMatching(events) { paths, _ ->
                deepFileRel in paths || deepRelDir in paths || "lvl1" in paths
            }
            assertTrue(initialPaths.isNotEmpty())

            // Wait for recursive WatchService registration of all 10 newly created directories + root
            withTimeout(5_000L) {
                while (watcher.watchedDirectoryCount < 11) {
                    delay(20L)
                }
            }
            // Modify the 10-level deep file and verify live watch observes the modification
            deepFile.writeText("package deep\nconst val DEPTH = 11")
            val modEv = awaitEventMatching(events) {
                deepFileRel in it.changedRelPaths && WatchChangeKind.MODIFIED in it.kinds
            }
            assertTrue(deepFileRel in modEv.changedRelPaths)
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun `debounces rapid concurrent agent writes and ignores VCS and build folders`(): Unit = runBlocking {
        val workspace = tempFolder.newFolder("ws-burst")
        File(workspace, ".git/objects").mkdirs()
        File(workspace, "build/tmp").mkdirs()
        File(workspace, "node_modules/pkg").mkdirs()
        File(workspace, ".gradle/cache").mkdirs()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(
            workspaceDir = workspace,
            debounceMs = 100L,
            maxCoalesceMs = 300L,
            reconcileIntervalMs = 60_000L,
        )
        val eventCount = AtomicInteger(0)
        val seenPaths = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val collector = scope.launch {
            watcher.events.collect { ev ->
                eventCount.incrementAndGet()
                seenPaths.addAll(ev.changedRelPaths)
            }
        }
        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }

            // Writes inside ignored directories must not emit events.
            File(workspace, ".git/objects/abc").writeText("git-blob")
            File(workspace, "build/tmp/out.bin").writeText("build-out")
            File(workspace, "node_modules/pkg/index.js").writeText("module")
            File(workspace, ".gradle/cache/task.bin").writeText("gradle")
            delay(350L)
            assertEquals("Ignored directories should not trigger events", 0, eventCount.get())

            // Rapid burst across 4 concurrent agent writers (24 files) should coalesce into far fewer UI ticks.
            val writers = (1..4).map { agentIdx ->
                launch(Dispatchers.IO) {
                    repeat(6) { fileIdx ->
                        File(workspace, "agent_${agentIdx}_file_${fileIdx}.kt").writeText("val id = $fileIdx")
                    }
                }
            }
            writers.forEach { it.join() }

            withTimeout(5_000L) {
                while (seenPaths.size < 24) {
                    delay(30L)
                }
            }
            assertTrue("Expected coalesced event bursts (< 24 events), got ${eventCount.get()}", eventCount.get() < 24)
            assertTrue(seenPaths.contains("agent_4_file_5.kt"))
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun `project switching cleans up previous watcher and recreates watcher for new workspace`(): Unit = runBlocking {
        val workspaceA = tempFolder.newFolder("proj-a")
        val workspaceB = tempFolder.newFolder("proj-b")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val watcherA = LocalWorkspaceFileWatcher(workspaceA, debounceMs = 40L, maxCoalesceMs = 100L)
        val eventsA = Channel<WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collectorA = scope.launch { watcherA.events.collect { eventsA.send(it) } }
        try {
            watcherA.start(scope)
            withTimeout(5_000L) {
                watcherA.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }
            assertTrue(watcherA.isRunning)
        } finally {
            watcherA.close()
            collectorA.cancel()
        }
        assertFalse(watcherA.isRunning)
        assertEquals(WatcherTransportMode.STOPPED, watcherA.mode.value)

        // Mutating workspace A after closing watcherA must produce no events
        File(workspaceA, "after_close.txt").writeText("stale")
        delay(200L)
        assertTrue(eventsA.tryReceive().isFailure)

        // Recreate watcher on workspace B
        val watcherB = LocalWorkspaceFileWatcher(workspaceB, debounceMs = 40L, maxCoalesceMs = 100L)
        val eventsB = Channel<WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collectorB = scope.launch { watcherB.events.collect { eventsB.send(it) } }
        try {
            watcherB.start(scope)
            withTimeout(5_000L) {
                watcherB.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }
            File(workspaceB, "MainB.kt").writeText("fun main() {}")
            val evB = awaitEventMatching(eventsB) { "MainB.kt" in it.changedRelPaths }
            assertEquals(WatcherTransportMode.WATCH_SERVICE_ACTIVE, evB.transportMode)
        } finally {
            collectorB.cancel()
            watcherB.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun `bounded polling fallback detects changes across more than 400 files`(): Unit = runBlocking {
        val workspace = tempFolder.newFolder("ws-poll-fallback")
        val srcDir = File(workspace, "src").apply { mkdirs() }
        repeat(450) { idx ->
            File(srcDir, "File_${idx.toString().padStart(3, '0')}.kt").writeText("val x$idx = $idx")
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(
            workspaceDir = workspace,
            fallbackPollIntervalMs = 150L,
            forcePollingFallback = true,
        )
        val events = Channel<WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collector = scope.launch { watcher.events.collect { events.send(it) } }
        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.POLLING_FALLBACK }
            }

            // Modify the 451st file (beyond legacy 400-file fingerprint limit)
            File(srcDir, "File_450.kt").writeText("val x450 = 999")
            val ev = awaitEventMatching(events) {
                it.transportMode == WatcherTransportMode.POLLING_FALLBACK &&
                    WatchChangeKind.POLL_SYNC in it.kinds
            }
            assertEquals(WatcherTransportMode.POLLING_FALLBACK, ev.transportMode)
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun `polling fallback captures baseline signature before publishing POLLING_FALLBACK mode`(): Unit = runBlocking {
        val workspace = tempFolder.newFolder("ws-poll-baseline-race")
        val srcDir = File(workspace, "src").apply { mkdirs() }
        repeat(300) { idx ->
            File(srcDir, "Seed_${idx.toString().padStart(3, '0')}.kt").writeText("val seed$idx = $idx")
        }

        // Repeat multiple times to ensure immediate post-mode-transition writes never race baseline computation.
        repeat(5) { iteration ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val watcher = LocalWorkspaceFileWatcher(
                workspaceDir = workspace,
                fallbackPollIntervalMs = 80L,
                forcePollingFallback = true,
            )
            val events = Channel<WorkspaceWatchEvent>(Channel.UNLIMITED)
            val collector = scope.launch { watcher.events.collect { events.send(it) } }
            try {
                watcher.start(scope)
                withTimeout(5_000L) {
                    watcher.mode.first { it == WatcherTransportMode.POLLING_FALLBACK }
                }

                // Write immediately on the very next instruction after POLLING_FALLBACK is observed
                File(srcDir, "RaceCheck_$iteration.kt").writeText("val iter = $iteration // ${System.nanoTime()}")
                val ev = awaitEventMatching(events, timeoutMs = 4_000L) {
                    it.transportMode == WatcherTransportMode.POLLING_FALLBACK &&
                        WatchChangeKind.POLL_SYNC in it.kinds
                }
                assertEquals(WatcherTransportMode.POLLING_FALLBACK, ev.transportMode)
            } finally {
                collector.cancel()
                watcher.close()
                scope.cancel()
            }
        }
        Unit
    }
}

package com.jarves.mh.multiagent.workspace

import com.jarves.mh.multiagent.git.GitHubSyncCoordinator
import com.jarves.mh.multiagent.git.GitPullOutcome
import com.jarves.mh.multiagent.git.GitPushAuthorizationPolicy
import com.jarves.mh.multiagent.host.HttpRemoteExecutionTransport
import com.jarves.mh.multiagent.ui.workspace.EditorSyncStatus
import com.jarves.mh.multiagent.ui.workspace.LiveFileEditorSyncEngine
import com.jarves.mh.multiagent.ui.workspace.LocalGitChangeType
import com.jarves.mh.multiagent.ui.workspace.LocalGitStatusReader
import com.jarves.mh.multiagent.ui.workspace.LocalWorkspaceFileWatcher
import com.jarves.mh.multiagent.ui.workspace.WatchChangeKind
import com.jarves.mh.multiagent.ui.workspace.WatcherTransportMode
import com.jarves.mh.multiagent.ui.workspace.WorkspaceFileTreeLoader
import com.jarves.mh.runtime.WorkspaceToolExecutor
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Part 3 end-to-end integration test suite bridging core engines (Part 1),
 * UI watcher/editor/git components (Part 2), and remote artifact sync.
 */
class WorkspaceSyncEndToEndIntegrationTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("orqen-e2e-sync-").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private fun runGit(dir: File, vararg args: String): String {
        val proc = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue("git ${args.joinToString(" ")} timed out", proc.waitFor(10, TimeUnit.SECONDS))
        if (proc.exitValue() != 0) {
            error("git ${args.joinToString(" ")} failed (${proc.exitValue()}): $out")
        }
        return out
    }

    private fun isGitAvailable(): Boolean = runCatching {
        val proc = ProcessBuilder("git", "--version").redirectErrorStream(true).start()
        proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
    }.getOrDefault(false)

    @Test
    fun atomicTempFilesFromBothAgentToolsAndLiveEditorAreIgnoredByWatcherAndTree(): Unit = runBlocking {
        val canonical = CanonicalWorkspaceResolver.resolveForProject(
            appFilesDir = tempRoot,
            projectId = "proj-temp-filter",
            projectSlug = "Temp Filter App",
        )
        val workspaceDir = canonical.hostDir

        // Simulate transient internal temp files from Part 1 (WorkspaceAtomicIo) & Part 2 (LiveFileEditorSyncController)
        File(workspaceDir, "${WorkspaceAtomicIo.TEMP_FILE_PREFIX}12345").writeText("tmp-part1")
        File(workspaceDir, ".Main.kt${LocalWorkspaceFileWatcher.TEMP_FILE_MARKER}999").writeText("tmp-part2")
        File(workspaceDir, "Main.kt").writeText("fun main() {}")

        val coreTree = WorkspaceFileTreeEngine.listVisibleTreeNodes(workspaceDir, expandedDirs = emptySet())
        assertEquals(listOf("Main.kt"), coreTree.nodes.map { it.relativePath })

        val uiTree = WorkspaceFileTreeLoader.loadVisibleTree(workspaceDir, emptyList())
        assertEquals(listOf("Main.kt"), uiTree.nodes.map { it.relPath })

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(workspaceDir, debounceMs = 40L, maxCoalesceMs = 100L)
        val events = Channel<com.jarves.mh.multiagent.ui.workspace.WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collector = scope.launch { watcher.events.collect { events.send(it) } }
        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }

            File(workspaceDir, "${WorkspaceAtomicIo.TEMP_FILE_PREFIX}burst").writeText("ignored-1")
            File(workspaceDir, ".Edit.kt${LocalWorkspaceFileWatcher.TEMP_FILE_MARKER}burst").writeText("ignored-2")
            delay(300L)
            assertTrue("Internal atomic temp files must not emit watcher events", events.tryReceive().isFailure)
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun endToEndLocalFirstPipelineAgentToWatcherToEditorToGitCommitPushAndSafePull(): Unit = runBlocking {
        assumeTrue("git binary required for end-to-end Git integration test", isGitAvailable())

        val bareRemote = File(tempRoot, "origin.git").apply { mkdirs() }
        runGit(bareRemote, "init", "--bare", "-b", "main")

        val canonical = CanonicalWorkspaceResolver.resolveForProject(
            appFilesDir = tempRoot,
            projectId = "proj-e2e-01",
            projectSlug = "ORQEN E2E App!!",
        )
        assertEquals("orqen-e2e-app", canonical.guestSlug)
        assertEquals("/workspace/orqen-e2e-app", canonical.guestMountPath)

        val workspaceDir = canonical.hostDir
        runGit(workspaceDir, "init", "-b", "main")
        runGit(workspaceDir, "config", "user.name", "ORQEN E2E")
        runGit(workspaceDir, "config", "user.email", "e2e@orqen.local")
        runGit(workspaceDir, "remote", "add", "origin", bareRemote.absolutePath)

        val mainFile = File(workspaceDir, "src/App.kt").apply {
            parentFile?.mkdirs()
            writeText("val version = 1\n")
        }
        runGit(workspaceDir, "add", "-A")
        runGit(workspaceDir, "commit", "-m", "chore: initial commit")
        runGit(workspaceDir, "push", "-u", "origin", "main")

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(workspaceDir, debounceMs = 40L, maxCoalesceMs = 100L)
        val events = Channel<com.jarves.mh.multiagent.ui.workspace.WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collector = scope.launch { watcher.events.collect { events.send(it) } }

        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }

            // 1. Open clean editor on src/App.kt
            var editorState = LiveFileEditorSyncEngine.loadFile(workspaceDir, mainFile)
            assertFalse(editorState.isDirty)

            // 2. AI agent modifies src/App.kt and creates src/Helper.kt via WorkspaceToolExecutor
            val executor = WorkspaceToolExecutor(workspaceDir = workspaceDir, projectSlug = canonical.guestSlug)
            val (editEv, _, _) = executor.executeTool(
                "edit_file",
                """{"path":"src/App.kt","target":"val version = 1","replacement":"val version = 2"}""",
            )
            assertTrue(editEv.success)
            val (createEv, _, _) = executor.executeTool(
                "write_file",
                """{"path":"src/Helper.kt","content":"fun helper() = 7\n"}""",
            )
            assertTrue(createEv.success)

            // 3. Watcher notifies Files tab
            withTimeout(5_000L) {
                while (true) {
                    val ev = events.receive()
                    if ("src/Helper.kt" in ev.changedRelPaths || "src/App.kt" in ev.changedRelPaths) break
                }
            }

            // 4. Clean open editor auto-reloads latest version
            editorState = LiveFileEditorSyncEngine.reconcileWithDisk(editorState, autoReloadWhenClean = true)
            assertEquals(EditorSyncStatus.AUTO_RELOADED, editorState.status)
            assertEquals("val version = 2\n", editorState.editorContent)

            // 5. User makes unsaved edit, then AI modifies disk concurrently -> CONFLICT protects user draft
            editorState = LiveFileEditorSyncEngine.onUserEdit(editorState, "val version = 2\nval userDraft = true\n")
            assertTrue(editorState.isDirty)
            val (conflictEditEv, _, _) = executor.executeTool(
                "edit_file",
                """{"path":"src/App.kt","target":"val version = 2","replacement":"val version = 3"}""",
            )
            assertTrue(conflictEditEv.success)
            editorState = LiveFileEditorSyncEngine.reconcileWithDisk(editorState, autoReloadWhenClean = true)
            assertEquals(EditorSyncStatus.CONFLICT, editorState.status)
            assertEquals("val version = 2\nval userDraft = true\n", editorState.editorContent)

            // Explicit user force-save resolves and writes atomically
            editorState = LiveFileEditorSyncEngine.saveAtomic(
                workspaceDir = workspaceDir,
                state = editorState,
                forceOverwriteOnConflict = true,
            )
            assertEquals(EditorSyncStatus.SYNCED, editorState.status)

            // 6. UI LocalGitStatusReader sees modified + untracked BEFORE any commit or push
            val uiGitStatus = LocalGitStatusReader.inspect(workspaceDir)
            assertTrue(uiGitStatus.changes.any { it.relPath == "src/App.kt" && it.changeType == LocalGitChangeType.MODIFIED })
            assertTrue(uiGitStatus.changes.any { it.relPath == "src/Helper.kt" && it.changeType == LocalGitChangeType.UNTRACKED })
            assertEquals(0, uiGitStatus.commitsAhead)
            val diff = LocalGitStatusReader.readDiff(workspaceDir, "src/App.kt")
            assertTrue(diff.contains("+val userDraft = true"))

            // 7. Local checkpoint commit separates local commit from remote push
            val syncCoordinator = GitHubSyncCoordinator(workspaceDir)
            val commitRes = syncCoordinator.commitCheckpointLocally(
                partNumber = 3,
                taskTitle = "wire end to end sync",
            )
            assertTrue(commitRes.success)
            assertEquals(1, LocalGitStatusReader.inspect(workspaceDir).commitsAhead)

            // 8. Unauthorized push is blocked; explicit approval pushes exact commit
            val blockedPush = syncCoordinator.pushWithPolicy(GitPushAuthorizationPolicy())
            assertFalse(blockedPush.success)

            val approvedPush = syncCoordinator.pushWithPolicy(
                GitPushAuthorizationPolicy(explicitUserApproval = true),
            )
            assertTrue(approvedPush.success)
            assertEquals(0, LocalGitStatusReader.inspect(workspaceDir).commitsAhead)

            // 9. Remote gets a new commit from another client; local dirty edit blocks safePull without data loss
            val secondClone = File(tempRoot, "second-clone")
            runGit(tempRoot, "clone", "-b", "main", bareRemote.absolutePath, secondClone.absolutePath)
            runGit(secondClone, "config", "user.name", "Remote Peer")
            runGit(secondClone, "config", "user.email", "peer@orqen.local")
            File(secondClone, "src/App.kt").writeText("val version = 99\n")
            runGit(secondClone, "add", "src/App.kt")
            runGit(secondClone, "commit", "-m", "feat: peer update")
            runGit(secondClone, "push", "origin", "main")

            mainFile.writeText("precious-uncommitted-local-edit\n")
            val pullRes = syncCoordinator.safePull()
            assertEquals(GitPullOutcome.BLOCKED_LOCAL_CHANGES, pullRes.outcome)
            assertEquals("precious-uncommitted-local-edit\n", mainFile.readText())
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
        }
        Unit
    }

    @Test
    fun remoteExecutionHttpArtifactsSyncAtomicallyIntoCanonicalWorkspaceAndTriggerWatcher(): Unit = runBlocking {
        val canonical = CanonicalWorkspaceResolver.resolveForProject(
            appFilesDir = tempRoot,
            projectId = "proj-remote-sync",
            projectSlug = "Remote Sync App",
        )
        val workspaceDir = canonical.hostDir

        val validBytes = "fun remoteBuilt() = 100\n".toByteArray(Charsets.UTF_8)
        val validSha = WorkspaceAtomicIo.computeSha256(validBytes)
        val corruptedBytes = "corrupted-payload".toByteArray(Charsets.UTF_8)

        val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val serverThread = Thread {
            while (running.get()) {
                val sock = runCatching { serverSocket.accept() }.getOrNull() ?: break
                Thread {
                    handleArtifactHttp(sock, validBytes, validSha, corruptedBytes)
                }.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val watcher = LocalWorkspaceFileWatcher(workspaceDir, debounceMs = 40L, maxCoalesceMs = 100L)
        val events = Channel<com.jarves.mh.multiagent.ui.workspace.WorkspaceWatchEvent>(Channel.UNLIMITED)
        val collector = scope.launch { watcher.events.collect { events.send(it) } }

        try {
            watcher.start(scope)
            withTimeout(5_000L) {
                watcher.mode.first { it == WatcherTransportMode.WATCH_SERVICE_ACTIVE }
            }

            val transport = HttpRemoteExecutionTransport(
                baseUrl = "http://127.0.0.1:${serverSocket.localPort}",
                bearerTokenProvider = { "remote-token" },
            )
            val result = transport.syncArtifactsToLocalWorkspace("task-r1", canonical)

            assertEquals(listOf("src/RemoteFeature.kt"), result.appliedPaths)
            assertTrue(result.rejectedPaths.containsKey("src/Corrupted.kt"))
            assertTrue(result.rejectedPaths.containsKey("../escape.txt"))
            assertTrue(result.rejectedPaths.containsKey(".git/config"))

            val appliedFile = File(workspaceDir, "src/RemoteFeature.kt")
            assertTrue(appliedFile.isFile)
            assertEquals("fun remoteBuilt() = 100\n", appliedFile.readText())
            assertFalse(File(tempRoot, "team_workspaces/escape.txt").exists())

            // Watcher sees the newly applied remote artifact in the local canonical workspace
            withTimeout(5_000L) {
                while (true) {
                    val ev = events.receive()
                    if ("src/RemoteFeature.kt" in ev.changedRelPaths) break
                }
            }
            val tree = WorkspaceFileTreeLoader.loadVisibleTree(workspaceDir, listOf("src"))
            assertTrue(tree.nodes.any { it.relPath == "src/RemoteFeature.kt" })
        } finally {
            collector.cancel()
            watcher.close()
            scope.cancel()
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { serverThread.join(1_000L) }
        }
        Unit
    }

    @Test
    fun pollingFallbackDeterministicAcross450FilesWithoutStartupRace(): Unit = runBlocking {
        repeat(3) { iteration ->
            val workspace = File(tempRoot, "poll-iter-$iteration").apply { mkdirs() }
            val srcDir = File(workspace, "src").apply { mkdirs() }
            repeat(450) { idx ->
                File(srcDir, "File_${idx.toString().padStart(3, '0')}.kt").writeText("val v = $idx")
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val watcher = LocalWorkspaceFileWatcher(
                workspaceDir = workspace,
                fallbackPollIntervalMs = 120L,
                forcePollingFallback = true,
            )
            val events = Channel<com.jarves.mh.multiagent.ui.workspace.WorkspaceWatchEvent>(Channel.UNLIMITED)
            val collector = scope.launch { watcher.events.collect { events.send(it) } }
            try {
                watcher.start(scope)
                withTimeout(5_000L) {
                    watcher.mode.first { it == WatcherTransportMode.POLLING_FALLBACK }
                }

                // Write new 451st file immediately after mode flips to POLLING_FALLBACK
                File(srcDir, "File_450.kt").writeText("val v = 450")
                val ev = withTimeout(5_000L) {
                    var matched: com.jarves.mh.multiagent.ui.workspace.WorkspaceWatchEvent? = null
                    while (matched == null) {
                        val candidate = events.receive()
                        if (candidate.transportMode == WatcherTransportMode.POLLING_FALLBACK &&
                            WatchChangeKind.POLL_SYNC in candidate.kinds
                        ) {
                            matched = candidate
                        }
                    }
                    matched
                }
                assertNotNull(ev)
            } finally {
                collector.cancel()
                watcher.close()
                scope.cancel()
            }
        }
        Unit
    }

    private fun handleArtifactHttp(
        socket: Socket,
        validBytes: ByteArray,
        validSha: String,
        corruptedBytes: ByteArray,
    ) {
        socket.use { sock ->
            val input = BufferedInputStream(sock.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var p3 = 0
            var p2 = 0
            var p1 = 0
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
                p3 = p2
                p2 = p1
                p1 = b
            }
            val lines = headerBytes.toString("UTF-8").split("\r\n").filter { it.isNotEmpty() }
            if (lines.isEmpty()) return
            val path = lines.first().split(" ").getOrNull(1)?.substringBefore("?") ?: return

            val (status, contentType, bodyBytes) = when (path) {
                "/v1/tasks/task-r1/artifacts" -> {
                    val json = JSONObject().put(
                        "artifacts",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("artifact_id", "a-valid")
                                    .put("relative_path", "src/RemoteFeature.kt")
                                    .put("sha256", validSha)
                                    .put("size_bytes", validBytes.size),
                            )
                            .put(
                                JSONObject()
                                    .put("artifact_id", "a-corrupt")
                                    .put("relative_path", "src/Corrupted.kt")
                                    .put("sha256", "0".repeat(64))
                                    .put("size_bytes", corruptedBytes.size),
                            )
                            .put(
                                JSONObject()
                                    .put("artifact_id", "a-escape")
                                    .put("relative_path", "../escape.txt")
                                    .put("sha256", WorkspaceAtomicIo.computeSha256("evil".toByteArray()))
                                    .put("size_bytes", 4),
                            )
                            .put(
                                JSONObject()
                                    .put("artifact_id", "a-git")
                                    .put("relative_path", ".git/config")
                                    .put("sha256", WorkspaceAtomicIo.computeSha256("evil-git".toByteArray()))
                                    .put("size_bytes", 8),
                            ),
                    ).toString()
                    Triple(200, "application/json", json.toByteArray(Charsets.UTF_8))
                }
                "/v1/tasks/task-r1/artifacts/a-valid/content" ->
                    Triple(200, "application/octet-stream", validBytes)
                "/v1/tasks/task-r1/artifacts/a-corrupt/content" ->
                    Triple(200, "application/octet-stream", corruptedBytes)
                "/v1/tasks/task-r1/artifacts/a-escape/content" ->
                    Triple(200, "application/octet-stream", "evil".toByteArray(Charsets.UTF_8))
                "/v1/tasks/task-r1/artifacts/a-git/content" ->
                    Triple(200, "application/octet-stream", "evil-git".toByteArray(Charsets.UTF_8))
                else -> Triple(404, "application/json", """{"error":"not_found"}""".toByteArray(Charsets.UTF_8))
            }

            val headers = buildString {
                append("HTTP/1.1 $status OK\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            sock.getOutputStream().apply {
                write(headers.toByteArray(Charsets.UTF_8))
                write(bodyBytes)
                flush()
            }
        }
    }
}

package com.jarves.mh.multiagent.workspace

import com.jarves.mh.runtime.WorkspaceToolExecutor
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Real-filesystem automated tests for ORQEN Local-First Workspace & Real-Time File Synchronization.
 * All tests operate on real temporary directories with real disk I/O and WatchService events.
 */
class LocalWorkspaceSyncTest {

    private lateinit var tempRoot: File
    private lateinit var workspaceDir: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("orqen-ws-sync-test-").toFile()
        workspaceDir = File(tempRoot, "team_workspaces/proj-123").apply { mkdirs() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempRoot.deleteRecursively()
    }

    @Test
    fun scenario01_02_03_04_agentCreateModifyRenameDeleteDetectedByWatcherAndTree() = runBlocking {
        val watcher = LocalWorkspaceWatcher(
            initialWorkspaceDir = workspaceDir,
            debounceMs = 60L,
            fallbackPollIntervalMs = 250L,
        )
        val executor = WorkspaceToolExecutor(workspaceDir = workspaceDir, projectSlug = "proj-slug")
        watcher.start(scope)
        try {
            // 1. AI creates a file
            val createDeferred = async {
                withTimeout(5_000L) {
                    watcher.events.first { "src/App.kt" in it.delta.created }
                }
            }
            val (createEv, _, _) = executor.executeTool(
                "write_file",
                """{"path":"src/App.kt","content":"fun main() = println(\"v1\")"}""",
            )
            assertTrue(createEv.success)
            val createdEvent = createDeferred.await()
            assertTrue("src/App.kt" in createdEvent.delta.created)

            val treeAfterCreate = WorkspaceFileTreeEngine.listVisibleTreeNodes(
                workspaceDir = workspaceDir,
                expandedDirs = setOf("src"),
            )
            assertTrue(treeAfterCreate.nodes.any { it.relativePath == "src/App.kt" })

            // 2. AI modifies existing file
            val modifyDeferred = async {
                withTimeout(5_000L) {
                    watcher.events.first { "src/App.kt" in it.delta.modified }
                }
            }
            val (editEv, _, _) = executor.executeTool(
                "edit_file",
                """{"path":"src/App.kt","target":"v1","replacement":"v2-updated"}""",
            )
            assertTrue(editEv.success)
            val modEvent = modifyDeferred.await()
            assertTrue("src/App.kt" in modEvent.delta.modified)
            assertTrue(File(workspaceDir, "src/App.kt").readText().contains("v2-updated"))

            // 4. AI renames file
            val renameDeferred = async {
                withTimeout(5_000L) {
                    watcher.events.first {
                        it.delta.renamed["src/App.kt"] == "src/MainApp.kt" ||
                            ("src/MainApp.kt" in it.delta.created && "src/App.kt" in it.delta.deleted)
                    }
                }
            }
            val (renameEv, _, _) = executor.executeTool(
                "rename_file",
                """{"from":"src/App.kt","to":"src/MainApp.kt"}""",
            )
            assertTrue(renameEv.success)
            renameDeferred.await()
            val treeAfterRename = WorkspaceFileTreeEngine.listVisibleTreeNodes(
                workspaceDir = workspaceDir,
                expandedDirs = setOf("src"),
            )
            assertTrue(treeAfterRename.nodes.any { it.relativePath == "src/MainApp.kt" })
            assertFalse(treeAfterRename.nodes.any { it.relativePath == "src/App.kt" })

            // 3. AI deletes file
            val deleteDeferred = async {
                withTimeout(5_000L) {
                    watcher.events.first { "src/MainApp.kt" in it.delta.deleted }
                }
            }
            val (delEv, _, _) = executor.executeTool(
                "delete_file",
                """{"path":"src/MainApp.kt"}""",
            )
            assertTrue(delEv.success)
            val delEvent = deleteDeferred.await()
            assertTrue("src/MainApp.kt" in delEvent.delta.deleted)
            val treeAfterDelete = WorkspaceFileTreeEngine.listVisibleTreeNodes(
                workspaceDir = workspaceDir,
                expandedDirs = setOf("src"),
            )
            assertFalse(treeAfterDelete.nodes.any { it.relativePath == "src/MainApp.kt" })
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun scenario05_terminalExternalProcessModificationDetectedByWatcher() = runBlocking {
        val target = File(workspaceDir, "README.md").apply { writeText("initial\n") }
        val watcher = LocalWorkspaceWatcher(
            initialWorkspaceDir = workspaceDir,
            debounceMs = 60L,
            fallbackPollIntervalMs = 250L,
        )
        watcher.start(scope)
        try {
            val deferred = async {
                withTimeout(5_000L) {
                    watcher.events.first { "README.md" in it.delta.modified }
                }
            }
            // Simulate terminal shell command writing directly to disk
            val proc = ProcessBuilder("sh", "-c", "printf 'terminal-update\\n' >> README.md")
                .directory(workspaceDir)
                .start()
            assertEquals(0, proc.waitFor())

            val event = deferred.await()
            assertTrue("README.md" in event.delta.modified)
            assertTrue(target.readText().contains("terminal-update"))
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun scenario07_08_openEditorExternalChangeAutoReloadsWhenCleanAndProtectsUnsavedEdits() {
        val file = File(workspaceDir, "notes.txt").apply { writeText("line1") }
        val editor = LiveEditorSyncEngine(workspaceDir)

        // Open file cleanly
        val opened = editor.openDocument("notes.txt").getOrThrow()
        assertFalse(opened.isDirty)
        assertEquals(EditorSyncStatus.IN_SYNC, opened.syncStatus)

        // External AI modifies file while editor is clean -> auto-reloads latest version
        WorkspaceAtomicIo.writeTextAtomicFile(file, "line1\nfrom-ai-v2")
        val afterCleanExternal = editor.checkExternalChange(opened, autoReloadIfClean = true)
        assertEquals(EditorSyncStatus.AUTO_RELOADED, afterCleanExternal.syncStatus)
        assertEquals("line1\nfrom-ai-v2", afterCleanExternal.currentContent)
        assertFalse(afterCleanExternal.isDirty)

        // User starts editing (unsaved changes)
        val dirtyState = editor.applyUserEdit(afterCleanExternal, "line1\nfrom-ai-v2\nuser-unsaved-edit")
        assertTrue(dirtyState.isDirty)

        // External AI modifies the same file while user has unsaved edits -> MUST NOT overwrite user edits
        WorkspaceAtomicIo.writeTextAtomicFile(file, "line1\nfrom-ai-v3-conflict")
        val conflictState = editor.checkExternalChange(dirtyState, autoReloadIfClean = true)
        assertEquals(EditorSyncStatus.CONFLICT_DIRTY, conflictState.syncStatus)
        assertTrue(conflictState.isOutdated)
        assertEquals("line1\nfrom-ai-v2\nuser-unsaved-edit", conflictState.currentContent)
        assertEquals("line1\nfrom-ai-v3-conflict", conflictState.latestDiskContent)

        // Non-force save must refuse to clobber external AI change
        val blockedSave = editor.save(conflictState, forceOverwrite = false)
        assertTrue(blockedSave is EditorSaveResult.Conflict)
        assertEquals("line1\nfrom-ai-v3-conflict", file.readText())

        // Explicit Reload Latest Version loads disk content cleanly
        val reloaded = editor.reloadLatestFromDisk(conflictState).getOrThrow()
        assertEquals("line1\nfrom-ai-v3-conflict", reloaded.currentContent)
        assertFalse(reloaded.isDirty)
        assertEquals(EditorSyncStatus.IN_SYNC, reloaded.syncStatus)
    }

    @Test
    fun scenario09_newNestedDirectoryDynamicallyRegisteredAndDetected() = runBlocking {
        val watcher = LocalWorkspaceWatcher(
            initialWorkspaceDir = workspaceDir,
            debounceMs = 60L,
            fallbackPollIntervalMs = 250L,
        )
        watcher.start(scope)
        try {
            val deferred = async {
                withTimeout(5_000L) {
                    watcher.events.first { "features/auth/data/AuthRepo.kt" in it.delta.created }
                }
            }
            val nestedDir = File(workspaceDir, "features/auth/data").apply { mkdirs() }
            WorkspaceAtomicIo.writeTextAtomicFile(File(nestedDir, "AuthRepo.kt"), "class AuthRepo")

            val event = deferred.await()
            assertTrue("features/auth/data/AuthRepo.kt" in event.delta.created)
            assertTrue(watcher.watchedDirectoryCount() >= 4)
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun scenario10_moreThan400FilesFullyIndexedAndPaginatedWithoutTruncation() {
        val batchDir = File(workspaceDir, "bulk").apply { mkdirs() }
        for (i in 1..520) {
            File(batchDir, "file_%04d.txt".format(i)).writeText("content-$i")
        }

        val fpBefore = WorkspaceFileTreeEngine.computeFullFingerprint(workspaceDir)
        // Modify file #520 (beyond old 400-file cap)
        val lastFile = File(batchDir, "file_0520.txt")
        lastFile.writeText("content-520-modified-beyond-400")
        lastFile.setLastModified(System.currentTimeMillis() + 5_000L)

        val fpAfter = WorkspaceFileTreeEngine.computeFullFingerprint(workspaceDir)
        assertNotEquals("Fingerprint must detect changes beyond 400 files", fpBefore, fpAfter)

        // Full expanded listing includes all 520 files + 1 directory = 521 nodes
        val fullPage = WorkspaceFileTreeEngine.listVisibleTreeNodes(
            workspaceDir = workspaceDir,
            expandedDirs = setOf("bulk"),
        )
        assertEquals(521, fullPage.totalVisibleCount)
        assertEquals(521, fullPage.nodes.size)
        assertFalse(fullPage.hasMore)

        // Safe pagination works cleanly
        val page1 = WorkspaceFileTreeEngine.listVisibleTreeNodes(
            workspaceDir = workspaceDir,
            expandedDirs = setOf("bulk"),
            offset = 0,
            limit = 200,
        )
        assertEquals(200, page1.nodes.size)
        assertTrue(page1.hasMore)

        val page3 = WorkspaceFileTreeEngine.listVisibleTreeNodes(
            workspaceDir = workspaceDir,
            expandedDirs = setOf("bulk"),
            offset = 400,
            limit = 200,
        )
        assertEquals(121, page3.nodes.size)
        assertFalse(page3.hasMore)
        assertTrue(page3.nodes.any { it.relativePath == "bulk/file_0520.txt" })
    }

    @Test
    fun scenario11_moreThan7DirectoryLevelsDetectedBySnapshotAndTree() {
        val deepPath = (1..12).joinToString("/") { "lvl$it" }
        val deepDir = File(workspaceDir, deepPath).apply { mkdirs() }
        val deepFile = File(deepDir, "DeepLeaf.kt").apply { writeText("object DeepLeaf") }

        val snap = WorkspaceFileTreeEngine.captureSnapshot(workspaceDir)
        val expectedRel = "$deepPath/DeepLeaf.kt"
        assertTrue("Snapshot must capture files deeper than 7 levels", expectedRel in snap.entries)

        val expanded = (1..12).map { depth -> (1..depth).joinToString("/") { "lvl$it" } }.toSet()
        val tree = WorkspaceFileTreeEngine.listVisibleTreeNodes(workspaceDir, expanded)
        assertTrue(tree.nodes.any { it.relativePath == expectedRel && it.depth == 12 })
        assertTrue(deepFile.isFile)
    }

    @Test
    fun scenario12_rapidConcurrentAgentFileModificationsCoalescedCleanly() = runBlocking {
        val watcher = LocalWorkspaceWatcher(
            initialWorkspaceDir = workspaceDir,
            debounceMs = 80L,
            fallbackPollIntervalMs = 250L,
        )
        val executor = WorkspaceToolExecutor(workspaceDir = workspaceDir, projectSlug = "proj-slug")
        watcher.start(scope)
        try {
            val jobs = (1..20).map { idx ->
                async(Dispatchers.IO) {
                    val (ev, _, _) = executor.executeTool(
                        "write_file",
                        """{"path":"concurrent/item_$idx.kt","content":"val x$idx = $idx"}""",
                    )
                    assertTrue(ev.success)
                }
            }
            jobs.awaitAll()

            val manualEvent = watcher.triggerManualRefresh()
            val snap = watcher.currentSnapshot()
            for (idx in 1..20) {
                assertTrue("concurrent/item_$idx.kt" in snap.entries)
            }
            assertNotNull(manualEvent)
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun scenario13_14_projectSwitchingAndWatcherCleanupRecreation() = runBlocking {
        val projectA = File(tempRoot, "team_workspaces/proj-A").apply { mkdirs() }
        val projectB = File(tempRoot, "team_workspaces/proj-B").apply { mkdirs() }

        val watcher = LocalWorkspaceWatcher(
            initialWorkspaceDir = projectA,
            debounceMs = 60L,
            fallbackPollIntervalMs = 250L,
        )
        watcher.start(scope)
        assertTrue(watcher.isRunning())
        assertTrue(watcher.watchedDirectoryCount() >= 1)

        // Switch to project B
        watcher.switchWorkspace(projectB, scope)
        assertTrue(watcher.isRunning())
        assertEquals(projectB.canonicalFile, watcher.currentWorkspaceDir)

        val deferredB = async {
            withTimeout(5_000L) {
                watcher.events.first {
                    it.workspaceRoot == projectB.canonicalPath && "b_file.txt" in it.delta.created
                }
            }
        }
        // Write to old project A (must not appear as project B event) and write to project B
        File(projectA, "a_ignored.txt").writeText("old-project")
        File(projectB, "b_file.txt").writeText("new-project")

        val eventB = deferredB.await()
        assertTrue("b_file.txt" in eventB.delta.created)
        assertFalse("a_ignored.txt" in eventB.delta.created)

        // Stop cleans up all keys
        watcher.stop()
        assertFalse(watcher.isRunning())
        assertEquals(0, watcher.watchedDirectoryCount())

        // Restart recreates watcher cleanly
        watcher.restart(scope)
        assertTrue(watcher.isRunning())
        assertTrue(watcher.watchedDirectoryCount() >= 1)

        val deferredAfterRestart = async {
            withTimeout(5_000L) {
                watcher.events.first { "after_restart.txt" in it.delta.created }
            }
        }
        File(projectB, "after_restart.txt").writeText("recovered")
        val restartEvent = deferredAfterRestart.await()
        assertTrue("after_restart.txt" in restartEvent.delta.created)

        watcher.stop()
    }

    @Test
    fun scenario18_canonicalWorkspacePathConsistencyBetweenProotAndAndroidAndRemoteArtifacts() {
        val canonical = CanonicalWorkspaceResolver.resolveForProject(
            appFilesDir = tempRoot,
            projectId = "uuid-abc-123",
            projectSlug = "My Cool App!",
        )
        assertEquals(File(tempRoot, "team_workspaces/uuid-abc-123").canonicalFile, canonical.hostDir)
        assertEquals("my-cool-app", canonical.guestSlug)
        assertEquals("/workspace/my-cool-app", canonical.guestMountPath)

        // Self-healing bogus paths ("/" or "/workspace/...") MUST resolve to projectId, not slug!
        val healed = CanonicalWorkspaceResolver.resolveSafeHostWorkspace(
            appFilesDir = tempRoot,
            requestedDir = File("/workspace/my-cool-app"),
            projectId = "uuid-abc-123",
            projectSlug = "My Cool App!",
        )
        assertTrue(CanonicalWorkspaceResolver.isSameCanonicalWorkspace(canonical.hostDir, healed.hostDir))

        // Host <-> PRoot guest path round-trip
        val hostFile = File(canonical.hostDir, "app/src/Main.kt")
        val guestPath = CanonicalWorkspaceResolver.hostFileToGuestPath(canonical, hostFile)
        assertEquals("/workspace/my-cool-app/app/src/Main.kt", guestPath)
        val backToHost = CanonicalWorkspaceResolver.guestPathToHostFile(canonical, guestPath!!)
        assertEquals(hostFile.canonicalFile, backToHost)

        // Path traversal blocked
        assertNull(CanonicalWorkspaceResolver.guestPathToHostFile(canonical, "/workspace/my-cool-app/../../etc/passwd"))
        assertNull(CanonicalWorkspaceResolver.guestPathToHostFile(canonical, "/etc/passwd"))

        // Remote artifact safe application
        val applyRes = CanonicalWorkspaceResolver.applyRemoteArtifacts(
            workspace = canonical,
            artifacts = listOf(
                RemoteArtifactFile("src/RemoteOutput.kt", "val remote = true".toByteArray()),
                RemoteArtifactFile("../escape.txt", "evil".toByteArray()),
                RemoteArtifactFile(".git/config", "evil-git".toByteArray()),
            ),
        )
        assertEquals(listOf("src/RemoteOutput.kt"), applyRes.appliedPaths)
        assertEquals(2, applyRes.rejectedPaths.size)
        assertEquals("val remote = true", File(canonical.hostDir, "src/RemoteOutput.kt").readText())
        assertFalse(File(tempRoot, "team_workspaces/escape.txt").exists())
    }
}

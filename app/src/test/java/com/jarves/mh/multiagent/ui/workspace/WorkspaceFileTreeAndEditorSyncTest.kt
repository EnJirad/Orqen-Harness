package com.jarves.mh.multiagent.ui.workspace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceFileTreeAndEditorSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `tree loader and signature support more than 400 files without arbitrary ceiling`() {
        val workspace = tempFolder.newFolder("ws-550")
        val subDir = File(workspace, "generated").apply { mkdirs() }
        repeat(550) { i ->
            File(subDir, "Item_${i.toString().padStart(3, '0')}.kt").writeText("val item$i = $i")
        }

        val sigBefore = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(workspace)
        // Mutating the 550th file (sorted last, past index 400) MUST change signature
        File(subDir, "Item_549.kt").writeText("val item549 = 99999")
        val sigAfter = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(workspace)
        assertNotEquals("Signature must track files beyond 400", sigBefore, sigAfter)

        // Page 1 (200 entries) when "generated" is expanded: 1 root dir + 199 files shown, total = 551
        val page1 = WorkspaceFileTreeLoader.loadVisibleTree(
            workspaceDir = workspace,
            expandedDirs = listOf("generated"),
            visibleLimit = 200,
        )
        assertEquals(200, page1.nodes.size)
        assertEquals(551, page1.totalEntryCount)
        assertTrue(page1.hasMore)

        // Expanding visibleLimit loads ALL 551 entries cleanly
        val fullPage = WorkspaceFileTreeLoader.loadVisibleTree(
            workspaceDir = workspace,
            expandedDirs = listOf("generated"),
            visibleLimit = 600,
        )
        assertEquals(551, fullPage.nodes.size)
        assertEquals(551, fullPage.totalEntryCount)
        assertFalse(fullPage.hasMore)
        assertTrue(fullPage.nodes.any { it.relPath == "generated/Item_549.kt" })
    }

    @Test
    fun `supports deeper than 7 directory levels and prunes deleted expanded directories`() {
        val workspace = tempFolder.newFolder("ws-depth-10")
        val deepPath = (1..10).joinToString("/") { "d$it" }
        val deepDir = File(workspace, deepPath).apply { mkdirs() }
        val leafFile = File(deepDir, "DeepLeaf.kt").apply { writeText("class DeepLeaf") }
        val staleExpanded = File(workspace, "obsolete_dir").apply { mkdirs() }

        val expanded = (1..10).map { depth -> (1..depth).joinToString("/") { "d$it" } } + "obsolete_dir"
        assertTrue(staleExpanded.deleteRecursively())

        val snapshot = WorkspaceFileTreeLoader.loadVisibleTree(
            workspaceDir = workspace,
            expandedDirs = expanded,
            visibleLimit = 100,
        )
        assertFalse("Deleted directory must be pruned from expanded state", "obsolete_dir" in snapshot.prunedExpandedDirs)
        assertTrue(snapshot.nodes.any { it.relPath == "$deepPath/DeepLeaf.kt" && it.depth == 10 })

        val searchResults = WorkspaceFileTreeLoader.searchWorkspaceFiles(workspace, "DeepLeaf")
        assertEquals(1, searchResults.size)
        assertEquals(leafFile.canonicalPath, searchResults.first().file.canonicalPath)
    }

    @Test
    fun `open clean editor auto-reloads external changes while dirty editor protects unsaved edits`() {
        val workspace = tempFolder.newFolder("ws-editor-sync")
        val file = File(workspace, "AppConfig.kt").apply { writeText("val version = 1\n") }

        // 1. Clean open editor receives external update from AI agent -> auto-reloads
        val cleanOpen = LiveFileEditorSyncEngine.loadFile(workspace, file)
        assertEquals("val version = 1\n", cleanOpen.editorContent)
        assertFalse(cleanOpen.isDirty)

        file.writeText("val version = 2\nval aiUpdated = true\n")
        val reloaded = LiveFileEditorSyncEngine.reconcileWithDisk(cleanOpen, autoReloadWhenClean = true)
        assertEquals(EditorSyncStatus.AUTO_RELOADED, reloaded.status)
        assertEquals("val version = 2\nval aiUpdated = true\n", reloaded.editorContent)
        assertFalse(reloaded.isDirty)

        // 2. User edits locally -> external process writes another change -> CONFLICT without losing user text!
        val dirtyState = LiveFileEditorSyncEngine.onUserEdit(reloaded, "val version = 2\nval userDraft = 42\n")
        assertTrue(dirtyState.isDirty)
        assertEquals(EditorSyncStatus.MODIFIED_LOCALLY, dirtyState.status)

        file.writeText("val version = 3\nval aiOverwriteAttempt = true\n")
        val conflicted = LiveFileEditorSyncEngine.reconcileWithDisk(dirtyState, autoReloadWhenClean = true)
        assertEquals(EditorSyncStatus.CONFLICT, conflicted.status)
        assertEquals("val version = 2\nval userDraft = 42\n", conflicted.editorContent)
        assertEquals("val version = 3\nval aiOverwriteAttempt = true\n", conflicted.externalDiskContent)

        // 3. Explicit save without force refuses overwrite while conflicted
        val blockedSave = LiveFileEditorSyncEngine.saveAtomic(workspace, conflicted, forceOverwriteOnConflict = false)
        assertEquals(EditorSyncStatus.CONFLICT, blockedSave.status)
        assertEquals("val version = 3\nval aiOverwriteAttempt = true\n", file.readText())

        // 4. User chooses "Reload Latest Version" -> loads disk cleanly
        val afterReload = LiveFileEditorSyncEngine.reloadLatestFromDisk(workspace, conflicted)
        assertEquals(EditorSyncStatus.SYNCED, afterReload.status)
        assertEquals("val version = 3\nval aiOverwriteAttempt = true\n", afterReload.editorContent)
    }

    @Test
    fun `atomic save, external deletion detection, and workspace path validation work cleanly`() {
        val workspace = tempFolder.newFolder("ws-atomic")
        val file = File(workspace, "Notes.md").apply { writeText("# Initial") }

        val initial = LiveFileEditorSyncEngine.loadFile(workspace, file)
        val edited = LiveFileEditorSyncEngine.onUserEdit(initial, "# Saved Atomically")
        val saved = LiveFileEditorSyncEngine.saveAtomic(workspace, edited)

        assertEquals(EditorSyncStatus.SYNCED, saved.status)
        assertNotNull(saved.lastSavedAtMs)
        assertEquals("# Saved Atomically", file.readText())
        assertTrue(
            "No leftover temp files allowed",
            workspace.listFiles()?.none { it.name.contains(LocalWorkspaceFileWatcher.TEMP_FILE_MARKER) } == true,
        )

        // External deletion preserves in-memory editor content and flags DELETED_EXTERNALLY
        assertTrue(file.delete())
        val deletedState = LiveFileEditorSyncEngine.reconcileWithDisk(saved, autoReloadWhenClean = true)
        assertEquals(EditorSyncStatus.DELETED_EXTERNALLY, deletedState.status)
        assertEquals("# Saved Atomically", deletedState.editorContent)

        // Path traversal outside workspace must be rejected
        val outside = tempFolder.newFile("outside_secret.txt").apply { writeText("secret") }
        var blockedOutside = false
        try {
            LiveFileEditorSyncEngine.loadFile(workspace, outside)
        } catch (_: IllegalArgumentException) {
            blockedOutside = true
        }
        assertTrue("Opening file outside workspace must be blocked", blockedOutside)
    }

    @Test
    fun `async reconcile merge never overwrites active user keystrokes or stale file switches`() {
        val workspace = tempFolder.newFolder("ws-async-reconcile-race")
        val fileA = File(workspace, "Active.kt").apply { writeText("val v = 1\n") }
        val fileB = File(workspace, "Other.kt").apply { writeText("val other = true\n") }

        // 1. User starts typing while IO reconcile is in flight and disk has NOT changed
        val snapshotClean = LiveFileEditorSyncEngine.loadFile(workspace, fileA)
        val reconciledUnchanged = LiveFileEditorSyncEngine.reconcileWithDisk(snapshotClean, autoReloadWhenClean = true)
        val userTyped = LiveFileEditorSyncEngine.onUserEdit(snapshotClean, "val v = 1\nval keystroke = true\n")

        val mergedUnchanged = LiveFileEditorSyncEngine.mergeAsyncReconcileResult(
            latestState = userTyped,
            snapshotBeforeIo = snapshotClean,
            reconciled = reconciledUnchanged,
        )
        assertNotNull(mergedUnchanged)
        assertEquals("val v = 1\nval keystroke = true\n", mergedUnchanged!!.editorContent)
        assertEquals(EditorSyncStatus.MODIFIED_LOCALLY, mergedUnchanged.status)
        assertTrue(mergedUnchanged.isDirty)

        // 2. Disk changes externally AND user starts typing while IO reconcile was computing AUTO_RELOADED
        fileA.writeText("val v = 2\nval externalAgent = true\n")
        val reconciledAutoReload = LiveFileEditorSyncEngine.reconcileWithDisk(snapshotClean, autoReloadWhenClean = true)
        assertEquals(EditorSyncStatus.AUTO_RELOADED, reconciledAutoReload.status)

        val mergedConflict = LiveFileEditorSyncEngine.mergeAsyncReconcileResult(
            latestState = userTyped,
            snapshotBeforeIo = snapshotClean,
            reconciled = reconciledAutoReload,
        )
        assertNotNull(mergedConflict)
        assertEquals("val v = 1\nval keystroke = true\n", mergedConflict!!.editorContent)
        assertEquals("val v = 2\nval externalAgent = true\n", mergedConflict.externalDiskContent)
        assertEquals(EditorSyncStatus.CONFLICT, mergedConflict.status)
        assertTrue(mergedConflict.isDirty)

        // 3. File deleted on disk while user was typing -> preserve keystrokes and flag DELETED_EXTERNALLY
        assertTrue(fileA.delete())
        val reconciledDeleted = LiveFileEditorSyncEngine.reconcileWithDisk(snapshotClean, autoReloadWhenClean = true)
        val mergedDeleted = LiveFileEditorSyncEngine.mergeAsyncReconcileResult(
            latestState = userTyped,
            snapshotBeforeIo = snapshotClean,
            reconciled = reconciledDeleted,
        )
        assertNotNull(mergedDeleted)
        assertEquals("val v = 1\nval keystroke = true\n", mergedDeleted!!.editorContent)
        assertEquals(EditorSyncStatus.DELETED_EXTERNALLY, mergedDeleted.status)

        // 4. User closed file or switched to fileB while reconcile was in flight -> do not clobber
        assertEquals(
            null,
            LiveFileEditorSyncEngine.mergeAsyncReconcileResult(
                latestState = null,
                snapshotBeforeIo = snapshotClean,
                reconciled = reconciledAutoReload,
            ),
        )
        val openFileB = LiveFileEditorSyncEngine.loadFile(workspace, fileB)
        assertEquals(
            openFileB,
            LiveFileEditorSyncEngine.mergeAsyncReconcileResult(
                latestState = openFileB,
                snapshotBeforeIo = snapshotClean,
                reconciled = reconciledAutoReload,
            ),
        )
    }

    @Test
    fun `ui helper labels never contain emojis`() {
        val labels = WatcherTransportMode.entries.map { formatWatcherModeLabel(it) } +
            LocalGitChangeType.entries.map { formatGitChangeLabel(it) }
        for (label in labels) {
            assertTrue(label.isNotBlank())
            val hasEmoji = label.codePoints().anyMatch { cp ->
                cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
            }
            assertFalse("UI label must not contain emojis: $label", hasEmoji)
        }
    }

    @Test
    fun `top-level collapsed folder bubbles recursive lastModifiedMs from deeply nested file`() {
        val workspace = tempFolder.newFolder("ws-recursive-mtime")
        val topDir = File(workspace, "app").apply { mkdirs() }
        val deepDir = File(topDir, "src/main/java/com/example").apply { mkdirs() }
        val deepFile = File(deepDir, "Feature.kt").apply { writeText("class Feature") }

        val oldTime = 1_700_000_000_000L
        val recentTime = 1_700_050_000_000L
        topDir.setLastModified(oldTime)
        File(topDir, "src").setLastModified(oldTime)
        File(topDir, "src/main").setLastModified(oldTime)
        File(topDir, "src/main/java").setLastModified(oldTime)
        deepDir.setLastModified(oldTime)
        deepFile.setLastModified(recentTime)

        // Load tree with ALL folders collapsed
        val snapshot = WorkspaceFileTreeLoader.loadVisibleTree(
            workspaceDir = workspace,
            expandedDirs = emptyList(),
        )
        val topNode = snapshot.nodes.firstOrNull { it.relPath == "app" }
        assertNotNull("Top-level folder 'app' must be present", topNode)
        assertEquals(
            "Top-level folder lastModifiedMs must bubble up from deeply nested child file",
            recentTime,
            topNode!!.lastModifiedMs,
        )
        assertEquals(
            "app/src/main/java/com/example/Feature.kt",
            topNode.latestModifiedDescendantRelPath,
        )
        assertTrue(WorkspaceFileTreeLoader.isRecentlyModified(topNode.lastModifiedMs, nowMs = recentTime + 60_000L))
        assertFalse(WorkspaceFileTreeLoader.isRecentlyModified(oldTime, nowMs = recentTime + 60_000L))
    }

    @Test
    fun `countModifiedDescendants matches nested git changes without prefix collisions`() {
        val changes = listOf(
            LocalGitFileChange(
                relPath = "app/src/main/java/Main.kt",
                changeType = LocalGitChangeType.MODIFIED,
                isStaged = false,
                isUnstaged = true,
            ),
            LocalGitFileChange(
                relPath = "app/build.gradle.kts",
                changeType = LocalGitChangeType.MODIFIED,
                isStaged = true,
                isUnstaged = false,
            ),
            LocalGitFileChange(
                relPath = "app2/README.md",
                changeType = LocalGitChangeType.ADDED,
                isStaged = true,
                isUnstaged = false,
            ),
            LocalGitFileChange(
                relPath = "docs/guide.md",
                changeType = LocalGitChangeType.UNTRACKED,
                isStaged = false,
                isUnstaged = true,
            ),
        )
        assertEquals(2, WorkspaceFileTreeLoader.countModifiedDescendants("app", changes))
        assertEquals(1, WorkspaceFileTreeLoader.countModifiedDescendants("app2", changes))
        assertEquals(1, WorkspaceFileTreeLoader.countModifiedDescendants("docs", changes))
        assertEquals(0, WorkspaceFileTreeLoader.countModifiedDescendants("gradle", changes))
    }
}

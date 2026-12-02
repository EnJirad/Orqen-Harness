package com.jarves.mh.multiagent.ui.workspace

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalGitStatusReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun runGit(dir: File, vararg args: String): Pair<Int, String> {
        val proc = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue("git timed out", proc.waitFor(10, TimeUnit.SECONDS))
        return proc.exitValue() to out
    }

    private fun isGitAvailable(): Boolean = runCatching {
        val proc = ProcessBuilder("git", "--version").redirectErrorStream(true).start()
        proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
    }.getOrDefault(false)

    @Test
    fun `parses porcelain v1 added modified deleted renamed untracked conflicted and ahead counts`() {
        val porcelain = """
            ## main...origin/main [ahead 2, behind 1]
            A  src/NewFile.kt
             M src/Modified.kt
             D src/Deleted.kt
            R  src/OldName.kt -> src/NewName.kt
            UU src/Conflict.kt
            ?? src/Untracked.kt
        """.trimIndent()

        val status = LocalGitStatusReader.parsePorcelainV1(porcelain, hasRemote = true)
        assertTrue(status.isGitRepository)
        assertEquals("main", status.branch)
        assertEquals("origin/main", status.upstreamBranch)
        assertEquals(2, status.commitsAhead)
        assertEquals(1, status.commitsBehind)
        assertTrue(status.hasMergeConflicts)
        assertEquals(6, status.changes.size)

        assertEquals(LocalGitChangeType.ADDED, status.changes[0].changeType)
        assertEquals(LocalGitChangeType.MODIFIED, status.changes[1].changeType)
        assertEquals(LocalGitChangeType.DELETED, status.changes[2].changeType)
        assertEquals(LocalGitChangeType.RENAMED, status.changes[3].changeType)
        assertEquals("src/OldName.kt", status.changes[3].previousPath)
        assertEquals("src/NewName.kt", status.changes[3].relPath)
        assertEquals(LocalGitChangeType.CONFLICTED, status.changes[4].changeType)
        assertEquals(LocalGitChangeType.UNTRACKED, status.changes[5].changeType)
    }

    @Test
    fun `editor modification and local commits are detected before push without mutating remote`() {
        assumeTrue("git binary required for real git repository test", isGitAvailable())

        val remoteDir = tempFolder.newFolder("remote.git")
        assertEquals(0, runGit(remoteDir, "init", "--bare").first)

        val workspace = tempFolder.newFolder("local-repo")
        assertEquals(0, runGit(workspace, "init", "-b", "main").first)
        assertEquals(0, runGit(workspace, "config", "user.name", "ORQEN Test").first)
        assertEquals(0, runGit(workspace, "config", "user.email", "test@orqen.local").first)
        assertEquals(0, runGit(workspace, "remote", "add", "origin", remoteDir.absolutePath).first)

        val readme = File(workspace, "README.md").apply { writeText("v1\n") }
        val toDelete = File(workspace, "Legacy.kt").apply { writeText("class Legacy\n") }
        assertEquals(0, runGit(workspace, "add", "-A").first)
        assertEquals(0, runGit(workspace, "commit", "-m", "initial").first)
        assertEquals(0, runGit(workspace, "push", "-u", "origin", "main").first)

        // Editor modifies README.md atomically, deletes Legacy.kt, adds NewScreen.kt
        val loaded = LiveFileEditorSyncEngine.loadFile(workspace, readme)
        val edited = LiveFileEditorSyncEngine.onUserEdit(loaded, "v2 from editor\n")
        val saved = LiveFileEditorSyncEngine.saveAtomic(workspace, edited)
        assertEquals(EditorSyncStatus.SYNCED, saved.status)
        assertTrue(toDelete.delete())
        File(workspace, "NewScreen.kt").writeText("fun NewScreen() {}\n")

        // Local Git status sees uncommitted changes BEFORE any commit/push
        val dirtyStatus = LocalGitStatusReader.inspect(workspace)
        assertTrue(dirtyStatus.isGitRepository)
        assertEquals("main", dirtyStatus.branch)
        assertEquals(0, dirtyStatus.commitsAhead)
        assertEquals(3, dirtyStatus.changes.size)
        assertTrue(dirtyStatus.changes.any { it.relPath == "README.md" && it.changeType == LocalGitChangeType.MODIFIED })
        assertTrue(dirtyStatus.changes.any { it.relPath == "Legacy.kt" && it.changeType == LocalGitChangeType.DELETED })
        assertTrue(dirtyStatus.changes.any { it.relPath == "NewScreen.kt" && it.changeType == LocalGitChangeType.UNTRACKED })

        // Diff inspection returns actual local diff
        val diff = LocalGitStatusReader.readDiff(workspace, "README.md")
        assertTrue(diff.contains("-v1"))
        assertTrue(diff.contains("+v2 from editor"))

        // Commit locally without pushing -> commitsAhead becomes 1, remote remains untouched
        assertEquals(0, runGit(workspace, "add", "-A").first)
        assertEquals(0, runGit(workspace, "commit", "-m", "local checkpoint").first)

        val aheadStatus = LocalGitStatusReader.inspect(workspace)
        assertEquals(1, aheadStatus.commitsAhead)
        assertTrue(aheadStatus.changes.isEmpty())
        assertFalse(aheadStatus.hasMergeConflicts)
    }
}

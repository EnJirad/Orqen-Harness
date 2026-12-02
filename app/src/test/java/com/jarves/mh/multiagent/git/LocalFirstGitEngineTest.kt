package com.jarves.mh.multiagent.git

import com.jarves.mh.multiagent.workspace.EditorSaveResult
import com.jarves.mh.multiagent.workspace.LiveEditorSyncEngine
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Real local + bare-remote Git tests covering Phase 6 & Phase 7 scenarios (6, 15, 16, 17).
 * Executes real `git` commands against temporary repositories on disk.
 */
class LocalFirstGitEngineTest {

    private lateinit var tempRoot: File
    private lateinit var remoteBareDir: File
    private lateinit var localWorkspaceDir: File
    private lateinit var secondaryCloneDir: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("orqen-git-local-first-").toFile()
        remoteBareDir = File(tempRoot, "remote.git").apply { mkdirs() }
        localWorkspaceDir = File(tempRoot, "local-workspace").apply { mkdirs() }
        secondaryCloneDir = File(tempRoot, "secondary-clone")

        runGit(remoteBareDir, "init", "--bare", "-b", "main")
        runGit(localWorkspaceDir, "init", "-b", "main")
        runGit(localWorkspaceDir, "config", "user.email", "orqen-test@example.com")
        runGit(localWorkspaceDir, "config", "user.name", "ORQEN Test")
        runGit(localWorkspaceDir, "remote", "add", "origin", remoteBareDir.absolutePath)

        File(localWorkspaceDir, "keep.txt").writeText("initial-keep\n")
        File(localWorkspaceDir, "to_delete.txt").writeText("delete-me\n")
        File(localWorkspaceDir, "to_rename.txt").writeText("rename-me-unique-body\n")
        runGit(localWorkspaceDir, "add", "-A")
        runGit(localWorkspaceDir, "commit", "-m", "chore: initial commit")
        runGit(localWorkspaceDir, "push", "-u", "origin", "main")
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun scenario06_editorModifiesFileAndGitDetectsModificationAndDiff() = runBlocking {
        val editor = LiveEditorSyncEngine(localWorkspaceDir)
        val gitEngine = LocalFirstGitEngine(localWorkspaceDir)

        val doc = editor.openDocument("keep.txt").getOrThrow()
        val edited = editor.applyUserEdit(doc, "initial-keep\nedited-from-live-editor\n")
        val saveRes = editor.save(edited)
        assertTrue(saveRes is EditorSaveResult.Saved)

        val state = gitEngine.inspectLocalState()
        assertTrue(state.isGitRepo)
        assertTrue(state.hasUncommittedChanges)
        assertTrue(state.changes.any { it.path == "keep.txt" && it.status == GitFileChangeStatus.MODIFIED })

        val diff = gitEngine.getLocalDiff("keep.txt")
        assertTrue(diff.contains("+edited-from-live-editor"))
    }

    @Test
    fun scenario15_gitStatusReflectsAddedModifiedDeletedRenamedBeforePush() = runBlocking {
        val gitEngine = LocalFirstGitEngine(localWorkspaceDir)

        // Modified
        File(localWorkspaceDir, "keep.txt").writeText("modified-content\n")
        // Untracked / Added
        File(localWorkspaceDir, "added.txt").writeText("brand-new\n")
        runGit(localWorkspaceDir, "add", "added.txt")
        // Deleted
        File(localWorkspaceDir, "to_delete.txt").delete()
        // Renamed (staged so git detects R)
        runGit(localWorkspaceDir, "mv", "to_rename.txt", "renamed.txt")

        val state = gitEngine.inspectLocalState()
        assertTrue(state.changes.any { it.path == "added.txt" && it.status == GitFileChangeStatus.ADDED })
        assertTrue(state.changes.any { it.path == "keep.txt" && it.status == GitFileChangeStatus.MODIFIED })
        assertTrue(state.changes.any { it.path == "to_delete.txt" && it.status == GitFileChangeStatus.DELETED })
        assertTrue(
            state.changes.any {
                it.path == "renamed.txt" &&
                    it.oldPath == "to_rename.txt" &&
                    it.status == GitFileChangeStatus.RENAMED
            },
        )
        // Local-first: remote still has only initial commit
        assertEquals(0, state.aheadCount)
    }

    @Test
    fun scenario16_localCommitSeparatedFromPushAndAuthorizedPushUploadsExactCommit() = runBlocking {
        val coordinator = GitHubSyncCoordinator(localWorkspaceDir)
        File(localWorkspaceDir, "feature.kt").writeText("fun feature() = 42\n")

        // 1. Local checkpoint commit only (no remote push yet)
        val commitRes = coordinator.commitCheckpointLocally(
            partNumber = 1,
            taskTitle = "add feature",
            changedFiles = listOf("feature.kt"),
        )
        assertTrue(commitRes.success)
        assertTrue(commitRes.commitSha.isNotBlank())

        val stateBeforePush = coordinator.getDetailedLocalState()
        assertEquals(1, stateBeforePush.aheadCount)
        assertFalse(stateBeforePush.hasUncommittedChanges)

        // 2. Unauthorized push must be blocked
        val blockedDefault = coordinator.pushWithPolicy(GitPushAuthorizationPolicy())
        assertFalse(blockedDefault.success)
        assertTrue(blockedDefault.errorDetails.contains("explicit user approval", ignoreCase = true))

        val blockedUnverifiedAuto = coordinator.pushWithPolicy(
            GitPushAuthorizationPolicy(
                autoPushEnabled = true,
                explicitUserApproval = false,
                testsPassed = false,
                reviewApproved = true,
            ),
        )
        assertFalse(blockedUnverifiedAuto.success)
        assertTrue(blockedUnverifiedAuto.errorDetails.contains("Tests", ignoreCase = true))

        // 3. Authorized push uploads exact local commit to bare remote
        val pushRes = coordinator.pushWithPolicy(
            GitPushAuthorizationPolicy(explicitUserApproval = true),
        )
        assertTrue(pushRes.success)
        assertEquals(commitRes.commitSha, pushRes.commitSha)

        val remoteHead = runGit(remoteBareDir, "rev-parse", "--short", "refs/heads/main").trim()
        assertEquals(commitRes.commitSha, remoteHead)

        val stateAfterPush = coordinator.getDetailedLocalState()
        assertEquals(0, stateAfterPush.aheadCount)
    }

    @Test
    fun scenario17_remotePullNeverSilentlyDestroysLocalModifications() = runBlocking {
        // Push a new remote commit from a secondary clone
        runGit(tempRoot, "clone", "-b", "main", remoteBareDir.absolutePath, secondaryCloneDir.absolutePath)
        runGit(secondaryCloneDir, "config", "user.email", "remote-dev@example.com")
        runGit(secondaryCloneDir, "config", "user.name", "Remote Dev")
        File(secondaryCloneDir, "keep.txt").writeText("remote-version-v2\n")
        runGit(secondaryCloneDir, "add", "keep.txt")
        runGit(secondaryCloneDir, "commit", "-m", "feat: remote update")
        runGit(secondaryCloneDir, "push", "origin", "main")

        // Create uncommitted local modification in local workspace
        val localFile = File(localWorkspaceDir, "keep.txt")
        localFile.writeText("precious-local-uncommitted-work\n")

        val gitEngine = LocalFirstGitEngine(localWorkspaceDir)
        val blockedPull = gitEngine.safePullFromRemote("origin", "main")
        assertEquals(GitPullOutcome.BLOCKED_LOCAL_CHANGES, blockedPull.outcome)
        // Precious local modification MUST remain untouched
        assertEquals("precious-local-uncommitted-work\n", localFile.readText())

        // Once local working tree is clean, fast-forward pull succeeds cleanly
        runGit(localWorkspaceDir, "checkout", "--", "keep.txt")
        val cleanPull = gitEngine.safePullFromRemote("origin", "main")
        assertEquals(GitPullOutcome.FAST_FORWARDED, cleanPull.outcome)
        assertEquals("remote-version-v2\n", localFile.readText())
    }

    private fun runGit(dir: File, vararg args: String): String {
        val proc = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) error("git ${args.joinToString(" ")} failed ($code): $out")
        return out
    }
}

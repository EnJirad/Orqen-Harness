package com.jarves.mh.multiagent.engine

import com.jarves.mh.runtime.LedgerEntry
import com.jarves.mh.runtime.LedgerStatus
import com.jarves.mh.runtime.VerificationLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests for the stale-evidence hole described in `.orqen/reports/core-agent-audit.md` (RC7).
 *
 * The ledger used to key only on `commit | command`. Agents edit files without committing, so
 * HEAD stayed identical while the bytes under test changed. Sequence that produced a false PASS:
 *
 *   1. commit abc, tests FAIL                      -> ledger[abc|cmd] = FAILED
 *   2. agent edits the code, HEAD is still abc     -> tree is dirty now
 *   3. same command runs again and PASSES          -> ledger[abc|cmd] = PASSED
 *   4. agent edits again and re-runs the command   -> previously returned the step-3 PASS unchanged
 *
 * Folding the working-tree fingerprint into the key means step 4 can no longer borrow step 3.
 */
class WorktreeRevisionEvidenceTest {

    private val command = "./gradlew testDebugUnitTest"

    @Test
    fun cleanTreeKeepsUsingThePlainCommit() {
        val revision = GitRevision.worktreeRevision(
            workspaceDir = File("/nonexistent"),
            commitSha = "abc1234",
            statusRunner = { _, _ -> "" },
        )
        assertEquals("a clean tree must key on the commit alone", "abc1234", revision)
    }

    @Test
    fun dirtyTreeAddsAWorktreeSuffix() {
        val revision = GitRevision.worktreeRevision(
            workspaceDir = File("/nonexistent"),
            commitSha = "abc1234",
            statusRunner = { _, _ -> " M app/src/main/java/Foo.kt" },
        )
        assertTrue("dirty revisions must be distinguishable from the clean one", revision.startsWith("abc1234+"))
        assertTrue(revision.contains("dirty:"))
    }

    @Test
    fun differentUncommittedEditsProduceDifferentRevisions() {
        fun revisionFor(status: String) = GitRevision.worktreeRevision(
            workspaceDir = File("/nonexistent"),
            commitSha = "abc1234",
            statusRunner = { _, _ -> status },
        )
        assertNotEquals(
            "two different working trees on the same commit must not share evidence",
            revisionFor(" M Foo.kt"),
            revisionFor(" M Foo.kt\n M Bar.kt"),
        )
    }

    @Test
    fun twoEditsToTheSameFileAreDistinctEvenWhenStatusTextMatches() {
        fun revisionFor(size: Long) = GitRevision.worktreeRevision(
            workspaceDir = File("/nonexistent"),
            commitSha = "abc1234",
            statusRunner = { _, _ -> " M Foo.kt" },
            fileSignature = { size.toString() },
        )
        assertNotEquals(
            "the same file edited twice must not reuse the first edit's evidence",
            revisionFor(100),
            revisionFor(250),
        )
    }

    @Test
    fun noCommitAndCleanTreeIsNoCommit() {
        assertEquals(
            "no-commit",
            GitRevision.worktreeRevision(File("/nonexistent"), null, statusRunner = { _, _ -> "" }),
        )
    }

    @Test
    fun ledgerDoesNotReuseAPassAcrossWorkingTreeChanges() {
        val file = File(System.getProperty("java.io.tmpdir"), "orqen-dirty-ledger-${System.nanoTime()}.tsv")
            .apply { delete() }
        val ledger = VerificationLedger(file)
        val now = 2_000_000L

        val clean = GitRevision.worktreeRevision(File("/nonexistent"), "abc1234", statusRunner = { _, _ -> "" })
        val dirtyEdit1 = GitRevision.worktreeRevision(File("/nonexistent"), "abc1234", statusRunner = { _, _ -> " M Foo.kt" })
        val dirtyEdit2 = GitRevision.worktreeRevision(File("/nonexistent"), "abc1234", statusRunner = { _, _ -> " M Foo.kt\n M Bar.kt" })

        ledger.record(LedgerEntry(ledger.entryKey(dirtyEdit1, command), LedgerStatus.PASSED, 0, now - 10, now))

        assertNotNull("the exact same tree may reuse its evidence", ledger.findReusable(command, dirtyEdit1, now + 10))
        assertNull("a further edit must invalidate that PASS", ledger.findReusable(command, dirtyEdit2, now + 10))
        assertNull("the clean commit must not inherit a dirty tree's PASS", ledger.findReusable(command, clean, now + 10))
    }

    @Test
    fun dirtyEvidenceSurvivesIfTheTreeIsRestoredExactly() {
        val file = File(System.getProperty("java.io.tmpdir"), "orqen-restore-ledger-${System.nanoTime()}.tsv")
            .apply { delete() }
        val ledger = VerificationLedger(file)
        val now = 3_000_000L
        val dirty = GitRevision.worktreeRevision(File("/nonexistent"), "abc1234", statusRunner = { _, _ -> " M Foo.kt" })

        ledger.record(LedgerEntry(ledger.entryKey(dirty, command), LedgerStatus.PASSED, 0, now - 10, now))

        val sameStateAgain = GitRevision.worktreeRevision(File("/nonexistent"), "abc1234", statusRunner = { _, _ -> " M Foo.kt" })
        assertEquals("the same uncommitted state must be recognised as the same revision", dirty, sameStateAgain)
        assertNotNull(ledger.findReusable(command, sameStateAgain, now + 10))
    }
}

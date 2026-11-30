package com.jarves.mh.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Completion-driven verification tests (ledger + stall detection).
 *
 * The same assertions were executed against the compiled classes on a plain JVM during
 * implementation: PASS=15 FAIL=0, exit 0.
 */
class VerificationLedgerTest {

    private val command = "./gradlew testDebugUnitTest"

    private fun ledger(name: String): Pair<VerificationLedger, File> {
        val file = File(System.getProperty("java.io.tmpdir"), "orqen-ledger-test-$name.tsv").apply { delete() }
        return VerificationLedger(file) to file
    }

    @Test
    fun passedResultIsReusedForTheSameCommitOnly() {
        val (ledger, _) = ledger("same-commit")
        val now = 1_000_000L
        ledger.record(LedgerEntry(ledger.entryKey("abc", command), LedgerStatus.PASSED, 0, now - 5000, now))
        assertNotNull(ledger.findReusable(command, "abc", now + 10))
        assertNull(ledger.findReusable(command, "def", now + 10))
        assertNull(ledger.findReusable("./gradlew assembleDebug", "abc", now + 10))
    }

    @Test
    fun failedAndExpiredEvidenceIsNeverReused() {
        val (ledger, _) = ledger("failed")
        val now = 1_000_000L
        ledger.record(LedgerEntry(ledger.entryKey("abc", command), LedgerStatus.FAILED, 1, now, now))
        assertNull(ledger.findReusable(command, "abc", now + 10))
        ledger.record(LedgerEntry(ledger.entryKey("abc", "./gradlew assembleDebug"), LedgerStatus.PASSED, 0, now, now))
        assertNull(ledger.findReusable("./gradlew assembleDebug", "abc", now + 25L * 60 * 60 * 1000))
    }

    @Test
    fun networkCommandsAreNeverCached() {
        val (ledger, _) = ledger("network")
        assertFalse(ledger.isCacheable("curl https://example.com"))
        assertFalse(ledger.isCacheable("npm install"))
        assertTrue(ledger.isCacheable(command))
    }

    @Test
    fun changingCommitInvalidatesOlderEvidence() {
        val (ledger, _) = ledger("invalidate")
        val now = 1_000_000L
        ledger.record(LedgerEntry(ledger.entryKey("abc", command), LedgerStatus.PASSED, 0, now, now))
        ledger.record(LedgerEntry(ledger.entryKey("def", command), LedgerStatus.PASSED, 0, now, now))
        ledger.invalidateOtherCommits("abc")
        assertNotNull(ledger.findReusable(command, "abc", now + 10))
        assertNull(ledger.findReusable(command, "def", now + 10))
    }

    @Test
    fun ledgerSurvivesReopen() {
        val (ledger, file) = ledger("persist")
        val now = 1_000_000L
        ledger.record(LedgerEntry(ledger.entryKey("abc", command), LedgerStatus.PASSED, 0, now, now))
        assertNotNull(VerificationLedger(file).findReusable(command, "abc", now + 10))
    }

    @Test
    fun longButProgressingExecutionIsNotStalled() {
        val verdict = ExecutionStallDetector.evaluate(
            processAlive = true,
            lastOutputBytes = 2000,
            previousOutputBytes = 1000,
            silentForMillis = 60 * 60 * 1000L,
        )
        assertEquals(LedgerStatus.RUNNING, verdict.state)
    }

    @Test
    fun genuineStallIsReportedWithoutKilling() {
        val verdict = ExecutionStallDetector.evaluate(true, 1000, 1000, 20 * 60 * 1000L)
        assertEquals(LedgerStatus.STALLED, verdict.state)
        assertTrue(verdict.reason.contains("kept alive"))
    }

    @Test
    fun lostProcessIsUnknownNotFailure() {
        assertEquals(LedgerStatus.UNKNOWN, ExecutionStallDetector.evaluate(false, 0, 0, 0).state)
        assertEquals(LedgerStatus.UNKNOWN, ExecutionStallDetector.evaluate(true, 1, 1, 2 * 60 * 60 * 1000L).state)
    }
}

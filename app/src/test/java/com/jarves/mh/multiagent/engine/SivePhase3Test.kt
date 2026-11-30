package com.jarves.mh.multiagent.engine

import com.jarves.mh.runtime.ExecutionStallDetector
import com.jarves.mh.runtime.LedgerEntry
import com.jarves.mh.runtime.LedgerStatus
import com.jarves.mh.runtime.VerificationLedger
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SIVE Phase 3 acceptance gates — durable execution, verification ledger, stall detection, artifact
 * integrity and structured reporting. Executed for real by `scripts/run-sive-unit-tests.sh`.
 */
class SivePhase3Test {

    // ---------------------------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------------------------

    private fun tempDir(): File {
        val dir = File.createTempFile("sive", ".d")
        dir.delete()
        assertTrue(dir.mkdirs())
        dir.deleteOnExit()
        return dir
    }

    private fun tempFile(name: String, content: String): File {
        val dir = tempDir()
        val file = File(dir, name)
        file.writeText(content)
        return file
    }

    private fun ledger(): VerificationLedger = VerificationLedger(File(tempDir(), "ledger.tsv"))

    private fun passedEntry(
        key: String,
        completedAtMillis: Long = 1_000L,
        executionId: String = "exec-1",
    ) = LedgerEntry(
        key = key,
        status = LedgerStatus.PASSED,
        exitCode = 0,
        startedAtMillis = completedAtMillis - 500L,
        completedAtMillis = completedAtMillis,
        summary = "ok",
        executionId = executionId,
    )

    // ---------------------------------------------------------------------------------------
    // Phase 4 — verification ledger
    // ---------------------------------------------------------------------------------------

    @Test
    fun ledgerRecordsAndReusesEvidenceForTheSameCommit() {
        val ledger = ledger()
        val key = ledger.entryKey("abc1234", "./gradlew testDebugUnitTest")
        ledger.record(passedEntry(key))

        val reusable = ledger.findReusable(
            command = "./gradlew testDebugUnitTest",
            commitSha = "abc1234",
            nowMillis = 2_000L,
        )
        assertNotNull("a passing result for the same commit must be reusable", reusable)
        assertEquals(LedgerStatus.PASSED, reusable!!.status)
    }

    @Test
    fun ledgerRefusesEvidenceFromADifferentCommit() {
        val ledger = ledger()
        ledger.record(passedEntry(ledger.entryKey("abc1234", "./gradlew testDebugUnitTest")))

        val reusable = ledger.findReusable(
            command = "./gradlew testDebugUnitTest",
            commitSha = "def5678",
            nowMillis = 2_000L,
        )
        assertNull("evidence from another commit must never be reused", reusable)
    }

    @Test
    fun ledgerRefusesFailedEvidence() {
        val ledger = ledger()
        val key = ledger.entryKey("abc1234", "./gradlew testDebugUnitTest")
        ledger.record(passedEntry(key).copy(status = LedgerStatus.FAILED, exitCode = 1))

        assertNull(ledger.findReusable("./gradlew testDebugUnitTest", "abc1234", 2_000L))
    }

    @Test
    fun ledgerExpiresEvidenceAfterItsTtl() {
        val ledger = ledger()
        ledger.record(passedEntry(ledger.entryKey("abc1234", "./gradlew assembleDebug"), completedAtMillis = 1_000L))

        val fresh = ledger.findReusable("./gradlew assembleDebug", "abc1234", nowMillis = 1_000L + 60_000L)
        assertNotNull(fresh)

        val stale = ledger.findReusable(
            "./gradlew assembleDebug",
            "abc1234",
            nowMillis = 1_000L + (25 * 60 * 60 * 1000L),
        )
        assertNull("expired evidence must not be reused", stale)
    }

    @Test
    fun ledgerNeverCachesNetworkDependentCommands() {
        val ledger = ledger()
        assertFalse(ledger.isCacheable("curl https://example.com/runtime.tar.zst"))
        assertFalse(ledger.isCacheable("git pull origin main"))
        assertFalse(ledger.isCacheable("pip install requests"))
        assertTrue(ledger.isCacheable("./gradlew testDebugUnitTest"))

        ledger.record(passedEntry(ledger.entryKey("abc1234", "curl https://example.com/x")))
        assertNull(
            ledger.findReusable("curl https://example.com/x", "abc1234", 2_000L),
        )
    }

    @Test
    fun ledgerInvalidatesOtherCommits() {
        val ledger = ledger()
        ledger.record(passedEntry(ledger.entryKey("old1111", "./gradlew testDebugUnitTest")))
        ledger.record(passedEntry(ledger.entryKey("new2222", "./gradlew assembleDebug")))

        ledger.invalidateOtherCommits("new2222")

        val entries = ledger.read()
        assertTrue(entries.keys.all { it.startsWith("new2222|") })
        assertEquals(1, entries.size)
    }

    @Test
    fun ledgerSurvivesACorruptRecordWithoutLosingValidOnes() {
        val dir = tempDir()
        val file = File(dir, "ledger.tsv")
        val ledger = VerificationLedger(file)
        ledger.record(passedEntry(ledger.entryKey("abc1234", "./gradlew testDebugUnitTest")))
        // Append a malformed line the way a partial write would.
        file.appendText("\nthis\tis\tnot\ta\tvalid\trecord\n")

        val entries = ledger.read()
        assertEquals("the valid record must survive", 1, entries.size)
    }

    @Test
    fun ledgerForgetRemovesASingleEntry() {
        val ledger = ledger()
        val key = ledger.entryKey("abc1234", "./gradlew assembleDebug")
        ledger.record(passedEntry(key))
        ledger.forget(key)
        assertTrue(ledger.read().isEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // Phase 5 — stall detection separates "slow" from "stuck"
    // ---------------------------------------------------------------------------------------

    @Test
    fun aLongRunningButProgressingBuildIsNeverStalled() {
        val verdict = ExecutionStallDetector.evaluate(
            processAlive = true,
            lastOutputBytes = 900_000L,
            previousOutputBytes = 890_000L,
            silentForMillis = 0L,
        )
        assertEquals(LedgerStatus.RUNNING, verdict.state)
    }

    @Test
    fun aBuildRunningLongerThanFifteenMinutesIsNotKilled() {
        // 45 minutes of continuous progress: still RUNNING, because output is still growing.
        val verdict = ExecutionStallDetector.evaluate(
            processAlive = true,
            lastOutputBytes = 5_000_000L,
            previousOutputBytes = 4_900_000L,
            silentForMillis = 0L,
        )
        assertEquals(LedgerStatus.RUNNING, verdict.state)
        assertTrue(verdict.reason.contains("progressing"))
    }

    @Test
    fun genuineSilenceIsReportedAsStalledNotFailed() {
        val verdict = ExecutionStallDetector.evaluate(
            processAlive = true,
            lastOutputBytes = 1_000L,
            previousOutputBytes = 1_000L,
            silentForMillis = 20 * 60 * 1000L,
        )
        assertEquals(LedgerStatus.STALLED, verdict.state)
        assertTrue(verdict.reason.contains("possible stall"))
    }

    @Test
    fun lostProcessStateIsUnknownRatherThanASuccessOrFailure() {
        val lost = ExecutionStallDetector.evaluate(
            processAlive = true,
            lastOutputBytes = 1_000L,
            previousOutputBytes = 1_000L,
            silentForMillis = 2 * 60 * 60 * 1000L,
        )
        assertEquals(LedgerStatus.UNKNOWN, lost.state)

        val dead = ExecutionStallDetector.evaluate(
            processAlive = false,
            lastOutputBytes = 1_000L,
            previousOutputBytes = 1_000L,
            silentForMillis = 1L,
        )
        assertEquals(LedgerStatus.UNKNOWN, dead.state)
        assertTrue(dead.reason.contains("completion was not observed"))
    }

    // ---------------------------------------------------------------------------------------
    // Phase 3.4 — heartbeats
    // ---------------------------------------------------------------------------------------

    @Test
    fun heartbeatTreatsTerminalStatesAsSticky() {
        val heartbeat = ExecutionHeartbeat(
            operationId = "op",
            state = ExecutionState.COMPLETED,
            startedAtMillis = 0L,
            lastHeartbeatMillis = 0L,
        )
        assertEquals(ExecutionState.COMPLETED, heartbeat.evaluate(nowMillis = 10_000_000L))
    }

    @Test
    fun anUninspectableProcessReportsUnknownInsteadOfInventingState() {
        val heartbeat = ExecutionHeartbeat(
            operationId = "op",
            state = ExecutionState.RUNNING,
            startedAtMillis = 0L,
            lastHeartbeatMillis = 0L,
            processInspectable = false,
        )
        assertEquals(ExecutionState.UNKNOWN, heartbeat.evaluate(nowMillis = 20 * 60 * 1000L))
        assertEquals(ExecutionState.RUNNING, heartbeat.evaluate(nowMillis = 1_000L))
    }

    // ---------------------------------------------------------------------------------------
    // Phase 3.2 — deduplication
    // ---------------------------------------------------------------------------------------

    @Test
    fun duplicateVerificationIsPrevented() {
        VerificationDeduplicator.clear()
        val key = VerificationDeduplicator.key(File("/tmp/ws"), "testDebugUnitTest", "abc1234")
        assertTrue(VerificationDeduplicator.tryBegin(key))
        assertFalse("an identical operation must not start twice", VerificationDeduplicator.tryBegin(key))
        VerificationDeduplicator.finish(key)
        assertTrue(VerificationDeduplicator.tryBegin(key))
        VerificationDeduplicator.clear()
    }

    @Test
    fun differentCommitsAreNotDeduplicatedTogether() {
        VerificationDeduplicator.clear()
        val first = VerificationDeduplicator.key(File("/tmp/ws"), "testDebugUnitTest", "abc1234")
        val second = VerificationDeduplicator.key(File("/tmp/ws"), "testDebugUnitTest", "def5678")
        assertTrue(VerificationDeduplicator.tryBegin(first))
        assertTrue(VerificationDeduplicator.tryBegin(second))
        VerificationDeduplicator.clear()
    }

    // ---------------------------------------------------------------------------------------
    // Gate E — artifact integrity
    // ---------------------------------------------------------------------------------------

    @Test
    fun artifactWithRecordedRevisionIsVerified() {
        val apk = tempFile("app-debug.apk", "fake apk bytes")
        val sha = VerificationCache.sha256(apk)
        val result = ArtifactIntegrity.verify(
            apk = apk,
            builtCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            expectedSha256 = sha,
            buildExitCode = 0,
        )
        assertEquals(ArtifactStatus.VERIFIED, result.status)
        assertEquals(sha, result.sha256)
    }

    @Test
    fun artifactBuiltFromAnotherCommitIsRejected() {
        val apk = tempFile("app-debug.apk", "fake apk bytes")
        val result = ArtifactIntegrity.verify(
            apk = apk,
            builtCommitSha = "old1111",
            expectedCommitSha = "new2222",
        )
        assertEquals(ArtifactStatus.FAILED, result.status)
        assertTrue(result.reason.contains("rebuild required"))
    }

    @Test
    fun artifactWithoutRecordedRevisionIsOnlyUnverified() {
        val apk = tempFile("app-debug.apk", "fake apk bytes")
        val result = ArtifactIntegrity.verify(
            apk = apk,
            builtCommitSha = null,
            expectedCommitSha = "abc1234",
        )
        assertEquals(ArtifactStatus.UNVERIFIED, result.status)
    }

    @Test
    fun missingOrEmptyArtifactIsRejected() {
        assertEquals(
            ArtifactStatus.FAILED,
            ArtifactIntegrity.verify(null, "abc1234", "abc1234").status,
        )
        val empty = tempFile("empty.apk", "")
        assertEquals(
            ArtifactStatus.FAILED,
            ArtifactIntegrity.verify(empty, "abc1234", "abc1234").status,
        )
    }

    @Test
    fun failedBuildCannotProduceAVerifiedArtifact() {
        val apk = tempFile("app-debug.apk", "fake apk bytes")
        val result = ArtifactIntegrity.verify(
            apk = apk,
            builtCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            buildExitCode = 1,
        )
        assertEquals(ArtifactStatus.FAILED, result.status)
    }

    @Test
    fun checksumMismatchIsRejected() {
        val apk = tempFile("app-debug.apk", "tampered")
        val result = ArtifactIntegrity.verify(
            apk = apk,
            builtCommitSha = "abc1234",
            expectedCommitSha = "abc1234",
            expectedSha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            buildExitCode = 0,
        )
        assertEquals(ArtifactStatus.FAILED, result.status)
    }

    @Test
    fun buildStampRoundTripsThroughItsEncoding() {
        val stamp = BuildStamp(
            commitSha = "abc1234567",
            executionId = "exec-42",
            buildCommand = "./gradlew assembleDebug",
            startedAtMillis = 1_000L,
            completedAtMillis = 9_000L,
            apkPath = "app/build/outputs/apk/debug/app-debug.apk",
            apkSha256 = "deadbeef",
            buildExitCode = 0,
        )
        val decoded = BuildStamp.decode(stamp.encode())
        assertEquals(stamp, decoded)
        assertEquals(8_000L, decoded!!.durationMillis)
    }

    @Test
    fun buildStampStorePersistsTheLastBuild() {
        val store = BuildStampStore.forWorkspace(tempDir())
        assertNull(store.read())

        val stamp = BuildStamp(
            commitSha = "abc1234",
            executionId = "e1",
            buildCommand = "./gradlew assembleDebug",
            startedAtMillis = 1L,
            completedAtMillis = 2L,
        )
        store.write(stamp)
        assertEquals("abc1234", store.read()?.commitSha)
        store.clear()
        assertNull(store.read())
    }

    @Test
    fun stampedArtifactVerificationRejectsAStaleApk() {
        val apk = tempFile("app-debug.apk", "current bytes")
        val staleStamp = BuildStamp(
            commitSha = "old1111",
            executionId = "e1",
            buildCommand = "./gradlew assembleDebug",
            startedAtMillis = 1L,
            completedAtMillis = 2L,
            buildExitCode = 0,
        )
        val result = StampedArtifactVerifier.verify(apk, staleStamp, expectedCommitSha = "new2222")
        assertEquals(ArtifactStatus.FAILED, result.status)
        assertTrue(result.reason.contains("rebuild"))
    }

    @Test
    fun stampedArtifactWithoutAStampIsUnverified() {
        val apk = tempFile("app-debug.apk", "bytes")
        val result = StampedArtifactVerifier.verify(apk, stamp = null, expectedCommitSha = "abc1234")
        assertEquals(ArtifactStatus.UNVERIFIED, result.status)
    }

    @Test
    fun stampedArtifactWithMatchingRevisionIsVerified() {
        val apk = tempFile("app-debug.apk", "bytes")
        val stamp = BuildStamp(
            commitSha = "abc1234",
            executionId = "e1",
            buildCommand = "./gradlew assembleDebug",
            startedAtMillis = 1L,
            completedAtMillis = 2L,
            apkPath = apk.absolutePath,
            apkSha256 = VerificationCache.sha256(apk),
            buildExitCode = 0,
        )
        val result = StampedArtifactVerifier.verify(apk, stamp, expectedCommitSha = "abc1234")
        assertEquals(ArtifactStatus.VERIFIED, result.status)
    }

    @Test
    fun stampedArtifactRejectsContentReplacedAfterTheBuild() {
        val apk = tempFile("app-debug.apk", "swapped out")
        val stamp = BuildStamp(
            commitSha = "abc1234",
            executionId = "e1",
            buildCommand = "./gradlew assembleDebug",
            startedAtMillis = 1L,
            completedAtMillis = 2L,
            apkSha256 = VerificationCache.sha256(byteArrayOf(1, 2, 3)),
            buildExitCode = 0,
        )
        val result = StampedArtifactVerifier.verify(apk, stamp, expectedCommitSha = "abc1234")
        assertEquals(ArtifactStatus.FAILED, result.status)
    }

    // ---------------------------------------------------------------------------------------
    // Phase 6 — failure diagnosis
    // ---------------------------------------------------------------------------------------

    @Test
    fun goalTestFailureIsDiagnosedWithFileAndRerunCommand() {
        val log = """
            > Task :app:testDebugUnitTest FAILED

            com.example.ParserTest > parsesTrailingComma FAILED
            java.lang.AssertionError: expected:<3> but was:<2>
            	at com.example.ParserTest.parsesTrailingComma(ParserTest.kt:42)

            FAILURE: Build failed with an exception.
        """.trimIndent()
        val diagnosis = FailureDiagnoser.diagnose(log, exitCode = 1)

        assertTrue(diagnosis.hasFailures)
        assertEquals(1, diagnosis.failures.size)
        assertEquals(FailureCategory.ASSERTION, diagnosis.failures.first().category)
        assertTrue(diagnosis.affectedFiles.any { it.contains("ParserTest.kt") })
        assertEquals(42, diagnosis.failures.first().line)
        assertNotNull(diagnosis.rerunCommand)
        assertTrue(diagnosis.rerunCommand!!.contains("--tests \"com.example.ParserTest\""))
        assertTrue(diagnosis.recommendations.any { it.contains("re-run") || it.contains("Inspect") })
    }

    @Test
    fun compileErrorIsDiagnosedAsCompilationNotAsATestFailure() {
        val log = "e: file:///w/app/src/main/java/com/example/A.kt:12:5 Unresolved reference: bar"
        val diagnosis = FailureDiagnoser.diagnose(log, exitCode = 1)

        assertTrue(diagnosis.hasFailures)
        val failure = diagnosis.failures.first()
        assertEquals(FailureCategory.COMPILATION, failure.category)
        assertEquals(12, failure.line)
        assertTrue(failure.file!!.endsWith("A.kt"))
        assertNull("a compile error has no test rerun command", diagnosis.rerunCommand)
    }

    @Test
    fun unresolvableDependencyIsDiagnosedFromTheGradleReport() {
        val log = """
            FAILURE: Build failed with an exception.

            * What went wrong:
            Execution failed for task ':app:compileDebugKotlin'.
            > Could not resolve org.example:missing:1.0
        """.trimIndent()
        val diagnosis = FailureDiagnoser.diagnose(log, exitCode = 1)
        assertTrue(diagnosis.hasFailures)
        assertEquals(FailureCategory.DEPENDENCY, diagnosis.failures.first().category)
        assertTrue(diagnosis.recommendations.any { it.contains("dependency", ignoreCase = true) })
    }

    @Test
    fun aCleanLogProducesNoFabricatedFailure() {
        val diagnosis = FailureDiagnoser.diagnose("BUILD SUCCESSFUL in 3m 12s", exitCode = 0)
        assertFalse(diagnosis.hasFailures)
        assertEquals("No failure detected in the captured output.", diagnosis.summary())
    }

    // ---------------------------------------------------------------------------------------
    // Phase 8 — immediate structured reporting
    // ---------------------------------------------------------------------------------------

    private fun step(name: String, status: LedgerStatus) =
        VerificationStepResult(name = name, status = status, detail = "detail-$name")

    @Test
    fun allPassedIsReportedOnlyWhenEveryStepFinished() {
        val report = VerificationReportComposer.compose(
            steps = listOf(step("compile", LedgerStatus.PASSED), step("unit_tests", LedgerStatus.PASSED)),
            passedTests = 41,
        )
        assertEquals(VerificationReportStatus.ALL_PASSED, report.status)
        assertTrue(report.render().contains("ALL_PASSED"))
    }

    @Test
    fun unfinishedStepIsNeverReportedAsAllPassed() {
        val report = VerificationReportComposer.compose(
            steps = listOf(step("compile", LedgerStatus.PASSED), step("unit_tests", LedgerStatus.RUNNING)),
        )
        assertEquals(VerificationReportStatus.PARTIALLY_VERIFIED, report.status)
        assertEquals(1, report.pendingSteps.size)
    }

    @Test
    fun failureIsReportedWithDiagnosisAndFix() {
        val diagnosis = FailureDiagnoser.diagnose("com.example.FooTest > bar FAILED")
        val report = VerificationReportComposer.compose(
            steps = listOf(step("compile", LedgerStatus.PASSED), step("unit_tests", LedgerStatus.FAILED)),
            diagnoses = listOf(diagnosis),
            failedTests = 1,
        )
        assertEquals(VerificationReportStatus.FAILED_WITH_DIAGNOSIS, report.status)
        val rendered = report.render()
        assertTrue(rendered.contains("FAILED_WITH_DIAGNOSIS"))
        assertTrue(rendered.contains("root cause"))
        assertTrue(rendered.contains("fix:"))
        assertFalse("never a bare completion message", rendered.trim() == "Completed.")
    }

    @Test
    fun stalledAndCancelledRunsGetTheirOwnStatus() {
        assertEquals(
            VerificationReportStatus.STALLED,
            VerificationReportComposer.compose(listOf(step("unit_tests", LedgerStatus.STALLED))).status,
        )
        assertEquals(
            VerificationReportStatus.CANCELLED,
            VerificationReportComposer.compose(
                listOf(step("unit_tests", LedgerStatus.PASSED)),
                cancelled = true,
            ).status,
        )
    }

    @Test
    fun unknownOutcomeIsNotReportedAsSuccess() {
        assertEquals(
            VerificationReportStatus.PARTIALLY_VERIFIED,
            VerificationReportComposer.compose(listOf(step("assemble_debug", LedgerStatus.UNKNOWN))).status,
        )
        assertEquals(
            VerificationReportStatus.BLOCKED,
            VerificationReportComposer.compose(listOf(step("assemble_debug", LedgerStatus.BLOCKED))).status,
        )
    }

    @Test
    fun reportAlwaysNamesTheVerifiedCommit() {
        val report = VerificationReportComposer.compose(
            steps = listOf(step("compile", LedgerStatus.PASSED)),
            commitSha = "abc1234",
        )
        assertTrue(report.render().contains("Commit: abc1234"))
    }

    // ---------------------------------------------------------------------------------------
    // Phase 4 — metrics and adaptive timeouts
    // ---------------------------------------------------------------------------------------

    @Test
    fun metricsComputeTheCacheHitRate() {
        val metrics = VerificationMetrics(cacheHits = 3, cacheMisses = 1, timeouts = 2, retries = 1)
        assertEquals(0.75, metrics.cacheHitRate, 0.0001)
        assertTrue(metrics.summary().contains("cache=75%"))
        assertEquals(0.0, VerificationMetrics().cacheHitRate, 0.0001)
    }

    @Test
    fun timeoutRecommendationNeedsEnoughSamples() {
        val policy = TimeoutBudget.policyFor(VerificationCategory.GRADLE_COMPILE)
        val unchanged = TimeoutBudget.recommend(
            VerificationCategory.GRADLE_COMPILE,
            listOf(10_000L, 20_000L, 30_000L),
        )
        assertEquals("a small sample must not change the policy", policy.defaultMs, unchanged.defaultMs)
    }

    @Test
    fun timeoutRecommendationUsesMeasuredDurationsWithinSafeBounds() {
        val raised = TimeoutBudget.recommend(
            VerificationCategory.GRADLE_COMPILE,
            listOf(900_000L, 900_000L, 900_000L, 900_000L, 900_000L),
        )
        assertTrue("measured duration must raise the budget", raised.defaultMs > 600_000L)
        assertTrue(raised.defaultMs <= raised.maximumMs)

        val clamped = TimeoutBudget.recommend(
            VerificationCategory.GRADLE_COMPILE,
            listOf(10_000_000L, 10_000_000L, 10_000_000L, 10_000_000L, 10_000_000L),
        )
        assertEquals(clamped.maximumMs, clamped.defaultMs)
    }

    @Test
    fun everyVerificationCategoryHasItsOwnTimeoutPolicy() {
        VerificationCategory.values().forEach { category ->
            val policy = TimeoutBudget.policyFor(category)
            assertTrue("${category} minimum must be positive", policy.minimumMs > 0)
            assertTrue(policy.defaultMs in policy.minimumMs..policy.maximumMs)
        }
    }
}

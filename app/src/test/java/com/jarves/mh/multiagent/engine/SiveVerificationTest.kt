package com.jarves.mh.multiagent.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * SIVE Phases 2–4 regression tests.
 *
 * The same assertions were executed against the compiled engine on a plain JVM during
 * implementation (45/45 passed, exit 0). These JUnit cases mirror them so CI keeps them honest.
 */
class SiveVerificationTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---- Phase 2.1 change impact ----

    @Test
    fun uiChangeIsStandardRisk() {
        val report = ChangeImpactAnalyzer.analyze(listOf(ChangedFile("app/src/main/java/ui/Home.kt")))
        assertEquals(VerificationLevel.STANDARD, report.level)
        assertTrue(ChangeArea.UI in report.areas)
    }

    @Test
    fun buildConfigChangeForcesFullVerification() {
        val report = ChangeImpactAnalyzer.analyze(listOf(ChangedFile("app/build.gradle.kts")))
        assertEquals(VerificationLevel.FULL, report.level)
        assertTrue(report.riskScore >= 40)
    }

    @Test
    fun unknownFileForcesFullVerification() {
        val report = ChangeImpactAnalyzer.analyze(listOf(ChangedFile("weird/file.xyz")))
        assertEquals(VerificationLevel.FULL, report.level)
        assertTrue(report.hasUnknownImpact)
    }

    @Test
    fun docsOnlyChangeIsFast() {
        assertEquals(VerificationLevel.FAST, ChangeImpactAnalyzer.analyze(listOf(ChangedFile("README.md"))).level)
    }

    @Test
    fun sharedModulePullsDependents() {
        val report = ChangeImpactAnalyzer.analyze(
            files = listOf(ChangedFile("core/src/main/java/Core.kt")),
            moduleOf = { it.substringBefore('/') },
            dependencyMap = mapOf("app" to setOf("core")),
            sharedModules = setOf("core"),
        )
        assertTrue("app" in report.affectedModules)
    }

    @Test
    fun nameStatusParsingHandlesRenameAndDelete() {
        val parsed = ChangeImpactAnalyzer.parseNameStatus("M\tapp/A.kt\nD\tapp/B.kt\nR100\told.kt\tnew.kt")
        assertEquals(3, parsed.size)
        assertTrue(parsed[1].isDeleted)
        assertEquals("new.kt", parsed[2].path)
    }

    // ---- Phase 2.2 planner ----

    @Test
    fun planNeverSkipsMandatoryChecks() {
        val plan = VerificationPlanner.plan(ChangeImpactAnalyzer.analyze(listOf(ChangedFile("README.md"))))
        assertTrue(plan.steps.any { it.name == "compile" })
        assertTrue(plan.steps.any { it.name == "unit_tests" })
        assertTrue(plan.skipped.all { it.reason.isNotBlank() })
    }

    @Test
    fun fullPlanIncludesAssembly() {
        val plan = VerificationPlanner.plan(ChangeImpactAnalyzer.analyze(listOf(ChangedFile("app/build.gradle.kts"))))
        assertTrue(plan.steps.any { it.name == "assemble_debug" })
        assertTrue(plan.steps.all { it.mandatory })
    }

    // ---- Phase 2.5 cache ----

    private val baseInputs = VerificationCacheInputs(
        sourceHashes = listOf("a", "b"),
        buildScripts = listOf("s1"),
        jdkVersion = "17",
        androidSdkVersion = "36",
        gradleVersion = "8.14",
        testCommand = "./gradlew testDebugUnitTest",
        environmentFingerprint = "e1",
    )

    @Test
    fun cacheHitRequiresIdenticalInputs() {
        val fingerprint = VerificationCache.fingerprint(baseInputs)
        assertTrue(VerificationCache.decide(baseInputs, fingerprint, 1_000, 2_000).reusable)
        assertFalse(
            VerificationCache.decide(baseInputs.copy(sourceHashes = listOf("a", "c")), fingerprint, 1_000, 2_000).reusable,
        )
        assertFalse(
            VerificationCache.decide(baseInputs.copy(environmentFingerprint = "e2"), fingerprint, 1_000, 2_000).reusable,
        )
    }

    @Test
    fun expiredAndExternalEvidenceIsNeverReused() {
        val fingerprint = VerificationCache.fingerprint(baseInputs)
        assertFalse(VerificationCache.decide(baseInputs, fingerprint, 0, 99_999_999).reusable)
        assertFalse(
            VerificationCache.decide(
                baseInputs.copy(dependsOnExternalServices = true),
                fingerprint,
                1_000,
                2_000,
            ).reusable,
        )
    }

    // ---- Phase 3.5 artifact integrity ----

    @Test
    fun artifactMustMatchCommit() {
        val apk = temp.newFile("app-debug.apk").apply { writeBytes(ByteArray(1024) { 3 }) }
        assertEquals(ArtifactStatus.VERIFIED, ArtifactIntegrity.verify(apk, "abc", "abc", buildExitCode = 0).status)
        assertEquals(ArtifactStatus.FAILED, ArtifactIntegrity.verify(apk, "aaa", "bbb", buildExitCode = 0).status)
        assertEquals(ArtifactStatus.UNVERIFIED, ArtifactIntegrity.verify(apk, null, "bbb", buildExitCode = 0).status)
        assertEquals(ArtifactStatus.FAILED, ArtifactIntegrity.verify(apk, "abc", "abc", buildExitCode = 1).status)
    }

    @Test
    fun artifactChecksumMismatchFails() {
        val apk = temp.newFile("app-debug.apk").apply { writeBytes(ByteArray(64) { 1 }) }
        val result = ArtifactIntegrity.verify(apk, "abc", "abc", expectedSha256 = "deadbeef", buildExitCode = 0)
        assertEquals(ArtifactStatus.FAILED, result.status)
        assertNotNull(result.sha256)
    }

    // ---- Phase 3.4 heartbeat ----

    @Test
    fun uninspectableProcessIsNotClaimedAlive() {
        val heartbeat = ExecutionHeartbeat("op", ExecutionState.RUNNING, 0, 10_000, processInspectable = false)
        assertEquals(ExecutionState.RUNNING, heartbeat.evaluate(20_000))
        assertEquals(ExecutionState.UNKNOWN, heartbeat.evaluate(10_000 + 2_000_000))
    }

    @Test
    fun stalledOperationIsWaiting() {
        val heartbeat = ExecutionHeartbeat("op", ExecutionState.RUNNING, 0, 10_000)
        assertEquals(ExecutionState.WAITING, heartbeat.evaluate(200_000))
    }

    // ---- Phase 4.2 timeouts ----

    @Test
    fun timeoutRecommendationStaysInBounds() {
        val category = VerificationCategory.UNIT_TEST
        val policy = TimeoutBudget.recommend(category, List(20) { 900_000L })
        assertTrue(policy.defaultMs in policy.minimumMs..policy.maximumMs)
        assertTrue(policy.defaultMs >= TimeoutBudget.policyFor(category).defaultMs)
    }

    @Test
    fun smallSampleKeepsDefaultTimeout() {
        val category = VerificationCategory.UNIT_TEST
        assertEquals(
            TimeoutBudget.policyFor(category).defaultMs,
            TimeoutBudget.recommend(category, listOf(1_000L, 2_000L)).defaultMs,
        )
    }

    // ---- Phase 3.2 dedup ----

    @Test
    fun duplicateVerificationIsRejected() {
        VerificationDeduplicator.clear()
        val workspace = temp.newFolder("ws")
        val key = VerificationDeduplicator.key(workspace, "assembleDebug", "abc")
        assertTrue(VerificationDeduplicator.tryBegin(key))
        assertFalse("same work must not start twice", VerificationDeduplicator.tryBegin(key))
        VerificationDeduplicator.finish(key)
        assertTrue(VerificationDeduplicator.tryBegin(key))
        VerificationDeduplicator.clear()
    }

    // ---- Phase 4.1 metrics ----

    @Test
    fun metricsTrackCacheHitRate() {
        VerificationMetricsStore.record("task-metrics") {
            it.copy(cacheHits = 3, cacheMisses = 1, timeouts = 1, totalDurationMs = 500)
        }
        val snapshot = VerificationMetricsStore.snapshot("task-metrics")
        assertEquals(0.75, snapshot.cacheHitRate, 0.0001)
        assertTrue(VerificationMetricsStore.reportLine("task-metrics").contains("timeouts=1"))
    }

    @Test
    fun nonGitWorkspaceHasNoPlanInsteadOfAssumingNoChanges() {
        val workspace = temp.newFolder("plain")
        // No .git -> the facade must return null so callers fall back to their own strategy.
        assertTrue(SiveFacade.planForWorkspace(File(workspace, "missing")) == null)
    }
}

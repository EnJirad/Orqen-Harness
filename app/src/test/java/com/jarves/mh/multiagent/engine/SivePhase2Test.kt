package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SIVE Phase 2 acceptance gates — change impact, adaptive planning, test selection and the safe
 * verification cache. Executed for real by `scripts/run-sive-unit-tests.sh`.
 */
class SivePhase2Test {

    // ---------------------------------------------------------------------------------------
    // 2.1 — smart change impact analyzer
    // ---------------------------------------------------------------------------------------

    @Test
    fun singleBusinessLogicFileSelectsStandardVerification() {
        val report = ChangeImpactAnalyzer.analyze(
            listOf(ChangedFile("app/src/main/java/com/example/Parser.kt")),
        )
        assertTrue(ChangeArea.BUSINESS_LOGIC in report.areas)
        assertEquals(VerificationLevel.STANDARD, report.level)
        assertTrue(report.requiredChecks.contains("unit_tests"))
        assertTrue(report.rationale.any { it.contains("Parser.kt") })
    }

    @Test
    fun buildConfigurationChangeForcesFullVerification() {
        val report = ChangeImpactAnalyzer.analyze(
            listOf(ChangedFile("app/build.gradle.kts")),
        )
        assertTrue(ChangeArea.BUILD_CONFIG in report.areas)
        assertEquals(VerificationLevel.FULL, report.level)
        assertTrue(report.requiredChecks.contains("assemble_debug"))
    }

    @Test
    fun multiModuleChangeCollectsEveryAffectedModule() {
        val report = ChangeImpactAnalyzer.analyze(
            listOf(
                ChangedFile("core/src/main/java/com/example/core/Engine.kt"),
                ChangedFile("app/src/main/java/com/example/ui/Home.kt"),
            ),
        )
        assertTrue("core must be affected", report.affectedModules.contains("core"))
        assertTrue("app must be affected", report.affectedModules.contains("app"))
    }

    @Test
    fun sharedModuleChangePullsInEveryDependentModule() {
        val report = ChangeImpactAnalyzer.analyze(
            files = listOf(ChangedFile("core/src/main/java/com/example/core/Engine.kt")),
            dependencyMap = mapOf("app" to setOf("core"), "feature" to setOf("core")),
            sharedModules = setOf("core"),
        )
        assertTrue(report.affectedModules.contains("app"))
        assertTrue(report.affectedModules.contains("feature"))
        assertTrue(report.rationale.any { it.contains("shared module") })
    }

    @Test
    fun unknownFileTypeWidensVerificationInsteadOfAssumingHarmless() {
        val report = ChangeImpactAnalyzer.analyze(listOf(ChangedFile("assets/data.bin")))
        assertTrue(report.hasUnknownImpact)
        assertEquals(VerificationLevel.FULL, report.level)
        assertTrue(report.rationale.any { it.contains("impact unknown") })
    }

    @Test
    fun deletedFileRaisesTheRiskScore() {
        val modified = ChangeImpactAnalyzer.analyze(
            listOf(ChangedFile("app/src/main/java/com/example/A.kt", 'M')),
        )
        val deleted = ChangeImpactAnalyzer.analyze(
            listOf(ChangedFile("app/src/main/java/com/example/A.kt", 'D')),
        )
        assertTrue("deleting code must not lower risk", deleted.riskScore > modified.riskScore)
    }

    @Test
    fun renamedFileIsParsedFromGitNameStatus() {
        val parsed = ChangeImpactAnalyzer.parseNameStatus(
            """
            M	app/src/main/java/com/example/A.kt
            R100	app/src/main/java/com/example/Old.kt	app/src/main/java/com/example/New.kt
            D	app/src/main/java/com/example/Gone.kt
            """.trimIndent(),
        )
        assertEquals(3, parsed.size)
        assertEquals('M', parsed[0].status)
        assertEquals("app/src/main/java/com/example/New.kt", parsed[1].path)
        assertTrue(parsed[1].isRenamed)
        assertTrue(parsed[2].isDeleted)
    }

    // ---------------------------------------------------------------------------------------
    // 2.2 / 2.3 — adaptive planner and test selection
    // ---------------------------------------------------------------------------------------

    @Test
    fun mandatoryChecksAreNeverSkippedEvenForFastPlans() {
        val impact = ChangeImpactAnalyzer.analyze(
            listOf(ChangedFile("README.md")),
        )
        assertEquals(VerificationLevel.FAST, impact.level)
        val plan = VerificationPlanner.plan(impact)
        assertTrue(
            "compile and unit_tests are mandatory regardless of level",
            plan.steps.map { it.name }.containsAll(listOf("compile", "unit_tests")),
        )
    }

    @Test
    fun everyPlanStepCarriesAnExplicitReason() {
        val plan = VerificationPlanner.plan(
            ChangeImpactAnalyzer.analyze(listOf(ChangedFile("app/build.gradle.kts"))),
        )
        assertTrue(plan.steps.isNotEmpty())
        plan.steps.forEach { step ->
            assertTrue("step ${step.name} needs a reason", step.reason.isNotBlank())
        }
        plan.skipped.forEach { step ->
            assertTrue("skipped ${step.name} needs a reason", step.reason.isNotBlank())
        }
    }

    @Test
    fun planExposesRealCommandsForEachSelectedStep() {
        val plan = VerificationPlanner.plan(
            ChangeImpactAnalyzer.analyze(listOf(ChangedFile("app/build.gradle.kts"))),
        )
        plan.steps.forEach { step ->
            val command = plan.commandFor(step.name)
            assertNotNull("no command for ${step.name}", command)
            assertTrue("command for ${step.name} must invoke gradlew", command!!.contains("./gradlew"))
        }
    }

    @Test
    fun anEmptyDiffNeverProducesAnEmptyPlan() {
        val impact = ChangeImpactAnalyzer.analyze(emptyList())
        val plan = VerificationPlanner.plan(impact)
        assertTrue(
            "an empty selection must never be treated as a successful verification",
            plan.steps.isNotEmpty(),
        )
    }

    @Test
    fun unknownImpactSkipsNothingForConvenience() {
        val plan = VerificationPlanner.plan(
            ChangeImpactAnalyzer.analyze(listOf(ChangedFile("assets/data.bin"))),
        )
        assertTrue(plan.steps.all { it.mandatory })
        assertTrue(plan.rationale.any { it.contains("Unknown impact") })
    }

    // ---------------------------------------------------------------------------------------
    // 2.5 — safe verification cache
    // ---------------------------------------------------------------------------------------

    private fun inputs(
        source: String = "hash-a",
        dependency: String = "dep-a",
        environment: String = "env-a",
        external: Boolean = false,
    ) = VerificationCacheInputs(
        sourceHashes = listOf(source),
        dependencyHashes = listOf(dependency),
        buildScripts = listOf("build-a"),
        jdkVersion = "17",
        androidSdkVersion = "36",
        gradleVersion = "8.14.3",
        pluginVersions = listOf("agp-8.11.0"),
        testCommand = "./gradlew testDebugUnitTest",
        environmentFingerprint = environment,
        dependsOnExternalServices = external,
    )

    @Test
    fun identicalInputsProduceIdenticalFingerprint() {
        assertEquals(
            VerificationCache.fingerprint(inputs()),
            VerificationCache.fingerprint(inputs()),
        )
        assertNotEquals(
            VerificationCache.fingerprint(inputs()),
            VerificationCache.fingerprint(inputs(source = "hash-b")),
        )
    }

    @Test
    fun validCacheHitIsReused() {
        val now = 1_000_000L
        val decision = VerificationCache.decide(
            inputs = inputs(),
            cachedFingerprint = VerificationCache.fingerprint(inputs()),
            cachedAtMillis = now - 1_000,
            nowMillis = now,
        )
        assertTrue(decision.reusable)
    }

    @Test
    fun sourceModificationInvalidatesCache() {
        val now = 1_000_000L
        val decision = VerificationCache.decide(
            inputs = inputs(source = "hash-b"),
            cachedFingerprint = VerificationCache.fingerprint(inputs(source = "hash-a")),
            cachedAtMillis = now - 1_000,
            nowMillis = now,
        )
        assertFalse(decision.reusable)
        assertTrue(decision.reason.contains("changed", ignoreCase = true))
    }

    @Test
    fun dependencyChangeInvalidatesCache() {
        val now = 1_000_000L
        val decision = VerificationCache.decide(
            inputs = inputs(dependency = "dep-b"),
            cachedFingerprint = VerificationCache.fingerprint(inputs(dependency = "dep-a")),
            cachedAtMillis = now - 1_000,
            nowMillis = now,
        )
        assertFalse(decision.reusable)
    }

    @Test
    fun environmentChangeInvalidatesCache() {
        val now = 1_000_000L
        val decision = VerificationCache.decide(
            inputs = inputs(environment = "env-b"),
            cachedFingerprint = VerificationCache.fingerprint(inputs(environment = "env-a")),
            cachedAtMillis = now - 1_000,
            nowMillis = now,
        )
        assertFalse(decision.reusable)
    }

    @Test
    fun expiredEvidenceIsNotReused() {
        val now = 10_000_000L
        val decision = VerificationCache.decide(
            inputs = inputs(),
            cachedFingerprint = VerificationCache.fingerprint(inputs()),
            cachedAtMillis = now - (7 * 60 * 60 * 1000L),
            nowMillis = now,
        )
        assertFalse(decision.reusable)
        assertTrue(decision.reason.contains("expired", ignoreCase = true))
    }

    @Test
    fun externalServiceDependenciesAreNeverCached() {
        val now = 1_000_000L
        val decision = VerificationCache.decide(
            inputs = inputs(external = true),
            cachedFingerprint = VerificationCache.fingerprint(inputs(external = true)),
            cachedAtMillis = now - 1_000,
            nowMillis = now,
        )
        assertFalse(decision.reusable)
        assertTrue(decision.reason.contains("external service", ignoreCase = true))
    }

    @Test
    fun corruptedCacheRecordIsNotReused() {
        val decision = VerificationCache.decide(
            inputs = inputs(),
            cachedFingerprint = "not-a-real-fingerprint",
            cachedAtMillis = 1L,
            nowMillis = 2_000L,
        )
        assertFalse(decision.reusable)
    }

    @Test
    fun missingCacheEntryIsNotReused() {
        val decision = VerificationCache.decide(
            inputs = inputs(),
            cachedFingerprint = null,
            cachedAtMillis = null,
            nowMillis = 1_000L,
        )
        assertFalse(decision.reusable)
    }

    @Test
    fun aCacheHitIsReportedAsCachedNotAsNewlyExecuted() {
        val report = VerificationReportComposer.compose(
            steps = listOf(
                VerificationStepResult(
                    name = "unit_tests",
                    status = com.jarves.mh.runtime.LedgerStatus.PASSED,
                    detail = "42 tests passed",
                    cached = true,
                ),
            ),
        )
        assertTrue(report.render().contains("cached evidence reused"))
    }
}

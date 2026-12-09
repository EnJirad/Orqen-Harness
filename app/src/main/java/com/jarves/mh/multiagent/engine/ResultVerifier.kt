package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import com.jarves.mh.runtime.BuildVerificationEvidence
import com.jarves.mh.runtime.TestExecutionEvidence
import com.jarves.mh.runtime.TestExecutionOutcome
import com.jarves.mh.runtime.WorkspaceToolExecutor
import java.io.File

enum class VerificationMode {
    AUTOMATED_VERIFICATION,
    COMMAND_VERIFICATION,
    FILE_VERIFICATION,
    TEST_VERIFICATION,
    BUILD_VERIFICATION,
    MANUAL_APPROVAL,
}

data class VerificationSpec(
    val mode: VerificationMode = VerificationMode.AUTOMATED_VERIFICATION,
    val expectedFiles: List<String> = emptyList(),
    val commandExitCode: Int? = null,
    val testsPassed: Boolean? = null,
    val testEvidence: List<TestExecutionEvidence> = emptyList(),
    val buildEvidence: List<BuildVerificationEvidence> = emptyList(),
    val expectedApkVariant: String? = null,
    val manualApproved: Boolean = false,
    val requireNonEmptySummary: Boolean = true,
)

data class VerificationOutcome(
    val passed: Boolean,
    val mode: VerificationMode,
    val details: String,
    val verifiedFiles: List<String> = emptyList(),
)

/**
 * Enforces real deliverable verification before any step or task may transition to COMPLETED.
 * Never treats an HTTP 200 / empty model reply as sufficient proof of completion.
 */
object ResultVerifier {
    fun verify(
        workspaceDir: File,
        outputSummary: String,
        spec: VerificationSpec,
    ): VerificationOutcome {
        if (spec.requireNonEmptySummary && outputSummary.isBlank()) {
            return VerificationOutcome(
                passed = false,
                mode = spec.mode,
                details = "Verification failed: empty execution summary.",
            )
        }

        return when (spec.mode) {
            VerificationMode.FILE_VERIFICATION -> {
                val missing = mutableListOf<String>()
                val unsafe = mutableListOf<String>()
                val verified = mutableListOf<String>()
                for (rel in spec.expectedFiles) {
                    if (!WorkspacePathValidator.isPathInsideRoot(workspaceDir, rel)) {
                        unsafe.add(rel)
                        continue
                    }
                    val f = File(workspaceDir, rel)
                    if (!f.isFile || f.length() == 0L) {
                        missing.add(rel)
                    } else {
                        verified.add(rel)
                    }
                }
                when {
                    unsafe.isNotEmpty() -> VerificationOutcome(false, spec.mode, "Unsafe paths rejected: ${unsafe.joinToString()}")
                    missing.isNotEmpty() -> VerificationOutcome(false, spec.mode, "Expected files missing or empty: ${missing.joinToString()}")
                    else -> VerificationOutcome(true, spec.mode, "Verified ${verified.size} file(s) on disk.", verified)
                }
            }
            VerificationMode.COMMAND_VERIFICATION -> {
                val code = spec.commandExitCode
                if (code == 0) {
                    VerificationOutcome(true, spec.mode, "Command exited with code 0.")
                } else {
                    VerificationOutcome(false, spec.mode, "Command verification failed (exitCode=$code).")
                }
            }
            VerificationMode.TEST_VERIFICATION -> {
                if (spec.testEvidence.isNotEmpty()) {
                    val lastTest = spec.testEvidence.last()
                    val passed = !lastTest.timedOut && lastTest.outcome == TestExecutionOutcome.TESTS_PASSED && lastTest.exitCode == 0
                    if (passed) {
                        VerificationOutcome(true, spec.mode, "Verified real test execution passed (exit 0): ${lastTest.command}")
                    } else {
                        VerificationOutcome(false, spec.mode, "Real test execution failed (${lastTest.outcome}, exit=${lastTest.exitCode}): ${lastTest.summary}")
                    }
                } else {
                    VerificationOutcome(
                        false,
                        spec.mode,
                        "Test verification rejected: no real TestExecutionEvidence (exitCode=0) was recorded. Prose 'TESTS_PASSED' is never accepted as proof.",
                    )
                }
            }
            VerificationMode.BUILD_VERIFICATION -> {
                val variant = spec.expectedApkVariant ?: "debug"
                val lastBuild = spec.buildEvidence.lastOrNull()
                if (lastBuild != null && lastBuild.exitCode != 0) {
                    VerificationOutcome(false, spec.mode, "Build command failed (exit=${lastBuild.exitCode}): ${lastBuild.errorSummary.orEmpty()}")
                } else {
                    val apk = WorkspaceToolExecutor.locateVerifiedApk(workspaceDir, variant)
                    if (apk != null && apk.isFile && apk.length() > 0L) {
                        val rel = apk.relativeTo(workspaceDir).path
                        // SIVE Gate E: tie the artifact to the revision that produced it. The stamp is
                        // written during the build, so it describes the revision the APK came from —
                        // not whatever happens to be checked out when verification runs.
                        val stamp = runCatching { BuildStampStore.forWorkspace(workspaceDir).read() }.getOrNull()
                        val expected = currentCommitSha(workspaceDir)
                        val integrity = StampedArtifactVerifier.verify(apk, stamp, expected)
                            .let { result ->
                                if (result.status != ArtifactStatus.VERIFIED && result.status != ArtifactStatus.FAILED) {
                                    // No stamp yet: fall back to the older check so behaviour is
                                    // unchanged for workspaces built before stamps existed.
                                    ArtifactIntegrity.verify(
                                        apk = apk,
                                        builtCommitSha = expected,
                                        expectedCommitSha = null,
                                        expectedSha256 = null,
                                        buildExitCode = lastBuild?.exitCode ?: 0,
                                    )
                                } else {
                                    ArtifactIntegrityResult(
                                        status = result.status,
                                        sha256 = result.sha256,
                                        sizeBytes = result.sizeBytes,
                                        reason = result.reason,
                                    )
                                }
                            }
                        when (integrity.status) {
                            ArtifactStatus.FAILED -> VerificationOutcome(
                                false,
                                spec.mode,
                                "APK integrity failed: ${integrity.reason}",
                            )
                            ArtifactStatus.VERIFIED -> VerificationOutcome(
                                true,
                                spec.mode,
                                "Verified $variant APK ($rel, ${integrity.sizeBytes} bytes). ${integrity.reason}",
                                listOf(rel),
                            )
                            ArtifactStatus.UNVERIFIED -> VerificationOutcome(
                                true,
                                spec.mode,
                                "Verified $variant APK on disk ($rel, ${apk.length()} bytes). " +
                                    "Integrity UNVERIFIED: ${integrity.reason}",
                                listOf(rel),
                            )
                        }
                    } else if (lastBuild != null && lastBuild.success && spec.expectedApkVariant == null) {
                        VerificationOutcome(true, spec.mode, "Build command succeeded (exit 0): ${lastBuild.command}")
                    } else {
                        VerificationOutcome(false, spec.mode, "Expected non-empty $variant APK not found on disk.")
                    }
                }
            }
            VerificationMode.MANUAL_APPROVAL -> {
                if (spec.manualApproved) {
                    VerificationOutcome(true, spec.mode, "Explicit owner approval recorded.")
                } else {
                    VerificationOutcome(false, spec.mode, "Awaiting explicit owner approval.")
                }
            }
            VerificationMode.AUTOMATED_VERIFICATION -> {
                if (spec.expectedFiles.isNotEmpty()) {
                    val missing = spec.expectedFiles.filter { rel ->
                        !WorkspacePathValidator.isPathInsideRoot(workspaceDir, rel) || !File(workspaceDir, rel).isFile
                    }
                    if (missing.isNotEmpty()) {
                        return VerificationOutcome(false, spec.mode, "Missing expected output files: ${missing.joinToString()}")
                    }
                }
                VerificationOutcome(true, spec.mode, "Automated output verification passed.", spec.expectedFiles)
            }
        }
    }

    /**
     * Reads the checked-out commit so an APK can be tied to the code that produced it.
     * Returns null when the workspace is not a git checkout or HEAD is unreadable — callers must
     * treat that as UNVERIFIED rather than assuming a match.
     */
    /**
     * Real commit SHA for the workspace. Resolution walks `.git/HEAD` through its ref (and
     * `packed-refs`) instead of returning the literal `ref: refs/heads/...` text.
     */
    private fun currentCommitSha(workspaceDir: File): String? = GitRevision.readHeadCommit(workspaceDir)
}

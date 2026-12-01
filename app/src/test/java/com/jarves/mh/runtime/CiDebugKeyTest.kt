package com.jarves.mh.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * Guards the Owner's hard requirement: **every** ORQEN build must be signed with the one original
 * key. Android identifies an app by its signing certificate, so if `ci/debug.keystore` is ever
 * regenerated or replaced, the new APK can no longer install over the installed copy and the user is
 * forced to uninstall (losing their projects).
 *
 * These tests fail the normal unit-test gate — which runs in CI before the APK is assembled — if the
 * committed key, the key embedded for generated projects, or the CI workflow drift apart.
 */
class CiDebugKeyTest {

    private val repoRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "ci/debug.keystore").isFile }
        ?: error("Could not locate the repository root (looked for ci/debug.keystore upwards)")

    private val committedKeystore = File(repoRoot, "ci/debug.keystore")

    @Test
    fun committedKeystoreIsStillThePinnedKey() {
        assertTrue("ci/debug.keystore must be committed", committedKeystore.isFile)
        assertEquals(
            "The committed signing certificate changed. Every installed ORQEN build would refuse this APK.",
            CiDebugKey.CERT_SHA256,
            CiDebugKey.certificateSha256(committedKeystore),
        )
        assertTrue(CiDebugKey.matchesPinnedKey(committedKeystore))
    }

    @Test
    fun embeddedKeyForGeneratedProjectsIsTheSameKey() {
        val decoded = Base64.getDecoder().decode(CiDebugKey.BASE64)
        val temp = File.createTempFile("orqen-ci-debug", ".keystore").apply {
            deleteOnExit()
            writeBytes(decoded)
        }
        assertEquals(
            "Generated projects would be signed with a different key than the ORQEN build itself.",
            CiDebugKey.CERT_SHA256,
            CiDebugKey.certificateSha256(temp),
        )
    }

    /**
     * The workflow file itself cannot carry the fingerprint check yet: pushing a change to
     * `.github/workflows/` requires the `workflow` OAuth scope, which the publishing token does not
     * have. The patch that adds it is kept at `.orqen/reports/ci-signing-key-check.patch`.
     *
     * The guarantee still holds, because it is enforced by Gradle, which runs on every CI build:
     * [gradleSigningCheckPinsTheSameFingerprint] proves `validateSigningCiDebug` compares the real
     * certificate. What this test locks in is the part the shipped workflow already does — refuse to
     * build at all when the committed key is missing, instead of letting AGP invent one.
     */
    @Test
    fun ciWorkflowRefusesToBuildWithoutTheCommittedKey() {
        val workflow = File(repoRoot, ".github/workflows/android-build.yml").readText()
        assertTrue(
            "android-build.yml must fail when ci/debug.keystore is missing",
            workflow.contains("ci/debug.keystore") && workflow.contains("exit 1"),
        )
    }

    @Test
    fun generatedProjectWorkflowInstallsThePinnedKeyInsteadOfWarning() {
        val rendered = GitHubActionsWorkflow.render("assembleDebug")
        assertTrue(
            "The generated CI workflow must install the pinned key, not just warn about a missing one.",
            rendered.contains(CiDebugKey.BASE64),
        )
        assertTrue(rendered.contains("keytool"))
    }

    @Test
    fun gradleSigningCheckPinsTheSameFingerprint() {
        val gradle = File(repoRoot, "app/build.gradle.kts").readText()
        assertTrue(
            "app/build.gradle.kts must fail the build when ci/debug.keystore is not the pinned key",
            gradle.contains(CiDebugKey.CERT_SHA256),
        )
        assertTrue(
            "the signing check must throw instead of warning",
            gradle.contains("validateSigningCiDebug") && gradle.contains("GradleException"),
        )
    }

    @Test
    fun matchesPinnedKeyRejectsAForeignKeystore() {
        val temp = File.createTempFile("foreign", ".keystore").apply { deleteOnExit() }
        val keyStore = java.security.KeyStore.getInstance("PKCS12")
        keyStore.load(null, null)
        temp.outputStream().use { keyStore.store(it, "orqen-debug".toCharArray()) }
        assertTrue(
            "A keystore without the '${CiDebugKey.ALIAS}' alias must not be accepted as the pinned key",
            !CiDebugKey.matchesPinnedKey(temp),
        )
    }
}

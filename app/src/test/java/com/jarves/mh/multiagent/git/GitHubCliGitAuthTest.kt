package com.jarves.mh.multiagent.git

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test suite for GitHub CLI-backed Git authentication across manual push and Auto-Push:
 * - Supported GitHub HTTPS remote scoping & non-GitHub host isolation
 * - Secret hygiene (never embedding tokens in URLs or logs)
 * - Same-profile Git + GitHub CLI verification (including profile mismatch detection)
 * - Disconnected / invalid session handling (manual push shows "เชื่อมต่อ GitHub"; Auto-Push keeps
 *   local commit without opening login UI)
 * - Write-permission denial (403 / denied to user) reported separately from login failures
 * - Existing Auto-Push authorization policy preservation
 */
class GitHubCliGitAuthTest {

    // --- 1. Remote classification & credential scoping ----------------------

    @Test
    fun classifyRemote_acceptsOnlySupportedGitHubHttpsRemotes() {
        val standard = GitHubCliGitAuth.classifyRemote("https://github.com/EnJirad/Orqen-Harness.git")
        assertTrue(standard is GitRemoteClassification.SupportedGitHubHttps)
        standard as GitRemoteClassification.SupportedGitHubHttps
        assertEquals("github.com", standard.host)
        assertEquals("EnJirad/Orqen-Harness", standard.ownerRepo)
        assertEquals("https://github.com/EnJirad/Orqen-Harness.git", standard.sanitizedUrl)
        assertFalse(standard.hadEmbeddedCredentials)

        val upperHostAndPort = GitHubCliGitAuth.classifyRemote("HTTPS://GITHUB.COM:443/EnJirad/Demo")
        assertTrue(upperHostAndPort is GitRemoteClassification.SupportedGitHubHttps)

        val legacyCredUrl = GitHubCliGitAuth.classifyRemote(
            "https://x-access-token:ghp_secretToken123456@github.com/EnJirad/Orqen-Harness.git",
        )
        assertTrue(legacyCredUrl is GitRemoteClassification.SupportedGitHubHttps)
        legacyCredUrl as GitRemoteClassification.SupportedGitHubHttps
        assertTrue(legacyCredUrl.hadEmbeddedCredentials)
        assertEquals("https://github.com/EnJirad/Orqen-Harness.git", legacyCredUrl.sanitizedUrl)
        assertFalse(legacyCredUrl.sanitizedUrl.contains("ghp_"))

        // Non-GitHub or unsupported transports MUST NOT be classified as SupportedGitHubHttps.
        val nonGitHubUrls = listOf(
            "http://github.com/EnJirad/Orqen-Harness.git",
            "https://gitlab.com/team/app.git",
            "https://bitbucket.org/team/app.git",
            "https://github.com.evil.com/EnJirad/Orqen-Harness.git",
            "https://evil-github.com/EnJirad/Orqen-Harness.git",
            "https://github.com:8443/EnJirad/Orqen-Harness.git",
            "git@github.com:EnJirad/Orqen-Harness.git",
            "ssh://git@github.com/EnJirad/Orqen-Harness.git",
            "/tmp/local-bare-remote.git",
            "file:///tmp/local-bare-remote.git",
        )
        for (url in nonGitHubUrls) {
            assertTrue(
                "URL must NOT receive GitHub CLI HTTPS credentials: $url",
                GitHubCliGitAuth.classifyRemote(url) is GitRemoteClassification.NonGitHub,
            )
        }
        assertEquals(GitRemoteClassification.InvalidOrEmpty, GitHubCliGitAuth.classifyRemote("   "))
    }

    @Test
    fun gitCredentialHelperArgs_scopedStrictlyToSupportedGitHubHttps() {
        val profile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad")

        val ghArgs = GitHubCliGitAuth.gitCredentialHelperArgs(
            "https://github.com/EnJirad/Orqen-Harness.git",
            profile,
        )
        assertEquals(
            listOf(
                "-c", "credential.helper=",
                "-c", "credential.https://github.com.helper=",
                "-c", "credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential",
            ),
            ghArgs,
        )

        // Non-GitHub and non-HTTPS remotes MUST receive zero GitHub CLI credential helper args.
        assertTrue(GitHubCliGitAuth.gitCredentialHelperArgs("https://gitlab.com/org/repo.git", profile).isEmpty())
        assertTrue(GitHubCliGitAuth.gitCredentialHelperArgs("http://github.com/org/repo.git", profile).isEmpty())
        assertTrue(GitHubCliGitAuth.gitCredentialHelperArgs("https://github.com.evil.com/org/repo.git", profile).isEmpty())
        assertTrue(GitHubCliGitAuth.gitCredentialHelperArgs("git@github.com:org/repo.git", profile).isEmpty())
        assertTrue(GitHubCliGitAuth.gitCredentialHelperArgs("/tmp/bare.git", profile).isEmpty())
    }

    @Test
    fun buildProcessEnvironment_alignsGitAndGhProfileAndDisablesPrompts() {
        val profile = GitHubCliAuthProfile(
            ghExecutablePath = "/root/.local/bin/gh",
            homeDir = "/root",
            ghConfigDir = "/root/.config/gh",
            expectedLogin = "EnJirad",
        )
        val env = GitHubCliGitAuth.buildProcessEnvironment(
            profile = profile,
            base = mapOf("PATH" to "/usr/bin:/bin"),
        )
        assertEquals("0", env["GIT_TERMINAL_PROMPT"])
        assertEquals("never", env["GCM_INTERACTIVE"])
        assertEquals("1", env["GH_PROMPT_DISABLED"])
        assertEquals("/root", env["HOME"])
        assertEquals("/root/.config/gh", env["GH_CONFIG_DIR"])
        assertTrue("PATH must include gh directory", env["PATH"]?.startsWith("/root/.local/bin:") == true)
    }

    // --- 2. Auth status parsing & secret hygiene ----------------------------

    @Test
    fun parseAuthStatusOutput_verifiesProfileAndDetectsMismatchOrInvalidSession() {
        val gh2Output = """
            github.com
              ✓ Logged in to github.com account EnJirad (/root/.config/gh/hosts.yml)
              - Active account: true
              - Git operations protocol: https
              - Token: gho_************************************
        """.trimIndent()

        val ok = GitHubCliGitAuth.parseAuthStatusOutput(0, gh2Output, expectedLogin = "enjirad")
        assertTrue(ok is GitHubCliAuthVerification.Authenticated)
        assertEquals("EnJirad", (ok as GitHubCliAuthVerification.Authenticated).login)

        val mismatch = GitHubCliGitAuth.parseAuthStatusOutput(0, gh2Output, expectedLogin = "DifferentUser")
        assertTrue(mismatch is GitHubCliAuthVerification.ProfileMismatch)
        mismatch as GitHubCliAuthVerification.ProfileMismatch
        assertEquals("DifferentUser", mismatch.expectedLogin)
        assertEquals("EnJirad", mismatch.actualLogin)

        val notLoggedIn = GitHubCliGitAuth.parseAuthStatusOutput(
            1,
            "You are not logged into any GitHub hosts. To log in, run: gh auth login",
            expectedLogin = null,
        )
        assertTrue(notLoggedIn is GitHubCliAuthVerification.NotAuthenticated)

        val expired = GitHubCliGitAuth.parseAuthStatusOutput(
            1,
            "X Failed to log in to github.com account EnJirad (/root/.config/gh/hosts.yml)\n- The token in /root/.config/gh/hosts.yml is invalid.",
            expectedLogin = "EnJirad",
        )
        assertTrue(expired is GitHubCliAuthVerification.SessionInvalid)
    }

    @Test
    fun sanitizeSecrets_redactsTokensAndEmbeddedUrlCredentials() {
        val dirty = "fatal: push to https://x-access-token:ghp_1234567890abcdef@github.com/a/b.git failed with gho_abcdefghijklm and github_pat_1234567890abc"
        val clean = GitHubCliGitAuth.sanitizeSecrets(dirty, extraSecrets = listOf("my-extra-secret"))
        assertFalse(clean.contains("ghp_1234567890abcdef"))
        assertFalse(clean.contains("gho_abcdefghijklm"))
        assertFalse(clean.contains("github_pat_1234567890abc"))
        assertTrue(clean.contains("https://***@github.com/a/b.git"))
    }

    // --- 3. LocalFirstGitEngine + GitHubSyncCoordinator push flows ----------

    @Test
    fun manualPush_usesGitHubCliCredentialHelperAndSucceedsWhenAuthenticated() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            val capturedPushArgs = mutableListOf<List<String>>()
            val capturedPushEnvs = mutableListOf<Map<String, String>>()
            val profile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad")

            val coordinator = GitHubSyncCoordinator(
                workspaceDir = repo,
                githubAuthProfile = profile,
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.Authenticated("EnJirad") },
                gitCommandRunner = hybridGitRunner(repo) { args, env ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        capturedPushEnvs += env
                        Result.success("Everything up-to-date")
                    } else {
                        null
                    }
                },
            )

            val result = coordinator.pushWithPolicy(
                GitPushAuthorizationPolicy(explicitUserApproval = true),
            )
            assertTrue("Expected manual push to succeed: ${result.message}", result.success)
            assertEquals(GitPushAuthOutcome.AUTHENTICATED, result.authOutcome)
            assertEquals(1, capturedPushArgs.size)
            val args = capturedPushArgs.single()
            assertTrue(args.contains("credential.helper="))
            assertTrue(args.contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential"))
            val env = capturedPushEnvs.single()
            assertEquals("0", env["GIT_TERMINAL_PROMPT"])
            assertEquals("/root", env["HOME"])
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun autoPush_usesSameGitHubCliMechanismAndPreservesExistingAuthorizationConditions() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            var verifierCalls = 0
            val capturedPushArgs = mutableListOf<List<String>>()
            val profile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad")

            val coordinator = GitHubSyncCoordinator(
                workspaceDir = repo,
                githubAuthProfile = profile,
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalls++
                    GitHubCliAuthVerification.Authenticated("EnJirad")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.success("ok")
                    } else {
                        null
                    }
                },
            )

            // Existing Auto-Push authorization guards MUST remain intact.
            assertFalse(coordinator.pushWithPolicy(GitPushAuthorizationPolicy()).success)
            assertFalse(
                coordinator.pushWithPolicy(
                    GitPushAuthorizationPolicy(autoPushEnabled = true, testsPassed = false, reviewApproved = true),
                ).success,
            )
            assertFalse(
                coordinator.pushWithPolicy(
                    GitPushAuthorizationPolicy(autoPushEnabled = true, testsPassed = true, reviewApproved = false),
                ).success,
            )
            assertEquals("Unauthorized auto-push must never invoke git push or auth verifier", 0, verifierCalls)
            assertTrue(capturedPushArgs.isEmpty())

            // Authorized Auto-Push uses the exact same GitHub CLI credential helper.
            val ok = coordinator.pushWithPolicy(
                GitPushAuthorizationPolicy(
                    autoPushEnabled = true,
                    explicitUserApproval = false,
                    testsPassed = true,
                    reviewApproved = true,
                ),
            )
            assertTrue("Authorized auto-push should succeed: ${ok.message}", ok.success)
            assertEquals(1, verifierCalls)
            assertEquals(1, capturedPushArgs.size)
            assertTrue(
                capturedPushArgs.single().contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential"),
            )
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun manualPush_whenNotConnected_promptsConnectGitHubAndPreservesLocalCommit() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            val headBefore = runRealGit(repo, "rev-parse", "--short", "HEAD").trim()
            var gitPushCalled = false
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(),
                authVerifier = GitHubCliAuthVerifier {
                    GitHubCliAuthVerification.NotAuthenticated("You are not logged into any GitHub hosts.")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        gitPushCalled = true
                        Result.failure(IllegalStateException("should not reach push"))
                    } else {
                        null
                    }
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse(res.success)
            assertFalse("git push should not run before auth passes", gitPushCalled)
            assertEquals(GitPushFailureKind.AUTHENTICATION, res.failureKind)
            assertTrue(res.requiresGitHubConnect)
            assertTrue("Manual push must show Connect GitHub action", res.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.GITHUB_CONNECT_REQUIRED, res.authOutcome)
            assertTrue(res.localCommitPreserved)
            assertEquals(headBefore, res.commitSha)
            assertEquals(headBefore, runRealGit(repo, "rev-parse", "--short", "HEAD").trim())
            assertTrue(res.errorDetails.contains("เชื่อมต่อ GitHub"))
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun autoPush_whenNotConnected_preservesLocalCommitAndDoesNotOpenLoginUi() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            val headBefore = runRealGit(repo, "rev-parse", "--short", "HEAD").trim()
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(),
                authVerifier = GitHubCliAuthVerifier {
                    GitHubCliAuthVerification.NotAuthenticated("not logged in")
                },
            )

            val res = engine.pushLocalCommits(
                GitPushAuthorizationPolicy(
                    autoPushEnabled = true,
                    explicitUserApproval = false,
                    testsPassed = true,
                    reviewApproved = true,
                ),
            )
            assertFalse(res.success)
            assertEquals(GitPushFailureKind.AUTHENTICATION, res.failureKind)
            assertTrue(res.requiresGitHubConnect)
            assertFalse("Auto-Push MUST NOT trigger login UI automatically", res.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.GITHUB_CONNECT_REQUIRED, res.authOutcome)
            assertTrue(res.localCommitPreserved)
            assertEquals(headBefore, runRealGit(repo, "rev-parse", "--short", "HEAD").trim())
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun profileMismatch_blocksPushAndRequestsReconnect() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            var pushInvoked = false
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    GitHubCliAuthVerification.ProfileMismatch(expectedLogin = "EnJirad", actualLogin = "SomeoneElse")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        pushInvoked = true
                        Result.success("should not run")
                    } else {
                        null
                    }
                },
            )

            val manualRes = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse(manualRes.success)
            assertFalse(pushInvoked)
            assertEquals(GitPushFailureKind.AUTHENTICATION, manualRes.failureKind)
            assertTrue(manualRes.requiresGitHubConnect)
            assertTrue(manualRes.shouldPromptGitHubConnect)
            assertTrue(manualRes.localCommitPreserved)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun connectedAccountWithoutWritePermission_reportsPermissionDeniedSeparatelyFromLogin() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/AnotherOrg/ProtectedRepo.git")
        try {
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.Authenticated("EnJirad") },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        Result.failure(
                            IllegalStateException(
                                "remote: Permission to AnotherOrg/ProtectedRepo.git denied to EnJirad.\n" +
                                    "fatal: unable to access 'https://github.com/AnotherOrg/ProtectedRepo.git/': The requested URL returned error: 403",
                            ),
                        )
                    } else {
                        null
                    }
                },
            )

            val manualRes = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse(manualRes.success)
            assertEquals(GitPushFailureKind.PERMISSION_DENIED, manualRes.failureKind)
            assertFalse("Write permission denial must NOT be treated as login failure", manualRes.requiresGitHubConnect)
            assertFalse("Write permission denial must NOT prompt GitHub login", manualRes.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.PERMISSION_DENIED, manualRes.authOutcome)
            assertTrue(manualRes.localCommitPreserved)
            assertTrue(manualRes.message.contains("ไม่มีสิทธิ์เขียน"))

            val autoRes = engine.pushLocalCommits(
                GitPushAuthorizationPolicy(
                    autoPushEnabled = true,
                    explicitUserApproval = false,
                    testsPassed = true,
                    reviewApproved = true,
                ),
            )
            assertFalse(autoRes.success)
            assertEquals(GitPushFailureKind.PERMISSION_DENIED, autoRes.failureKind)
            assertFalse(autoRes.requiresGitHubConnect)
            assertFalse(autoRes.shouldPromptGitHubConnect)
            assertTrue(autoRes.localCommitPreserved)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun nonGitHubRemote_neverAttachesGitHubCliCredentialsOrPromptsGitHubLogin() = runBlocking {
        val repo = createTempRepoWithCommit("https://gitlab.com/team/private-app.git")
        try {
            var verifierCalled = false
            val capturedPushArgs = mutableListOf<List<String>>()
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalled = true
                    GitHubCliAuthVerification.NotAuthenticated("not logged in")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.failure(
                            IllegalStateException(
                                "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled",
                            ),
                        )
                    } else {
                        null
                    }
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse(res.success)
            assertFalse("GitHub CLI verifier must NOT be called for non-GitHub remotes", verifierCalled)
            assertEquals(1, capturedPushArgs.size)
            assertTrue(
                "GitHub CLI credential helper must NEVER be attached to non-GitHub remotes",
                capturedPushArgs.single().none { it.contains("gh auth git-credential") },
            )
            assertEquals(GitPushFailureKind.AUTHENTICATION, res.failureKind)
            assertFalse("Non-GitHub remote must NOT prompt Connect GitHub", res.requiresGitHubConnect)
            assertFalse(res.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, res.authOutcome)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun legacyEmbeddedCredentialsInOriginUrl_areStrippedBeforePushAndNeverLogged() = runBlocking {
        val secretPat = "ghp_superSecretLegacyToken98765"
        val repo = createTempRepoWithCommit("https://x-access-token:$secretPat@github.com/EnJirad/Orqen-Harness.git")
        try {
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.Authenticated("EnJirad") },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) Result.success("ok") else null
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertTrue(res.success)
            val remoteAfter = runRealGit(repo, "remote", "get-url", "origin").trim()
            assertEquals("https://github.com/EnJirad/Orqen-Harness.git", remoteAfter)
            assertFalse(remoteAfter.contains(secretPat))
            assertFalse(res.message.contains(secretPat))
            assertFalse(res.errorDetails.contains(secretPat))
        } finally {
            repo.deleteRecursively()
        }
    }

    // --- 4. Real shell execution of buildGuestPushScript --------------------

    @Test
    fun guestPushScript_preservesLocalCommitAndStripsLegacyUrlCredsWhenNotLoggedIn() {
        val root = Files.createTempDirectory("orqen-guest-push-auth").toFile()
        try {
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    echo "You are not logged into any GitHub hosts. To log in, run: gh auth login" >&2
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            initEmptyRepo(workspace)
            runRealGit(
                workspace,
                "remote",
                "add",
                "origin",
                "https://x-access-token:ghp_legacySecret12345@github.com/EnJirad/Demo.git",
            )
            File(workspace, "app.txt").writeText("precious local work\n")

            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(profile = profile)
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Expected non-zero exit when gh is not logged in", 1, exitCode)
            assertTrue("Expected auth-required marker in output:\n$output", output.contains(GitPushDiagnostics.MARKER_GITHUB_AUTH_REQUIRED))
            assertTrue("Expected local commit SHA marker in output:\n$output", output.contains("ORQEN_LOCAL_COMMIT_SHA="))
            assertFalse("Legacy token must not appear in script output", output.contains("ghp_legacySecret12345"))

            // Local commit MUST be preserved on disk and remote URL must be stripped of credentials!
            val log = runRealGit(workspace, "log", "-1", "--pretty=%s").trim()
            assertEquals("chore: sync from ORQEN AI Team", log)
            val cleanRemote = runRealGit(workspace, "remote", "get-url", "origin").trim()
            assertEquals("https://github.com/EnJirad/Demo.git", cleanRemote)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_detectsProfileMismatchAndPreservesLocalCommit() {
        val root = Files.createTempDirectory("orqen-guest-push-mismatch").toFile()
        try {
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    echo "github.com"
                    echo "  ✓ Logged in to github.com account OtherUser (/root/.config/gh/hosts.yml)"
                    exit 0
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            initEmptyRepo(workspace)
            runRealGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/Demo.git")
            File(workspace, "work.txt").writeText("local commit data\n")

            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(profile = profile)
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals(1, exitCode)
            assertTrue(output.contains(GitPushDiagnostics.MARKER_GITHUB_PROFILE_MISMATCH))
            assertEquals("chore: sync from ORQEN AI Team", runRealGit(workspace, "log", "-1", "--pretty=%s").trim())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_pushesNonGitHubBareRemoteWithoutInvokingGh() {
        val root = Files.createTempDirectory("orqen-guest-push-nongh").toFile()
        try {
            val bare = File(root, "remote.git").apply { mkdirs() }
            runRealGit(bare, "init", "--bare")
            runRealGit(bare, "symbolic-ref", "HEAD", "refs/heads/main")

            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            initEmptyRepo(workspace)
            runRealGit(workspace, "remote", "add", "origin", bare.absolutePath)
            File(workspace, "hello.txt").writeText("hello non-github\n")

            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(profile = profile)
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Non-GitHub bare remote push should succeed:\n$output", 0, exitCode)
            assertFalse("gh must NEVER be called for non-GitHub remotes", markerFile.exists())
            assertTrue(output.contains("ORQEN_PUSHED_SHA="))
            val remoteLog = runRealGit(bare, "log", "-1", "--pretty=%s", "refs/heads/main").trim()
            assertEquals("chore: sync from ORQEN AI Team", remoteLog)
        } finally {
            root.deleteRecursively()
        }
    }

    // --- 5. Effective push URL resolution (pushurl & pushInsteadOf) ---------

    @Test
    fun classifyEffectivePushUrls_and_gitCredentialHelperArgs_handleSingleAndMixedTargets() {
        val profile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad")

        val singleGh = GitHubCliGitAuth.classifyEffectivePushUrls("https://github.com/EnJirad/Orqen-Harness.git\n")
        assertTrue(singleGh.hasSupportedGitHubHttps)
        assertFalse(singleGh.hasNonGitHub)
        assertFalse(singleGh.isMixed)
        assertEquals(
            listOf(
                "-c", "credential.helper=",
                "-c", "credential.https://github.com.helper=",
                "-c", "credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential",
            ),
            GitHubCliGitAuth.gitCredentialHelperArgs(singleGh, profile),
        )

        val nonGh = GitHubCliGitAuth.classifyEffectivePushUrls("https://gitlab.com/team/app.git\ngit@github.com:team/app.git\n")
        assertFalse(nonGh.hasSupportedGitHubHttps)
        assertTrue(nonGh.hasNonGitHub)
        assertTrue(GitHubCliGitAuth.gitCredentialHelperArgs(nonGh, profile).isEmpty())

        val mixed = GitHubCliGitAuth.classifyEffectivePushUrls(
            "https://github.com/EnJirad/Orqen-Harness.git\nhttps://gitlab.com/team/mirror.git\n",
        )
        assertTrue(mixed.hasSupportedGitHubHttps)
        assertTrue(mixed.hasNonGitHub)
        assertTrue(mixed.isMixed)
        val mixedArgs = GitHubCliGitAuth.gitCredentialHelperArgs(mixed, profile)
        assertFalse("Mixed push target must not wipe global credential.helper for non-GitHub mirror", mixedArgs.contains("credential.helper="))
        assertTrue(mixedArgs.contains("credential.https://github.com.helper="))
        assertTrue(mixedArgs.contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential"))
    }

    @Test
    fun fetchGitHubHttps_withNonGitHubPushUrl_manualAndAutoPushSkipGitHubCliAuthAndPrompt() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            // Fetch URL is GitHub HTTPS, but effective push URL is GitLab HTTPS.
            runRealGit(repo, "remote", "set-url", "--push", "origin", "https://gitlab.com/team/private-app.git")

            var verifierCalled = false
            val capturedPushArgs = mutableListOf<List<String>>()
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalled = true
                    GitHubCliAuthVerification.NotAuthenticated("not logged in")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.failure(
                            IllegalStateException(
                                "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled",
                            ),
                        )
                    } else {
                        null
                    }
                },
            )

            val manualRes = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            val autoRes = engine.pushLocalCommits(
                GitPushAuthorizationPolicy(
                    autoPushEnabled = true,
                    explicitUserApproval = false,
                    testsPassed = true,
                    reviewApproved = true,
                ),
            )

            assertFalse("GitHub CLI verifier must NOT be called when effective pushurl is non-GitHub", verifierCalled)
            assertEquals(2, capturedPushArgs.size)
            assertTrue(capturedPushArgs.all { args -> args.none { it.contains("gh auth git-credential") } })
            for (res in listOf(manualRes, autoRes)) {
                assertFalse(res.success)
                assertFalse("Must NOT require GitHub connect for non-GitHub pushurl", res.requiresGitHubConnect)
                assertFalse(res.shouldPromptGitHubConnect)
                assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, res.authOutcome)
            }
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun fetchGitHubHttps_withPushInsteadOfNonGitHub_skipsGitHubCliAuth() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            runRealGit(repo, "config", "url.https://gitlab.com/.pushInsteadOf", "https://github.com/")

            var verifierCalled = false
            val capturedPushArgs = mutableListOf<List<String>>()
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalled = true
                    GitHubCliAuthVerification.NotAuthenticated("not logged in")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.failure(
                            IllegalStateException(
                                "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled",
                            ),
                        )
                    } else {
                        null
                    }
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse("pushInsteadOf targeting GitLab must NOT call GitHub CLI verifier", verifierCalled)
            assertTrue(capturedPushArgs.single().none { it.contains("gh auth git-credential") })
            assertFalse(res.requiresGitHubConnect)
            assertFalse(res.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, res.authOutcome)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun fetchNonGitHub_withGitHubHttpsPushUrl_manualAndAutoPushUseGitHubCliAuth() = runBlocking {
        val repo = createTempRepoWithCommit("git@github.com:EnJirad/Orqen-Harness.git")
        try {
            // Fetch URL is SSH, but effective push URL is GitHub HTTPS.
            runRealGit(repo, "remote", "set-url", "--push", "origin", "https://github.com/EnJirad/Orqen-Harness.git")

            val capturedPushArgs = mutableListOf<List<String>>()
            var verifierCalls = 0
            val authenticatedEngine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalls++
                    GitHubCliAuthVerification.Authenticated("EnJirad")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.success("ok")
                    } else {
                        null
                    }
                },
            )

            val manualOk = authenticatedEngine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            val autoOk = authenticatedEngine.pushLocalCommits(
                GitPushAuthorizationPolicy(
                    autoPushEnabled = true,
                    explicitUserApproval = false,
                    testsPassed = true,
                    reviewApproved = true,
                ),
            )
            assertTrue("Manual push should succeed via GitHub CLI helper", manualOk.success)
            assertTrue("Auto-Push should succeed via GitHub CLI helper", autoOk.success)
            assertEquals(GitPushAuthOutcome.AUTHENTICATED, manualOk.authOutcome)
            assertEquals(GitPushAuthOutcome.AUTHENTICATED, autoOk.authOutcome)
            assertEquals(2, verifierCalls)
            assertEquals(2, capturedPushArgs.size)
            assertTrue(
                capturedPushArgs.all { args ->
                    args.contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential")
                },
            )

            // When disconnected: manual push prompts Connect GitHub; Auto-Push preserves commit without login UI.
            val disconnectedEngine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.NotAuthenticated("not logged in") },
            )
            val manualFail = disconnectedEngine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse(manualFail.success)
            assertTrue(manualFail.requiresGitHubConnect)
            assertTrue(manualFail.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.GITHUB_CONNECT_REQUIRED, manualFail.authOutcome)

            val autoFail = disconnectedEngine.pushLocalCommits(
                GitPushAuthorizationPolicy(
                    autoPushEnabled = true,
                    explicitUserApproval = false,
                    testsPassed = true,
                    reviewApproved = true,
                ),
            )
            assertFalse(autoFail.success)
            assertTrue(autoFail.requiresGitHubConnect)
            assertFalse("Auto-Push must never auto-open login UI", autoFail.shouldPromptGitHubConnect)
            assertTrue(autoFail.localCommitPreserved)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun fetchNonGitHub_withPushInsteadOfGitHubHttps_usesGitHubCliAuth() = runBlocking {
        val repo = createTempRepoWithCommit("git@github.com:EnJirad/Orqen-Harness.git")
        try {
            runRealGit(repo, "config", "url.https://github.com/.pushInsteadOf", "git@github.com:")

            var verifierCalls = 0
            val capturedPushArgs = mutableListOf<List<String>>()
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalls++
                    GitHubCliAuthVerification.Authenticated("EnJirad")
                },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.success("ok")
                    } else {
                        null
                    }
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertTrue(res.success)
            assertEquals(1, verifierCalls)
            assertEquals(GitPushAuthOutcome.AUTHENTICATED, res.authOutcome)
            assertTrue(
                capturedPushArgs.single().contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential"),
            )
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun legacyEmbeddedCredentialsInPushUrl_areStrippedBeforePushAndNeverLogged() = runBlocking {
        val secretPat = "ghp_legacyPushUrlSecret987654"
        val repo = createTempRepoWithCommit("git@github.com:EnJirad/Orqen-Harness.git")
        try {
            runRealGit(
                repo,
                "remote",
                "set-url",
                "--push",
                "origin",
                "https://x-access-token:$secretPat@github.com/EnJirad/Orqen-Harness.git",
            )
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.Authenticated("EnJirad") },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) Result.success("ok") else null
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertTrue(res.success)
            val pushUrlAfter = runRealGit(repo, "remote", "get-url", "--push", "origin").trim()
            val fetchUrlAfter = runRealGit(repo, "remote", "get-url", "origin").trim()
            assertEquals("https://github.com/EnJirad/Orqen-Harness.git", pushUrlAfter)
            assertEquals("git@github.com:EnJirad/Orqen-Harness.git", fetchUrlAfter)
            assertFalse(pushUrlAfter.contains(secretPat))
            assertFalse(res.message.contains(secretPat))
            assertFalse(res.errorDetails.contains(secretPat))
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun mixedPushUrls_githubAndGitlab_usesHostScopedHelperAndDiagnosesGitlabFailureAsNonGitHub() = runBlocking {
        val repo = createTempRepoWithCommit("https://github.com/EnJirad/Orqen-Harness.git")
        try {
            runRealGit(repo, "remote", "set-url", "--add", "--push", "origin", "https://github.com/EnJirad/Orqen-Harness.git")
            runRealGit(repo, "remote", "set-url", "--add", "--push", "origin", "https://gitlab.com/team/mirror.git")

            val capturedPushArgs = mutableListOf<List<String>>()
            val engine = LocalFirstGitEngine(
                workspaceDir = repo,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.Authenticated("EnJirad") },
                gitCommandRunner = hybridGitRunner(repo) { args, _ ->
                    if ("push" in args) {
                        capturedPushArgs += args
                        Result.failure(
                            IllegalStateException(
                                "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled",
                            ),
                        )
                    } else {
                        null
                    }
                },
            )

            val res = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse(res.success)
            val args = capturedPushArgs.single()
            assertFalse("Mixed push must not wipe global credential.helper", args.contains("credential.helper="))
            assertTrue(args.contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential"))
            assertFalse("GitLab mirror failure must not request GitHub Connect", res.requiresGitHubConnect)
            assertFalse(res.shouldPromptGitHubConnect)
            assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, res.authOutcome)
        } finally {
            repo.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_fetchGitHubHttps_withLocalBarePushUrl_pushesWithoutInvokingGh() {
        val root = Files.createTempDirectory("orqen-guest-push-bare-pushurl").toFile()
        try {
            val bare = File(root, "remote.git").apply { mkdirs() }
            runRealGit(bare, "init", "--bare")
            runRealGit(bare, "symbolic-ref", "HEAD", "refs/heads/main")

            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            initEmptyRepo(workspace)
            // Fetch URL is GitHub HTTPS, but pushurl points to a non-GitHub bare remote.
            runRealGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/Demo.git")
            runRealGit(workspace, "remote", "set-url", "--push", "origin", bare.absolutePath)
            File(workspace, "hello.txt").writeText("pushed via pushurl\n")

            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(profile = profile)
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Push to local bare pushurl should succeed without gh:\n$output", 0, exitCode)
            assertFalse("gh must NEVER be called when effective pushurl is non-GitHub", markerFile.exists())
            assertTrue("ORQEN_REMOTE_URL must report effective push URL:\n$output", output.contains("ORQEN_REMOTE_URL=${bare.absolutePath}"))
            val remoteLog = runRealGit(bare, "log", "-1", "--pretty=%s", "refs/heads/main").trim()
            assertEquals("chore: sync from ORQEN AI Team", remoteLog)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_fetchSsh_withGitHubHttpsPushUrl_verifiesGhStripsLegacyCredsAndEmitsPushUrl() {
        val root = Files.createTempDirectory("orqen-guest-push-ssh-to-ghhttps").toFile()
        try {
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    echo "You are not logged into any GitHub hosts. To log in, run: gh auth login" >&2
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            initEmptyRepo(workspace)
            // Fetch URL is SSH, pushurl is GitHub HTTPS with legacy embedded credentials.
            runRealGit(workspace, "remote", "add", "origin", "git@github.com:EnJirad/Demo.git")
            runRealGit(
                workspace,
                "remote",
                "set-url",
                "--push",
                "origin",
                "https://x-access-token:ghp_pushUrlSecret55555@github.com/EnJirad/Demo.git",
            )
            File(workspace, "work.txt").writeText("local commit data\n")

            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(profile = profile)
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals(1, exitCode)
            assertTrue("gh MUST be invoked when effective pushurl is GitHub HTTPS", markerFile.exists())
            assertTrue("Expected auth-required marker:\n$output", output.contains(GitPushDiagnostics.MARKER_GITHUB_AUTH_REQUIRED))
            assertTrue(
                "ORQEN_REMOTE_URL must report sanitized effective pushurl:\n$output",
                output.contains("ORQEN_REMOTE_URL=https://github.com/EnJirad/Demo.git"),
            )
            assertFalse("Legacy token must not leak into script output", output.contains("ghp_pushUrlSecret55555"))
            assertEquals("https://github.com/EnJirad/Demo.git", runRealGit(workspace, "remote", "get-url", "--push", "origin").trim())
            assertEquals("git@github.com:EnJirad/Demo.git", runRealGit(workspace, "remote", "get-url", "origin").trim())
            assertEquals("chore: sync from ORQEN AI Team", runRealGit(workspace, "log", "-1", "--pretty=%s").trim())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_fetchGitHubHttps_withPushInsteadOfLocalBare_pushesWithoutInvokingGh() {
        val root = Files.createTempDirectory("orqen-guest-push-insteadof").toFile()
        try {
            val bare = File(root, "EnJirad/Demo.git").apply { mkdirs() }
            runRealGit(bare, "init", "--bare")
            runRealGit(bare, "symbolic-ref", "HEAD", "refs/heads/main")

            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            initEmptyRepo(workspace)
            runRealGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/Demo.git")
            runRealGit(workspace, "config", "url.${root.absolutePath}/.pushInsteadOf", "https://github.com/")
            File(workspace, "hello.txt").writeText("pushed via pushInsteadOf\n")

            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(profile = profile)
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Push redirected via pushInsteadOf to bare repo should succeed:\n$output", 0, exitCode)
            assertFalse("gh must NEVER be called when pushInsteadOf resolves to non-GitHub", markerFile.exists())
            assertTrue(output.contains("ORQEN_REMOTE_URL=${bare.absolutePath}"))
            val remoteLog = runRealGit(bare, "log", "-1", "--pretty=%s", "refs/heads/main").trim()
            assertEquals("chore: sync from ORQEN AI Team", remoteLog)
        } finally {
            root.deleteRecursively()
        }
    }

    // --- 6. Non-fast-forward recovery against actual rejecting push endpoint -

    @Test
    fun resolveRejectingPushEndpoint_handlesSingleMultiAnonymizedAndAmbiguousPushOutputs() {
        // 1. Anonymized SSH push URL (`git@` stripped by git in `To ...`) matches configured pushurl.
        val sshPushOut = """
            To github.com:EnJirad/Fork.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'github.com:EnJirad/Fork.git'
        """.trimIndent()
        val sshEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(
            rawEffectivePushUrls = "git@github.com:EnJirad/Fork.git\n",
            rawOutput = sshPushOut,
        )
        assertTrue(sshEndpoint != null)
        assertEquals("git@github.com:EnJirad/Fork.git", sshEndpoint!!.fetchUrl)
        assertTrue(sshEndpoint.classification is GitRemoteClassification.NonGitHub)

        // 2. Mixed multi-pushurl: GitLab failed with auth, GitHub HTTPS rejected non-fast-forward -> picks GitHub HTTPS only.
        val mixedOut = """
            fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled
            To https://github.com/EnJirad/Fork.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'https://github.com/EnJirad/Fork.git'
        """.trimIndent()
        val mixedEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(
            rawEffectivePushUrls = "https://gitlab.com/team/mirror.git\nhttps://github.com/EnJirad/Fork.git\n",
            rawOutput = mixedOut,
        )
        assertTrue(mixedEndpoint != null)
        assertEquals("https://github.com/EnJirad/Fork.git", mixedEndpoint!!.fetchUrl)
        assertTrue(mixedEndpoint.classification is GitRemoteClassification.SupportedGitHubHttps)

        // 3. Multi-pushurl where BOTH targets rejected with non-fast-forward -> ambiguous (null).
        val bothRejectedOut = """
            To /tmp/mirror1.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to '/tmp/mirror1.git'
            To /tmp/mirror2.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to '/tmp/mirror2.git'
        """.trimIndent()
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(
                rawEffectivePushUrls = "/tmp/mirror1.git\n/tmp/mirror2.git\n",
                rawOutput = bothRejectedOut,
            ),
        )

        // 4. Multi-pushurl where mirror1 ALREADY updated a ref and mirror2 rejected non-fast-forward -> null
        // (including when wrapped with LocalFirstGitEngine's "git ... exited with 1: " prefix).
        val oneUpdatedOut = """
            git push -u origin main exited with 1: To /tmp/mirror1.git
               1111111..2222222  main -> main
            To /tmp/mirror2.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to '/tmp/mirror2.git'
        """.trimIndent()
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(
                rawEffectivePushUrls = "/tmp/mirror1.git\n/tmp/mirror2.git\n",
                rawOutput = oneUpdatedOut,
            ),
        )
    }

    @Test
    fun localFirstGitEngine_nonFastForwardRecovery_fetchesRejectingPushUrlInsteadOfFetchUrl() = runBlocking {
        val root = Files.createTempDirectory("orqen-nff-pushurl-engine").toFile()
        try {
            val fetchBare = createBareRepo(File(root, "fetch-upstream.git"))
            val pushBare = createBareRepo(File(root, "push-fork.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            // Seed both remotes with the shared base commit.
            runRealGit(workspace, "remote", "add", "origin", fetchBare.absolutePath)
            runRealGit(workspace, "push", "-u", "origin", "main")
            runRealGit(workspace, "push", pushBare.absolutePath, "main:refs/heads/main")
            // Point pushurl at pushBare while keeping fetch URL at fetchBare.
            runRealGit(workspace, "remote", "set-url", "--push", "origin", pushBare.absolutePath)

            // Diverge BOTH repositories with distinct commits.
            commitAndPushFromClone(root, fetchBare, "fetch-clone", "fetch_only.txt", "from-fetch\n", "fetch-repo: unrelated upstream commit")
            commitAndPushFromClone(root, pushBare, "push-clone", "push_only.txt", "from-push\n", "push-repo: fork remote commit")

            // Local workspace creates a new commit and pushes via LocalFirstGitEngine.
            File(workspace, "ours.txt").writeText("ours\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "ours: local change")

            val engine = LocalFirstGitEngine(workspace)
            val result = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertTrue("Expected non-fast-forward recovery against pushurl to succeed: ${result.message} / ${result.errorDetails}", result.success)

            val workspaceLog = runRealGit(workspace, "log", "--format=%s")
            val pushBareLog = runRealGit(pushBare, "log", "--format=%s", "refs/heads/main")
            assertTrue("Workspace must integrate push-repo commit:\n$workspaceLog", workspaceLog.contains("push-repo: fork remote commit"))
            assertTrue("Workspace must keep local commit:\n$workspaceLog", workspaceLog.contains("ours: local change"))
            assertFalse("Workspace MUST NOT integrate commit from fetch-only repository:\n$workspaceLog", workspaceLog.contains("fetch-repo: unrelated upstream commit"))
            assertTrue("Push repo must contain both its commit and ours:\n$pushBareLog", pushBareLog.contains("push-repo: fork remote commit") && pushBareLog.contains("ours: local change"))
            assertFalse("Push repo MUST NOT receive fetch-repo's unrelated commit:\n$pushBareLog", pushBareLog.contains("fetch-repo: unrelated upstream commit"))
            assertFalse("Fetch-only file must not exist in workspace", File(workspace, "fetch_only.txt").exists())
            assertTrue("Push-repo file must exist in workspace", File(workspace, "push_only.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun localFirstGitEngine_nonFastForwardRecovery_usesRejectingPushEndpointAuthPolicy() = runBlocking {
        // Case A: SSH fetch URL + GitHub HTTPS pushurl -> recovery fetch MUST target the GitHub HTTPS pushurl WITH gh credential helper.
        val repoA = createTempRepoWithCommit("git@github.com:EnJirad/Upstream.git")
        try {
            runRealGit(repoA, "remote", "set-url", "--push", "origin", "https://github.com/EnJirad/Fork.git")
            val capturedFetchArgs = mutableListOf<List<String>>()
            val capturedExactFetchConfigs = mutableListOf<Pair<File, String>>()
            val engineA = LocalFirstGitEngine(
                workspaceDir = repoA,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier { GitHubCliAuthVerification.Authenticated("EnJirad") },
                gitCommandRunner = hybridGitRunner(repoA) { args, _ ->
                    when {
                        "push" in args -> Result.failure(
                            IllegalStateException(
                                "To https://github.com/EnJirad/Fork.git\n" +
                                    " ! [rejected]        main -> main (fetch first)\n" +
                                    "error: failed to push some refs to 'https://github.com/EnJirad/Fork.git'",
                            ),
                        )
                        "fetch" in args -> {
                            capturedFetchArgs += args
                            args.firstOrNull { it.startsWith("include.path=") }
                                ?.removePrefix("include.path=")
                                ?.let(::File)
                                ?.let { cfg -> capturedExactFetchConfigs += cfg to cfg.readText() }
                            Result.failure(IllegalStateException("stop-after-capturing-fetch"))
                        }
                        else -> null
                    }
                },
            )

            engineA.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertEquals("Expected recovery fetch to be attempted once", 1, capturedFetchArgs.size)
            val fetchArgs = capturedFetchArgs.single()
            val (cfgFileA, cfgTextA) = capturedExactFetchConfigs.single()
            val fetchTokenA = fetchArgs[fetchArgs.indexOf("--") + 1]
            assertTrue("Recovery fetch must use synthetic no-rewrite alias token: $fetchArgs", fetchTokenA.startsWith("orqen-exact-fetch-"))
            assertFalse("Recovery fetch must NOT pass literal URL that url.*.insteadOf can rewrite again: $fetchArgs", fetchArgs.contains("https://github.com/EnJirad/Fork.git"))
            assertTrue("Exact-fetch config must map token strictly to rejecting GitHub HTTPS pushurl:\n$cfgTextA", cfgTextA.contains("[url \"https://github.com/EnJirad/Fork.git\"]") && cfgTextA.contains("insteadOf = $fetchTokenA"))
            assertFalse("Temporary exact-fetch gitconfig must be cleaned up after fetch", cfgFileA.exists())
            assertTrue("Recovery fetch must target refs/heads/main: $fetchArgs", fetchArgs.contains("refs/heads/main"))
            assertFalse("Recovery fetch must NOT pass remote name 'origin': $fetchArgs", fetchArgs.contains("origin"))
            assertTrue(
                "Recovery fetch for GitHub HTTPS pushurl must attach GitHub CLI credential helper: $fetchArgs",
                fetchArgs.contains("credential.https://github.com.helper=!/root/.local/bin/gh auth git-credential"),
            )
        } finally {
            repoA.deleteRecursively()
        }

        // Case B: GitHub HTTPS fetch URL + GitLab HTTPS pushurl -> recovery fetch MUST target GitLab pushurl WITHOUT gh credential helper.
        val repoB = createTempRepoWithCommit("https://github.com/EnJirad/Upstream.git")
        try {
            runRealGit(repoB, "remote", "set-url", "--push", "origin", "https://gitlab.com/team/fork.git")
            var verifierCalled = false
            val capturedFetchArgs = mutableListOf<List<String>>()
            val capturedExactFetchConfigs = mutableListOf<Pair<File, String>>()
            val engineB = LocalFirstGitEngine(
                workspaceDir = repoB,
                githubAuthProfile = GitHubCliAuthProfile.forGuestProot(expectedLogin = "EnJirad"),
                authVerifier = GitHubCliAuthVerifier {
                    verifierCalled = true
                    GitHubCliAuthVerification.Authenticated("EnJirad")
                },
                gitCommandRunner = hybridGitRunner(repoB) { args, _ ->
                    when {
                        "push" in args -> Result.failure(
                            IllegalStateException(
                                "To https://gitlab.com/team/fork.git\n" +
                                    " ! [rejected]        main -> main (fetch first)\n" +
                                    "error: failed to push some refs to 'https://gitlab.com/team/fork.git'",
                            ),
                        )
                        "fetch" in args -> {
                            capturedFetchArgs += args
                            args.firstOrNull { it.startsWith("include.path=") }
                                ?.removePrefix("include.path=")
                                ?.let(::File)
                                ?.let { cfg -> capturedExactFetchConfigs += cfg to cfg.readText() }
                            Result.failure(IllegalStateException("stop-after-capturing-fetch"))
                        }
                        else -> null
                    }
                },
            )

            engineB.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse("GitHub CLI verifier must not be called for non-GitHub pushurl", verifierCalled)
            assertEquals(1, capturedFetchArgs.size)
            val fetchArgs = capturedFetchArgs.single()
            val (cfgFileB, cfgTextB) = capturedExactFetchConfigs.single()
            val fetchTokenB = fetchArgs[fetchArgs.indexOf("--") + 1]
            assertTrue("Recovery fetch must use synthetic no-rewrite alias token: $fetchArgs", fetchTokenB.startsWith("orqen-exact-fetch-"))
            assertFalse("Recovery fetch must NOT pass literal URL that url.*.insteadOf can rewrite again: $fetchArgs", fetchArgs.contains("https://gitlab.com/team/fork.git"))
            assertTrue("Exact-fetch config must map token strictly to rejecting GitLab pushurl:\n$cfgTextB", cfgTextB.contains("[url \"https://gitlab.com/team/fork.git\"]") && cfgTextB.contains("insteadOf = $fetchTokenB"))
            assertFalse("Temporary exact-fetch gitconfig must be cleaned up after fetch", cfgFileB.exists())
            assertFalse("Recovery fetch must NOT pass remote name 'origin': $fetchArgs", fetchArgs.contains("origin"))
            assertTrue(
                "Recovery fetch for non-GitHub pushurl must NEVER attach GitHub CLI credentials: $fetchArgs",
                fetchArgs.none { it.contains("gh auth git-credential") },
            )
        } finally {
            repoB.deleteRecursively()
        }
    }

    @Test
    fun localFirstGitEngine_nonFastForwardRecovery_refusesAmbiguousMultiPushUrlRejection() = runBlocking {
        val root = Files.createTempDirectory("orqen-nff-multi-ambiguous").toFile()
        try {
            val fetchBare = createBareRepo(File(root, "fetch.git"))
            val pushBare1 = createBareRepo(File(root, "push1.git"))
            val pushBare2 = createBareRepo(File(root, "push2.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "remote", "add", "origin", fetchBare.absolutePath)
            runRealGit(workspace, "push", "-u", "origin", "main")
            runRealGit(workspace, "push", pushBare1.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", pushBare2.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "remote", "set-url", "--push", "origin", pushBare1.absolutePath)
            runRealGit(workspace, "remote", "set-url", "--add", "--push", "origin", pushBare2.absolutePath)

            commitAndPushFromClone(root, fetchBare, "fetch-clone", "fetch.txt", "f\n", "fetch-only")
            commitAndPushFromClone(root, pushBare1, "push1-clone", "p1.txt", "1\n", "push1-only")
            commitAndPushFromClone(root, pushBare2, "push2-clone", "p2.txt", "2\n", "push2-only")

            File(workspace, "ours.txt").writeText("ours\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "ours: local")
            val headBefore = runRealGit(workspace, "rev-parse", "HEAD").trim()

            val engine = LocalFirstGitEngine(workspace)
            val result = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse("Ambiguous multi-pushurl non-fast-forward must not silently integrate one repo", result.success)
            assertEquals(GitPushFailureKind.NON_FAST_FORWARD, result.failureKind)
            assertEquals("HEAD must remain untouched when multi-pushurl rejection is ambiguous", headBefore, runRealGit(workspace, "rev-parse", "HEAD").trim())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_nonFastForwardRecovery_fetchesRejectingPushUrlInsteadOfFetchUrl() {
        val root = Files.createTempDirectory("orqen-guest-nff-pushurl").toFile()
        try {
            val fetchBare = createBareRepo(File(root, "fetch-upstream.git"))
            val pushBare = createBareRepo(File(root, "push-fork.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }

            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "remote", "add", "origin", fetchBare.absolutePath)
            runRealGit(workspace, "push", "-u", "origin", "main")
            runRealGit(workspace, "push", pushBare.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "remote", "set-url", "--push", "origin", pushBare.absolutePath)

            commitAndPushFromClone(root, fetchBare, "fetch-clone", "fetch_only.txt", "from-fetch\n", "fetch-repo: unrelated upstream commit")
            commitAndPushFromClone(root, pushBare, "push-clone", "push_only.txt", "from-push\n", "push-repo: fork remote commit")

            File(workspace, "ours.txt").writeText("ours via guest script\n")
            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(
                profile = profile,
                commitMessage = "ours: guest commit",
            )
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Guest push script should recover against rejecting pushurl:\n$output", 0, exitCode)
            assertFalse("gh must NEVER be invoked for non-GitHub pushurl", markerFile.exists())
            assertTrue("Expected recovery marker in output:\n$output", output.contains("ORQEN_PUSH_RECOVERED=1"))

            val workspaceLog = runRealGit(workspace, "log", "--format=%s")
            val pushBareLog = runRealGit(pushBare, "log", "--format=%s", "refs/heads/main")
            assertTrue("Workspace must integrate push-repo commit:\n$workspaceLog", workspaceLog.contains("push-repo: fork remote commit"))
            assertTrue("Workspace must keep guest commit:\n$workspaceLog", workspaceLog.contains("ours: guest commit"))
            assertFalse("Workspace MUST NOT integrate fetch-repo commit:\n$workspaceLog", workspaceLog.contains("fetch-repo: unrelated upstream commit"))
            assertFalse("Push repo MUST NOT receive fetch-repo commit:\n$pushBareLog", pushBareLog.contains("fetch-repo: unrelated upstream commit"))
            assertFalse(File(workspace, "fetch_only.txt").exists())
            assertTrue(File(workspace, "push_only.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_nonFastForwardRecovery_pushInsteadOfLocalBare_recoversWithoutInvokingGh() {
        val root = Files.createTempDirectory("orqen-guest-nff-insteadof").toFile()
        try {
            val bare = createBareRepo(File(root, "EnJirad/Demo.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }

            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            // Fetch URL is GitHub HTTPS, pushInsteadOf redirects pushes to local bare repo.
            runRealGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/Demo.git")
            runRealGit(workspace, "config", "url.${root.absolutePath}/.pushInsteadOf", "https://github.com/")
            runRealGit(workspace, "push", "-u", "origin", "main")

            // Another clone pushes a new commit to the local bare push target.
            commitAndPushFromClone(root, bare, "other-clone", "mirror.txt", "mirror\n", "mirror: remote commit")

            File(workspace, "ours.txt").writeText("ours\n")
            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(
                profile = profile,
                commitMessage = "ours: insteadof commit",
            )
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Recovery against pushInsteadOf bare target should succeed without gh:\n$output", 0, exitCode)
            assertFalse("gh must NEVER be called even during non-fast-forward recovery", markerFile.exists())
            assertTrue(output.contains("ORQEN_PUSH_RECOVERED=1"))
            val bareLog = runRealGit(bare, "log", "--format=%s", "refs/heads/main")
            assertTrue(bareLog.contains("mirror: remote commit"))
            assertTrue(bareLog.contains("ours: insteadof commit"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_nonFastForwardRecovery_refusesAmbiguousMultiPushUrlRejection() {
        val root = Files.createTempDirectory("orqen-guest-nff-multi-ambiguous").toFile()
        try {
            val fetchBare = createBareRepo(File(root, "fetch.git"))
            val pushBare1 = createBareRepo(File(root, "push1.git"))
            val pushBare2 = createBareRepo(File(root, "push2.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val fakeGh = File(root, "fake-gh").apply {
                writeText("#!/bin/sh\nexit 1\n")
                setExecutable(true)
            }

            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "remote", "add", "origin", fetchBare.absolutePath)
            runRealGit(workspace, "push", "-u", "origin", "main")
            runRealGit(workspace, "push", pushBare1.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", pushBare2.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "remote", "set-url", "--push", "origin", pushBare1.absolutePath)
            runRealGit(workspace, "remote", "set-url", "--add", "--push", "origin", pushBare2.absolutePath)

            commitAndPushFromClone(root, fetchBare, "fetch-clone", "fetch.txt", "f\n", "fetch-only")
            commitAndPushFromClone(root, pushBare1, "push1-clone", "p1.txt", "1\n", "push1-only")
            commitAndPushFromClone(root, pushBare2, "push2-clone", "p2.txt", "2\n", "push2-only")

            File(workspace, "ours.txt").writeText("ours\n")
            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(
                profile = profile,
                commitMessage = "ours: preserved local commit",
            )
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Ambiguous multi-pushurl rejection must exit non-zero:\n$output", 1, exitCode)
            assertFalse("Must NOT report recovery when multiple push URLs rejected:\n$output", output.contains("ORQEN_PUSH_RECOVERED=1"))
            val workspaceLog = runRealGit(workspace, "log", "--format=%s")
            assertTrue("Local commit must be preserved:\n$workspaceLog", workspaceLog.contains("ours: preserved local commit"))
            assertFalse("Must not integrate fetch-only:\n$workspaceLog", workspaceLog.contains("fetch-only"))
            assertFalse("Must not arbitrarily integrate push1-only:\n$workspaceLog", workspaceLog.contains("push1-only"))
            assertFalse("Must not arbitrarily integrate push2-only:\n$workspaceLog", workspaceLog.contains("push2-only"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun formatExactFetchUrlConfig_escapesQuotesAndBackslashesAndRejectsControlChars() {
        val token = GitHubCliGitAuth.createExactFetchAliasToken()
        assertTrue(token.startsWith("orqen-exact-fetch-"))
        assertTrue(token.endsWith("://target"))

        val formatted = GitHubCliGitAuth.formatExactFetchUrlConfig(
            exactUrl = """/tmp/dir "a"\b=1#2/repo.git""",
            aliasToken = token,
        )
        assertEquals(
            "[url \"/tmp/dir \\\"a\\\"\\\\b=1#2/repo.git\"]\n\tinsteadOf = $token\n",
            formatted,
        )
        assertEquals(null, GitHubCliGitAuth.formatExactFetchUrlConfig("https://github.com/a/b\ninjected", token))
        assertEquals(null, GitHubCliGitAuth.formatExactFetchUrlConfig("", token))
    }

    @Test
    fun localFirstGitEngine_nonFastForwardRecovery_pushInsteadOfWithMatchingInsteadOf_fetchesRejectingRepoNotRewrittenRepo() = runBlocking {
        val root = Files.createTempDirectory("orqen-nff-pushinsteadof-vs-insteadof-engine").toFile()
        try {
            val repoB = createBareRepo(File(root, "repo_b.git"))
            val repoC = createBareRepo(File(root, "repo_c.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "push", repoB.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", repoC.absolutePath, "main:refs/heads/main")

            // origin uses an alias rewritten by pushInsteadOf -> repoB, while a separate insteadOf
            // rule matches repoB -> repoC. Passing repoB literally to `git fetch` would rewrite
            // repoB to repoC and integrate commits from the wrong repository.
            runRealGit(workspace, "remote", "add", "origin", "alias://team/app.git")
            runRealGit(workspace, "config", "url.${repoB.absolutePath}.pushInsteadOf", "alias://team/app.git")
            runRealGit(workspace, "config", "url.${repoC.absolutePath}.insteadOf", repoB.absolutePath)

            commitAndPushFromClone(root, repoB, "clone-b", "from_b.txt", "b\n", "repo-b: rejecting push repo commit")
            commitAndPushFromClone(root, repoC, "clone-c", "from_c.txt", "c\n", "repo-c: unrelated insteadOf repo commit")

            File(workspace, "ours.txt").writeText("ours\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "ours: local change")

            val engine = LocalFirstGitEngine(workspace)
            val result = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertTrue("Expected recovery against repoB without re-applying insteadOf->repoC: ${result.message} / ${result.errorDetails}", result.success)

            val workspaceLog = runRealGit(workspace, "log", "--format=%s")
            val repoBLog = runRealGit(repoB, "log", "--format=%s", "refs/heads/main")
            assertTrue("Workspace must integrate repoB commit:\n$workspaceLog", workspaceLog.contains("repo-b: rejecting push repo commit"))
            assertTrue("Workspace must keep local commit:\n$workspaceLog", workspaceLog.contains("ours: local change"))
            assertFalse("Workspace MUST NOT integrate repoC commit via second insteadOf rewrite:\n$workspaceLog", workspaceLog.contains("repo-c: unrelated insteadOf repo commit"))
            assertTrue("repoB must contain both its commit and ours:\n$repoBLog", repoBLog.contains("repo-b: rejecting push repo commit") && repoBLog.contains("ours: local change"))
            assertFalse("repoB MUST NOT receive repoC's unrelated commit:\n$repoBLog", repoBLog.contains("repo-c: unrelated insteadOf repo commit"))
            assertTrue(File(workspace, "from_b.txt").exists())
            assertFalse(File(workspace, "from_c.txt").exists())
            val leftoverTempConfigs = File(workspace, ".git").listFiles().orEmpty().filter { it.name.startsWith("orqen-exact-fetch-") }
            assertTrue("No temporary exact-fetch gitconfig files should remain: $leftoverTempConfigs", leftoverTempConfigs.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun localFirstGitEngine_nonFastForwardRecovery_chainedInsteadOfAndEqualsInPath_fetchesExactRejectingRepo() = runBlocking {
        val root = Files.createTempDirectory("orqen-nff-chained-insteadof-eq").toFile()
        try {
            val repoA = createBareRepo(File(root, "repo_a.git"))
            val repoB = createBareRepo(File(root, "repo=b #1.git"))
            val repoC = createBareRepo(File(root, "repo_c.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "push", repoA.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", repoB.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", repoC.absolutePath, "main:refs/heads/main")

            // Chained insteadOf rules: origin=repoA -> repoB (applied once on push), while a
            // separate insteadOf maps repoB -> repoC. Also exercises `=`, space, and `#` in path.
            runRealGit(workspace, "remote", "add", "origin", repoA.absolutePath)
            runRealGit(workspace, "config", "url.${repoB.absolutePath}.insteadOf", repoA.absolutePath)
            runRealGit(workspace, "config", "url.${repoC.absolutePath}.insteadOf", repoB.absolutePath)

            commitAndPushFromClone(root, repoB, "clone-b", "b_eq.txt", "b\n", "repo-b-eq: expected commit")
            commitAndPushFromClone(root, repoC, "clone-c", "c_wrong.txt", "c\n", "repo-c-wrong: chained insteadOf commit")

            File(workspace, "ours.txt").writeText("ours\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "ours: local eq change")

            val engine = LocalFirstGitEngine(workspace)
            val result = engine.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertTrue("Expected recovery against repo=b #1.git to succeed: ${result.message} / ${result.errorDetails}", result.success)

            val repoBLog = runRealGit(repoB, "log", "--format=%s", "refs/heads/main")
            assertTrue(repoBLog.contains("repo-b-eq: expected commit"))
            assertTrue(repoBLog.contains("ours: local eq change"))
            assertFalse(repoBLog.contains("repo-c-wrong: chained insteadOf commit"))
            assertTrue(File(workspace, "b_eq.txt").exists())
            assertFalse(File(workspace, "c_wrong.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_nonFastForwardRecovery_pushInsteadOfWithMatchingInsteadOf_fetchesRejectingRepoNotRewrittenRepo() {
        val root = Files.createTempDirectory("orqen-guest-nff-pushinsteadof-vs-insteadof").toFile()
        try {
            val repoB = createBareRepo(File(root, "repo=b #guest.git"))
            val repoC = createBareRepo(File(root, "repo_c.git"))
            val workspace = File(root, "workspace").apply { mkdirs() }
            val fakeHome = File(root, "home").apply { mkdirs() }
            val markerFile = File(root, "gh-was-called")
            val fakeGh = File(root, "fake-gh").apply {
                writeText(
                    """
                    #!/bin/sh
                    touch '${markerFile.absolutePath}'
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }

            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "push", repoB.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", repoC.absolutePath, "main:refs/heads/main")

            // pushInsteadOf rewrites alias -> repoB, while another insteadOf matches repoB -> repoC.
            runRealGit(workspace, "remote", "add", "origin", "alias://team/guest-app.git")
            runRealGit(workspace, "config", "url.${repoB.absolutePath}.pushInsteadOf", "alias://team/guest-app.git")
            runRealGit(workspace, "config", "url.${repoC.absolutePath}.insteadOf", repoB.absolutePath)

            commitAndPushFromClone(root, repoB, "clone-b", "from_b.txt", "b\n", "repo-b: guest rejecting push commit")
            commitAndPushFromClone(root, repoC, "clone-c", "from_c.txt", "c\n", "repo-c: guest wrong insteadOf commit")

            File(workspace, "ours.txt").writeText("ours via guest script\n")
            val profile = GitHubCliAuthProfile(
                ghExecutablePath = fakeGh.absolutePath,
                homeDir = fakeHome.absolutePath,
                expectedLogin = "EnJirad",
            )
            val script = GitHubCliGitAuth.buildGuestPushScript(
                profile = profile,
                commitMessage = "ours: guest no-rewrite commit",
            )
            val (exitCode, output) = runShellScript(workspace, script)

            assertEquals("Guest push recovery should fetch repoB without re-applying insteadOf->repoC:\n$output", 0, exitCode)
            assertFalse("gh must NEVER be called for non-GitHub rejecting push target", markerFile.exists())
            assertTrue("Expected recovery marker:\n$output", output.contains("ORQEN_PUSH_RECOVERED=1"))

            val workspaceLog = runRealGit(workspace, "log", "--format=%s")
            val repoBLog = runRealGit(repoB, "log", "--format=%s", "refs/heads/main")
            assertTrue("Workspace must integrate repoB commit:\n$workspaceLog", workspaceLog.contains("repo-b: guest rejecting push commit"))
            assertTrue("Workspace must keep guest commit:\n$workspaceLog", workspaceLog.contains("ours: guest no-rewrite commit"))
            assertFalse("Workspace MUST NOT integrate repoC commit:\n$workspaceLog", workspaceLog.contains("repo-c: guest wrong insteadOf commit"))
            assertTrue("repoB must contain both its commit and ours:\n$repoBLog", repoBLog.contains("repo-b: guest rejecting push commit") && repoBLog.contains("ours: guest no-rewrite commit"))
            assertFalse("repoB MUST NOT receive repoC's commit:\n$repoBLog", repoBLog.contains("repo-c: guest wrong insteadOf commit"))
            assertTrue(File(workspace, "from_b.txt").exists())
            assertFalse(File(workspace, "from_c.txt").exists())
            val leftoverTempConfigs = File(workspace, ".git").listFiles().orEmpty().filter { it.name.startsWith("orqen-exact-fetch-") }
            assertTrue("No temporary exact-fetch gitconfig files should remain: $leftoverTempConfigs", leftoverTempConfigs.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun resolveRejectingPushEndpoint_distinguishesOrRefusesPushUrlsDifferingOnlyBySshUsername() {
        val scpMulti = "alice@git.example.test:repo.git\nbob@git.example.test:repo.git\n"

        // 1. Anonymized SCP output matching two distinct SSH usernames -> MUST refuse (null), never pick alice@.
        val anonymizedScpOut = """
            To git.example.test:repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'git.example.test:repo.git'
        """.trimIndent()
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(scpMulti, anonymizedScpOut),
        )

        // 2. Anonymized `To` line + user-preserving `failed to push some refs to 'bob@...'` -> MUST pick bob@.
        val bobFailedToScpOut = """
            Permission denied (publickey).
            fatal: Could not read from remote repository.
            To git.example.test:repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'bob@git.example.test:repo.git'
        """.trimIndent()
        val bobScpEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(scpMulti, bobFailedToScpOut)
        assertTrue("Expected bob@ SCP endpoint to resolve uniquely", bobScpEndpoint != null)
        assertEquals("bob@git.example.test:repo.git", bobScpEndpoint!!.fetchUrl)

        // 3. Explicit username in `To` line -> MUST pick bob@.
        val bobDirectToOut = """
            To bob@git.example.test:repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'bob@git.example.test:repo.git'
        """.trimIndent()
        val bobDirectEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(scpMulti, bobDirectToOut)
        assertTrue(bobDirectEndpoint != null)
        assertEquals("bob@git.example.test:repo.git", bobDirectEndpoint!!.fetchUrl)

        // 4. Both SSH users rejected with identical anonymized `To` sections -> MUST refuse (null).
        val bothAnonScpOut = """
            To git.example.test:repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'git.example.test:repo.git'
            To git.example.test:repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'git.example.test:repo.git'
        """.trimIndent()
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(scpMulti, bothAnonScpOut),
        )

        // 5. Distinct ssh:// usernames: anonymized -> null; user-preserving -> exact user.
        val sshSchemeMulti = "ssh://alice@git.example.test:2222/repo.git\nssh://bob@git.example.test:2222/repo.git\n"
        val anonymizedSshSchemeOut = """
            To ssh://git.example.test:2222/repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'ssh://git.example.test:2222/repo.git'
        """.trimIndent()
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(sshSchemeMulti, anonymizedSshSchemeOut),
        )
        val bobSshSchemeOut = """
            To ssh://git.example.test:2222/repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'ssh://bob@GIT.EXAMPLE.TEST:2222/repo.git'
        """.trimIndent()
        val bobSshEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(sshSchemeMulti, bobSshSchemeOut)
        assertTrue(bobSshEndpoint != null)
        assertEquals("ssh://bob@git.example.test:2222/repo.git", bobSshEndpoint!!.fetchUrl)

        // 6. Explicit SSH user vs implicit/default SSH user (no username): anonymized output is ambiguous -> null.
        val userVsDefaultMulti = "alice@git.example.test:repo.git\ngit.example.test:repo.git\n"
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(userVsDefaultMulti, anonymizedScpOut),
        )
        val aliceExplicitOut = """
            To git.example.test:repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'alice@git.example.test:repo.git'
        """.trimIndent()
        val aliceExplicitEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(userVsDefaultMulti, aliceExplicitOut)
        assertTrue(aliceExplicitEndpoint != null)
        assertEquals("alice@git.example.test:repo.git", aliceExplicitEndpoint!!.fetchUrl)

        // 7. Distinct non-GitHub HTTPS users: anonymized -> null; user-preserving -> exact user.
        val httpsUserMulti = "https://alice:pw1@git.example.test/team/repo.git\nhttps://bob:pw2@git.example.test/team/repo.git\n"
        val anonHttpsOut = """
            To https://git.example.test/team/repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'https://git.example.test/team/repo.git'
        """.trimIndent()
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint(httpsUserMulti, anonHttpsOut),
        )
        val bobHttpsOut = """
            To https://git.example.test/team/repo.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'https://bob@git.example.test/team/repo.git'
        """.trimIndent()
        val bobHttpsEndpoint = GitHubCliGitAuth.resolveRejectingPushEndpoint(httpsUserMulti, bobHttpsOut)
        assertTrue(bobHttpsEndpoint != null)
        assertEquals("https://bob:pw2@git.example.test/team/repo.git", bobHttpsEndpoint!!.fetchUrl)

        // 8. Conflicting explicit SSH username against a single configured push URL -> null.
        assertEquals(
            null,
            GitHubCliGitAuth.resolveRejectingPushEndpoint("alice@git.example.test:repo.git\n", bobDirectToOut),
        )
    }

    @Test
    fun localFirstGitEngine_nonFastForwardRecovery_distinctSshUsers_refusesAmbiguousAndTargetsExactUser() = runBlocking {
        // Case A: Anonymized output with distinct SSH users -> MUST refuse recovery (never fetch alice@).
        val repoA = createTempRepoWithCommit("https://github.com/EnJirad/Upstream.git")
        try {
            runRealGit(repoA, "remote", "set-url", "--push", "origin", "alice@git.example.test:repo.git")
            runRealGit(repoA, "remote", "set-url", "--add", "--push", "origin", "bob@git.example.test:repo.git")
            val capturedFetchArgs = mutableListOf<List<String>>()
            val headBefore = runRealGit(repoA, "rev-parse", "HEAD").trim()
            val engineA = LocalFirstGitEngine(
                workspaceDir = repoA,
                gitCommandRunner = hybridGitRunner(repoA) { args, _ ->
                    when {
                        "push" in args -> Result.failure(
                            IllegalStateException(
                                "To git.example.test:repo.git\n" +
                                    " ! [rejected]        main -> main (fetch first)\n" +
                                    "error: failed to push some refs to 'git.example.test:repo.git'",
                            ),
                        )
                        "fetch" in args -> {
                            capturedFetchArgs += args
                            Result.failure(IllegalStateException("fetch-must-not-run"))
                        }
                        else -> null
                    }
                },
            )
            val resultA = engineA.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertFalse("Ambiguous anonymized SSH pushurls must not recover", resultA.success)
            assertEquals(GitPushFailureKind.NON_FAST_FORWARD, resultA.failureKind)
            assertTrue("Fetch must NEVER run when distinct SSH usernames collide after anonymization: $capturedFetchArgs", capturedFetchArgs.isEmpty())
            assertEquals(headBefore, runRealGit(repoA, "rev-parse", "HEAD").trim())
        } finally {
            repoA.deleteRecursively()
        }

        // Case B: User-preserving `failed to push some refs to 'bob@...'` -> MUST fetch ONLY bob@ (never alice@).
        val repoB = createTempRepoWithCommit("https://github.com/EnJirad/Upstream.git")
        try {
            runRealGit(repoB, "remote", "set-url", "--push", "origin", "alice@git.example.test:repo.git")
            runRealGit(repoB, "remote", "set-url", "--add", "--push", "origin", "bob@git.example.test:repo.git")
            val capturedConfigs = mutableListOf<String>()
            val engineB = LocalFirstGitEngine(
                workspaceDir = repoB,
                gitCommandRunner = hybridGitRunner(repoB) { args, _ ->
                    when {
                        "push" in args -> Result.failure(
                            IllegalStateException(
                                "Permission denied (publickey).\n" +
                                    "fatal: Could not read from remote repository.\n" +
                                    "To git.example.test:repo.git\n" +
                                    " ! [rejected]        main -> main (fetch first)\n" +
                                    "error: failed to push some refs to 'bob@git.example.test:repo.git'",
                            ),
                        )
                        "fetch" in args -> {
                            args.firstOrNull { it.startsWith("include.path=") }
                                ?.removePrefix("include.path=")
                                ?.let(::File)
                                ?.let { cfg -> capturedConfigs += cfg.readText() }
                            Result.failure(IllegalStateException("stop-after-capturing-fetch"))
                        }
                        else -> null
                    }
                },
            )
            engineB.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))
            assertEquals("Expected exactly one recovery fetch attempt", 1, capturedConfigs.size)
            assertTrue("Exact-fetch config must target bob@:\n${capturedConfigs.single()}", capturedConfigs.single().contains("[url \"bob@git.example.test:repo.git\"]"))
            assertFalse("Exact-fetch config must NEVER target alice@:\n${capturedConfigs.single()}", capturedConfigs.single().contains("alice@"))
        } finally {
            repoB.deleteRecursively()
        }

        // Case C: Real Git + core.sshCommand routing alice@ (diverged) and bob@ (diverged) to distinct repos ->
        // MUST NEVER integrate alice@'s commits into workspace or bob@.
        val rootC = Files.createTempDirectory("orqen-engine-nff-real-ssh-users").toFile()
        try {
            val bareAlice = createBareRepo(File(rootC, "alice.git"))
            val bareBob = createBareRepo(File(rootC, "bob.git"))
            val workspace = File(rootC, "workspace").apply { mkdirs() }
            val fakeSsh = File(rootC, "fake-ssh.sh").apply {
                writeText(
                    """
                    #!/bin/sh
                    _target=""
                    _cmd=""
                    for _a in "${'$'}@"; do
                      case "${'$'}_a" in
                        *@*) _target="${'$'}_a" ;;
                      esac
                      _cmd="${'$'}_a"
                    done
                    case "${'$'}_target" in
                      alice@*)
                        case "${'$'}_cmd" in
                          *git-receive-pack*) echo "Permission denied (publickey)." >&2; exit 1 ;;
                          *git-upload-pack*) exec git-upload-pack '${bareAlice.absolutePath}' ;;
                        esac
                        ;;
                      bob@*)
                        case "${'$'}_cmd" in
                          *git-receive-pack*) exec git-receive-pack '${bareBob.absolutePath}' ;;
                          *git-upload-pack*) exec git-upload-pack '${bareBob.absolutePath}' ;;
                        esac
                        ;;
                    esac
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }

            initEmptyRepo(workspace)
            File(workspace, "base.txt").writeText("base\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "base: shared")
            runRealGit(workspace, "push", bareAlice.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "push", bareBob.absolutePath, "main:refs/heads/main")
            runRealGit(workspace, "remote", "add", "origin", bareAlice.absolutePath)
            runRealGit(workspace, "remote", "set-url", "--push", "origin", "alice@example.test:repo.git")
            runRealGit(workspace, "remote", "set-url", "--add", "--push", "origin", "bob@example.test:repo.git")
            runRealGit(workspace, "config", "core.sshCommand", fakeSsh.absolutePath)

            commitAndPushFromClone(rootC, bareAlice, "clone-alice", "alice.txt", "a\n", "alice-repo: wrong ssh user commit")
            commitAndPushFromClone(rootC, bareBob, "clone-bob", "bob.txt", "b\n", "bob-repo: rejecting ssh user commit")

            File(workspace, "ours.txt").writeText("ours\n")
            runRealGit(workspace, "add", "-A")
            runRealGit(workspace, "commit", "-m", "ours: local ssh commit")

            val engineC = LocalFirstGitEngine(workspace)
            engineC.pushLocalCommits(GitPushAuthorizationPolicy(explicitUserApproval = true))

            val wsLog = runRealGit(workspace, "log", "--format=%s")
            val bobLog = runRealGit(bareBob, "log", "--format=%s", "refs/heads/main")
            assertTrue("Workspace must keep local commit:\n$wsLog", wsLog.contains("ours: local ssh commit"))
            assertFalse("Workspace MUST NOT integrate alice@ repo commit:\n$wsLog", wsLog.contains("alice-repo: wrong ssh user commit"))
            assertFalse("bob@ repo MUST NOT receive alice@ repo commit:\n$bobLog", bobLog.contains("alice-repo: wrong ssh user commit"))
        } finally {
            rootC.deleteRecursively()
        }
    }

    @Test
    fun guestPushScript_nonFastForwardRecovery_distinctSshUsers_refusesAmbiguousAndTargetsExactUser() {
        val root = Files.createTempDirectory("orqen-guest-nff-ssh-users").toFile()
        try {
            val realGitPath = ProcessBuilder("/bin/sh", "-c", "command -v git")
                .redirectErrorStream(true)
                .start()
                .let { proc ->
                    val p = proc.inputStream.bufferedReader().readText().trim()
                    proc.waitFor()
                    p.ifBlank { "/usr/bin/git" }
                }

            // Case A: Anonymized output across alice@ and bob@ -> MUST refuse recovery and NEVER invoke git fetch.
            run {
                val caseRoot = File(root, "case-anon").apply { mkdirs() }
                val binDir = File(caseRoot, "bin").apply { mkdirs() }
                val fakeHome = File(caseRoot, "home").apply { mkdirs() }
                val workspace = File(caseRoot, "workspace").apply { mkdirs() }
                val fetchLog = File(caseRoot, "fetch.log")

                val fakeGh = File(binDir, "gh").apply {
                    writeText("#!/bin/sh\nexit 1\n")
                    setExecutable(true)
                }
                File(binDir, "git").apply {
                    writeText(
                        """
                        #!/bin/sh
                        for _arg in "${'$'}@"; do
                          if [ "${'$'}_arg" = "push" ]; then
                            printf '%s\n' "To git.example.test:repo.git"
                            printf '%s\n' " ! [rejected]        main -> main (fetch first)"
                            printf '%s\n' "error: failed to push some refs to 'git.example.test:repo.git'"
                            exit 1
                          fi
                          if [ "${'$'}_arg" = "fetch" ]; then
                            printf '%s\n' "${'$'}*" >> '${fetchLog.absolutePath}'
                            exit 1
                          fi
                        done
                        exec '$realGitPath' "${'$'}@"
                        """.trimIndent() + "\n",
                    )
                    setExecutable(true)
                }

                initEmptyRepo(workspace)
                File(workspace, "base.txt").writeText("base\n")
                runRealGit(workspace, "add", "-A")
                runRealGit(workspace, "commit", "-m", "base: shared")
                runRealGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/Upstream.git")
                runRealGit(workspace, "remote", "set-url", "--push", "origin", "alice@git.example.test:repo.git")
                runRealGit(workspace, "remote", "set-url", "--add", "--push", "origin", "bob@git.example.test:repo.git")
                File(workspace, "ours.txt").writeText("ours\n")

                val script = GitHubCliGitAuth.buildGuestPushScript(
                    profile = GitHubCliAuthProfile(
                        ghExecutablePath = fakeGh.absolutePath,
                        homeDir = fakeHome.absolutePath,
                        expectedLogin = "EnJirad",
                    ),
                    commitMessage = "ours: preserved anon ssh",
                )
                val (exitCode, output) = runShellScript(workspace, script)
                assertEquals("Ambiguous anonymized SSH pushurls must fail without recovering:\n$output", 1, exitCode)
                assertFalse("Must NOT attempt fetch when distinct SSH users collide after anonymization", fetchLog.exists())
                assertFalse("Must NOT emit recovery marker:\n$output", output.contains("ORQEN_PUSH_RECOVERY=non-fast-forward"))
                val wsLog = runRealGit(workspace, "log", "--format=%s")
                assertTrue("Local commit must be preserved:\n$wsLog", wsLog.contains("ours: preserved anon ssh"))
            }

            // Case B: User-preserving `failed to push some refs to 'bob@...'` -> MUST fetch bob@ (never alice@).
            run {
                val caseRoot = File(root, "case-bob").apply { mkdirs() }
                val binDir = File(caseRoot, "bin").apply { mkdirs() }
                val fakeHome = File(caseRoot, "home").apply { mkdirs() }
                val workspace = File(caseRoot, "workspace").apply { mkdirs() }
                val capturedCfg = File(caseRoot, "captured-exact-fetch.cfg")

                val fakeGh = File(binDir, "gh").apply {
                    writeText("#!/bin/sh\nexit 1\n")
                    setExecutable(true)
                }
                File(binDir, "git").apply {
                    writeText(
                        """
                        #!/bin/sh
                        _is_push=0
                        _is_fetch=0
                        _inc=""
                        for _arg in "${'$'}@"; do
                          case "${'$'}_arg" in
                            push) _is_push=1 ;;
                            fetch) _is_fetch=1 ;;
                            include.path=*) _inc=${'$'}{_arg#include.path=} ;;
                          esac
                        done
                        if [ "${'$'}_is_push" = "1" ]; then
                          printf '%s\n' "Permission denied (publickey)."
                          printf '%s\n' "To git.example.test:repo.git"
                          printf '%s\n' " ! [rejected]        main -> main (fetch first)"
                          printf '%s\n' "error: failed to push some refs to 'bob@git.example.test:repo.git'"
                          exit 1
                        fi
                        if [ "${'$'}_is_fetch" = "1" ]; then
                          if [ -n "${'$'}_inc" ] && [ -f "${'$'}_inc" ]; then
                            cat "${'$'}_inc" > '${capturedCfg.absolutePath}'
                          fi
                          exit 1
                        fi
                        exec '$realGitPath' "${'$'}@"
                        """.trimIndent() + "\n",
                    )
                    setExecutable(true)
                }

                initEmptyRepo(workspace)
                File(workspace, "base.txt").writeText("base\n")
                runRealGit(workspace, "add", "-A")
                runRealGit(workspace, "commit", "-m", "base: shared")
                runRealGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/Upstream.git")
                runRealGit(workspace, "remote", "set-url", "--push", "origin", "alice@git.example.test:repo.git")
                runRealGit(workspace, "remote", "set-url", "--add", "--push", "origin", "bob@git.example.test:repo.git")
                File(workspace, "ours.txt").writeText("ours\n")

                val script = GitHubCliGitAuth.buildGuestPushScript(
                    profile = GitHubCliAuthProfile(
                        ghExecutablePath = fakeGh.absolutePath,
                        homeDir = fakeHome.absolutePath,
                        expectedLogin = "EnJirad",
                    ),
                    commitMessage = "ours: target bob",
                )
                val (exitCode, output) = runShellScript(workspace, script)
                assertEquals("Expected script to exit 1 after stubbed fetch:\n$output", 1, exitCode)
                assertTrue("Expected exact-fetch config to be captured:\n$output", capturedCfg.exists())
                val cfgText = capturedCfg.readText()
                assertTrue("Guest recovery fetch must target bob@:\n$cfgText", cfgText.contains("[url \"bob@git.example.test:repo.git\"]"))
                assertFalse("Guest recovery fetch must NEVER target alice@:\n$cfgText", cfgText.contains("alice@"))
            }

            // Case C: Real Git + core.sshCommand routing alice@ and bob@ to distinct bare repos (both diverged) ->
            // guest script MUST refuse ambiguous dual rejection and integrate neither repository.
            run {
                val caseRoot = File(root, "case-real-ssh").apply { mkdirs() }
                val bareAlice = createBareRepo(File(caseRoot, "alice.git"))
                val bareBob = createBareRepo(File(caseRoot, "bob.git"))
                val workspace = File(caseRoot, "workspace").apply { mkdirs() }
                val fakeHome = File(caseRoot, "home").apply { mkdirs() }
                val fakeGh = File(caseRoot, "fake-gh").apply {
                    writeText("#!/bin/sh\nexit 1\n")
                    setExecutable(true)
                }
                val fakeSsh = File(caseRoot, "fake-ssh.sh").apply {
                    writeText(
                        """
                        #!/bin/sh
                        _target=""
                        _cmd=""
                        for _a in "${'$'}@"; do
                          case "${'$'}_a" in
                            *@*) _target="${'$'}_a" ;;
                          esac
                          _cmd="${'$'}_a"
                        done
                        case "${'$'}_target" in
                          alice@*) _repo='${bareAlice.absolutePath}' ;;
                          bob@*) _repo='${bareBob.absolutePath}' ;;
                          *) exit 1 ;;
                        esac
                        case "${'$'}_cmd" in
                          *git-receive-pack*) exec git-receive-pack "${'$'}_repo" ;;
                          *git-upload-pack*) exec git-upload-pack "${'$'}_repo" ;;
                          *) exit 1 ;;
                        esac
                        """.trimIndent() + "\n",
                    )
                    setExecutable(true)
                }

                initEmptyRepo(workspace)
                File(workspace, "base.txt").writeText("base\n")
                runRealGit(workspace, "add", "-A")
                runRealGit(workspace, "commit", "-m", "base: shared")
                runRealGit(workspace, "push", bareAlice.absolutePath, "main:refs/heads/main")
                runRealGit(workspace, "push", bareBob.absolutePath, "main:refs/heads/main")
                runRealGit(workspace, "remote", "add", "origin", bareAlice.absolutePath)
                runRealGit(workspace, "remote", "set-url", "--push", "origin", "alice@example.test:repo.git")
                runRealGit(workspace, "remote", "set-url", "--add", "--push", "origin", "bob@example.test:repo.git")
                runRealGit(workspace, "config", "core.sshCommand", fakeSsh.absolutePath)

                commitAndPushFromClone(caseRoot, bareAlice, "clone-alice", "alice.txt", "a\n", "alice-repo: remote commit")
                commitAndPushFromClone(caseRoot, bareBob, "clone-bob", "bob.txt", "b\n", "bob-repo: remote commit")

                File(workspace, "ours.txt").writeText("ours\n")
                val script = GitHubCliGitAuth.buildGuestPushScript(
                    profile = GitHubCliAuthProfile(
                        ghExecutablePath = fakeGh.absolutePath,
                        homeDir = fakeHome.absolutePath,
                        expectedLogin = "EnJirad",
                    ),
                    commitMessage = "ours: real ssh preserved",
                )
                val (exitCode, output) = runShellScript(workspace, script)
                assertEquals("Dual SSH rejection must exit non-zero without arbitrary recovery:\n$output", 1, exitCode)
                assertFalse("Must NOT report recovery:\n$output", output.contains("ORQEN_PUSH_RECOVERED=1"))
                val wsLog = runRealGit(workspace, "log", "--format=%s")
                assertTrue("Local commit must be preserved:\n$wsLog", wsLog.contains("ours: real ssh preserved"))
                assertFalse("Workspace must NOT integrate alice-repo:\n$wsLog", wsLog.contains("alice-repo: remote commit"))
                assertFalse("Workspace must NOT integrate bob-repo:\n$wsLog", wsLog.contains("bob-repo: remote commit"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    // --- Helpers ------------------------------------------------------------

    private fun createBareRepo(dir: File): File {
        dir.mkdirs()
        runRealGit(dir, "init", "--bare")
        runRealGit(dir, "symbolic-ref", "HEAD", "refs/heads/main")
        return dir
    }

    private fun commitAndPushFromClone(
        root: File,
        bareRemote: File,
        cloneName: String,
        fileName: String,
        content: String,
        message: String,
    ) {
        val cloneDir = File(root, cloneName)
        runRealGit(root, "clone", bareRemote.absolutePath, cloneDir.absolutePath)
        runRealGit(cloneDir, "config", "user.name", "Other Dev")
        runRealGit(cloneDir, "config", "user.email", "other@orqen.local")
        runRealGit(cloneDir, "config", "commit.gpgsign", "false")
        File(cloneDir, fileName).writeText(content)
        runRealGit(cloneDir, "add", "-A")
        runRealGit(cloneDir, "commit", "-m", message)
        runRealGit(cloneDir, "push", "origin", "main")
    }

    private fun initEmptyRepo(dir: File) {
        runRealGit(dir, "init")
        runRealGit(dir, "symbolic-ref", "HEAD", "refs/heads/main")
        runRealGit(dir, "config", "user.name", "Orqen Test")
        runRealGit(dir, "config", "user.email", "test@orqen.local")
        runRealGit(dir, "config", "commit.gpgsign", "false")
    }

    private fun createTempRepoWithCommit(remoteUrl: String): File {
        val dir = Files.createTempDirectory("orqen-gh-cli-auth-test").toFile()
        initEmptyRepo(dir)
        runRealGit(dir, "remote", "add", "origin", remoteUrl)
        File(dir, "README.md").writeText("# Test\n")
        runRealGit(dir, "add", "-A")
        runRealGit(dir, "commit", "-m", "feat: initial")
        return dir
    }

    private fun hybridGitRunner(
        dir: File,
        intercept: (args: List<String>, env: Map<String, String>) -> Result<String>?,
    ): (List<String>, Map<String, String>) -> Result<String> = { args, env ->
        intercept(args, env) ?: runCatching { runRealGit(dir, *args.toTypedArray(), extraEnv = env) }
    }

    private fun runRealGit(
        dir: File,
        vararg args: String,
        extraEnv: Map<String, String> = emptyMap(),
    ): String {
        val pb = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .redirectErrorStream(true)
        pb.environment().putAll(extraEnv)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) error("git ${args.joinToString(" ")} exited with $code: $out")
        return out
    }

    private fun runShellScript(dir: File, script: String): Pair<Int, String> {
        val proc = ProcessBuilder("/bin/sh", "-lc", script)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        return code to out
    }
}

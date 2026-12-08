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

    // --- Helpers ------------------------------------------------------------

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

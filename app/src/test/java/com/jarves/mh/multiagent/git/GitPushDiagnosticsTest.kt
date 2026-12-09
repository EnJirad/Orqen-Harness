package com.jarves.mh.multiagent.git

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the diagnosis of real `git push` rejections and the automatic, non-destructive
 * recovery from a non-fast-forward rejection.
 *
 * Regression context: the UI used to show only the last log line, which for every rejected
 * push is git's generic trailer ("error: failed to push some refs to '<url>'"), so the actual
 * cause printed above it was thrown away.
 */
class GitPushDiagnosticsTest {

    // --- Fixtures: verbatim git output -------------------------------------

    private val nonFastForwardOutput = """
        To https://github.com/EnJirad/Orgen.git
         ! [rejected]        main -> main (fetch first)
        error: failed to push some refs to 'https://github.com/EnJirad/Orgen.git'
        hint: Updates were rejected because the remote contains work that you do
        hint: not have locally. This is usually caused by another repository pushing
        hint: to the same ref. You may want to first integrate the remote changes
        hint: (e.g., 'git pull ...') before pushing again.
        hint: See the 'Note about fast-forwards' in 'git push --help' for details.
    """.trimIndent()

    private val authOutput = """
        remote: Invalid username or password.
        fatal: Authentication failed for 'https://github.com/EnJirad/Orgen.git/'
    """.trimIndent()

    private val workflowScopeOutput = """
        ! [remote rejected] main -> main (refusing to allow a Personal Access Token to create or update workflow `.github/workflows/android-build.yml` without `workflow` scope)
        error: failed to push some refs to 'https://github.com/EnJirad/Orqen-Harness.git'
    """.trimIndent()

    // --- Diagnosis ---------------------------------------------------------

    @Test
    fun nonFastForwardIsDiagnosedAsRecoverable() {
        val diagnosis = GitPushDiagnostics.diagnose(nonFastForwardOutput)
        assertEquals(GitPushFailureKind.NON_FAST_FORWARD, diagnosis.kind)
        assertTrue(diagnosis.autoRecoverable)
        assertTrue(GitPushDiagnostics.isNonFastForward(nonFastForwardOutput))
    }

    @Test
    fun highlightsSurfaceTheCauseAndNotTheGenericTrailer() {
        val highlights = GitPushDiagnostics.highlights(nonFastForwardOutput)
        assertTrue("expected at least one highlight", highlights.isNotEmpty())
        assertEquals("! [rejected]        main -> main (fetch first)", highlights.first())
        assertTrue(
            "generic trailer must not be the only thing reported",
            highlights.none { it.startsWith("error: failed to push some refs") },
        )
        assertTrue("hint boilerplate must be dropped", highlights.none { it.startsWith("hint:") })
    }

    @Test
    fun describeFailureAlwaysCarriesCauseAndRemedy() {
        val described = GitPushDiagnostics.describeFailure(nonFastForwardOutput)
        assertTrue(described.contains("non-fast-forward"))
        assertTrue("remedy must be present", described.contains("rebase"))
        assertTrue(described.contains("[rejected]"))
    }

    @Test
    fun authenticationFailureIsNotReportedAsRecoverable() {
        val diagnosis = GitPushDiagnostics.diagnose(authOutput)
        assertEquals(GitPushFailureKind.AUTHENTICATION, diagnosis.kind)
        assertFalse(diagnosis.autoRecoverable)
    }

    @Test
    fun missingWorkflowScopeWinsOverGenericAuthWording() {
        // The rejection mentions both a token and generic phrases; scope must be the headline
        // because it needs a different fix than a wrong password.
        val diagnosis = GitPushDiagnostics.diagnose(workflowScopeOutput)
        assertEquals(GitPushFailureKind.WORKFLOW_SCOPE, diagnosis.kind)
    }

    @Test
    fun pushProtectionSecretIsClassifiedAndNeverAutoRecovered() {
        val output = """
            remote: error: GH013: Repository rule violations found for refs/heads/main.
            remote: - GITHUB PUSH PROTECTION
            remote:   —————————————————————————————————————————
            remote:    Push cannot contain secrets
            remote:
            error: failed to push some refs to 'https://github.com/EnJirad/Orqen-Harness.git'
        """.trimIndent()
        val diagnosis = GitPushDiagnostics.diagnose(output)
        assertEquals(GitPushFailureKind.SECRET_SCANNING, diagnosis.kind)
        assertFalse("secret-scanning rejection must never auto-recover", diagnosis.autoRecoverable)
        assertFalse("secret-scanning is not a branch-protection issue", diagnosis.requiresGitHubConnect)
        assertTrue(
            "remedy must tell the user to revoke and rewrite, not bypass",
            diagnosis.remedy.contains("เพิกถอน") && diagnosis.remedy.contains("ประวัติ"),
        )

        // `GH013` also prints the branch-protection "rule violations" trailer; secret scanning
        // must still win because it is the more specific and more dangerous cause.
        val ruleViolationOnly = """
            remote: error: GH013: push declined due to repository rule violations.
            remote: GITHUB PUSH PROTECTION
        """.trimIndent()
        assertEquals(
            GitPushFailureKind.SECRET_SCANNING,
            GitPushDiagnostics.diagnose(ruleViolationOnly).kind,
        )
        assertEquals(
            GitPushFailureKind.SECRET_SCANNING,
            GitPushDiagnostics.diagnoseWithScriptMarkers(ruleViolationOnly).kind,
        )

        // Secret-scanning failure must never prompt GitHub Connect (for manual or auto push).
        val githubRemote = GitRemoteClassification.SupportedGitHubHttps(
            host = "github.com",
            ownerRepo = "EnJirad/Orqen-Harness",
            sanitizedUrl = "https://github.com/EnJirad/Orqen-Harness.git",
        )
        for (isAutoPush in listOf(false, true)) {
            val prompt = GitHubCliGitAuth.resolvePushPromptState(
                isAutoPush = isAutoPush,
                remoteClassification = githubRemote,
                diagnosis = diagnosis,
                localCommitSha = "06e576d",
            )
            assertFalse("secret-scanning must not show connect dialog", prompt.visible)
            assertFalse("secret-scanning must not offer connect action", prompt.showConnectGitHubAction)
            assertEquals(GitPushAuthOutcome.NONE, prompt.outcome)
        }

        // Any leaked GitHub token in raw push output must be redacted in describeFailure.
        val fakeToken = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"
        val leakyOutput = """
            remote: error: GH013: Push cannot contain secrets ($fakeToken)
            error: failed to push some refs to 'https://github.com/EnJirad/Orqen-Harness.git'
        """.trimIndent()
        val described = GitPushDiagnostics.describeFailure(leakyOutput)
        assertFalse("describeFailure must scrub leaked tokens", described.contains(fakeToken))
        assertTrue("describeFailure must keep secret-scanning diagnosis", described.contains("Push Protection"))
    }

    @Test
    fun unrelatedHistoriesAreNotAutoMerged() {
        val diagnosis = GitPushDiagnostics.diagnose(
            "fatal: refusing to merge unrelated histories\n" +
                "error: failed to push some refs to 'https://github.com/EnJirad/Orgen.git'",
        )
        assertEquals(GitPushFailureKind.UNRELATED_HISTORIES, diagnosis.kind)
        assertFalse("merging unrelated histories must never be automatic", diagnosis.autoRecoverable)
    }

    @Test
    fun remainingKindsAreClassified() {
        assertEquals(
            GitPushFailureKind.PROTECTED_BRANCH,
            GitPushDiagnostics.diagnose(
                "remote: error: GH006: Protected branch update failed for refs/heads/main.",
            ).kind,
        )
        assertEquals(
            GitPushFailureKind.LARGE_FILE,
            GitPushDiagnostics.diagnose(
                "remote: error: GH001: Large files detected. File app-debug.apk is 120.00 MB; " +
                    "this exceeds GitHub's file size limit of 100.00 MB",
            ).kind,
        )
        assertEquals(
            GitPushFailureKind.REMOTE_NOT_FOUND,
            GitPushDiagnostics.diagnose(
                "remote: Repository not found.\nfatal: repository 'https://github.com/x/y.git/' not found",
            ).kind,
        )
        assertEquals(
            GitPushFailureKind.NETWORK,
            GitPushDiagnostics.diagnose("fatal: unable to access 'https://github.com/x/y.git/': Could not resolve host: github.com").kind,
        )
        assertEquals(
            GitPushFailureKind.UNKNOWN,
            GitPushDiagnostics.diagnose("error: failed to push some refs to 'somewhere'").kind,
        )
    }

    @Test
    fun emptyOutputDoesNotCrash() {
        assertEquals(GitPushFailureKind.UNKNOWN, GitPushDiagnostics.diagnose("").kind)
        assertTrue(GitPushDiagnostics.highlights("").isEmpty())
        assertTrue(GitPushDiagnostics.describeFailure("").isNotBlank())
    }

    @Test
    fun scriptMarkersOverrideTheVaguerGitCause() {
        // The scripts do the recovery themselves, so a reference they refuse must win over the
        // generic "remote moved ahead" reading of the same log.
        val diverged = GitPushDiagnostics.diagnoseWithScriptMarkers(
            nonFastForwardOutput + "\n" + GitPushDiagnostics.MARKER_DIVERGED_TOO_FAR,
        )
        assertFalse("a refused integration must not advertise auto-recovery", diverged.autoRecoverable)
        assertTrue(
            "remedy must point at the remote URL: ${diverged.remedy}",
            diverged.remedy.contains("git remote -v"),
        )

        val dirty = GitPushDiagnostics.diagnoseWithScriptMarkers(
            nonFastForwardOutput + "\n" + GitPushDiagnostics.MARKER_DIRTY_WORKTREE,
        )
        assertFalse(dirty.autoRecoverable)
        assertTrue(
            "should mention uncommitted work: ${dirty.summary}",
            dirty.summary.contains("commit"),
        )

        val conflict = GitPushDiagnostics.diagnoseWithScriptMarkers(
            nonFastForwardOutput + "\n" + GitPushDiagnostics.MARKER_REBASE_CONFLICT,
        )
        assertFalse(conflict.autoRecoverable)
        assertTrue(
            "should mention conflicts: ${conflict.summary}",
            conflict.summary.contains("conflict"),
        )

        // Without a marker nothing changes: the plain diagnosis is passed through untouched.
        assertEquals(
            GitPushDiagnostics.diagnose(nonFastForwardOutput),
            GitPushDiagnostics.diagnoseWithScriptMarkers(nonFastForwardOutput),
        )
    }

    @Test
    fun couldNotReadUsernameOnGitHubPromptsConnectWithoutBlamingExpiredPat() {
        val output = """
            fatal: could not read Username for 'https://github.com': No such device or address
            error: failed to push some refs to 'https://github.com/EnJirad/Orqen-Harness.git'
        """.trimIndent()
        val diagnosis = GitPushDiagnostics.diagnose(output)
        assertEquals(GitPushFailureKind.AUTHENTICATION, diagnosis.kind)
        assertTrue("GitHub HTTPS missing credential should offer Connect GitHub", diagnosis.requiresGitHubConnect)
        assertFalse("Should not falsely blame an expired token", diagnosis.summary.contains("หมดอายุ"))
        assertTrue("Remedy should guide user to Connect GitHub", diagnosis.remedy.contains("เชื่อมต่อ GitHub"))

        // Even when git only prints the host-only prompt line, GitHub HTTPS must still be recognized.
        val hostOnly = GitPushDiagnostics.diagnose(
            "fatal: could not read Username for 'https://github.com': terminal prompts disabled",
        )
        assertEquals(GitPushFailureKind.AUTHENTICATION, hostOnly.kind)
        assertTrue(hostOnly.requiresGitHubConnect)
    }

    @Test
    fun writePermissionDeniedIsSeparatedFromLoginFailures() {
        val output = """
            remote: Permission to SomeOrg/LockedRepo.git denied to EnJirad.
            fatal: unable to access 'https://github.com/SomeOrg/LockedRepo.git/': The requested URL returned error: 403
        """.trimIndent()
        val diagnosis = GitPushDiagnostics.diagnose(output)
        assertEquals(GitPushFailureKind.PERMISSION_DENIED, diagnosis.kind)
        assertFalse("Connected account lacking write access must NOT prompt re-login", diagnosis.requiresGitHubConnect)
        assertFalse(diagnosis.autoRecoverable)
        assertTrue(diagnosis.summary.contains("ไม่มีสิทธิ์เขียน"))
    }

    @Test
    fun nonGitHubRemoteAuthFailureDoesNotPromptConnectGitHub() {
        val output = "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled"
        val diagnosis = GitPushDiagnostics.diagnose(output, remoteUrl = "https://gitlab.com/org/repo.git")
        assertEquals(GitPushFailureKind.AUTHENTICATION, diagnosis.kind)
        assertFalse("Non-GitHub remote must NEVER prompt Connect GitHub", diagnosis.requiresGitHubConnect)
    }

    @Test
    fun githubAuthScriptMarkersRequestConnectGitHub() {
        for (marker in listOf(
            GitPushDiagnostics.MARKER_GITHUB_AUTH_REQUIRED,
            GitPushDiagnostics.MARKER_GITHUB_CLI_MISSING,
            GitPushDiagnostics.MARKER_GITHUB_PROFILE_MISMATCH,
            GitPushDiagnostics.MARKER_GITHUB_SESSION_INVALID,
        )) {
            val diagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(marker)
            assertEquals(GitPushFailureKind.AUTHENTICATION, diagnosis.kind)
            assertTrue("Expected requiresGitHubConnect for $marker", diagnosis.requiresGitHubConnect)
            assertFalse(diagnosis.autoRecoverable)
        }
    }

    // --- Recovery against a real remote -----------------------------------

    private fun git(dir: File, vararg args: String): String {
        val proc = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("git ${args.joinToString(" ")} failed: $out", 0, code)
        return out
    }

    private fun initRepo(dir: File) {
        dir.mkdirs()
        git(dir, "init")
        // `git init -b` needs git 2.28+, so pin the branch through symbolic-ref instead.
        git(dir, "symbolic-ref", "HEAD", "refs/heads/main")
        git(dir, "config", "user.name", "Orqen Test")
        git(dir, "config", "user.email", "test@orqen.local")
        git(dir, "config", "commit.gpgsign", "false")
    }

    @Test
    fun nonFastForwardPushRecoversByIntegratingRemoteCommits() = runBlocking {
        val root = Files.createTempDirectory("orqen-push-recovery").toFile()

        // Bare remote whose default branch is main.
        val remote = File(root, "remote.git")
        remote.mkdirs()
        git(remote, "init", "--bare")
        git(remote, "symbolic-ref", "HEAD", "refs/heads/main")

        // Our workspace: commits first and pushes successfully.
        val workspace = File(root, "workspace")
        initRepo(workspace)
        git(workspace, "remote", "add", "origin", remote.absolutePath)
        File(workspace, "ours.txt").writeText("ours\n")
        git(workspace, "add", "-A")
        git(workspace, "commit", "-m", "ours: first")
        git(workspace, "push", "-u", "origin", "main")
        val engine = LocalFirstGitEngine(workspace)

        val cleanPush = engine.pushLocalCommits(
            GitPushAuthorizationPolicy(explicitUserApproval = true),
        )
        assertTrue("push with up-to-date remote must succeed: ${cleanPush.message}", cleanPush.success)

        // Another developer pushes to the same branch.
        val other = File(root, "other")
        git(root, "clone", remote.absolutePath, other.absolutePath)
        git(other, "config", "user.name", "Other Dev")
        git(other, "config", "user.email", "other@orqen.local")
        File(other, "theirs.txt").writeText("theirs\n")
        git(other, "add", "-A")
        git(other, "commit", "-m", "theirs: remote only")
        git(other, "push", "origin", "main")
        val remoteHeadBefore = git(other, "rev-parse", "HEAD").trim()

        // We commit locally without fetching, then push: this is the reported failure.
        File(workspace, "ours2.txt").writeText("ours2\n")
        git(workspace, "add", "-A")
        git(workspace, "commit", "-m", "ours: second")
        val ourSha = git(workspace, "rev-parse", "HEAD").trim()

        val result = engine.pushLocalCommits(
            GitPushAuthorizationPolicy(explicitUserApproval = true),
        )
        assertTrue("non-fast-forward push should be recovered: ${result.message}", result.success)
        assertFalse(result.message.contains("failed"))

        // Both histories must survive on the remote: nothing was force pushed.
        val remoteLog = git(workspace, "log", "--format=%H %s", "origin/main")
        assertTrue("remote commit was dropped: $remoteLog", remoteLog.contains(remoteHeadBefore))
        assertFalse(
            "the pre-rebase commit must be rewritten, not published as-is: $remoteLog",
            remoteLog.contains(ourSha),
        )
        assertTrue(remoteLog.contains("theirs: remote only"))
        assertTrue(remoteLog.contains("ours: second"))
        assertEquals(
            "rebase must keep our commit on top of the remote",
            git(workspace, "rev-parse", "HEAD").trim(),
            git(workspace, "rev-parse", "origin/main").trim(),
        )
        assertTrue(result.commitSha.isNotBlank())
    }

    @Test
    fun dirtyWorktreeIsReportedInsteadOfRebasingOverLocalEdits() = runBlocking {
        val root = Files.createTempDirectory("orqen-push-dirty").toFile()

        val remote = File(root, "remote.git")
        remote.mkdirs()
        git(remote, "init", "--bare")
        git(remote, "symbolic-ref", "HEAD", "refs/heads/main")

        val workspace = File(root, "workspace")
        initRepo(workspace)
        git(workspace, "remote", "add", "origin", remote.absolutePath)
        File(workspace, "ours.txt").writeText("ours\n")
        git(workspace, "add", "-A")
        git(workspace, "commit", "-m", "ours: first")
        git(workspace, "push", "-u", "origin", "main")

        val other = File(root, "other")
        git(root, "clone", remote.absolutePath, other.absolutePath)
        git(other, "config", "user.name", "Other Dev")
        git(other, "config", "user.email", "other@orqen.local")
        File(other, "theirs.txt").writeText("theirs\n")
        git(other, "add", "-A")
        git(other, "commit", "-m", "theirs: remote only")
        git(other, "push", "origin", "main")

        // Local commit plus uncommitted edits: rebasing here could lose work, so refuse.
        File(workspace, "ours2.txt").writeText("ours2\n")
        git(workspace, "add", "-A")
        git(workspace, "commit", "-m", "ours: second")
        File(workspace, "ours.txt").writeText("uncommitted edit\n")

        val engine = LocalFirstGitEngine(workspace)
        val result = engine.pushLocalCommits(
            GitPushAuthorizationPolicy(explicitUserApproval = true),
        )
        assertFalse(result.success)
        assertTrue("unexpected message: ${result.message}", result.message.contains("uncommitted"))
        assertEquals(
            "uncommitted edit must survive",
            "uncommitted edit\n",
            File(workspace, "ours.txt").readText(),
        )
    }
}

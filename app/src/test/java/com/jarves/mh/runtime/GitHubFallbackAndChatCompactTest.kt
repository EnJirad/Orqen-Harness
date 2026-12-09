package com.jarves.mh.runtime

import com.jarves.mh.multiagent.ui.compactPreviewText
import com.jarves.mh.multiagent.ui.formatHarnessElapsedSeconds
import com.jarves.mh.multiagent.ui.shouldAutoCollapseChatMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GitHubFallbackAndChatCompactTest {

    @After
    fun tearDown() {
        BuildModePolicy.githubOnly = false
        BuildModePolicy.clearDeviceFallback()
    }

    @Test
    fun `markDeviceRequiresGitHubBuild enables githubOnly and blocks local gradle`() {
        BuildModePolicy.githubOnly = false
        BuildModePolicy.clearDeviceFallback()

        BuildModePolicy.markDeviceRequiresGitHubBuild("Gradle OOM on device")

        assertTrue(BuildModePolicy.githubOnly)
        assertTrue(BuildModePolicy.deviceFallbackToGitHub)
        assertEquals("Gradle OOM on device", BuildModePolicy.deviceFallbackReason)
        assertTrue(BuildModePolicy.blocksLocalAndroidBuild("./gradlew assembleDebug"))
        assertFalse(BuildModePolicy.blocksLocalAndroidBuild("git push origin main"))
    }

    @Test
    fun `workflow render includes unit test step and debug apk build step`() {
        assertEquals("testDebugUnitTest", GitHubActionsWorkflow.unitTestTaskFor("assembleDebug"))
        assertEquals("testOnlineDebugUnitTest", GitHubActionsWorkflow.unitTestTaskFor("assembleOnlineDebug"))
        assertEquals(":app:testOnlineDebugUnitTest", GitHubActionsWorkflow.unitTestTaskFor(":app:assembleOnlineDebug"))

        val yml = GitHubActionsWorkflow.render("assembleOnlineDebug")
        assertTrue(yml.contains("./gradlew testOnlineDebugUnitTest --no-daemon --stacktrace"))
        assertTrue(yml.contains("./gradlew assembleOnlineDebug --no-daemon --stacktrace"))
    }

    @Test
    fun `sanitizeRepoName produces valid github repo slugs`() {
        assertEquals("my-cool-app", GitHubApkBuildService.sanitizeRepoName("My Cool App!"))
        assertEquals("orqen-project", GitHubApkBuildService.sanitizeRepoName("โปรเจกต์ทดสอบ"))
        assertEquals("demo_v2.1", GitHubApkBuildService.sanitizeRepoName("  demo_v2.1  "))
    }

    @Test
    fun `ensureGitHubRepository requests auth when gh is not signed in`() {
        val dir = Files.createTempDirectory("orqen-gh-auth-test").toFile()
        try {
            val service = GitHubApkBuildService(
                shell = GitHubApkShell { _, _, _ -> 1 to "not logged in" },
            )
            val result = service.ensureGitHubRepository(dir, "MyApp") {}
            assertTrue(result.requiresGitHubAuth)
            assertEquals(null, result.slug)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `ensureGitHubRepository creates repo automatically when gh is authenticated`() {
        val dir = Files.createTempDirectory("orqen-gh-create-test").toFile()
        val commands = mutableListOf<String>()
        try {
            val service = GitHubApkBuildService(
                shell = GitHubApkShell { _, _, script ->
                    commands.add(script)
                    when {
                        script.contains("gh api user --jq .login") -> 0 to "octocat"
                        else -> 0 to "ok"
                    }
                },
            )
            val result = service.ensureGitHubRepository(dir, "Super Finance App") {}
            assertFalse(result.requiresGitHubAuth)
            assertTrue(result.createdNow)
            assertEquals("octocat/super-finance-app", result.slug)
            assertTrue(commands.any { it.contains("gh repo create 'super-finance-app'") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `build propagates requiresGitHubAuth when workspace has no remote and user is not logged in`() = runBlocking {
        val dir = Files.createTempDirectory("orqen-gh-build-test").toFile()
        try {
            val service = GitHubApkBuildService(
                shell = GitHubApkShell { _, _, _ -> 1 to "auth required" },
            )
            val res = service.build(dir, "assembleDebug", projectName = "BudgetApp", autoCreateRepo = true) {}
            assertTrue(res.requiresGitHubAuth)
            assertFalse(res.isSuccess)
            assertEquals(null, res.artifactDownloadUrl)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `long chat messages auto-collapse and produce concise previews`() {
        assertFalse(shouldAutoCollapseChatMessage("สวัสดีครับ"))
        val longByChars = "a".repeat(500)
        assertTrue(shouldAutoCollapseChatMessage(longByChars))
        val previewChars = compactPreviewText(longByChars)
        assertTrue(previewChars.endsWith("…"))
        assertTrue(previewChars.length < longByChars.length)

        val longByLines = (1..12).joinToString("\n") { "line $it" }
        assertTrue(shouldAutoCollapseChatMessage(longByLines))
        val previewLines = compactPreviewText(longByLines)
        assertTrue(previewLines.lines().size <= 6)
        assertTrue(previewLines.endsWith("…"))

        assertEquals("5s", formatHarnessElapsedSeconds(5))
        assertEquals("1m 5s", formatHarnessElapsedSeconds(65))
    }

    @Test
    fun `repositorySlug prefers origin pushurl over fetch url`() {
        val root = Files.createTempDirectory("orqen-gh-apk-slug-test").toFile()
        try {
            val service = GitHubApkBuildService(shell = GitHubApkShell { _, _, _ -> 0 to "" })

            val splitGhPush = File(root, "split-gh-push").apply { File(this, ".git").mkdirs() }
            File(splitGhPush, ".git/config").writeText(
                """
                [remote "origin"]
                    url = https://github.com/EnJirad/UpstreamFetch.git
                    pushurl = https://github.com/EnJirad/ForkPush.git
                """.trimIndent() + "\n",
            )
            assertEquals("EnJirad/ForkPush", service.repositorySlug(splitGhPush))

            val gitlabFetchGhPush = File(root, "gitlab-fetch-gh-push").apply { File(this, ".git").mkdirs() }
            File(gitlabFetchGhPush, ".git/config").writeText(
                """
                [remote "origin"]
                    url = https://gitlab.com/team/app.git
                    pushurl = https://github.com/EnJirad/PushOnly.git
                """.trimIndent() + "\n",
            )
            assertEquals("EnJirad/PushOnly", service.repositorySlug(gitlabFetchGhPush))

            val ghFetchGitlabPush = File(root, "gh-fetch-gitlab-push").apply { File(this, ".git").mkdirs() }
            File(ghFetchGitlabPush, ".git/config").writeText(
                """
                [remote "origin"]
                    url = https://github.com/EnJirad/FetchOnly.git
                    pushurl = https://gitlab.com/team/app.git
                """.trimIndent() + "\n",
            )
            assertEquals(null, service.repositorySlug(ghFetchGitlabPush))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `build push recovery integrates rejecting push target instead of fetch origin`() = runBlocking {
        val root = Files.createTempDirectory("orqen-gh-apk-nff-test").toFile()
        try {
            fun runGit(dir: File, vararg args: String): String {
                val proc = ProcessBuilder(listOf("git") + args)
                    .directory(dir)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText()
                val code = proc.waitFor()
                if (code != 0) error("git ${args.joinToString(" ")} exited $code: $out")
                return out
            }

            val fetchBare = File(root, "EnJirad/UpstreamFetch.git").apply { mkdirs() }
            runGit(fetchBare, "init", "--bare")
            runGit(fetchBare, "symbolic-ref", "HEAD", "refs/heads/main")

            val pushBare = File(root, "EnJirad/ForkPush.git").apply { mkdirs() }
            runGit(pushBare, "init", "--bare")
            runGit(pushBare, "symbolic-ref", "HEAD", "refs/heads/main")

            val workspace = File(root, "workspace").apply { mkdirs() }
            runGit(workspace, "init")
            runGit(workspace, "symbolic-ref", "HEAD", "refs/heads/main")
            runGit(workspace, "config", "user.name", "Orqen Test")
            runGit(workspace, "config", "user.email", "test@orqen.local")
            runGit(workspace, "config", "commit.gpgsign", "false")
            File(workspace, "base.txt").writeText("base\n")
            runGit(workspace, "add", "-A")
            runGit(workspace, "commit", "-m", "base: shared")
            runGit(workspace, "push", fetchBare.absolutePath, "main:refs/heads/main")
            runGit(workspace, "push", pushBare.absolutePath, "main:refs/heads/main")

            // Configure split fetch URL vs push URL, with insteadOf mapping both to local bare repos
            // so both UpstreamFetch and ForkPush are live and reachable (proving recovery targets ForkPush only).
            runGit(workspace, "remote", "add", "origin", "https://github.com/EnJirad/UpstreamFetch.git")
            runGit(workspace, "remote", "set-url", "--push", "origin", "https://github.com/EnJirad/ForkPush.git")
            runGit(workspace, "config", "url.${root.absolutePath}/.insteadOf", "https://github.com/")

            // Advance BOTH remotes with distinct commits.
            val fetchClone = File(root, "fetch-clone")
            runGit(root, "clone", fetchBare.absolutePath, fetchClone.absolutePath)
            runGit(fetchClone, "config", "user.name", "Other")
            runGit(fetchClone, "config", "user.email", "other@orqen.local")
            runGit(fetchClone, "config", "commit.gpgsign", "false")
            File(fetchClone, "fetch_only.txt").writeText("wrong repo\n")
            runGit(fetchClone, "add", "-A")
            runGit(fetchClone, "commit", "-m", "fetch-repo: wrong history")
            runGit(fetchClone, "push", "origin", "main")

            val pushClone = File(root, "push-clone")
            runGit(root, "clone", pushBare.absolutePath, pushClone.absolutePath)
            runGit(pushClone, "config", "user.name", "Other")
            runGit(pushClone, "config", "user.email", "other@orqen.local")
            runGit(pushClone, "config", "commit.gpgsign", "false")
            File(pushClone, "push_only.txt").writeText("fork history\n")
            runGit(pushClone, "add", "-A")
            runGit(pushClone, "commit", "-m", "push-repo: expected fork commit")
            runGit(pushClone, "push", "origin", "main")

            val fakeHome = File(root, "home").apply { mkdirs() }
            val fakeGh = File(root, "fake-gh").apply {
                writeText("#!/bin/sh\nexit 1\n")
                setExecutable(true)
            }
            var capturedPushScript: String? = null
            var dispatchedWorkflowCommand: String? = null
            val service = GitHubApkBuildService(
                shell = GitHubApkShell { ws, _, script ->
                    if (script.contains("ORQEN_PUSH_URL=")) {
                        capturedPushScript = script
                        val proc = ProcessBuilder("/bin/sh", "-lc", script)
                            .directory(ws)
                            .redirectErrorStream(true)
                            .start()
                        val out = proc.inputStream.bufferedReader().readText()
                        proc.waitFor() to out
                    } else {
                        dispatchedWorkflowCommand = script
                        1 to "unexpected workflow dispatch"
                    }
                },
                githubAuthProfile = com.jarves.mh.multiagent.git.GitHubCliAuthProfile(
                    ghExecutablePath = fakeGh.absolutePath,
                    homeDir = fakeHome.absolutePath,
                    expectedLogin = "EnJirad",
                ),
            )

            val result = service.build(workspace, "assembleDebug", projectName = "Demo", autoCreateRepo = false) {}

            assertTrue("Expected shared guest push script to run", capturedPushScript != null)
            assertFalse("Push script must not fetch named origin", capturedPushScript!!.contains("fetch origin"))
            assertFalse("Push script must not rebase onto origin tracking branch", capturedPushScript!!.contains("rebase 'origin/"))
            assertEquals("Must not dispatch GitHub Actions when effective push URL targeted non-GitHub path", null, dispatchedWorkflowCommand)
            assertTrue("Expected clean non-GitHub effective push error: ${result.error}", result.error.orEmpty().contains("not a GitHub repository"))

            val wsLog = runGit(workspace, "log", "--format=%s")
            val pushLog = runGit(pushBare, "log", "--format=%s", "refs/heads/main")
            assertTrue("Workspace must integrate push-repo commit:\n$wsLog", wsLog.contains("push-repo: expected fork commit"))
            assertFalse("Workspace MUST NOT integrate fetch-repo history:\n$wsLog", wsLog.contains("fetch-repo: wrong history"))
            assertTrue("Push repo must receive workflow commit:\n$pushLog", pushLog.contains("ci: sync project and build/test with GitHub Actions"))
            assertFalse("Push repo MUST NOT receive fetch-repo history:\n$pushLog", pushLog.contains("fetch-repo: wrong history"))
            assertFalse(File(workspace, "fetch_only.txt").exists())
            assertTrue(File(workspace, "push_only.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `build strictly matches pushed commit sha and resolves token-free browser artifact url without downloading zip`() = runBlocking {
        val ws = Files.createTempDirectory("orqen-gh-metadata-only-test").toFile()
        try {
            File(ws, ".git").mkdirs()
            File(ws, ".git/HEAD").writeText("ref: refs/heads/main\n")
            File(ws, ".git/config").writeText(
                """
                [remote "origin"]
                    url = https://github.com/octocat/demo-app.git
                """.trimIndent() + "\n",
            )
            val pushedSha = "1234567890abcdef1234567890abcdef12345678"
            val commands = mutableListOf<String>()
            var runListPolls = 0

            val service = GitHubApkBuildService(
                shell = GitHubApkShell { _, _, script ->
                    commands += script
                    when {
                        script.contains("ORQEN_PUSH_URL=") ->
                            0 to "ORQEN_REMOTE_URL=https://github.com/octocat/demo-app.git\nORQEN_PUSH_URL=https://github.com/octocat/demo-app.git\nORQEN_PUSHED_SHA=$pushedSha\n"
                        script.startsWith("gh workflow run ") ->
                            0 to "dispatched"
                        script.startsWith("gh run list ") -> {
                            runListPolls++
                            val json = if (runListPolls == 1) {
                                // Stale completed run from an old commit + in_progress run for pushedSha
                                """[
                                    {"databaseId":700,"status":"completed","conclusion":"success","headSha":"0000000oldcommit0000","url":"https://github.com/octocat/demo-app/actions/runs/700"},
                                    {"databaseId":777,"status":"in_progress","conclusion":"","headSha":"$pushedSha","url":"https://github.com/octocat/demo-app/actions/runs/777"}
                                ]"""
                            } else {
                                """[
                                    {"databaseId":700,"status":"completed","conclusion":"success","headSha":"0000000oldcommit0000","url":"https://github.com/octocat/demo-app/actions/runs/700"},
                                    {"databaseId":777,"status":"completed","conclusion":"success","headSha":"$pushedSha","url":"https://github.com/octocat/demo-app/actions/runs/777"}
                                ]"""
                            }
                            0 to json
                        }
                        script == "gh api repos/octocat/demo-app/actions/runs/777/artifacts" ->
                            0 to """{"artifacts":[{"id":888,"name":"app-debug-apk","size_in_bytes":42000000,"expired":false,"workflow_run":{"id":777,"head_sha":"$pushedSha"}}]}"""
                        else -> 1 to "unexpected command: $script"
                    }
                },
                pollIntervalMs = 1L,
                maxWaitMs = 5_000L,
                initialDelayMs = 0L,
            )

            val res = service.build(ws, "assembleDebug", projectName = "demo-app", autoCreateRepo = false) {}

            assertTrue("Expected browser artifact metadata success: ${res.error}", res.isSuccess)
            assertEquals("https://github.com/octocat/demo-app/actions/runs/777/artifacts/888", res.artifactDownloadUrl)
            assertEquals("https://github.com/octocat/demo-app/actions/runs/777#artifacts", res.runUrl)
            assertEquals(777L, res.runId)
            assertEquals(888L, res.artifactId)
            assertEquals("app-debug-apk", res.artifactName)
            assertEquals(42000000L, res.artifactSizeBytes)
            assertEquals(pushedSha, res.commitSha)
            assertEquals(2, runListPolls)
            assertFalse("Must never run gh run download", commands.any { it.contains("gh run download") })
            assertFalse("Must never create local gh-artifact download dir", File(ws, "build/gh-artifact").exists())
            assertFalse("Must never copy APK into local apk/ folder", File(ws, "apk").exists())
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun `build extracts concise failure log excerpt on failed ci run without downloading artifacts`() = runBlocking {
        val ws = Files.createTempDirectory("orqen-gh-fail-log-test").toFile()
        try {
            File(ws, ".git").mkdirs()
            File(ws, ".git/HEAD").writeText("ref: refs/heads/main\n")
            File(ws, ".git/config").writeText(
                """
                [remote "origin"]
                    url = https://github.com/octocat/demo-app.git
                """.trimIndent() + "\n",
            )
            val pushedSha = "fedcba9876543210"
            val service = GitHubApkBuildService(
                shell = GitHubApkShell { _, _, script ->
                    when {
                        script.contains("ORQEN_PUSH_URL=") ->
                            0 to "ORQEN_PUSH_URL=https://github.com/octocat/demo-app.git\nORQEN_PUSHED_SHA=$pushedSha\n"
                        script.startsWith("gh workflow run ") -> 0 to "dispatched"
                        script.startsWith("gh run list ") ->
                            0 to """[{"databaseId":912,"status":"completed","conclusion":"failure","headSha":"$pushedSha","url":"https://github.com/octocat/demo-app/actions/runs/912"}]"""
                        script == "gh run view 912 --repo octocat/demo-app --log-failed" ->
                            0 to "2026-12-09T20:00:00Z > Task :app:testOnlineDebugUnitTest FAILED\n2026-12-09T20:00:01Z e: Broken.kt:12:5 Type mismatch"
                        else -> 1 to "unexpected: $script"
                    }
                },
                pollIntervalMs = 1L,
                maxWaitMs = 5_000L,
                initialDelayMs = 0L,
            )

            val res = service.build(ws, "assembleDebug", projectName = "demo-app", autoCreateRepo = false) {}

            assertFalse(res.isSuccess)
            assertEquals(912L, res.runId)
            assertEquals(pushedSha, res.commitSha)
            assertEquals("https://github.com/octocat/demo-app/actions/runs/912#artifacts", res.runUrl)
            assertTrue(res.failureLogExcerpt.orEmpty().contains("Type mismatch"))
            assertTrue(res.error.orEmpty().contains("912"))
        } finally {
            ws.deleteRecursively()
        }
    }
}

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
            assertEquals(null, res.apkFile)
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
}

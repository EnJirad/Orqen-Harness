package com.jarves.mh.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubOffloadTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun routesHeavyCommandsAndRejectsUnknownShellEntrypoints() {
        val local = OffloadCommandRouter.Destination.LOCAL_LIGHTWEIGHT
        val heavy = OffloadCommandRouter.Destination.REMOTE_HEAVY
        val blocked = OffloadCommandRouter.Destination.BLOCKED
        assertEquals(local, OffloadCommandRouter.route("git diff --stat").destination)
        assertEquals(heavy, OffloadCommandRouter.route("./gradlew test").destination)
        assertEquals(heavy, OffloadCommandRouter.route("npm ci && npm test").destination)
        assertEquals(heavy, OffloadCommandRouter.route("bash ./scripts/build.sh").destination)
        assertEquals(heavy, OffloadCommandRouter.route("echo $(cargo build)").destination)
        assertEquals(blocked, OffloadCommandRouter.route("sh -c arbitrary").destination)
        assertEquals(blocked, OffloadCommandRouter.route("git diff --ext-diff").destination)
        assertEquals(blocked, OffloadCommandRouter.route("git status; git reset --hard").destination)
        assertFalse(GitHubOffload.allowedSource("app/build/output.apk"))
        assertFalse(GitHubOffload.allowedSource(".env.production"))
    }

    @Test
    fun projectWorkflowSelectsOnlyTheRequestedStep() {
        val workspace = workspace()
        assertEquals("Node CI", OffloadWorkflow.select(workspace, "npm test")?.job)
        assertFalse(requireNotNull(OffloadWorkflow.select(workspace, "npm test")).pushApplies("feature/ui"))
        assertTrue(requireNotNull(OffloadWorkflow.select(workspace, "npm test")).pushApplies("main"))
        assertNull(OffloadWorkflow.select(workspace, "./gradlew test"))
        assertNull(OffloadWorkflow.select(workspace, "npm test && echo done"))
    }

    @Test
    fun reusesVerifiedRunWithoutDispatchingOrRecheckingJobs() = runBlocking {
        val workspace = workspace()
        val state = temporary.newFolder()
        var jobRequests = 0
        val shell = GitHubApkShell { _, _, command ->
            if ("/jobs?" in command) jobRequests++
            responses(command, "success")
        }
        val first = GitHubOffload(shell, state, { "owner" }).execute(workspace, "task-1", "npm test", emptySet())
        val resumed = GitHubOffload(shell, state, { "owner" }).execute(workspace, "task-1", "npm test", emptySet())
        assertTrue(first.passed)
        assertTrue(resumed.passed)
        assertEquals(125L, resumed.runId)
        assertEquals(1, jobRequests)
    }

    @Test
    fun successfulWorkflowWithSkippedRequiredStepDoesNotPass() = runBlocking {
        val result = GitHubOffload(
            GitHubApkShell { _, _, command -> responses(command, "skipped") },
            temporary.newFolder(), { "owner" },
        ).execute(workspace(), "task", "npm test", emptySet())
        assertFalse(result.passed)
        assertEquals(OffloadPhase.BLOCKED, result.phase)
    }

    @Test
    fun aWorkflowForAnotherRevisionDoesNotSatisfyVerification() = runBlocking {
        val result = GitHubOffload(
            GitHubApkShell { _, _, command ->
                val (code, output) = responses(command, "success")
                code to if (command.endsWith("/actions/runs/125")) output.replace(head, "b".repeat(40)) else output
            },
            temporary.newFolder(), { "owner" },
        ).execute(workspace(), "task", "npm test", emptySet())
        assertFalse(result.passed)
        assertTrue(result.detail.contains("different revision"))
    }

    private val head = "a".repeat(40)

    private fun workspace(): File {
        val root = temporary.newFolder()
        File(root, ".github/workflows").apply { mkdirs() }
        File(root, ".github/workflows/node.yml").writeText(
            """
            on:
              push:
                branches: [main]
              workflow_dispatch:
            jobs:
              test:
                name: Node CI
                steps:
                  - name: Unit tests
                    run: npm test
            """.trimIndent(),
        )
        return root
    }

    private fun responses(command: String, stepConclusion: String): Pair<Int, String> = 0 to when {
        command.startsWith("test ") -> ""
        command.startsWith("git remote get-url") -> "https://github.com/owner/project.git"
        command.startsWith("git symbolic-ref") -> "main"
        command == "gh api user --jq .login" -> "owner"
        command.endsWith("--jq .permissions.push") -> "true"
        command.startsWith("git rev-parse") -> head
        "status --porcelain" in command -> ""
        "ls-remote" in command -> "$head\trefs/heads/main"
        "head_sha=" in command -> """{"workflow_runs":[{"id":125,"head_sha":"$head","head_branch":"main","event":"push"}]}"""
        command.endsWith("/actions/runs/125") ->
            """{"head_sha":"$head","head_branch":"main","path":".github/workflows/node.yml","status":"completed","conclusion":"success","run_attempt":1}"""
        "/jobs?" in command -> """{"jobs":[{"name":"Node CI","conclusion":"success","steps":[{"name":"Unit tests","conclusion":"$stepConclusion"}]}]}"""
        "/artifacts?" in command -> """{"artifacts":[]}"""
        else -> error("Unexpected process: $command")
    }
}

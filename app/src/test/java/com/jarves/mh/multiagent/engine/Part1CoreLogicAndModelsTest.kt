package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.collab.AgentProfileEntity
import com.jarves.mh.multiagent.locks.FileLockManager
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentActivityState
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.office.AutonomousIdleActivity
import com.jarves.mh.multiagent.office.CharacterAnimationState
import com.jarves.mh.multiagent.office.OfficeInteractionPhase
import com.jarves.mh.multiagent.office.OfficeInteractionType
import com.jarves.mh.multiagent.office.OfficeRoomManager
import com.jarves.mh.multiagent.office.OfficeRuntimeInput
import com.jarves.mh.multiagent.office.OfficeWorldEngine
import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.PersistentTaskStatus
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.StepStatus
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import com.jarves.mh.multiagent.persistence.VerificationEvidenceEntity
import com.jarves.mh.multiagent.recovery.ExecutionLivenessMonitor
import com.jarves.mh.multiagent.recovery.ProcessRecoveryCoordinator
import com.jarves.mh.multiagent.recovery.RecoverySchedulerBackend
import com.jarves.mh.multiagent.recovery.ScheduledRecoveryWork
import com.jarves.mh.multiagent.ui.parseCompletionSummary
import com.jarves.mh.multiagent.workspace.WorkspaceFileTreeEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Focused regression & unit test suite for Part 1 (Core Logic & Domain Models) of plan-3dd4ae29:
 * - Post-push GitHub Actions APK delivery engine (polling, artifact download, Zip-Slip guard)
 * - Durable terminal completion & zero zombie re-execution on recovery
 * - Structured completion summary builder (topic headings + full `folder/folder/file` paths)
 * - Human-friendly SPV plan response formatter (replaces raw 6-step boilerplate)
 * - Dynamic Manager task queue & detailed plan state tracker
 * - Critical-path conflict-free parallel batch planner & idle-coder work stealing
 * - Core WorkspaceFileTreeEngine recursive directory last-modified propagation
 * - AI Office core simulation (Owner avatar, live Agent-to-Agent conversation walking, idle life)
 */
class Part1CoreLogicAndModelsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ==================== 1. APK DELIVERY MANAGER ====================

    @Test
    fun `parseGitHubRemoteUrl handles https and ssh urls cleanly`() {
        val https = ApkDeliveryManager.parseGitHubRemoteUrl("https://github.com/orqen-org/orqen-android.git")
        assertEquals(GitHubRepoCoordinates("orqen-org", "orqen-android"), https)

        val ssh = ApkDeliveryManager.parseGitHubRemoteUrl("git@github.com:orqen-org/orqen-android.git")
        assertEquals(GitHubRepoCoordinates("orqen-org", "orqen-android"), ssh)

        val plain = ApkDeliveryManager.parseGitHubRemoteUrl("https://github.com/en-dev/MyApp/")
        assertEquals(GitHubRepoCoordinates("en-dev", "MyApp"), plain)

        assertNull(ApkDeliveryManager.parseGitHubRemoteUrl("https://gitlab.com/other/repo.git"))
        assertNull(ApkDeliveryManager.parseGitHubRemoteUrl(""))

        assertEquals(GitHubRepoCoordinates("octocat", "demo-app"), ApkDeliveryManager.parseGitHubRepoSlug("octocat/demo-app"))
        assertNull(ApkDeliveryManager.parseGitHubRepoSlug("https://gitlab.com/other/repo.git"))
        assertNull(ApkDeliveryManager.parseGitHubRepoSlug("gitlab.com/other"))
    }

    @Test
    fun `awaitBuildAndResolveArtifact strictly matches commit SHA resolves metadata only and returns token-free browser url`() = runBlocking {
        var pollCount = 0
        var artifactQueries = 0
        var clock = 1_000L
        val secretToken = "ghp_secret_test_token_123"
        val targetSha = "abc1234567890def"

        val fakeClient = object : ApkDeliveryHttpClient {
            override suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse {
                return when {
                    url.contains("/actions/workflows/") -> {
                        pollCount++
                        val body = when (pollCount) {
                            // Poll 1 includes a stale completed run from another commit — MUST be ignored!
                            1 -> """{"workflow_runs":[
                                {"id":8999,"status":"completed","conclusion":"success","head_sha":"0000000stale000","name":"android-build"},
                                {"id":9001,"status":"queued","conclusion":null,"head_sha":"$targetSha","name":"android-build"}
                            ]}"""
                            2 -> """{"workflow_runs":[
                                {"id":8999,"status":"completed","conclusion":"success","head_sha":"0000000stale000","name":"android-build"},
                                {"id":9001,"status":"in_progress","conclusion":null,"head_sha":"$targetSha","name":"android-build"}
                            ]}"""
                            else -> """{"workflow_runs":[
                                {"id":8999,"status":"completed","conclusion":"success","head_sha":"0000000stale000","name":"android-build"},
                                {"id":9001,"status":"completed","conclusion":"success","head_sha":"$targetSha","name":"android-build"}
                            ]}"""
                        }
                        HttpJsonResponse(200, body)
                    }
                    url.contains("/actions/runs/9001/artifacts") -> {
                        artifactQueries++
                        val body = """{"artifacts":[{"id":55,"name":"orqen-online-debug-apk","size_in_bytes":78749157,"archive_download_url":"https://api.github.com/repos/en/app/actions/artifacts/55/zip","expired":false,"workflow_run":{"id":9001,"head_sha":"$targetSha"}}]}"""
                        HttpJsonResponse(200, body)
                    }
                    else -> HttpJsonResponse(404, "{}")
                }
            }
        }

        val manager = ApkDeliveryManager(
            httpClient = fakeClient,
            nowProvider = { clock },
            sleepFn = { ms -> clock += ms },
        )
        val config = ApkDeliveryConfig(
            repo = GitHubRepoCoordinates("en", "app"),
            commitSha = targetSha,
            pollIntervalMs = 100L,
            maxWaitMs = 5_000L,
            githubToken = secretToken,
        )
        val result = manager.awaitBuildAndResolveArtifact(config)

        assertTrue("Expected metadata resolution success: ${result.state.errorMessage}", result.success)
        assertEquals(ApkDeliveryStatus.ARTIFACT_READY, result.state.status)
        assertEquals("9001", result.state.runId)
        assertEquals(9001L, result.runId)
        assertEquals(55L, result.artifactId)
        assertEquals("https://github.com/en/app/actions/runs/9001/artifacts/55", result.artifactDownloadUrl)
        assertEquals("https://github.com/en/app/actions/runs/9001#artifacts", result.workflowRunUrl)
        assertTrue(ApkDeliveryManager.isSafeTokenFreeGitHubUrl(result.artifactDownloadUrl, secretToken))
        assertFalse(result.artifactDownloadUrl!!.contains(secretToken))
        assertEquals(78749157L, result.state.fileSizeBytes)
        assertTrue(result.state.requiresBrowserLoginNote)
        assertEquals(3, pollCount)
        assertEquals(1, artifactQueries)

        // Idempotency guard: repeating resolution for the same (repo, commitSha) must NOT re-poll or duplicate work
        val cached = manager.awaitBuildAndResolveArtifact(config)
        assertTrue(cached.success)
        assertEquals(result.artifactDownloadUrl, cached.artifactDownloadUrl)
        assertEquals(3, pollCount)
        assertEquals(1, artifactQueries)
    }

    @Test
    fun `awaitBuildAndResolveArtifact fails closed on invalid sha stale runs expired artifacts and token leaks`() = runBlocking {
        val secretToken = "ghp_super_secret_token_xyz"

        // 1. Blank or non-hex Commit SHA must fail closed without polling
        var callsOnInvalidSha = 0
        val countingClient = object : ApkDeliveryHttpClient {
            override suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse {
                callsOnInvalidSha++
                return HttpJsonResponse(200, "{}")
            }
        }
        val mgrInvalid = ApkDeliveryManager(httpClient = countingClient, sleepFn = {})
        val invalidShaRes = mgrInvalid.awaitBuildAndResolveArtifact(
            ApkDeliveryConfig(
                repo = GitHubRepoCoordinates("en", "app"),
                commitSha = "unknown",
                githubToken = secretToken,
            ),
        )
        assertFalse(invalidShaRes.success)
        assertEquals(ApkDeliveryStatus.FAILED, invalidShaRes.state.status)
        assertEquals(0, callsOnInvalidSha)

        // 2. Failed CI run redacts secret token and exposes token-free run URL
        val failedRunClient = object : ApkDeliveryHttpClient {
            override suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse =
                HttpJsonResponse(200, """{"workflow_runs":[{"id":9002,"status":"completed","conclusion":"failure","head_sha":"def9999"}]}""")
        }
        val mgrFailed = ApkDeliveryManager(httpClient = failedRunClient, sleepFn = {})
        val failedRes = mgrFailed.awaitBuildAndResolveArtifact(
            ApkDeliveryConfig(
                repo = GitHubRepoCoordinates("en", "app"),
                commitSha = "def9999",
                githubToken = secretToken,
            ),
        )
        assertFalse(failedRes.success)
        assertEquals(ApkDeliveryStatus.FAILED, failedRes.state.status)
        assertTrue(failedRes.state.errorMessage!!.contains("9002"))
        assertFalse(failedRes.state.errorMessage!!.contains(secretToken))
        assertEquals("https://github.com/en/app/actions/runs/9002#artifacts", failedRes.workflowRunUrl)
        assertNull(failedRes.artifactDownloadUrl)

        // 3. Expired artifact or mismatched workflow_run head_sha must be rejected
        val expiredArtifactClient = object : ApkDeliveryHttpClient {
            override suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse = when {
                url.contains("/actions/workflows/") ->
                    HttpJsonResponse(200, """{"workflow_runs":[{"id":9003,"status":"completed","conclusion":"success","head_sha":"cafe1234"}]}""")
                url.contains("/actions/runs/9003/artifacts") ->
                    HttpJsonResponse(
                        200,
                        """{"artifacts":[
                            {"id":71,"name":"orqen-online-debug-apk","size_in_bytes":1000,"expired":true,"workflow_run":{"id":9003,"head_sha":"cafe1234"}},
                            {"id":72,"name":"orqen-online-debug-apk","size_in_bytes":1000,"expired":false,"workflow_run":{"id":9003,"head_sha":"deadbeef"}}
                        ]}""",
                    )
                else -> HttpJsonResponse(404, "{}")
            }
        }
        val mgrExpired = ApkDeliveryManager(httpClient = expiredArtifactClient, sleepFn = {})
        val expiredRes = mgrExpired.awaitBuildAndResolveArtifact(
            ApkDeliveryConfig(
                repo = GitHubRepoCoordinates("en", "app"),
                commitSha = "cafe1234",
                githubToken = secretToken,
            ),
        )
        assertFalse(expiredRes.success)
        assertEquals(ApkDeliveryStatus.FAILED, expiredRes.state.status)
        assertNull(expiredRes.artifactDownloadUrl)

        // 4. Token-free URL safety validator
        assertTrue(ApkDeliveryManager.isSafeTokenFreeGitHubUrl("https://github.com/en/app/actions/runs/9001/artifacts/55", secretToken))
        assertFalse(ApkDeliveryManager.isSafeTokenFreeGitHubUrl("https://x-access-token:$secretToken@github.com/en/app/actions/runs/9001/artifacts/55", secretToken))
        assertFalse(ApkDeliveryManager.isSafeTokenFreeGitHubUrl("https://github.com/en/app/actions/runs/9001/artifacts/55?token=$secretToken", secretToken))
        assertFalse(ApkDeliveryManager.isSafeTokenFreeGitHubUrl("https://evil.example.com/en/app/actions/runs/9001/artifacts/55", secretToken))
        assertFalse(ApkDeliveryManager.isSafeTokenFreeGitHubUrl("http://github.com/en/app/actions/runs/9001/artifacts/55", secretToken))
    }

    @Test
    fun `completion gate closes task immediately once all 6 conditions hold without zip download or install`() {
        val secretToken = "ghp_gate_secret_999"
        val readyResult = ApkDeliveryResult(
            success = true,
            state = ApkDeliveryState(
                status = ApkDeliveryStatus.ARTIFACT_READY,
                repoSlug = "EnJirad/Orqen-Harness",
                runId = "48374189858",
                artifactId = 16309626434L,
                commitSha = "a1b2c3d4e5f6",
                artifactDownloadUrl = "https://github.com/EnJirad/Orqen-Harness/actions/runs/48374189858/artifacts/16309626434",
                workflowRunUrl = "https://github.com/EnJirad/Orqen-Harness/actions/runs/48374189858#artifacts",
            ),
        )
        val passEval = ApkDeliveryCompletionGate.fromDeliveryResult(
            codeChangesCompleted = true,
            acceptanceCriteriaPassed = true,
            commitAndPushSucceeded = true,
            pushedCommitSha = "a1b2c3d4e5f6",
            deliveryResult = readyResult,
            secretTokenForRedactionCheck = secretToken,
        )
        assertTrue("Expected all 6 completion gate conditions to pass", passEval.canCompleteImmediately)
        assertTrue(passEval.missingConditions.isEmpty())
        assertEquals(readyResult.artifactDownloadUrl, passEval.artifactBrowserUrl)

        // Mismatched commit SHA must fail closed on CI & Artifact match conditions
        val mismatchEval = ApkDeliveryCompletionGate.fromDeliveryResult(
            codeChangesCompleted = true,
            acceptanceCriteriaPassed = true,
            commitAndPushSucceeded = true,
            pushedCommitSha = "9999999ffff",
            deliveryResult = readyResult,
            secretTokenForRedactionCheck = secretToken,
        )
        assertFalse(mismatchEval.canCompleteImmediately)
        assertTrue(CompletionGateCondition.GITHUB_ACTIONS_CI_PASSED in mismatchEval.missingConditions)
        assertTrue(CompletionGateCondition.ARTIFACT_MATCHED_COMMIT_AND_RUN in mismatchEval.missingConditions)

        // Token embedded in URL must fail closed on safe link condition
        val leakedUrlEval = ApkDeliveryCompletionGate.evaluate(
            ApkDeliveryCompletionGateInput(
                codeChangesCompleted = true,
                acceptanceCriteriaPassed = true,
                commitAndPushSucceeded = true,
                pushedCommitSha = "a1b2c3d4e5f6",
                ciCompletedSuccess = true,
                workflowRunId = 100L,
                workflowRunHeadSha = "a1b2c3d4e5f6",
                artifactId = 200L,
                artifactDownloadUrl = "https://github.com/o/r/actions/runs/100/artifacts/200?token=$secretToken",
                secretTokenForRedactionCheck = secretToken,
            ),
        )
        assertFalse(leakedUrlEval.canCompleteImmediately)
        assertTrue(CompletionGateCondition.SAFE_ARTIFACT_DOWNLOAD_LINK_READY in leakedUrlEval.missingConditions)
    }

    @Test
    fun `ci build failure extractor filters noise redacts secrets and retry guard stops no-progress loops`() {
        val secret = "ghp_ci_log_secret_abc123"
        val rawLog = """
            2026-12-09T20:00:01.000Z Downloading gradle wrapper...
            2026-12-09T20:00:02.000Z Authorization: Bearer $secret
            2026-12-09T20:00:03.000Z > Task :app:compileOnlineDebugKotlin FAILED
            2026-12-09T20:00:04.000Z e: file:///src/App.kt:42:10 Unresolved reference: missingSymbol
            2026-12-09T20:00:05.000Z FAILURE: Build failed with an exception.
        """.trimIndent()

        val extracted = CiBuildFailureFeedbackExtractor.extract(rawLog, secretToken = secret)
        assertTrue(extracted.conciseSummary.contains("Unresolved reference: missingSymbol"))
        assertTrue(extracted.conciseSummary.contains(":app:compileOnlineDebugKotlin FAILED"))
        assertFalse("Noise lines should be excluded", extracted.conciseSummary.contains("Downloading gradle wrapper"))
        assertFalse("Secrets must be redacted from CI feedback", extracted.conciseSummary.contains(secret))

        // Retry guard: 1st failure allows AI fix; identical failure on new commit stops on streak=2
        val guard = CiBuildRetryGuard(maxAttempts = 3, maxIdenticalFailureStreak = 2)
        val first = guard.recordFailureAndDecide("aaaa111", rawLog, secret)
        assertTrue(first.allowRetry)
        val secondSameError = guard.recordFailureAndDecide("bbbb222", rawLog, secret)
        assertFalse("Repeated identical error fingerprint must halt no-progress loop", secondSameError.allowRetry)

        // Retry guard: unchanged commit SHA immediately halts no-progress loop
        val guardSameSha = CiBuildRetryGuard(maxAttempts = 3, maxIdenticalFailureStreak = 3)
        assertTrue(guardSameSha.recordFailureAndDecide("cccc333", "e: Error A").allowRetry)
        val sameShaRetry = guardSameSha.recordFailureAndDecide("cccc333", "e: Error B")
        assertFalse("Unchanged commit SHA must halt no-progress loop", sameShaRetry.allowRetry)
    }

    // ==================== 2. DURABLE COMPLETION & ZERO ZOMBIE RECOVERY ====================

    @Test
    fun `completed plan is permanently marked terminal and never restarted on recovery`() {
        val ws = tempFolder.newFolder("completed-plan-ws")
        val plan = MultiPartPlanManager.createPlan(
            projectId = "proj-done",
            taskId = "T-DONE-1",
            projectName = "Orqen",
            objective = "Implement core logic and tests",
            workspaceDir = ws,
            explicitSubtasks = listOf("Core Logic", "Integration"),
        )
        assertTrue(MultiPartPlanManager.persistPlan(ws, plan).valid)
        assertFalse(MultiPartPlanManager.isPlanTerminal(ws))

        val summaryMd = "# สรุปผลการดำเนินงานทั้งหมด\n## Core Logic\n- เสร็จสมบูรณ์"
        val finalState = MultiPartPlanManager.markExecutionCompleted(
            workspaceDir = ws,
            planIdFallback = plan.planId,
            completionSummary = summaryMd,
        )

        assertEquals(SpvPlanningStage.COMPLETED, finalState.stage)
        assertNull(finalState.currentPartId)
        assertNull(finalState.currentStepId)
        assertNull(finalState.activeDelegationPartId)
        assertNull(finalState.recoveryState)
        assertNotNull(finalState.completedAtMs)
        assertTrue(MultiPartPlanManager.isExecutionPermanentlyCompleted(ws))
        assertTrue(MultiPartPlanManager.isPlanTerminal(ws, plan.planId))
        assertEquals(summaryMd, MultiPartPlanManager.loadCompletedSummary(ws))

        // Simulating app restart: recoverAfterRestart must NOT reset any part to RECOVERING
        val afterRestart = MultiPartPlanManager.recoverAfterRestart(ws)
        assertNotNull(afterRestart)
        assertTrue(afterRestart!!.parts.all { it.status == ExecutionPartStatus.COMPLETED })
        assertNull(MultiPartPlanManager.selectNextEligiblePart(afterRestart))
        assertEquals(SpvPlanningStage.COMPLETED, MultiPartPlanManager.loadExecutionState(ws)?.stage)
        assertNull(MultiPartPlanManager.loadExecutionState(ws)?.recoveryState)
    }

    @Test
    fun `execution recovery supervisor and process recovery finalize already-completed tasks without reviving them`() {
        val ws = tempFolder.newFolder("zombie-guard-ws")
        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(
            projectId = "proj-z",
            projectName = "ZombieGuard",
            workspacePath = ws.absolutePath,
            projectType = "ANDROID",
        )
        store.upsertProject(project)

        val staleCompletedTask = TaskEntity(
            taskId = "T-ZOMBIE-1",
            projectId = project.projectId,
            title = "Already finished task",
            description = "All steps done before crash",
            status = PersistentTaskStatus.RUNNING, // crash right before task row updated
            planId = "plan-z1",
        )
        store.upsertTask(staleCompletedTask)
        store.upsertStep(
            TaskStepEntity(
                stepId = "step-1",
                taskId = staleCompletedTask.taskId,
                sequenceNumber = 1,
                title = "Core Logic",
                description = "Done",
                assignedAgentId = "agent-02",
                status = StepStatus.COMPLETED,
                idempotencyKey = "k1",
            ),
        )

        val supervisor = ExecutionRecoverySupervisor(store, CheckpointManager(store), FileLockManager())
        val report = supervisor.reconcileOnStartup()
        assertFalse("Completed task must NOT be recovered as active", staleCompletedTask.taskId in report.recoveredTaskIds)
        assertTrue("Completed task must be recorded in skippedCompletedTaskIds", staleCompletedTask.taskId in report.skippedCompletedTaskIds)
        assertEquals(PersistentTaskStatus.COMPLETED, store.getTask(staleCompletedTask.taskId)?.status)

        // Now test ProcessRecoveryCoordinator when workspace execution.json is COMPLETED
        val task2 = TaskEntity(
            taskId = "T-ZOMBIE-2",
            projectId = project.projectId,
            title = "Workspace already marked completed",
            description = "execution.json says COMPLETED",
            status = PersistentTaskStatus.QUEUED,
            planId = "plan-z2",
        )
        store.upsertTask(task2)
        MultiPartPlanManager.markExecutionCompleted(ws, planIdFallback = "plan-z2", completionSummary = "Done")

        val fakeScheduler = object : RecoverySchedulerBackend {
            private val work = mutableMapOf<String, ScheduledRecoveryWork>()
            override fun scheduleUnique(taskId: String, requireNetwork: Boolean, delayMs: Long): Boolean {
                work[taskId] = ScheduledRecoveryWork(
                    uniqueWorkName = "rec_$taskId",
                    taskId = taskId,
                    requireNetwork = requireNetwork,
                    delayMs = delayMs,
                )
                return true
            }
            override fun cancel(taskId: String) {
                work.remove(taskId)
            }
            override fun scheduledWork(): List<ScheduledRecoveryWork> = work.values.toList()
        }
        val procRecovery = ProcessRecoveryCoordinator(
            store = store,
            checkpointManager = CheckpointManager(store),
            livenessMonitor = ExecutionLivenessMonitor(store),
            scheduler = fakeScheduler,
        )
        val procSummary = procRecovery.reconcileOnStartup(projectScopeId = project.projectId)
        assertFalse(task2.taskId in procSummary.scheduledTaskIds)
        assertFalse(task2.taskId in procSummary.resumableAwaitingUserTaskIds)
        assertTrue(task2.taskId in procSummary.skippedTaskIds)
        assertEquals(PersistentTaskStatus.COMPLETED, store.getTask(task2.taskId)?.status)
    }

    // ==================== 3. STRUCTURED COMPLETION SUMMARY BUILDER ====================

    @Test
    fun `completion summary builder produces categorized topics and normalized folder-file paths compatible with UI parser`() {
        val ws = tempFolder.newFolder("summary-ws")
        val task = TaskEntity(
            taskId = "T-SUM-1",
            projectId = "proj-1",
            title = "Build APK delivery & recovery",
            description = "Full feature delivery",
            status = PersistentTaskStatus.COMPLETED,
        )
        val steps = listOf(
            TaskStepEntity(
                stepId = "s1",
                taskId = task.taskId,
                sequenceNumber = 1,
                title = "Part 1: Core Logic & Domain Models",
                description = "Core",
                assignedAgentId = "agent-02",
                status = StepStatus.COMPLETED,
                targetFiles = listOf(
                    "${ws.absolutePath}/app/src/main/java/com/jarves/mh/multiagent/engine/ApkDeliveryManager.kt",
                    ".orqen/state/execution.json",
                    "../../etc/passwd",
                ),
                outputSummary = "Implemented ApkDeliveryManager and durable completion guard",
                idempotencyKey = "s1",
            ),
            TaskStepEntity(
                stepId = "s2",
                taskId = task.taskId,
                sequenceNumber = 2,
                title = "Part 2: UI Components & Screens",
                description = "UI",
                assignedAgentId = "agent-03",
                status = StepStatus.COMPLETED,
                targetFiles = listOf("./app/src/main/java/com/jarves/mh/multiagent/ui/ApkDeliveryUiCard.kt"),
                outputSummary = "Rendered rounded-square icons and APK install card",
                idempotencyKey = "s2",
            ),
        )
        val evidence = listOf(
            VerificationEvidenceEntity(
                taskId = task.taskId,
                stepId = "s1",
                evidenceType = "TEST",
                command = "testOnlineDebugUnitTest",
                exitCode = 0,
                changedFiles = listOf("app/src/test/java/com/jarves/mh/multiagent/engine/Part1CoreLogicAndModelsTest.kt"),
            ),
        )

        val summary = TaskCompletionSummaryBuilder.build(
            task = task,
            steps = steps,
            evidence = evidence,
            workspaceRoot = ws,
        )
        val markdown = summary.renderMarkdown()

        assertEquals(3, summary.modifiedFilePaths.size)
        assertTrue("app/src/main/java/com/jarves/mh/multiagent/engine/ApkDeliveryManager.kt" in summary.modifiedFilePaths)
        assertTrue("app/src/main/java/com/jarves/mh/multiagent/ui/ApkDeliveryUiCard.kt" in summary.modifiedFilePaths)
        assertTrue("app/src/test/java/com/jarves/mh/multiagent/engine/Part1CoreLogicAndModelsTest.kt" in summary.modifiedFilePaths)
        assertFalse(summary.modifiedFilePaths.any { it.contains("execution.json") || it.contains("..") })

        // Verify seamless compatibility with Part 2 UI parser
        val parsed = parseCompletionSummary(markdown)
        assertTrue(parsed.topics.size >= 2)
        assertTrue("app/src/main/java/com/jarves/mh/multiagent/engine/ApkDeliveryManager.kt" in parsed.modifiedFilePaths)
    }

    // ==================== 4. HUMAN-FRIENDLY SPV PLAN RESPONSE FORMATTER ====================

    @Test
    fun `spv plan response formatter replaces raw 6-step boilerplate with concrete work queue and assignments`() {
        val objective = """
            ## Normalized Task Brief
            **Primary Objective:** เพิ่มระบบรอ GitHub Actions บิ้ว APK แล้วดาวน์โหลดมาแสดงปุ่มติดตั้ง
            ### Final Agreed Requirements & Decisions
            - แก้ปัญหาโฟลเดอร์บนสุดแสดงสถานะถูกแก้ล่าสุดตามไฟล์ลูก
            - แก้ปัญหาเข้าโปรเจกต์แล้วรีสตาร์ทงานที่ทำเสร็จไปแล้วซ้ำ
            ### Rejected / Superseded Ideas (DO NOT IMPLEMENT)
            - ไม่ต้องทำอันนี้
        """.trimIndent()

        val steps = listOf(
            PlannedStep(
                stepId = "s1",
                sequenceNumber = 1,
                title = "Part 1: Core Logic & Domain Models",
                description = "Core",
                expectedOutput = "Core output",
                assignedAgentId = "agent-02",
            ),
            PlannedStep(
                stepId = "s2",
                sequenceNumber = 2,
                title = "Part 1 Review & QA: Core Logic & Domain Models",
                description = "QA",
                expectedOutput = "Review verdict",
                assignedAgentId = "agent-01",
                requiresReview = true,
            ),
            PlannedStep(
                stepId = "s3",
                sequenceNumber = 3,
                title = "Part 2: UI Components & Screens",
                description = "UI",
                expectedOutput = "UI output",
                assignedAgentId = "agent-03",
            ),
        )
        val candidates = listOf(
            AgentProfileEntity(
                agentId = "agent-01",
                displayName = "SPV",
                role = "Manager",
                providerId = "p1",
                modelId = "m1",
                capabilities = setOf("review"),
            ),
            AgentProfileEntity(
                agentId = "agent-02",
                displayName = "Dev",
                role = "Developer",
                providerId = "p1",
                modelId = "m2",
                capabilities = setOf("code"),
            ),
            AgentProfileEntity(
                agentId = "agent-03",
                displayName = "Specialist",
                role = "UI Specialist",
                providerId = "p1",
                modelId = "m3",
                capabilities = setOf("code", "ui"),
            ),
        )

        val formatted = SpvPlanResponseFormatter.formatOwnerPlanBrief(
            objective = objective,
            assignedSteps = steps,
            candidates = candidates,
            parallelSwarmEnabled = true,
        )

        assertFalse("Must not leak raw 6-step boilerplate header", formatted.contains("วางแผนงานเสร็จแล้ว ("))
        assertFalse("Must not leak raw Part 1 boilerplate", formatted.contains("Part 1: Core Logic & Domain Models"))
        assertFalse("Must exclude rejected ideas section", formatted.contains("ไม่ต้องทำอันนี้"))
        assertTrue(formatted.contains("เพิ่มระบบรอ GitHub Actions"))
        assertTrue(formatted.contains("Dev:"))
        assertTrue(formatted.contains("Specialist:"))
        assertTrue(formatted.contains("SPV:"))
    }

    // ==================== 5. MANAGER TASK QUEUE TRACKER ====================

    @Test
    fun `manager task queue tracker appends new commands cleanly while active runs and purges completed before reply`() {
        var now = 1_000L
        val tracker = ManagerTaskQueueTracker(nowProvider = { now })

        // Enqueue first command -> becomes RUNNING
        val s1 = tracker.enqueueCommand("T-1", "proj-1", "Build APK downloader")
        assertEquals("T-1", s1.activeItem?.taskId)
        assertEquals(ManagerQueueItemStatus.RUNNING, s1.activeItem?.status)
        assertTrue(s1.pendingQueue.isEmpty())

        // Enqueue second & third commands while T-1 is still running -> cleanly queued without corrupting T-1
        now += 100L
        tracker.enqueueCommand("T-2", "proj-1", "Fix AI Office walking", priority = 5)
        now += 100L
        val s3 = tracker.enqueueCommand("T-3", "proj-1", "Urgent stop button fix", priority = 9)

        assertEquals("T-1", s3.activeItem?.taskId)
        assertEquals(listOf("T-3", "T-2"), s3.pendingQueue.map { it.taskId })
        assertEquals(3, s3.totalPendingAndActive)

        // Complete T-1 -> completely purged from active/pending, archived in history, T-3 promoted!
        val archived = tracker.completeAndPurgeTask("T-1", "# Summary T-1")
        assertEquals(ManagerQueueItemStatus.COMPLETED, archived?.status)
        val afterComplete = tracker.snapshot.value
        assertEquals("T-3", afterComplete.activeItem?.taskId)
        assertEquals(listOf("T-2"), afterComplete.pendingQueue.map { it.taskId })
        assertFalse(afterComplete.pendingQueue.any { it.taskId == "T-1" })
        assertEquals("T-1", afterComplete.completedHistory.first().taskId)

        // Stop All immediately clears active and pending work
        val afterStop = tracker.stopAll()
        assertNull(afterStop.activeItem)
        assertTrue(afterStop.pendingQueue.isEmpty())
        assertFalse(afterStop.hasActiveWork)

        // Reconcile with store never revives COMPLETED or CANCELLED tasks
        val reconciled = tracker.reconcileWithStore(
            projectId = "proj-1",
            tasks = listOf(
                TaskEntity("T-DONE", "proj-1", "Done", "desc", status = PersistentTaskStatus.COMPLETED),
                TaskEntity("T-STOP", "proj-1", "Stopped", "desc", status = PersistentTaskStatus.CANCELLED, ownerStopRequested = true),
            ),
        )
        assertFalse(reconciled.hasActiveWork)
    }

    // ==================== 6. PARALLEL BATCH PLANNER ====================

    @Test
    fun `parallel batch planner prioritizes critical path avoids file conflicts and rebalances idle coders`() {
        val stepA = TaskStepEntity(
            stepId = "sA",
            taskId = "T-P",
            sequenceNumber = 1,
            title = "Core Engine",
            description = "Core",
            assignedAgentId = "agent-02",
            targetFiles = listOf("app/src/main/Core.kt"),
            status = StepStatus.READY,
            idempotencyKey = "kA",
        )
        val stepB = TaskStepEntity(
            stepId = "sB",
            taskId = "T-P",
            sequenceNumber = 2,
            title = "UI Layer",
            description = "UI",
            assignedAgentId = "agent-02", // initially same agent -> should be stolen by idle agent-03!
            targetFiles = listOf("app/src/main/Ui.kt"),
            status = StepStatus.READY,
            idempotencyKey = "kB",
        )
        val stepConflict = TaskStepEntity(
            stepId = "sC",
            taskId = "T-P",
            sequenceNumber = 3,
            title = "Conflicting Core Edit",
            description = "Same file as sA",
            assignedAgentId = "agent-04",
            targetFiles = listOf("app/src/main/Core.kt"),
            status = StepStatus.READY,
            idempotencyKey = "kC",
        )
        val stepDownstream = TaskStepEntity(
            stepId = "sFinal",
            taskId = "T-P",
            sequenceNumber = 4,
            title = "Integration",
            description = "Depends on sA and sB",
            assignedAgentId = "agent-01",
            dependencies = listOf("sA", "sB"),
            status = StepStatus.PENDING,
            idempotencyKey = "kF",
        )

        val rebalanced = ParallelBatchPlanner.rebalanceForIdleCoders(
            eligibleSteps = listOf(stepA, stepB, stepConflict),
            availableCoderIds = listOf("agent-02", "agent-03", "agent-04"),
        )
        assertEquals("agent-02", rebalanced[0].assignedAgentId)
        assertEquals("agent-03", rebalanced[1].assignedAgentId)

        val batch = ParallelBatchPlanner.selectOptimalParallelBatch(
            allSteps = rebalanced + stepDownstream,
            eligibleSteps = rebalanced,
            maxConcurrency = 3,
        )
        assertEquals(listOf("sA", "sB"), batch.map { it.stepId })
        assertFalse("Conflicting target file step must not share wave with sA", batch.any { it.stepId == "sC" })
    }

    // ==================== 7. RECURSIVE FOLDER LAST-MODIFIED ENGINE ====================

    @Test
    fun `workspace file tree engine propagates nested file mtime up to top-level folder`() {
        val root = tempFolder.newFolder("mtime-ws")
        val nestedDir = File(root, "app/src/main/java").apply { mkdirs() }
        val deepFile = File(nestedDir, "Engine.kt").apply { writeText("class Engine") }
        val siblingFile = File(root, "README.md").apply { writeText("# Readme") }

        val baseline = 1_700_000_000_000L
        val newer = 1_700_000_500_000L
        File(root, "app").setLastModified(baseline)
        File(root, "app/src").setLastModified(baseline)
        File(root, "app/src/main").setLastModified(baseline)
        nestedDir.setLastModified(baseline)
        siblingFile.setLastModified(baseline)
        deepFile.setLastModified(newer)

        val snapshot = WorkspaceFileTreeEngine.captureSnapshot(root)
        assertEquals(newer, snapshot.entries["app"]?.lastModifiedMs)
        assertEquals(newer, snapshot.entries["app/src/main/java"]?.lastModifiedMs)

        val topChildren = WorkspaceFileTreeEngine.listDirectoryChildren(root)
        val appNode = topChildren.first { it.relativePath == "app" }
        assertEquals(newer, appNode.lastModifiedMs)

        val treePage = WorkspaceFileTreeEngine.listVisibleTreeNodes(root, expandedDirs = emptySet())
        assertEquals(newer, treePage.nodes.first { it.relativePath == "app" }.lastModifiedMs)
    }

    // ==================== 8. AI OFFICE CORE ENGINE UPGRADES ====================

    @Test
    fun `ai office exposes owner avatar walks agents to live conversation partner and drives idle life`() {
        val engine = OfficeWorldEngine()
        val dev = AgentState(
            config = AgentConfig(
                slot = AgentSlot.AGENT_2,
                name = "Dev",
                role = AgentRole(AgentRoleType.SOFTWARE_ENGINEER, systemInstructions = "Code", responsibilities = listOf("Code")),
            ),
            activityState = AgentActivityState(ActivityType.WAITING, "", "IDLE"),
            lifecycleState = AgentLifecycleState.IDLE,
            isWorking = false,
        )
        val qa = AgentState(
            config = AgentConfig(
                slot = AgentSlot.AGENT_4,
                name = "QA",
                role = AgentRole(AgentRoleType.TESTER, systemInstructions = "Test", responsibilities = listOf("Test")),
            ),
            activityState = AgentActivityState(ActivityType.WAITING, "", "IDLE"),
            lifecycleState = AgentLifecycleState.IDLE,
            isWorking = false,
        )

        engine.synchronizeWithRuntime(
            OfficeRuntimeInput(agents = listOf(dev, qa), ownerName = "En", nowMs = 1_000L),
        )

        // 1. Owner avatar is present in Executive Office without breaking 1:1 agent character count
        val initialSnap = engine.snapshot.value
        assertEquals(2, initialSnap.characters.size)
        assertNotNull(initialSnap.ownerCharacter)
        assertTrue(initialSnap.ownerCharacter!!.isOwnerAvatar)
        assertEquals("En", initialSnap.ownerCharacter!!.displayName)
        assertEquals(OfficeRoomManager.ROOM_EXECUTIVE, initialSnap.ownerCharacter!!.currentRoomId)
        assertEquals(3, initialSnap.allRenderableCharacters().size)

        // 2. Live Agent-to-Agent conversation: Dev walks directly to stand adjacent to QA & both talk
        assertTrue(
            engine.triggerAgentConversation(
                initiatorAgentId = AgentSlot.AGENT_2.id,
                targetAgentId = AgentSlot.AGENT_4.id,
                message = "Reviewing ApkDeliveryManager",
                type = OfficeInteractionType.CODE_REVIEW,
            ),
        )
        // Tick until Dev arrives and enters IN_CONVERSATION
        var sawConversation = false
        repeat(400) {
            engine.tick(50L)
            val snap = engine.snapshot.value
            val ix = snap.activeInteractions.firstOrNull()
            if (ix?.phase == OfficeInteractionPhase.IN_CONVERSATION) {
                val devChar = snap.characters.first { it.agentId == AgentSlot.AGENT_2.id }
                val qaChar = snap.characters.first { it.agentId == AgentSlot.AGENT_4.id }
                assertTrue(
                    "Dev should stand close to QA during conversation",
                    devChar.position.horizontalDistanceTo(qaChar.position) <= 2.2f,
                )
                assertEquals(CharacterAnimationState.TALKING, qaChar.animationState)
                sawConversation = true
            }
        }
        assertTrue("Expected live agent-to-agent conversation phase", sawConversation)

        // 3. Autonomous idle life: after idle interval elapses, an idle agent starts wandering with a thought
        var sawAutonomousActivity = false
        repeat(250) {
            engine.tick(100L)
            val snap = engine.snapshot.value
            if (snap.characters.any { it.autonomousActivity != AutonomousIdleActivity.NONE && it.currentThought.isNotBlank() }) {
                sawAutonomousActivity = true
            }
        }
        assertTrue("Idle AI agents should autonomously wander with live thoughts", sawAutonomousActivity)
    }

}

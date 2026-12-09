package com.jarves.mh.runtime

import com.jarves.mh.multiagent.engine.CompactEvidenceRecord
import com.jarves.mh.multiagent.engine.CompactEvidenceParser
import com.jarves.mh.multiagent.engine.VerificationCache
import com.jarves.mh.multiagent.git.GitHubCliGitAuth
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

enum class OffloadPhase {
    IDLE, PLANNING, CODING, PREPARING_REMOTE_EXECUTION, COMMITTING, PUSHING,
    WAITING_FOR_RUNNER, REMOTE_SETUP, REMOTE_TESTING, REMOTE_BUILDING, VERIFYING_EVIDENCE,
    REPAIRING, ARTIFACT_READY, COMPLETED, FAILED, BLOCKED,
}

data class OffloadResult(
    val phase: OffloadPhase,
    val detail: String,
    val head: String? = null,
    val runId: Long? = null,
    val testCommand: String? = null,
    val buildPassed: Boolean = false,
    val artifactUrl: String? = null,
    val artifactName: String? = null,
    val artifactDigest: String? = null,
    val repository: String? = null,
) {
    val passed: Boolean get() = phase == OffloadPhase.COMPLETED || phase == OffloadPhase.ARTIFACT_READY
}

internal data class OffloadWorkflow(
    val file: String,
    val job: String,
    val step: String,
    val command: String,
    val push: Boolean,
    val dispatch: Boolean,
    val pushBranches: List<String> = emptyList(),
    val pushBranchesIgnored: List<String> = emptyList(),
) {
    fun pushApplies(branch: String): Boolean {
        if (!push) return false
        if (pushBranchesIgnored.any { branchGlobMatches(it, branch) }) return false
        if (pushBranches.isEmpty()) return true
        return pushBranches.fold(false) { included, pattern ->
            if (branchGlobMatches(pattern.removePrefix("!"), branch)) !pattern.startsWith('!') else included
        }
    }

    private fun branchGlobMatches(pattern: String, branch: String): Boolean {
        val parts = pattern.split("**").map { section ->
            section.split('*').joinToString("[^/]*") { part ->
                part.split('?').joinToString("[^/]") { Regex.escape(it) }
            }
        }
        return Regex(parts.joinToString(".*")).matches(branch)
    }

    companion object {
        fun inferredTests(workspace: File): String? =
            workflows(workspace).firstOrNull { WorkspaceToolExecutor.isTestCommand(it.command) }?.command

        fun select(workspace: File, command: String): OffloadWorkflow? =
            workflows(workspace).firstOrNull {
                CompactEvidenceParser.commandScope(it.command) == CompactEvidenceParser.commandScope(command)
            }

        private fun workflows(workspace: File): Sequence<OffloadWorkflow> =
            File(workspace, ".github/workflows").listFiles().orEmpty().asSequence()
                .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.name.matches(Regex("[A-Za-z0-9_.-]+\\.ya?ml")) && it.length() <= 256 * 1024 }
                .sortedBy(File::getName)
                .flatMap fileLoop@ { file ->
                    val workflow = runCatching {
                        val options = LoaderOptions().apply { maxAliasesForCollections = 0 }
                        Yaml(SafeConstructor(options)).load<Any>(file.readText()) as? Map<*, *>
                    }.getOrNull() ?: return@fileLoop emptySequence()
                    // SnakeYAML supports YAML 1.1, where an unquoted 'on' is a boolean key.
                    val triggers = workflow["on"] ?: workflow[true]
                    val events = when (triggers) {
                        is Map<*, *> -> triggers.keys
                        is List<*> -> triggers
                        else -> listOf(triggers)
                    }
                    if ("push" !in events && "workflow_dispatch" !in events) return@fileLoop emptySequence()
                    val pushFilters = (triggers as? Map<*, *>)?.get("push") as? Map<*, *>
                    val branches = (pushFilters?.get("branches") as? List<*>).orEmpty().filterIsInstance<String>()
                    val ignored = (pushFilters?.get("branches-ignore") as? List<*>).orEmpty().filterIsInstance<String>()
                    val jobs = workflow["jobs"] as? Map<*, *> ?: return@fileLoop emptySequence()
                    jobs.asSequence().flatMap jobLoop@ { (id, rawJob) ->
                        val job = rawJob as? Map<*, *> ?: return@jobLoop emptySequence()
                        if (job["continue-on-error"] != null && job["continue-on-error"] != false) return@jobLoop emptySequence()
                        val jobName = (job["name"] ?: id) as? String ?: return@jobLoop emptySequence()
                        val steps = (job["steps"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                        steps.asSequence().mapNotNull { step ->
                            val run = (step["run"] as? String)?.trim()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                            val name = step["name"] as? String ?: "Run ${run.lineSequence().first()}"
                            if (step["continue-on-error"] != null && step["continue-on-error"] != false) return@mapNotNull null
                            OffloadWorkflow(file.name, jobName, name, run, "push" in events, "workflow_dispatch" in events, branches, ignored)
                        }
                    }
                }
    }
}

/** Executes only repository-defined Actions workflows. Agent shell strings are never sent to GitHub. */
internal class GitHubOffload(
    private val shell: GitHubApkShell,
    private val storage: File,
    private val expectedLogin: () -> String?,
    private val onUpdate: (File, OffloadResult) -> Unit = { _, _ -> },
) {
    private val execution = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    suspend fun execute(
        workspace: File,
        taskId: String?,
        command: String,
        taskFiles: Set<String>,
        progress: suspend (String) -> Unit = {},
    ): OffloadResult = execution.computeIfAbsent(workspace.canonicalPath) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            try {
                runPipeline(workspace, taskId, command, taskFiles, progress)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                OffloadResult(OffloadPhase.BLOCKED,
                    "GitHub Actions verification stopped: ${GitHubCliGitAuth.sanitizeSecrets(error.message.orEmpty()).take(500)}")
                    .also { onUpdate(workspace, it) }
            }
        }
    }

    private suspend fun runPipeline(
        workspace: File,
        taskId: String?,
        command: String,
        taskFiles: Set<String>,
        progress: suspend (String) -> Unit,
    ): OffloadResult {
        fun query(script: String): String? = shell.run(workspace, GitHubApkBuildService.GUEST_WORKSPACE, script)
            .let { (code, output) -> output.trim().takeIf { code == 0 } }
        fun blocked(detail: String) = OffloadResult(OffloadPhase.BLOCKED, detail).also { onUpdate(workspace, it) }
        fun json(script: String) = query(script)?.let { runCatching { JSONObject(it) }.getOrNull() }

        progress("Preparing GitHub Actions verification")
        onUpdate(workspace, OffloadResult(OffloadPhase.PREPARING_REMOTE_EXECUTION, "Selecting a project workflow"))
        val workflow = OffloadWorkflow.select(workspace, command)
            ?: return blocked("No checked-in GitHub Actions step matches $command. Add a named step to the appropriate project workflow.")
        if (query("""test "$(git rev-parse --show-toplevel)" = "$(pwd -P)" """) == null) {
            return blocked("Open the repository root before starting GitHub Actions.")
        }
        val fetch = query("git remote get-url origin") ?: return blocked("Configure a GitHub origin first.")
        val push = query("git remote get-url --push --all origin") ?: return blocked("Configure a single GitHub push target.")
        val repo = remoteRepo(fetch) ?: return blocked("Origin must be a GitHub repository.")
        if (!repo.equals(remoteRepo(push), true)) return blocked("Origin fetch and push point to different repositories.")
        if (!push.startsWith("https://github.com/") || !fetch.startsWith("https://github.com/")) {
            return blocked("Use an HTTPS GitHub origin to run with the connected account.")
        }
        val branch = query("git symbolic-ref --quiet --short HEAD")?.takeIf { branchPattern.matches(it) }
            ?: return blocked("Check out a branch before starting GitHub Actions.")
        val pushExpected = workflow.pushApplies(branch)
        if (!pushExpected && !workflow.dispatch) return blocked("The workflow does not run on $branch.")
        val login = expectedLogin()?.takeIf(String::isNotBlank) ?: return blocked("Connect GitHub in Settings.")
        if (!login.equals(query("gh api user --jq .login"), true)) return blocked("The active GitHub account does not match Settings.")
        val startingHead = query("git rev-parse --verify HEAD")?.takeIf { shaPattern.matches(it) }
            ?: return blocked("Create the initial commit before offloading.")
        val status = query("git -c core.fsmonitor=false status --porcelain --untracked-files=all -- . ':(exclude).orqen/'")
            ?: return blocked("Cannot inspect the Git worktree.")
        if (status.isNotBlank()) {
            if (query("gh api repos/$repo --jq .permissions.push") != "true") return blocked("GitHub write permission is required for $repo.")
            if (taskFiles.isEmpty() || taskFiles.any { !allowedSource(it) }) {
                return blocked("Review and commit the changed files before starting GitHub Actions.")
            }
            if (query("git diff --cached --name-only") != "") return blocked("Review the existing staged files before starting GitHub Actions.")
            onUpdate(workspace, OffloadResult(OffloadPhase.COMMITTING, "Committing task files"))
            val paths = taskFiles.sorted().joinToString(" ") { quote(it) }
            val committed = query(
                """
                set -e
                test "$(git rev-parse --verify HEAD)" = ${quote(startingHead)}
                test "$(git symbolic-ref --short HEAD)" = ${quote(branch)}
                test -z "$(git ls-files -u)"
                for path in $paths; do
                  test ! -d "${'$'}path"
                  if git --literal-pathspecs ls-files -- "${'$'}path" | grep -Fqx -- "${'$'}path" || test -f "${'$'}path"; then
                    git -c core.fsmonitor=false -c core.hooksPath=/dev/null --literal-pathspecs add -A -- "${'$'}path"
                  fi
                done
                if ! git diff --cached --quiet; then
                  git -c core.hooksPath=/dev/null -c user.name=ORQEN -c user.email=orqen@users.noreply.github.com commit -m 'Verify task with GitHub Actions'
                fi
                """.trimIndent(),
            )
            if (committed == null) return blocked("Could not commit the selected task files. Inspect Git status before retrying.")
            if (query("git -c core.fsmonitor=false status --porcelain --untracked-files=all -- . ':(exclude).orqen/'") != "") {
                return blocked("The worktree has additional changes outside the committed task files.")
            }
        }

        val head = query("git rev-parse --verify HEAD")?.takeIf { shaPattern.matches(it) }
            ?: return blocked("Cannot resolve the exact commit to send to GitHub.")
        val ref = "refs/heads/$branch"
        val endpoint = "repos/$repo/actions/workflows/${workflow.file}"
        val stateKey = VerificationCache.sha256(listOf(repo.lowercase(), branch, head, workflow.file).joinToString("\n").toByteArray())
        val state = File(storage, "$stateKey.json")
        val previous = runCatching { JSONObject(state.readText()) }.getOrNull()
        fun persist(phase: OffloadPhase, runId: Long? = null, dispatchRequested: Boolean = false,
            proof: OffloadResult? = null, artifactId: Long? = null, expiresAt: String? = null,
        ) {
            val record = JSONObject()
                .put("taskId", taskId).put("repository", repo).put("branch", branch).put("head", head)
                .put("workflow", workflow.file).put("verificationScope", workflow.command)
                .put("phase", phase.name).put("runId", runId)
                .put("dispatchRequested", dispatchRequested || previous?.optBoolean("dispatchRequested") == true)
            if (proof?.passed == true) {
                record.put("testPassed", true).put("buildPassed", proof.buildPassed)
                    .put("artifactId", artifactId).put("artifactName", proof.artifactName)
                    .put("artifactDigest", proof.artifactDigest).put("artifactExpiresAt", expiresAt)
            }
            storage.mkdirs()
            val temporary = File.createTempFile(stateKey, ".tmp", storage)
            try {
                java.io.FileOutputStream(temporary).use {
                    it.write(record.toString().toByteArray())
                    it.fd.sync()
                }
                java.nio.file.Files.move(temporary.toPath(), state.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
        }

        fun remoteHead(): String? {
            val auth = "-c credential.helper= -c 'credential.helper=!gh auth git-credential'"
            return query("GIT_TERMINAL_PROMPT=0 git $auth ls-remote origin ${quote(ref)}")
                ?.substringBefore('\t')
        }
        val remote = remoteHead() ?: return blocked("Cannot verify the current GitHub branch.")
        if (remote != head) {
            if (query("gh api repos/$repo --jq .permissions.push") != "true") return blocked("GitHub write permission is required for $repo.")
            persist(OffloadPhase.PUSHING)
            onUpdate(workspace, OffloadResult(OffloadPhase.PUSHING, "Pushing $branch", head))
            val (exit, error) = shell.run(
                workspace, GitHubApkBuildService.GUEST_WORKSPACE,
                """
                set -e
                test "$(git remote get-url origin)" = ${quote(fetch)}
                test "$(git remote get-url --push --all origin)" = ${quote(push)}
                test "$(git rev-parse --verify HEAD)" = ${quote(head)}
                GIT_TERMINAL_PROMPT=0 git -c core.hooksPath=/dev/null -c credential.helper= -c 'credential.helper=!gh auth git-credential' push --porcelain origin ${quote("$head:$ref")}
                """.trimIndent(),
            )
            if (exit != 0) return blocked("Push failed: ${GitHubCliGitAuth.sanitizeSecrets(error).takeLast(750)}")
            if (remoteHead() != head) return blocked("GitHub did not confirm the pushed revision.")
        }

        if (previous?.optBoolean("testPassed") == true &&
            previous.optString("verificationScope") == workflow.command
        ) {
            val cachedRun = previous.optLong("runId").takeIf { it > 0 }
            val cachedArtifact = previous.optLong("artifactId").takeIf { it > 0 }
            val alive = cachedArtifact == null || runCatching {
                java.time.Instant.parse(previous.optString("artifactExpiresAt")).isAfter(java.time.Instant.now())
            }.getOrDefault(false)
            if (cachedRun != null && alive) {
                val url = cachedArtifact?.let { "https://github.com/$repo/actions/runs/$cachedRun/artifacts/$it" }
                return OffloadResult(
                    if (url == null) OffloadPhase.COMPLETED else OffloadPhase.ARTIFACT_READY,
                    "Reused verified GitHub Actions #$cachedRun · ${workflow.step}", head, cachedRun,
                    workflow.command, previous.optBoolean("buildPassed"), url,
                    previous.optString("artifactName").takeIf(String::isNotBlank),
                    previous.optString("artifactDigest").takeIf(String::isNotBlank), repo,
                ).also { onUpdate(workspace, it) }
            }
        }

        var runId = previous?.optLong("runId", 0L)?.takeIf { it > 0 }
        fun findRun(): Long? {
            val runs = json("gh api ${quote("$endpoint/runs?head_sha=$head&per_page=25")}")?.optJSONArray("workflow_runs") ?: return null
            return (0 until runs.length()).asSequence().mapNotNull(runs::optJSONObject)
                .firstOrNull { it.optString("head_sha") == head && it.optString("head_branch") == branch &&
                    it.optString("event") in setOf("push", "workflow_dispatch") }
                ?.optLong("id")?.takeIf { it > 0 }
        }
        runId = runId ?: findRun()
        if (runId == null && !pushExpected && workflow.dispatch && previous?.optBoolean("dispatchRequested") != true) {
            if (remoteHead() != head) return blocked("The remote branch changed before workflow dispatch.")
            persist(OffloadPhase.WAITING_FOR_RUNNER, dispatchRequested = true)
            if (query("gh workflow run ${quote(workflow.file)} --repo $repo --ref ${quote(branch)}") == null) {
                return blocked("GitHub could not confirm dispatch. Check the Actions page before starting another run.")
            }
        }

        var waitMs = 4_000L
        var completed: JSONObject? = null
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 95 * 60_000L) {
            runId = runId ?: findRun()
            val run = runId?.let { json("gh api repos/$repo/actions/runs/$it") }
            if (run != null && (run.optString("head_sha") != head || run.optString("head_branch") != branch ||
                    run.optString("path").substringBefore('@') != ".github/workflows/${workflow.file}")) {
                return blocked("Workflow result belongs to a different revision, branch, or workflow.")
            }
            if (run?.optString("status") == "completed") {
                completed = run
                break
            }
            if (runId == null && System.currentTimeMillis() - started > 3 * 60_000L) break
            val phase = when {
                run?.optString("status") != "in_progress" -> OffloadPhase.WAITING_FOR_RUNNER
                else -> {
                    val activeStep = query(
                        "gh api 'repos/$repo/actions/runs/$runId/jobs?per_page=50' --jq '.jobs[].steps[] | select(.status == \"in_progress\") | .name'",
                    ).orEmpty().lowercase()
                    when {
                        "test" in activeStep -> OffloadPhase.REMOTE_TESTING
                        listOf("build", "compile", "assemble", "package").any { it in activeStep } -> OffloadPhase.REMOTE_BUILDING
                        else -> OffloadPhase.REMOTE_SETUP
                    }
                }
            }
            persist(phase, runId, dispatchRequested = !pushExpected && workflow.dispatch)
            onUpdate(workspace, OffloadResult(phase, "Waiting for GitHub Actions", head, runId, repository = repo))
            progress("GitHub Actions ${runId?.let { "#$it" } ?: "queued"}")
            delay(waitMs)
            waitMs = (waitMs * 3 / 2).coerceAtMost(30_000)
        }
        val id = runId ?: return blocked("GitHub Actions did not register a run for this branch and commit.")
        val run = completed ?: return blocked("GitHub Actions is still running. Resume to continue monitoring run #$id.")
        if (run.optString("conclusion") != "success") {
            val log = query("gh run view $id --repo $repo --log-failed | tail -c 6000").orEmpty()
            val detail = "GitHub Actions #$id ${run.optString("conclusion")}.\n" +
                GitHubCliGitAuth.sanitizeSecrets(log).takeLast(4500)
            persist(OffloadPhase.FAILED, id)
            return OffloadResult(OffloadPhase.FAILED, detail, head, id, workflow.command).also { onUpdate(workspace, it) }
        }

        val attempt = run.optInt("run_attempt").takeIf { it > 0 } ?: return blocked("Unknown workflow attempt.")
        val runEndpoint = "repos/$repo/actions/runs/$id"
        persist(OffloadPhase.VERIFYING_EVIDENCE, id)
        onUpdate(workspace, OffloadResult(OffloadPhase.VERIFYING_EVIDENCE, "Validating GitHub Actions results", head, id))
        val jobsResult = json("gh api ${quote("$runEndpoint/attempts/$attempt/jobs?per_page=100")}")
            ?: return blocked("Cannot read job metadata for run #$id.")
        val jobs = jobsResult.optJSONArray("jobs") ?: return blocked("GitHub returned incomplete job metadata.")
        if (jobsResult.optInt("total_count") > jobs.length()) return blocked("Run has more jobs than the verification response includes.")
        val matches = (0 until jobs.length()).mapNotNull(jobs::optJSONObject)
            .filter { it.optString("name") == workflow.job && it.optString("conclusion") == "success" }
        val requiredStepPassed = matches.isNotEmpty() && matches.all { job ->
            val steps = job.optJSONArray("steps") ?: return@all false
            (0 until steps.length()).mapNotNull(steps::optJSONObject)
                .singleOrNull { it.optString("name") == workflow.step }?.optString("conclusion") == "success"
        }
        if (!requiredStepPassed) return blocked("GitHub Actions did not execute the required step ${workflow.step} successfully.")
        val artifacts = json("gh api ${quote("$runEndpoint/artifacts?per_page=100")}")?.optJSONArray("artifacts")
        val apk = artifacts?.let { list ->
            (0 until list.length()).asSequence().mapNotNull(list::optJSONObject).firstOrNull {
                it.optString("name") in setOf("orqen-online-debug-apk", "app-debug-apk") &&
                    !it.optBoolean("expired") && it.optLong("id") > 0 &&
                    CompactEvidenceRecord.normalizeDigest(it.optString("digest")) != null
            }
        }
        val checkoutHead = query("git rev-parse --verify HEAD")
        val checkoutStatus = query("git -c core.fsmonitor=false status --porcelain --untracked-files=all -- . ':(exclude).orqen/'")
        if (checkoutHead != head || checkoutStatus != "") return blocked("The checked-out source changed while GitHub Actions was running.")
        val digest = (apk?.optString("digest") ?: artifacts?.let { list ->
            (0 until list.length()).asSequence().mapNotNull(list::optJSONObject)
                .filter { !it.optBoolean("expired") }
                .map { it.optString("digest") }
                .firstOrNull { CompactEvidenceRecord.normalizeDigest(it) != null }
        })?.let { CompactEvidenceRecord.normalizeDigest(it) }
        val artifactUrl = apk?.let { "https://github.com/$repo/actions/runs/$id/artifacts/${it.optLong("id")}" }
        val built = matches.any { job ->
            val steps = job.optJSONArray("steps") ?: return@any false
            (0 until steps.length()).mapNotNull(steps::optJSONObject).any { step ->
                step.optString("conclusion") == "success" &&
                    step.optString("name").contains(Regex("(?i)\\b(build|assemble|compile|package)\\b"))
            }
        }
        val result = OffloadResult(
            if (artifactUrl == null) OffloadPhase.COMPLETED else OffloadPhase.ARTIFACT_READY,
            "Verified GitHub Actions #$id · ${workflow.job} / ${workflow.step}",
            head, id, workflow.command, built, artifactUrl, apk?.optString("name"), digest, repo,
        )
        persist(result.phase, id, proof = result, artifactId = apk?.optLong("id"), expiresAt = apk?.optString("expires_at"))
        return result.also { onUpdate(workspace, it) }
    }

    companion object {
        private val shaPattern = Regex("[a-fA-F0-9]{40}")
        private val branchPattern = Regex("[A-Za-z0-9][A-Za-z0-9._/-]*")
        private val remotePattern = Regex("(?:https://github\\.com/|git@github\\.com:|ssh://git@github\\.com/)([A-Za-z0-9-]+/[A-Za-z0-9_.-]+)")
        private fun remoteRepo(url: String) = remotePattern.matchEntire(url)?.groupValues?.get(1)?.removeSuffix(".git")
        private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

        internal fun allowedSource(path: String): Boolean {
            val parts = path.split('/')
            if (path.isBlank() || path.any { it.isISOControl() || it == '\\' } || parts.any { it in setOf("", ".", "..") }) return false
            val disallowed = setOf(".git", ".orqen", ".gradle", ".idea", "node_modules", "build", "dist", "target", ".venv", "__pycache__", "apk")
            return parts.none { it in disallowed || it.startsWith(".env") || it.contains("credential", ignoreCase = true) } &&
                !path.endsWith(".apk", true) && !path.endsWith(".aab", true) && !path.endsWith(".zip", true) &&
                !path.endsWith(".keystore", true) && !path.endsWith(".pem", true) && !path.endsWith(".key", true)
        }
    }
}

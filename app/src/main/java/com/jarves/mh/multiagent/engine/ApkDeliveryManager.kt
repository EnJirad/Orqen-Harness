package com.jarves.mh.multiagent.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pure domain lifecycle stage for post-push GitHub Actions CI verification and
 * browser-based APK artifact delivery.
 *
 * Strictly metadata-only: never downloads ZIP archives, never extracts APKs locally,
 * never tracks in-app download progress, and never installs APKs from the build flow.
 */
enum class ApkDeliveryStatus {
    IDLE,
    WAITING_FOR_BUILD,
    BUILDING,
    RESOLVING_ARTIFACT,
    ARTIFACT_READY,
    FAILED,
}

data class GitHubRepoCoordinates(
    val owner: String,
    val repo: String,
) {
    val slug: String get() = "$owner/$repo"

    /** `owner/repo`, the form GitHub's API and chat summaries use. */
    val fullName: String get() = slug
}

data class GitHubWorkflowRunInfo(
    val runId: Long,
    val status: String, // queued, in_progress, completed, waiting, requested
    val conclusion: String?, // success, failure, cancelled, timed_out, skipped, null
    val headSha: String,
    val htmlUrl: String = "",
    val workflowName: String = "android-build",
    val createdAt: String = "",
) {
    val isCompleted: Boolean get() = status.equals("completed", ignoreCase = true)
    val isSuccess: Boolean get() = isCompleted && conclusion.equals("success", ignoreCase = true)
    val isTerminalFailure: Boolean
        get() = isCompleted && !conclusion.equals("success", ignoreCase = true)
}

data class GitHubArtifactInfo(
    val artifactId: Long,
    val name: String,
    val sizeInBytes: Long,
    val archiveDownloadUrl: String = "",
    val workflowRunId: Long? = null,
    val workflowRunHeadSha: String? = null,
    val expired: Boolean = false,
    val createdAt: String = "",
    val expiresAt: String = "",
)

data class ApkDeliveryConfig(
    val repo: GitHubRepoCoordinates,
    val commitSha: String,
    val branch: String = "main",
    val workflowFileOrName: String = "android-build.yml",
    val preferredArtifactName: String = DEFAULT_ARTIFACT_NAME,
    val githubToken: String? = null,
    val pollIntervalMs: Long = 10_000L,
    val maxWaitMs: Long = 20 * 60_000L,
    val apiBaseUrl: String = "https://api.github.com",
) {
    companion object {
        const val DEFAULT_ARTIFACT_NAME = "orqen-online-debug-apk"
    }
}

data class ApkDeliveryState(
    val status: ApkDeliveryStatus = ApkDeliveryStatus.IDLE,
    val repoSlug: String? = null,
    val workflowName: String = "android-build",
    val artifactName: String = ApkDeliveryConfig.DEFAULT_ARTIFACT_NAME,
    val artifactId: Long? = null,
    val runId: String? = null,
    val commitSha: String? = null,
    val artifactDownloadUrl: String? = null,
    val workflowRunUrl: String? = null,
    val fileSizeBytes: Long = 0L,
    val requiresBrowserLoginNote: Boolean = true,
    val statusDetail: String? = null,
    val errorMessage: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class ApkDeliveryResult(
    val success: Boolean,
    val state: ApkDeliveryState,
    val artifactDownloadUrl: String? = state.artifactDownloadUrl,
    val workflowRunUrl: String? = state.workflowRunUrl,
    val artifactId: Long? = state.artifactId,
    val runId: Long? = state.runId?.toLongOrNull(),
    val commitSha: String? = state.commitSha,
)

/**
 * Pure JSON metadata HTTP transport abstraction so unit tests can verify CI polling,
 * strict Commit-SHA matching, artifact metadata selection, and token-free URL construction
 * deterministically without live network or binary ZIP downloads.
 */
interface ApkDeliveryHttpClient {
    suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse
}

data class HttpJsonResponse(
    val statusCode: Int,
    val body: String,
)

/**
 * Default [HttpURLConnection]-based GitHub REST metadata client running strictly on [Dispatchers.IO].
 * Fetches workflow run and artifact metadata JSON only; never downloads binary artifact archives.
 */
class DefaultGitHubApkHttpClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 60_000,
) : ApkDeliveryHttpClient {

    override suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse = withContext(ioDispatcher) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "ORQEN-Android-Client")
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpJsonResponse(statusCode = code, body = text)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Native Kotlin post-push GitHub Actions CI Watcher & Artifact Metadata Resolver.
 *
 * Lifecycle:
 *   push -> WAITING_FOR_BUILD -> BUILDING -> RESOLVING_ARTIFACT -> ARTIFACT_READY (or FAILED)
 *
 * Performance & Security Guarantees:
 * - Pure Native Kotlin logic — zero LLM calls and zero AI tokens while waiting for CI or building URLs.
 * - Strictly matches workflow runs and artifacts against the pushed Commit SHA (never falls back to stale runs).
 * - Never downloads ZIP archives, never extracts APKs, never stores local APK files for in-app installation.
 * - Constructs token-free GitHub web browser URLs (`https://github.com/{owner}/{repo}/actions/runs/{runId}/artifacts/{artifactId}`)
 *   supporting GitHub browser login for private repositories.
 * - Deduplicates repeated resolution calls for an already-verified `(repo, commitSha)` pair.
 */
class ApkDeliveryManager(
    private val httpClient: ApkDeliveryHttpClient = DefaultGitHubApkHttpClient(),
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val sleepFn: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(ApkDeliveryState())
    val state: StateFlow<ApkDeliveryState> = _state.asStateFlow()

    @Volatile
    private var lastResolvedKey: String? = null

    fun reset() {
        lastResolvedKey = null
        _state.value = ApkDeliveryState(updatedAtMs = nowProvider())
    }

    /**
     * Waits for the GitHub Actions run strictly matching [config.commitSha] to succeed, inspects
     * artifact metadata via GitHub REST API, and publishes a token-free browser download URL
     * without downloading or extracting any ZIP archive.
     */
    suspend fun awaitBuildAndResolveArtifact(config: ApkDeliveryConfig): ApkDeliveryResult {
        val startedAt = nowProvider()
        val workflowDisplay = config.workflowFileOrName.removeSuffix(".yml").removeSuffix(".yaml")
            .ifBlank { "android-build" }
        val cleanSha = config.commitSha.trim()

        if (!isValidCommitSha(cleanSha)) {
            return fail(
                reason = "ไม่พบ Commit SHA ที่ถูกต้องสำหรับการตรวจสอบ GitHub Actions Artifact",
                workflowDisplay = workflowDisplay,
                config = config,
            )
        }
        if (!isSafeRepoSegment(config.repo.owner) || !isSafeRepoSegment(config.repo.repo)) {
            return fail(
                reason = "ข้อมูล GitHub repository ไม่ถูกต้อง (${config.repo.slug})",
                workflowDisplay = workflowDisplay,
                config = config,
            )
        }

        // Idempotency guard: if this exact (repo, commitSha) already resolved cleanly, return immediately
        // without re-polling GitHub Actions or duplicating delivery work.
        val resolutionKey = "${config.repo.slug.lowercase()}@${cleanSha.lowercase()}"
        val current = _state.value
        if (lastResolvedKey == resolutionKey &&
            current.status == ApkDeliveryStatus.ARTIFACT_READY &&
            isSafeTokenFreeGitHubUrl(current.artifactDownloadUrl, config.githubToken)
        ) {
            return ApkDeliveryResult(success = true, state = current)
        }

        updateState(
            ApkDeliveryState(
                status = ApkDeliveryStatus.WAITING_FOR_BUILD,
                repoSlug = config.repo.slug,
                workflowName = workflowDisplay,
                artifactName = config.preferredArtifactName,
                commitSha = cleanSha.take(12),
                statusDetail = "กำลังรอ GitHub Actions รับงานบิ้ว APK สำหรับ commit ${cleanSha.take(7)}",
                updatedAtMs = startedAt,
            ),
        )

        try {
            // Phase 1: Poll workflow runs until a run strictly matching commitSha reaches completed
            val completedRun = pollUntilRunCompleted(config, cleanSha, startedAt, workflowDisplay)
                ?: return fail(
                    reason = "หมดเวลารอบิ้ว APK บน GitHub Actions (เกิน ${config.maxWaitMs / 60_000L} นาที)",
                    workflowDisplay = workflowDisplay,
                    config = config,
                )

            val safeRunUrl = buildWorkflowRunBrowserUrl(config.repo, completedRun.runId)

            if (completedRun.isTerminalFailure) {
                return fail(
                    reason = "GitHub Actions build #${completedRun.runId} ไม่สำเร็จ (${completedRun.conclusion ?: "unknown"})",
                    workflowDisplay = workflowDisplay,
                    config = config,
                    runId = completedRun.runId.toString(),
                    workflowRunUrl = safeRunUrl,
                )
            }

            // Phase 2: Resolve APK artifact metadata ONLY (zero ZIP download / extraction)
            updateState(
                _state.value.copy(
                    status = ApkDeliveryStatus.RESOLVING_ARTIFACT,
                    repoSlug = config.repo.slug,
                    workflowName = completedRun.workflowName.ifBlank { workflowDisplay },
                    runId = completedRun.runId.toString(),
                    workflowRunUrl = safeRunUrl,
                    statusDetail = "บิ้วสำเร็จแล้ว กำลังตรวจสอบลิงก์ APK Artifact (${config.preferredArtifactName})",
                    updatedAtMs = nowProvider(),
                ),
            )

            val artifacts = fetchRunArtifacts(config, completedRun.runId)
            val artifact = selectMatchingApkArtifact(
                artifacts = artifacts,
                preferredName = config.preferredArtifactName,
                expectedRunId = completedRun.runId,
                expectedCommitSha = cleanSha,
            )
            if (artifact == null) {
                val hasOnlyExpired = artifacts.any {
                    it.expired && (
                        it.name.equals(config.preferredArtifactName, ignoreCase = true) ||
                            it.name.contains("apk", ignoreCase = true)
                        )
                }
                val reason = if (hasOnlyExpired) {
                    "ไฟล์ APK artifact '${config.preferredArtifactName}' หมดอายุแล้วบน GitHub Actions (Run #${completedRun.runId})"
                } else {
                    "ไม่พบไฟล์ APK artifact ที่ตรงกับ commit ${cleanSha.take(7)} ใน GitHub Actions run #${completedRun.runId}"
                }
                return fail(
                    reason = reason,
                    workflowDisplay = workflowDisplay,
                    config = config,
                    runId = completedRun.runId.toString(),
                    workflowRunUrl = safeRunUrl,
                )
            }

            val artifactBrowserUrl = buildArtifactBrowserUrl(
                repo = config.repo,
                runId = completedRun.runId,
                artifactId = artifact.artifactId,
            )
            if (!isSafeTokenFreeGitHubUrl(artifactBrowserUrl, config.githubToken) ||
                !isSafeTokenFreeGitHubUrl(safeRunUrl, config.githubToken)
            ) {
                return fail(
                    reason = "ไม่สามารถสร้างลิงก์ GitHub Artifact ที่ปลอดภัยได้ (ตรวจพบ URL ไม่ปลอดภัย)",
                    workflowDisplay = workflowDisplay,
                    config = config,
                    runId = completedRun.runId.toString(),
                )
            }

            val readyState = ApkDeliveryState(
                status = ApkDeliveryStatus.ARTIFACT_READY,
                repoSlug = config.repo.slug,
                workflowName = completedRun.workflowName.ifBlank { workflowDisplay },
                artifactName = artifact.name,
                artifactId = artifact.artifactId,
                runId = completedRun.runId.toString(),
                commitSha = cleanSha.take(12),
                artifactDownloadUrl = artifactBrowserUrl,
                workflowRunUrl = safeRunUrl,
                fileSizeBytes = artifact.sizeInBytes,
                requiresBrowserLoginNote = true,
                statusDetail = "พบ APK Artifact บน GitHub Actions แล้ว พร้อมเปิดหน้าดาวน์โหลดผ่านเบราว์เซอร์",
                errorMessage = null,
                updatedAtMs = nowProvider(),
            )
            lastResolvedKey = resolutionKey
            updateState(readyState)
            return ApkDeliveryResult(success = true, state = readyState)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            val safeMsg = redactToken(err.message ?: err.javaClass.simpleName, config.githubToken)
            return fail("เกิดข้อผิดพลาดระหว่างตรวจสอบ GitHub Actions Artifact: $safeMsg", workflowDisplay, config)
        }
    }

    private suspend fun pollUntilRunCompleted(
        config: ApkDeliveryConfig,
        commitSha: String,
        startedAt: Long,
        workflowDisplay: String,
    ): GitHubWorkflowRunInfo? {
        var useRepoWideFallback = config.workflowFileOrName.isBlank()
        while (true) {
            currentCoroutineContext().ensureActive()
            val runsUrl = if (useRepoWideFallback) {
                buildRepoRunsUrl(config.copy(commitSha = commitSha))
            } else {
                buildRunsUrl(config.copy(commitSha = commitSha))
            }
            var resp = httpClient.getJson(runsUrl, config.githubToken)
            if (!useRepoWideFallback && resp.statusCode == 404) {
                useRepoWideFallback = true
                resp = httpClient.getJson(buildRepoRunsUrl(config.copy(commitSha = commitSha)), config.githubToken)
            }

            if (resp.statusCode in 200..299) {
                val runs = parseWorkflowRuns(resp.body)
                val matched = selectMatchingRun(runs, commitSha)
                if (matched != null) {
                    if (matched.isCompleted) {
                        return matched
                    }
                    val phase = if (matched.status.equals("in_progress", ignoreCase = true)) {
                        ApkDeliveryStatus.BUILDING
                    } else {
                        ApkDeliveryStatus.WAITING_FOR_BUILD
                    }
                    updateState(
                        _state.value.copy(
                            status = phase,
                            repoSlug = config.repo.slug,
                            workflowName = matched.workflowName.ifBlank { workflowDisplay },
                            runId = matched.runId.toString(),
                            workflowRunUrl = buildWorkflowRunBrowserUrl(config.repo, matched.runId),
                            statusDetail = if (phase == ApkDeliveryStatus.BUILDING) {
                                "กำลังบิ้ว APK บน GitHub Actions (Run #${matched.runId})"
                            } else {
                                "อยู่ในคิวรอบิ้วบน GitHub Actions (Run #${matched.runId})"
                            },
                            updatedAtMs = nowProvider(),
                        ),
                    )
                }
            } else if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw IllegalStateException("GitHub API ปฏิเสธสิทธิ์เข้าถึง (HTTP ${resp.statusCode}) กรุณาตรวจสอบ GitHub Token")
            }

            if (nowProvider() - startedAt >= config.maxWaitMs) {
                return null
            }
            sleepFn(config.pollIntervalMs.coerceAtLeast(1L))
        }
    }

    private suspend fun fetchRunArtifacts(config: ApkDeliveryConfig, runId: Long): List<GitHubArtifactInfo> {
        val base = config.apiBaseUrl.trimEnd('/')
        val url = "$base/repos/${config.repo.owner}/${config.repo.repo}/actions/runs/$runId/artifacts"
        val resp = httpClient.getJson(url, config.githubToken)
        if (resp.statusCode !in 200..299) return emptyList()
        return parseArtifacts(resp.body)
    }

    private fun fail(
        reason: String,
        workflowDisplay: String,
        config: ApkDeliveryConfig,
        runId: String? = _state.value.runId,
        workflowRunUrl: String? = _state.value.workflowRunUrl,
    ): ApkDeliveryResult {
        val safeReason = redactToken(reason, config.githubToken)
        val safeRunUrl = workflowRunUrl?.takeIf { isSafeTokenFreeGitHubUrl(it, config.githubToken) }
        val failedState = ApkDeliveryState(
            status = ApkDeliveryStatus.FAILED,
            repoSlug = config.repo.slug,
            workflowName = workflowDisplay,
            artifactName = config.preferredArtifactName,
            runId = runId,
            commitSha = config.commitSha.trim().take(12).ifBlank { null },
            artifactDownloadUrl = null,
            workflowRunUrl = safeRunUrl,
            statusDetail = null,
            errorMessage = safeReason,
            updatedAtMs = nowProvider(),
        )
        updateState(failedState)
        return ApkDeliveryResult(success = false, state = failedState)
    }

    private fun updateState(next: ApkDeliveryState) {
        _state.value = next
    }

    companion object {
        private val HTTPS_REPO_REGEX = Regex("""github\.com[:/]([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?/?$""")
        private val HEX_COMMIT_SHA_REGEX = Regex("""^[0-9a-fA-F]{7,40}$""")
        private val REPO_SEGMENT_REGEX = Regex("""^[A-Za-z0-9_.-]+$""")
        private val TOKEN_SUBSTRING_REGEX = Regex(
            """(?i)(ghp_[A-Za-z0-9_]+|gho_[A-Za-z0-9_]+|ghu_[A-Za-z0-9_]+|ghs_[A-Za-z0-9_]+|github_pat_[A-Za-z0-9_]+|access_token=|token=|x-access-token)""",
        )

        fun isValidCommitSha(sha: String?): Boolean {
            val clean = sha?.trim().orEmpty()
            return clean.isNotEmpty() && HEX_COMMIT_SHA_REGEX.matches(clean)
        }

        fun commitShaMatches(candidateSha: String?, expectedSha: String?): Boolean {
            val cand = candidateSha?.trim()?.lowercase().orEmpty()
            val exp = expectedSha?.trim()?.lowercase().orEmpty()
            if (!isValidCommitSha(cand) || !isValidCommitSha(exp)) return false
            return cand == exp || cand.startsWith(exp) || exp.startsWith(cand)
        }

        fun isSafeRepoSegment(segment: String?): Boolean {
            val clean = segment?.trim().orEmpty()
            return clean.isNotEmpty() &&
                clean != "." &&
                clean != ".." &&
                REPO_SEGMENT_REGEX.matches(clean)
        }

        /**
         * Builds the canonical token-free GitHub web browser URL for a specific workflow artifact:
         * `https://github.com/{owner}/{repo}/actions/runs/{runId}/artifacts/{artifactId}`
         *
         * Supports public and private repositories alike: GitHub automatically prompts the user
         * to sign in in their browser if authentication is required, without ever embedding a token.
         */
        fun buildArtifactBrowserUrl(
            repo: GitHubRepoCoordinates,
            runId: Long,
            artifactId: Long,
        ): String? {
            if (!isSafeRepoSegment(repo.owner) || !isSafeRepoSegment(repo.repo)) return null
            if (runId <= 0L || artifactId <= 0L) return null
            return "https://github.com/${repo.owner}/${repo.repo}/actions/runs/$runId/artifacts/$artifactId"
        }

        /**
         * Builds the canonical token-free GitHub web browser URL for the workflow run's artifacts section:
         * `https://github.com/{owner}/{repo}/actions/runs/{runId}#artifacts`
         */
        fun buildWorkflowRunBrowserUrl(
            repo: GitHubRepoCoordinates,
            runId: Long,
        ): String? {
            if (!isSafeRepoSegment(repo.owner) || !isSafeRepoSegment(repo.repo)) return null
            if (runId <= 0L) return null
            return "https://github.com/${repo.owner}/${repo.repo}/actions/runs/$runId#artifacts"
        }

        /**
         * Validates that [url] is an HTTPS `github.com` browser URL with zero embedded credentials,
         * query parameters, or GitHub token substrings.
         */
        fun isSafeTokenFreeGitHubUrl(url: String?, secretToken: String? = null): Boolean {
            val raw = url?.trim().orEmpty()
            if (raw.isEmpty()) return false
            if (raw.any { it.isWhitespace() }) return false
            if (!secretToken.isNullOrBlank() && raw.contains(secretToken)) return false
            if (TOKEN_SUBSTRING_REGEX.containsMatchIn(raw)) return false
            val parsed = runCatching { URL(raw) }.getOrNull() ?: return false
            if (!parsed.protocol.equals("https", ignoreCase = true)) return false
            if (!parsed.host.equals("github.com", ignoreCase = true)) return false
            if (!parsed.userInfo.isNullOrBlank()) return false
            if (!parsed.query.isNullOrBlank()) return false
            val path = parsed.path.orEmpty()
            if (!path.contains("/actions/runs/")) return false
            return true
        }

        fun redactToken(message: String, secretToken: String?): String {
            var cleaned = message
            if (!secretToken.isNullOrBlank()) {
                cleaned = cleaned.replace(secretToken, "***")
            }
            return cleaned.replace(TOKEN_SUBSTRING_REGEX, "***")
        }

        /**
         * Reads the workspace's own git remote and resolves it to GitHub coordinates.
         *
         * This is deliberately a local, deterministic lookup: post-push APK delivery must not cost a
         * model call just to find out which repository it already lives in.
         */
        fun detectGitHubRepoFromWorkspace(workspaceDir: File): GitHubRepoCoordinates? {
            val configFile = File(workspaceDir, ".git/config")
            if (!configFile.isFile) return null
            val text = runCatching { configFile.readText() }.getOrDefault("")

            var inOriginRemote = false
            var sawOriginRemote = false
            val originPushUrls = mutableListOf<String>()
            val originFetchUrls = mutableListOf<String>()
            val fallbackPushUrls = mutableListOf<String>()
            val fallbackFetchUrls = mutableListOf<String>()

            for (rawLine in text.lineSequence()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('#') || trimmed.startsWith(';')) continue
                if (trimmed.startsWith('[') && trimmed.endsWith(']')) {
                    inOriginRemote = trimmed.equals("[remote \"origin\"]", ignoreCase = true)
                    if (inOriginRemote) sawOriginRemote = true
                    continue
                }
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx <= 0) continue
                val key = trimmed.substring(0, eqIdx).trim().lowercase()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (value.isBlank()) continue
                when (key) {
                    "pushurl" -> if (inOriginRemote) originPushUrls += value else fallbackPushUrls += value
                    "url" -> if (inOriginRemote) originFetchUrls += value else fallbackFetchUrls += value
                }
            }

            if (sawOriginRemote) {
                if (originPushUrls.isNotEmpty()) {
                    return originPushUrls.firstNotNullOfOrNull { parseGitHubRepoSlug(it) }
                }
                return originFetchUrls.firstNotNullOfOrNull { parseGitHubRepoSlug(it) }
            }
            return fallbackPushUrls.firstNotNullOfOrNull { parseGitHubRepoSlug(it) }
                ?: fallbackFetchUrls.firstNotNullOfOrNull { parseGitHubRepoSlug(it) }
        }

        /** Accepts `owner/repo`, an HTTPS clone URL, an SSH remote, or a GitHub web URL. */
        fun parseGitHubRepoSlug(raw: String?): GitHubRepoCoordinates? {
            val value = raw?.trim().orEmpty()
            if (value.isBlank()) return null
            parseGitHubRemoteUrl(value)?.let { return it }
            if (value.contains("github.com", ignoreCase = true)) {
                val cleaned = value
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("git@")
                    .removeSuffix(".git")
                    .replace(':', '/')
                    .substringAfter("github.com/", "")
                    .trim('/')
                val parts = cleaned.split('/').filter { it.isNotBlank() }
                if (parts.size < 2) return null
                val owner = parts[0]
                val repo = parts[1].removeSuffix(".git")
                if (!isSafeRepoSegment(owner) || !isSafeRepoSegment(repo)) return null
                return GitHubRepoCoordinates(owner, repo)
            }
            if (!value.contains("://") && !value.contains('@') && !value.contains(':')) {
                val parts = value.trim('/').split('/').filter { it.isNotBlank() }
                if (parts.size == 2) {
                    val owner = parts[0]
                    val repo = parts[1].removeSuffix(".git")
                    // GitHub user/org names never contain dots, preventing bare host/path strings from matching.
                    if (!owner.contains('.') && isSafeRepoSegment(owner) && isSafeRepoSegment(repo)) {
                        return GitHubRepoCoordinates(owner, repo)
                    }
                }
            }
            return null
        }

        fun parseGitHubRemoteUrl(remoteUrl: String): GitHubRepoCoordinates? {
            val cleaned = remoteUrl.trim().removeSuffix("/")
            if (cleaned.isBlank()) return null
            val match = HTTPS_REPO_REGEX.find(cleaned) ?: return null
            val owner = match.groupValues[1].trim()
            val repo = match.groupValues[2].trim().removeSuffix(".git")
            if (owner.isBlank() || repo.isBlank()) return null
            return GitHubRepoCoordinates(owner = owner, repo = repo)
        }

        fun buildRunsUrl(config: ApkDeliveryConfig): String {
            val base = config.apiBaseUrl.trimEnd('/')
            val wf = config.workflowFileOrName.trim().ifBlank { "android-build.yml" }
            val query = buildString {
                append("per_page=10")
                if (config.commitSha.isNotBlank()) {
                    append("&head_sha=${config.commitSha.trim()}")
                } else if (config.branch.isNotBlank()) {
                    append("&branch=${config.branch.trim()}")
                }
            }
            return "$base/repos/${config.repo.owner}/${config.repo.repo}/actions/workflows/$wf/runs?$query"
        }

        fun buildRepoRunsUrl(config: ApkDeliveryConfig): String {
            val base = config.apiBaseUrl.trimEnd('/')
            val query = buildString {
                append("per_page=10")
                if (config.commitSha.isNotBlank()) {
                    append("&head_sha=${config.commitSha.trim()}")
                } else if (config.branch.isNotBlank()) {
                    append("&branch=${config.branch.trim()}")
                }
            }
            return "$base/repos/${config.repo.owner}/${config.repo.repo}/actions/runs?$query"
        }

        fun parseWorkflowRuns(jsonText: String): List<GitHubWorkflowRunInfo> {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("workflow_runs") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("id", -1L)
                    if (id <= 0L) continue
                    val conclusionRaw = if (o.isNull("conclusion")) null else o.optString("conclusion").ifBlank { null }
                    add(
                        GitHubWorkflowRunInfo(
                            runId = id,
                            status = o.optString("status", "queued"),
                            conclusion = conclusionRaw,
                            headSha = o.optString("head_sha", ""),
                            htmlUrl = o.optString("html_url", ""),
                            workflowName = o.optString("name", "android-build"),
                            createdAt = o.optString("created_at", ""),
                        ),
                    )
                }
            }
        }

        /**
         * Strictly selects the newest workflow run whose `headSha` matches [commitSha].
         * Fails closed (returns `null`) if [commitSha] is invalid or no run matches — never falls
         * back to an older/unrelated commit's run.
         */
        fun selectMatchingRun(runs: List<GitHubWorkflowRunInfo>, commitSha: String): GitHubWorkflowRunInfo? {
            if (runs.isEmpty() || !isValidCommitSha(commitSha)) return null
            return runs
                .filter { commitShaMatches(it.headSha, commitSha) }
                .maxByOrNull { it.runId }
        }

        fun parseArtifacts(jsonText: String): List<GitHubArtifactInfo> {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("artifacts") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("id", -1L)
                    val name = o.optString("name", "").trim()
                    if (id <= 0L || name.isBlank()) continue
                    val workflowRunObj = o.optJSONObject("workflow_run")
                    val wfRunId = workflowRunObj?.optLong("id", -1L)?.takeIf { it > 0L }
                    val wfHeadSha = workflowRunObj?.optString("head_sha", "")?.trim()?.takeIf { it.isNotBlank() }
                    add(
                        GitHubArtifactInfo(
                            artifactId = id,
                            name = name,
                            sizeInBytes = o.optLong("size_in_bytes", 0L),
                            archiveDownloadUrl = o.optString("archive_download_url", ""),
                            workflowRunId = wfRunId,
                            workflowRunHeadSha = wfHeadSha,
                            expired = o.optBoolean("expired", false),
                            createdAt = o.optString("created_at", ""),
                            expiresAt = o.optString("expires_at", ""),
                        ),
                    )
                }
            }
        }

        /**
         * Selects the non-expired APK artifact strictly bound to [expectedRunId] and [expectedCommitSha]
         * (when those metadata fields are present on the GitHub artifact record).
         */
        fun selectMatchingApkArtifact(
            artifacts: List<GitHubArtifactInfo>,
            preferredName: String,
            expectedRunId: Long,
            expectedCommitSha: String,
        ): GitHubArtifactInfo? {
            if (artifacts.isEmpty() || expectedRunId <= 0L || !isValidCommitSha(expectedCommitSha)) return null
            val eligible = artifacts.filter { art ->
                !art.expired &&
                    art.artifactId > 0L &&
                    (art.workflowRunId == null || art.workflowRunId == expectedRunId) &&
                    (art.workflowRunHeadSha == null || commitShaMatches(art.workflowRunHeadSha, expectedCommitSha))
            }
            if (eligible.isEmpty()) return null
            return eligible
                .filter { it.name.equals(preferredName, ignoreCase = true) }
                .maxByOrNull { it.artifactId }
                ?: eligible
                    .filter { it.name.contains("apk", ignoreCase = true) }
                    .maxByOrNull { it.artifactId }
        }
    }
}

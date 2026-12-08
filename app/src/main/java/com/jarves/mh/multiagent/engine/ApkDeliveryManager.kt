package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Pure domain lifecycle stage for post-push GitHub Actions APK build & local download delivery.
 * Mirrors the UI delivery phases cleanly without depending on Android/Compose UI classes.
 */
enum class ApkDeliveryStatus {
    IDLE,
    WAITING_FOR_BUILD,
    BUILDING,
    DOWNLOADING,
    READY_TO_INSTALL,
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
    val archiveDownloadUrl: String,
    val expired: Boolean = false,
)

data class ApkDeliveryConfig(
    val repo: GitHubRepoCoordinates,
    val commitSha: String,
    val branch: String = "main",
    val workflowFileOrName: String = "android-build.yml",
    val preferredArtifactName: String = DEFAULT_ARTIFACT_NAME,
    val githubToken: String? = null,
    val downloadsDir: File,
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
    val workflowName: String = "android-build",
    val artifactName: String = ApkDeliveryConfig.DEFAULT_ARTIFACT_NAME,
    val runId: String? = null,
    val commitSha: String? = null,
    val localApkPath: String? = null,
    val fileSizeBytes: Long = 0L,
    val downloadProgress: Float? = null,
    val statusDetail: String? = null,
    val errorMessage: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class ApkDeliveryResult(
    val success: Boolean,
    val state: ApkDeliveryState,
    val apkFile: File? = null,
)

/**
 * Pure HTTP transport abstraction so unit tests can verify polling, artifact download,
 * zip extraction, error handling, and security guards deterministically without live network.
 */
interface ApkDeliveryHttpClient {
    suspend fun getJson(url: String, bearerToken: String?): HttpJsonResponse
    suspend fun downloadStream(
        url: String,
        bearerToken: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): HttpBinaryResponse
}

data class HttpJsonResponse(
    val statusCode: Int,
    val body: String,
)

data class HttpBinaryResponse(
    val statusCode: Int,
    val bytes: ByteArray,
    val contentLength: Long = bytes.size.toLong(),
)

/**
 * Default [HttpURLConnection]-based GitHub REST transport running strictly on [Dispatchers.IO].
 * Follows GitHub's artifact redirect cleanly without forwarding the Authorization header to third-party blob hosts.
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

    override suspend fun downloadStream(
        url: String,
        bearerToken: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): HttpBinaryResponse = withContext(ioDispatcher) {
        var currentUrl = url
        var redirects = 0
        var includeAuth = true
        while (redirects <= 5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ORQEN-Android-Client")
                if (includeAuth && !bearerToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: return@withContext HttpBinaryResponse(code, ByteArray(0), 0L)
                    // Never leak GitHub Bearer token to Azure/S3 signed blob redirect URLs
                    includeAuth = URL(location).host.equals(URL(currentUrl).host, ignoreCase = true)
                    currentUrl = location
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    return@withContext HttpBinaryResponse(code, ByteArray(0), 0L)
                }
                val total = conn.contentLengthLong
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                BufferedInputStream(conn.inputStream).use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
                val data = out.toByteArray()
                return@withContext HttpBinaryResponse(code, data, data.size.toLong())
            } finally {
                conn.disconnect()
            }
        }
        HttpBinaryResponse(508, ByteArray(0), 0L)
    }
}

/**
 * Post-push GitHub Actions APK Build Watcher & Local Downloader.
 *
 * Lifecycle:
 *   push -> WAITING_FOR_BUILD -> BUILDING -> DOWNLOADING -> READY_TO_INSTALL (or FAILED)
 *
 * Security & Reliability Guarantees:
 * - Runs all network & disk I/O off the Main thread via [ioDispatcher].
 * - Validates ZIP entries against Zip-Slip / path traversal before writing to [downloadsDir].
 * - Verifies APK magic header (`PK`) and non-empty payload before marking READY_TO_INSTALL.
 * - Uses atomic temp-file rename so partially downloaded APKs are never exposed for installation.
 * - Never embeds or logs authentication tokens in state messages.
 */
class ApkDeliveryManager(
    private val httpClient: ApkDeliveryHttpClient = DefaultGitHubApkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val sleepFn: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(ApkDeliveryState())
    val state: StateFlow<ApkDeliveryState> = _state.asStateFlow()

    fun reset() {
        _state.value = ApkDeliveryState(updatedAtMs = nowProvider())
    }

    /**
     * Waits for the GitHub Actions run matching [config.commitSha] to complete, downloads the APK
     * artifact archive, safely extracts the `.apk` into [config.downloadsDir], and publishes live
     * [ApkDeliveryState] transitions throughout.
     */
    suspend fun awaitBuildAndDownloadApk(config: ApkDeliveryConfig): ApkDeliveryResult {
        val startedAt = nowProvider()
        val workflowDisplay = config.workflowFileOrName.removeSuffix(".yml").removeSuffix(".yaml")
        updateState(
            ApkDeliveryState(
                status = ApkDeliveryStatus.WAITING_FOR_BUILD,
                workflowName = workflowDisplay,
                artifactName = config.preferredArtifactName,
                commitSha = config.commitSha.take(12).ifBlank { null },
                statusDetail = "กำลังรอ GitHub Actions รับงานบิ้ว APK สำหรับ commit ${config.commitSha.take(7)}",
                updatedAtMs = startedAt,
            ),
        )

        try {
            // Phase 1: Poll workflow runs until matching run reaches completed
            val completedRun = pollUntilRunCompleted(config, startedAt, workflowDisplay)
                ?: return fail("หมดเวลารอบิ้ว APK บน GitHub Actions (เกิน ${config.maxWaitMs / 60_000L} นาที)", workflowDisplay, config)

            if (completedRun.isTerminalFailure) {
                return fail(
                    "GitHub Actions build #${completedRun.runId} ไม่สำเร็จ (${completedRun.conclusion ?: "unknown"})",
                    workflowDisplay,
                    config,
                    runId = completedRun.runId.toString(),
                )
            }

            // Phase 2: Resolve APK artifact metadata
            updateState(
                _state.value.copy(
                    status = ApkDeliveryStatus.DOWNLOADING,
                    runId = completedRun.runId.toString(),
                    downloadProgress = 0.05f,
                    statusDetail = "บิ้วสำเร็จแล้ว กำลังค้นหาไฟล์ APK artifact (${config.preferredArtifactName})",
                    updatedAtMs = nowProvider(),
                ),
            )

            val artifact = findApkArtifact(config, completedRun.runId)
                ?: return fail(
                    "ไม่พบไฟล์ APK artifact '${config.preferredArtifactName}' ใน GitHub Actions run #${completedRun.runId}",
                    workflowDisplay,
                    config,
                    runId = completedRun.runId.toString(),
                )

            if (artifact.expired) {
                return fail(
                    "ไฟล์ APK artifact '${artifact.name}' หมดอายุแล้วบน GitHub Actions",
                    workflowDisplay,
                    config,
                    runId = completedRun.runId.toString(),
                )
            }

            // Phase 3: Download ZIP archive with progress reporting
            val binary = httpClient.downloadStream(
                url = artifact.archiveDownloadUrl,
                bearerToken = config.githubToken,
            ) { downloaded, total ->
                val effectiveTotal = if (total > 0L) total else artifact.sizeInBytes
                val progress = if (effectiveTotal > 0L) {
                    (downloaded.toFloat() / effectiveTotal.toFloat()).coerceIn(0.05f, 0.95f)
                } else null
                updateState(
                    _state.value.copy(
                        status = ApkDeliveryStatus.DOWNLOADING,
                        artifactName = artifact.name,
                        runId = completedRun.runId.toString(),
                        downloadProgress = progress,
                        statusDetail = "กำลังดาวน์โหลด APK ลงเครื่อง (${formatBytes(downloaded)})",
                        updatedAtMs = nowProvider(),
                    ),
                )
            }

            if (binary.statusCode !in 200..299 || binary.bytes.isEmpty()) {
                return fail(
                    "ดาวน์โหลด APK artifact ไม่สำเร็จ (HTTP ${binary.statusCode})",
                    workflowDisplay,
                    config,
                    runId = completedRun.runId.toString(),
                )
            }

            // Phase 4: Safely extract & validate APK file into local downloadsDir
            val extractedFile = withContext(ioDispatcher) {
                extractApkSafely(
                    archiveBytes = binary.bytes,
                    downloadsDir = config.downloadsDir,
                    runId = completedRun.runId,
                    commitSha = config.commitSha,
                )
            } ?: return fail(
                "ไม่พบไฟล์ .apk ที่ถูกต้องภายใน artifact archive หรือตรวจพบเส้นทางไฟล์ไม่ปลอดภัย",
                workflowDisplay,
                config,
                runId = completedRun.runId.toString(),
            )

            val readyState = ApkDeliveryState(
                status = ApkDeliveryStatus.READY_TO_INSTALL,
                workflowName = workflowDisplay,
                artifactName = artifact.name,
                runId = completedRun.runId.toString(),
                commitSha = config.commitSha.take(12).ifBlank { null },
                localApkPath = extractedFile.canonicalPath,
                fileSizeBytes = extractedFile.length(),
                downloadProgress = 1.0f,
                statusDetail = "ดาวน์โหลด APK ลงเครื่องเรียบร้อยแล้ว พร้อมกดติดตั้งได้ทันที",
                errorMessage = null,
                updatedAtMs = nowProvider(),
            )
            updateState(readyState)
            return ApkDeliveryResult(success = true, state = readyState, apkFile = extractedFile)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            val safeMsg = (err.message ?: err.javaClass.simpleName)
                .let { msg -> if (!config.githubToken.isNullOrBlank()) msg.replace(config.githubToken, "***") else msg }
            return fail("เกิดข้อผิดพลาดระหว่างรอ/ดาวน์โหลด APK: $safeMsg", workflowDisplay, config)
        }
    }

    private suspend fun pollUntilRunCompleted(
        config: ApkDeliveryConfig,
        startedAt: Long,
        workflowDisplay: String,
    ): GitHubWorkflowRunInfo? {
        val runsUrl = buildRunsUrl(config)
        while (true) {
            currentCoroutineContext().ensureActive()
            val resp = httpClient.getJson(runsUrl, config.githubToken)
            if (resp.statusCode in 200..299) {
                val runs = parseWorkflowRuns(resp.body)
                val matched = selectMatchingRun(runs, config.commitSha)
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
                            workflowName = matched.workflowName.ifBlank { workflowDisplay },
                            runId = matched.runId.toString(),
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

    private suspend fun findApkArtifact(config: ApkDeliveryConfig, runId: Long): GitHubArtifactInfo? {
        val base = config.apiBaseUrl.trimEnd('/')
        val url = "$base/repos/${config.repo.owner}/${config.repo.repo}/actions/runs/$runId/artifacts"
        val resp = httpClient.getJson(url, config.githubToken)
        if (resp.statusCode !in 200..299) return null
        val artifacts = parseArtifacts(resp.body)
        return artifacts.firstOrNull { it.name.equals(config.preferredArtifactName, ignoreCase = true) }
            ?: artifacts.firstOrNull { it.name.contains("apk", ignoreCase = true) }
    }

    private fun fail(
        reason: String,
        workflowDisplay: String,
        config: ApkDeliveryConfig,
        runId: String? = _state.value.runId,
    ): ApkDeliveryResult {
        val failedState = ApkDeliveryState(
            status = ApkDeliveryStatus.FAILED,
            workflowName = workflowDisplay,
            artifactName = config.preferredArtifactName,
            runId = runId,
            commitSha = config.commitSha.take(12).ifBlank { null },
            statusDetail = null,
            errorMessage = reason,
            updatedAtMs = nowProvider(),
        )
        updateState(failedState)
        return ApkDeliveryResult(success = false, state = failedState, apkFile = null)
    }

    private fun updateState(next: ApkDeliveryState) {
        _state.value = next
    }

    companion object {
        private val HTTPS_REPO_REGEX = Regex("""github\.com[:/]([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?/?$""")

        /**
         * Parses `owner` and `repo` from HTTPS or SSH GitHub remote URLs.
         */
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
            val repo = parts[1]
            if (owner.isBlank() || repo.isBlank() || owner.contains(' ')) return null
            return GitHubRepoCoordinates(owner, repo)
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

        fun selectMatchingRun(runs: List<GitHubWorkflowRunInfo>, commitSha: String): GitHubWorkflowRunInfo? {
            if (runs.isEmpty()) return null
            val cleanSha = commitSha.trim()
            if (cleanSha.isNotBlank()) {
                runs.firstOrNull { it.headSha.equals(cleanSha, ignoreCase = true) || it.headSha.startsWith(cleanSha, ignoreCase = true) }
                    ?.let { return it }
            }
            return runs.firstOrNull()
        }

        fun parseArtifacts(jsonText: String): List<GitHubArtifactInfo> {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("artifacts") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("id", -1L)
                    val downloadUrl = o.optString("archive_download_url", "")
                    if (id <= 0L || downloadUrl.isBlank()) continue
                    add(
                        GitHubArtifactInfo(
                            artifactId = id,
                            name = o.optString("name", ""),
                            sizeInBytes = o.optLong("size_in_bytes", 0L),
                            archiveDownloadUrl = downloadUrl,
                            expired = o.optBoolean("expired", false),
                        ),
                    )
                }
            }
        }

        /**
         * Safely extracts the first valid `.apk` entry from a GitHub Actions artifact ZIP archive
         * into [downloadsDir], blocking Zip-Slip directory traversal and validating APK magic bytes.
         */
        fun extractApkSafely(
            archiveBytes: ByteArray,
            downloadsDir: File,
            runId: Long,
            commitSha: String,
        ): File? {
            if (archiveBytes.size < 4) return null
            downloadsDir.mkdirs()
            val canonicalDownloadsDir = downloadsDir.canonicalFile

            ZipInputStream(archiveBytes.inputStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val rawName = entry.name.replace('\\', '/')
                    // Security: strictly reject Zip-Slip traversal or absolute paths
                    if (entry.isDirectory || rawName.startsWith("/") || rawName.contains("..")) {
                        zis.closeEntry()
                        continue
                    }
                    if (!rawName.endsWith(".apk", ignoreCase = true)) {
                        zis.closeEntry()
                        continue
                    }

                    val baseName = rawName.substringAfterLast('/')
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .ifBlank { "app-debug.apk" }
                    val shortSha = commitSha.trim().take(7).replace(Regex("[^A-Za-z0-9]"), "")
                    val outputName = if (shortSha.isNotBlank()) {
                        "${baseName.removeSuffix(".apk")}_${shortSha}_run${runId}.apk"
                    } else {
                        "${baseName.removeSuffix(".apk")}_run${runId}.apk"
                    }

                    if (!WorkspacePathValidator.isPathInsideRoot(canonicalDownloadsDir, outputName)) {
                        zis.closeEntry()
                        continue
                    }

                    val finalFile = File(canonicalDownloadsDir, outputName)
                    val tempFile = File(canonicalDownloadsDir, "$outputName.downloading.tmp")
                    val bytesWritten = copyStreamToFile(zis, tempFile)
                    zis.closeEntry()

                    if (bytesWritten < 4L || !hasZipPkHeader(tempFile)) {
                        tempFile.delete()
                        return null
                    }
                    if (finalFile.exists()) finalFile.delete()
                    if (!tempFile.renameTo(finalFile)) {
                        tempFile.copyTo(finalFile, overwrite = true)
                        tempFile.delete()
                    }
                    return finalFile
                }
            }
            return null
        }

        private fun copyStreamToFile(input: InputStream, dest: File): Long {
            var total = 0L
            val buf = ByteArray(16 * 1024)
            FileOutputStream(dest).use { out ->
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.fd.sync()
            }
            return total
        }

        private fun hasZipPkHeader(file: File): Boolean {
            if (!file.isFile || file.length() < 4L) return false
            val header = ByteArray(2)
            file.inputStream().use { input ->
                if (input.read(header) < 2) return false
            }
            return header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        }

        private fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
            return String.format(java.util.Locale.US, "%.1f MB", kb / 1024.0)
        }
    }
}

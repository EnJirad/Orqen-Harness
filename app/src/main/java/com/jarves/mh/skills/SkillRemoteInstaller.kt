package com.jarves.mh.skills

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Installs AI Skills directly from the internet (GitHub repositories, GitHub Gists, or any raw
 * Markdown URL) instead of only accepting local files.
 *
 * Supported inputs:
 *  - `owner/repo`                        -> scans the repo for SKILL.md files (skills folder)
 *  - `https://github.com/owner/repo`     -> same, using the default branch
 *  - `https://github.com/owner/repo/tree/main/some/skills` -> only that folder
 *  - `https://github.com/owner/repo/blob/main/skills/x.md` -> that single file
 *  - `https://raw.githubusercontent.com/.../SKILL.md`    -> that single file
 *  - any other `https://...` Markdown URL                  -> that single file
 *
 * Everything runs on [Dispatchers.IO]; nothing here touches the Main thread.
 */
class SkillRemoteInstaller(private val skillManager: SkillManager) {

    data class Outcome(
        val installed: List<AgentSkill>,
        val skippedDuplicates: Int,
        val discovered: Int,
        val notes: List<String>,
    )

    suspend fun install(rawInput: String, onProgress: (String) -> Unit = {}): Result<Outcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = GithubRef.parse(rawInput)
                onProgress("Checking ${target.displayLabel}…")

                val markdownFiles: List<RemoteMarkdown> = when (target) {
                    is GithubRef.Repo -> collectRepoMarkdown(target, onProgress)
                    is GithubRef.SingleFile -> listOf(fetchMarkdown(target.rawUrl))
                    is GithubRef.RawUrl -> listOf(fetchMarkdown(target.url))
                }
                require(markdownFiles.isNotEmpty()) {
                    "ไม่พบไฟล์สกิล (.md) ในลิงก์นี้ — ตรวจสอบว่า repository มี SKILL.md หรือโฟลเดอร์ skills/"
                }

                onProgress("พบ ${markdownFiles.size} ไฟล์ กำลังติดตั้ง…")
                val parsed = markdownFiles.map { file ->
                    val skill = AutoSkillProjectAnalyzer.parseMarkdownSkill(
                        rawMarkdown = file.content,
                        fallbackName = file.suggestedName,
                    )
                    skill.copy(
                        description = skill.description.ifBlank { "Installed from ${file.origin}" },
                        category = inferCategory(skill),
                        tags = (skill.tags + listOfNotNull(target.repoName?.lowercase())).distinct(),
                    ) to file.origin
                }

                val (installed, skipped) = skillManager.installRemoteSkills(parsed.map { it.first })
                val notes = installed.map { "ติดตั้ง '${it.name}' สำเร็จ" } +
                    if (skipped > 0) listOf("ข้ามสกิลที่ซ้ำ $skipped รายการ") else emptyList()

                Outcome(
                    installed = installed,
                    skippedDuplicates = skipped,
                    discovered = markdownFiles.size,
                    notes = notes,
                )
            }
        }

    private fun collectRepoMarkdown(
        repo: GithubRef.Repo,
        onProgress: (String) -> Unit,
    ): List<RemoteMarkdown> {
        val apiRepo = "https://api.github.com/repos/${repo.owner}/${repo.repo}"
        val repoJson = getJson(apiRepo)
        val defaultBranch = repoJson.optString("default_branch").ifBlank { "main" }
        val branch = repo.branch ?: defaultBranch
        val subtree = repo.path?.trim('/')?.takeIf { it.isNotBlank() }

        onProgress("อ่านรายการไฟล์จาก ${repo.owner}/${repo.repo}@$branch…")
        val treeJson = getJson("$apiRepo/git/trees/$branch?recursive=1")
        val tree = treeJson.optJSONArray("tree") ?: throw IllegalStateException("ไม่พบไฟล์ใน repository นี้")
        val truncated = treeJson.optBoolean("truncated", false)

        val candidates = mutableListOf<String>()
        for (i in 0 until tree.length()) {
            val entry = tree.optJSONObject(i) ?: continue
            if (entry.optString("type") != "blob") continue
            val path = entry.optString("path")
            if (!isSkillMarkdown(path)) continue
            if (subtree != null && !path.startsWith("$subtree/")) continue
            candidates += path
        }

        val selected = if (subtree != null) {
            candidates
        } else {
            // Prefer curated locations first, then any shallow SKILL.md, to avoid importing README noise.
            val curated = candidates.filter {
                val lower = it.lowercase()
                lower.startsWith("skills/") || lower.startsWith(".ai/skills/") ||
                    lower.startsWith(".claude/skills/") || lower.endsWith("/skill.md") || lower == "skill.md"
            }
            val shallow = candidates.filter { it.count { c -> c == '/' } <= 1 && !it.lowercase().startsWith("readme") }
            (curated + shallow).distinct()
        }
        if (selected.isEmpty()) return emptyList()

        if (truncated) onProgress("Repository ใหญ่: ใช้รายการไฟล์ชุดแรก")

        return selected.take(MAX_FILES).mapIndexed { index, path ->
            onProgress("ดาวน์โหลด ${index + 1}/${selected.size}: $path")
            val url = "https://raw.githubusercontent.com/${repo.owner}/${repo.repo}/$branch/$path"
            fetchMarkdown(url, suggestedName = path.substringAfterLast('/').removeSuffix(".md"))
        }
    }

    private fun isSkillMarkdown(path: String): Boolean {
        val lower = path.lowercase()
        if (!lower.endsWith(".md") && !lower.endsWith(".markdown")) return false
        if (lower.contains("/node_modules/")) return false
        return true
    }

    private fun fetchMarkdown(url: String, suggestedName: String? = null): RemoteMarkdown {
        val text = getText(url)
        require(text.isNotBlank()) { "ไฟล์จาก $url ว่างเปล่า" }
        val name = suggestedName?.takeIf { it.isNotBlank() }
            ?: url.substringAfterLast('/').substringBefore('?').removeSuffix(".md").removeSuffix(".markdown")
                .ifBlank { "Remote Skill" }
        return RemoteMarkdown(content = text, suggestedName = name, origin = url)
    }

    private fun inferCategory(skill: AgentSkill): SkillCategory {
        val haystack = (skill.name + " " + skill.description + " " + skill.tags.joinToString(" ")).lowercase()
        return when {
            listOf("kotlin", "android", "compose", "gradle").any { it in haystack } -> SkillCategory.ANDROID
            listOf("react", "vue", "css", "html", "frontend", "web").any { it in haystack } -> SkillCategory.WEB
            listOf("api", "backend", "fastapi", "node", "django", "database", "sql").any { it in haystack } -> SkillCategory.BACKEND
            listOf("ui", "ux", "design", "figma").any { it in haystack } -> SkillCategory.UI_UX
            listOf("test", "qa", "pytest", "jest").any { it in haystack } -> SkillCategory.QA_TESTING
            listOf("git", "docker", "ci", "devops", "deploy").any { it in haystack } -> SkillCategory.DEVOPS
            else -> SkillCategory.GENERAL
        }
    }

    private fun getJson(url: String): JSONObject = JSONObject(getText(url))

    private fun getText(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("Accept", "application/vnd.github+json, text/plain, */*")
            setRequestProperty("User-Agent", "ORQEN-Android")
            instanceFollowRedirects = true
        }
        return try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            when {
                code in 200..299 -> body
                code == 403 && body.contains("rate limit", ignoreCase = true) ->
                    throw IllegalStateException("GitHub จำกัดจำนวนคำขอชั่วคราว (rate limit) กรุณาลองใหม่ภายหลัง")
                code == 404 -> throw IllegalStateException("ไม่พบลิงก์นี้บน GitHub (404)")
                else -> throw IllegalStateException("ดาวน์โหลดไม่สำเร็จ (HTTP $code)")
            }
        } finally {
            connection.disconnect()
        }
    }

    private data class RemoteMarkdown(val content: String, val suggestedName: String, val origin: String)

    /** Parsed user input describing where to fetch skills from. */
    private sealed interface GithubRef {
        val displayLabel: String
        val repoName: String?

        data class Repo(
            val owner: String,
            val repo: String,
            val branch: String? = null,
            val path: String? = null,
        ) : GithubRef {
            override val displayLabel: String get() = "$owner/$repo" + (path?.let { " › $it" } ?: "")
            override val repoName: String? get() = repo
        }

        data class SingleFile(val rawUrl: String, override val repoName: String?) : GithubRef {
            override val displayLabel: String get() = rawUrl
        }

        data class RawUrl(val url: String) : GithubRef {
            override val displayLabel: String get() = url
            override val repoName: String? get() = null
        }

        companion object {
            fun parse(input: String): GithubRef {
                val trimmed = input.trim()
                require(trimmed.isNotBlank()) { "กรุณาวางลิงก์ GitHub หรือชื่อ repository" }

                // Bare "owner/repo"
                if (!trimmed.startsWith("http", true) && trimmed.count { it == '/' } == 1 &&
                    !trimmed.endsWith(".md")
                ) {
                    val (owner, repo) = trimmed.split('/')
                    return Repo(owner, repo)
                }

                val normalized = if (trimmed.startsWith("http", true)) trimmed else "https://$trimmed"
                val url = runCatching { URL(normalized) }.getOrElse { throw IllegalArgumentException("ลิงก์ไม่ถูกต้อง") }
                val host = url.host.lowercase()
                val segments = url.path.trim('/').split('/').filter { it.isNotBlank() }

                if (host == "raw.githubusercontent.com" && segments.size >= 3) {
                    val rest = segments.drop(2).joinToString("/")
                    return SingleFile(
                        rawUrl = "https://raw.githubusercontent.com/${segments[0]}/${segments[1]}/$rest",
                        repoName = segments[1],
                    )
                }

                if (host == "github.com" || host == "www.github.com") {
                    if (segments.size < 2) throw IllegalArgumentException("ลิงก์ GitHub ต้องอยู่ในรูปแบบ github.com/owner/repo")
                    val owner = segments[0]
                    val repo = segments[1].removeSuffix(".git")
                    if (segments.size >= 4 && segments[2] == "blob") {
                        val branch = segments[3]
                        val path = segments.drop(4).joinToString("/")
                        return SingleFile(
                            rawUrl = "https://raw.githubusercontent.com/$owner/$repo/$branch/$path",
                            repoName = repo,
                        )
                    }
                    if (segments.size >= 4 && segments[2] == "tree") {
                        val branch = segments[3]
                        val path = segments.drop(4).joinToString("/").ifBlank { null }
                        return Repo(owner, repo, branch, path)
                    }
                    return Repo(owner, repo)
                }

                // Any other direct URL: treat it as a single raw markdown file.
                return RawUrl(normalized)
            }
        }
    }

    private companion object {
        const val MAX_FILES = 20
    }
}

package com.jarves.mh.multiagent.git

import java.io.File
import java.net.URI
import java.util.UUID

/**
 * Classification of a Git remote URL for scoping GitHub CLI authentication.
 *
 * Security invariant: GitHub CLI credentials (`gh auth git-credential`) may ONLY be attached
 * to [SupportedGitHubHttps] remotes. Non-GitHub remotes (GitLab, custom hosts, SSH, plaintext
 * HTTP, or local filesystem remotes) must never receive GitHub CLI credentials.
 */
sealed class GitRemoteClassification {
    data class SupportedGitHubHttps(
        val host: String,
        val ownerRepo: String?,
        val sanitizedUrl: String,
        val hadEmbeddedCredentials: Boolean = false,
    ) : GitRemoteClassification()

    data class NonGitHub(
        val scheme: String,
        val host: String?,
        val sanitizedUrl: String,
        val hadEmbeddedCredentials: Boolean = false,
    ) : GitRemoteClassification()

    data object InvalidOrEmpty : GitRemoteClassification()
}

/**
 * Classification of the effective push URLs for a Git remote as resolved by Git itself
 * (`git remote get-url --push --all <remote>`), which accounts for `remote.<name>.pushurl`,
 * fallback to `remote.<name>.url`, and `url.<base>.pushInsteadOf` / `url.<base>.insteadOf`.
 */
data class GitEffectivePushTarget(
    val effectiveUrls: List<String>,
    val classifications: List<GitRemoteClassification>,
) {
    val supportedGitHubHttpsTargets: List<GitRemoteClassification.SupportedGitHubHttps>
        get() = classifications.filterIsInstance<GitRemoteClassification.SupportedGitHubHttps>()

    val nonGitHubTargets: List<GitRemoteClassification.NonGitHub>
        get() = classifications.filterIsInstance<GitRemoteClassification.NonGitHub>()

    val hasSupportedGitHubHttps: Boolean
        get() = supportedGitHubHttpsTargets.isNotEmpty()

    val hasNonGitHub: Boolean
        get() = nonGitHubTargets.isNotEmpty()

    val isMixed: Boolean
        get() = hasSupportedGitHubHttps && hasNonGitHub

    val primaryClassification: GitRemoteClassification
        get() = supportedGitHubHttpsTargets.firstOrNull()
            ?: nonGitHubTargets.firstOrNull()
            ?: GitRemoteClassification.InvalidOrEmpty

    val primarySanitizedUrl: String
        get() = when (val c = primaryClassification) {
            is GitRemoteClassification.SupportedGitHubHttps -> c.sanitizedUrl
            is GitRemoteClassification.NonGitHub -> c.sanitizedUrl
            GitRemoteClassification.InvalidOrEmpty -> ""
        }
}

/**
 * The concrete push endpoint that rejected a `git push` with a non-fast-forward error, paired with
 * its classification so recovery `git fetch` targets the exact rejecting repository with that
 * endpoint's own credential policy (never the named remote's fetch URL).
 */
class GitRejectingPushEndpoint(
    val fetchUrl: String,
    val sanitizedUrl: String,
    val classification: GitRemoteClassification,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GitRejectingPushEndpoint) return false
        return fetchUrl == other.fetchUrl &&
            sanitizedUrl == other.sanitizedUrl &&
            classification == other.classification
    }

    override fun hashCode(): Int {
        var result = fetchUrl.hashCode()
        result = 31 * result + sanitizedUrl.hashCode()
        result = 31 * result + classification.hashCode()
        return result
    }

    override fun toString(): String =
        "GitRejectingPushEndpoint(sanitizedUrl=$sanitizedUrl, classification=$classification)"
}

/**
 * Execution profile tying Git and GitHub CLI (`gh`) to the exact same environment and account
 * that the app logged into.
 */
data class GitHubCliAuthProfile(
    val ghExecutablePath: String,
    val homeDir: String? = null,
    val ghConfigDir: String? = null,
    val expectedLogin: String? = null,
    val hostname: String = DEFAULT_GITHUB_HOST,
) {
    companion object {
        const val DEFAULT_GITHUB_HOST = "github.com"
        const val GUEST_GH_PATH = "/root/.local/bin/gh"
        const val GUEST_HOME_DIR = "/root"

        fun forGuestProot(
            expectedLogin: String? = null,
            ghExecutablePath: String = GUEST_GH_PATH,
            homeDir: String = GUEST_HOME_DIR,
            ghConfigDir: String? = null,
        ): GitHubCliAuthProfile = GitHubCliAuthProfile(
            ghExecutablePath = ghExecutablePath.trim().ifBlank { GUEST_GH_PATH },
            homeDir = homeDir.trim().ifBlank { GUEST_HOME_DIR },
            ghConfigDir = ghConfigDir?.trim()?.takeIf { it.isNotBlank() },
            expectedLogin = expectedLogin?.trim()?.takeIf { it.isNotBlank() },
            hostname = DEFAULT_GITHUB_HOST,
        )

        fun defaultHost(
            expectedLogin: String? = null,
            ghExecutablePath: String? = null,
            homeDir: String? = System.getenv("HOME")?.takeIf { it.isNotBlank() },
            ghConfigDir: String? = System.getenv("GH_CONFIG_DIR")?.takeIf { it.isNotBlank() },
        ): GitHubCliAuthProfile {
            val resolvedGh = ghExecutablePath?.trim()?.takeIf { it.isNotBlank() }
                ?: if (File(GUEST_GH_PATH).canExecute()) GUEST_GH_PATH else "gh"
            return GitHubCliAuthProfile(
                ghExecutablePath = resolvedGh,
                homeDir = homeDir?.trim()?.takeIf { it.isNotBlank() },
                ghConfigDir = ghConfigDir?.trim()?.takeIf { it.isNotBlank() },
                expectedLogin = expectedLogin?.trim()?.takeIf { it.isNotBlank() },
                hostname = DEFAULT_GITHUB_HOST,
            )
        }
    }
}

/**
 * Result of checking whether GitHub CLI is available and authenticated under the same profile
 * as the app's connected GitHub account.
 */
sealed class GitHubCliAuthVerification {
    data class Authenticated(
        val login: String,
        val hostname: String = GitHubCliAuthProfile.DEFAULT_GITHUB_HOST,
    ) : GitHubCliAuthVerification()

    data class CliNotInstalled(
        val executablePath: String,
    ) : GitHubCliAuthVerification()

    data class NotAuthenticated(
        val details: String = "",
    ) : GitHubCliAuthVerification()

    data class SessionInvalid(
        val details: String = "",
    ) : GitHubCliAuthVerification()

    data class ProfileMismatch(
        val expectedLogin: String,
        val actualLogin: String,
    ) : GitHubCliAuthVerification()
}

fun interface GitHubCliAuthVerifier {
    fun verify(profile: GitHubCliAuthProfile): GitHubCliAuthVerification
}

/**
 * Production verifier that checks `gh auth status --hostname <host> --active` inside the exact
 * [GitHubCliAuthProfile] environment used for Git operations.
 */
class ProcessGitHubCliAuthVerifier : GitHubCliAuthVerifier {
    override fun verify(profile: GitHubCliAuthProfile): GitHubCliAuthVerification {
        val executable = profile.ghExecutablePath
        if (executable.contains('/') && !File(executable).canExecute()) {
            return GitHubCliAuthVerification.CliNotInstalled(executable)
        }
        return try {
            val pb = ProcessBuilder(
                executable,
                "auth",
                "status",
                "--hostname",
                profile.hostname,
                "--active",
            ).redirectErrorStream(true)
            val env = GitHubCliGitAuth.buildProcessEnvironment(profile, pb.environment())
            pb.environment().clear()
            pb.environment().putAll(env)
            val proc = pb.start()
            val rawOutput = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            val sanitized = GitHubCliGitAuth.sanitizeSecrets(rawOutput)
            GitHubCliGitAuth.parseAuthStatusOutput(
                exitCode = exitCode,
                output = sanitized,
                expectedLogin = profile.expectedLogin,
                hostname = profile.hostname,
            )
        } catch (_: java.io.IOException) {
            GitHubCliAuthVerification.CliNotInstalled(executable)
        } catch (err: Throwable) {
            GitHubCliAuthVerification.NotAuthenticated(
                GitHubCliGitAuth.sanitizeSecrets(err.message.orEmpty()),
            )
        }
    }
}

/**
 * High-level authentication outcome of a push attempt, separating login issues from repository
 * write-permission denials and non-GitHub remotes.
 */
enum class GitPushAuthOutcome {
    NONE,
    AUTHENTICATED,
    GITHUB_CONNECT_REQUIRED,
    PERMISSION_DENIED,
    NON_GITHUB_AUTH_FAILED,
}

/**
 * UI-consumable state representing whether a failed push should present the "เชื่อมต่อ GitHub"
 * action (reusing the existing GitHub login flow instead of asking for a PAT).
 *
 * Invariants:
 * - For Auto-Push (`isAutoPush == true`), [visible] and [showConnectGitHubAction] are ALWAYS false
 *   so Auto-Push preserves the local commit and never opens a login dialog on its own.
 * - For [GitPushAuthOutcome.PERMISSION_DENIED], [showConnectGitHubAction] is ALWAYS false because
 *   the account is already connected; the issue is repository write permission, not login.
 * - For non-GitHub remotes, [showConnectGitHubAction] is ALWAYS false.
 */
data class GitPushPromptState(
    val visible: Boolean = false,
    val outcome: GitPushAuthOutcome = GitPushAuthOutcome.NONE,
    val title: String = "",
    val message: String = "",
    val remedy: String = "",
    val remoteUrl: String = "",
    val localCommitSha: String = "",
    val localCommitPreserved: Boolean = false,
    val showConnectGitHubAction: Boolean = false,
    val isAutoPush: Boolean = false,
)

/**
 * Shared GitHub CLI authentication helper used by both manual push and Auto-Push across
 * [LocalFirstGitEngine], [GitHubSyncCoordinator], and [com.jarves.mh.ui.MainViewModel].
 */
object GitHubCliGitAuth {

    val SUPPORTED_GITHUB_HOSTS: Set<String> = setOf("github.com")

    private val EMBEDDED_URL_CREDS_REGEX = Regex("""(https?://)([^/\s@]+)@""", RegexOption.IGNORE_CASE)
    private val GITHUB_TOKEN_REGEX = Regex(
        """\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9_]{10,}\b|\bgithub_pat_[A-Za-z0-9_]{10,}\b""",
    )
    private val X_ACCESS_TOKEN_REGEX = Regex("""x-access-token:[^\s@'"]+""", RegexOption.IGNORE_CASE)
    private val BEARER_TOKEN_REGEX = Regex("""(?i)(Authorization:\s*Bearer\s+)\S+""")
    private val AUTH_LOGIN_ACCOUNT_REGEX = Regex(
        """(?i)logged in to\s+\S+\s+(?:account|as)\s+([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))""",
    )
    private val URL_IN_LOG_REGEX = Regex(
        """(?:https?://[^\s'"]+|ssh://[^\s'"]+|git@[A-Za-z0-9._-]+:[^\s'"]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val NON_FAST_FORWARD_LINE_REGEX = Regex(
        """fetch first|non-fast-forward|remote contains work|tip of your current branch is behind""",
        RegexOption.IGNORE_CASE,
    )
    private val PUSH_REF_UPDATED_LINE_REGEX = Regex(
        """^\s*(?:[0-9a-f]{4,}\.\.[0-9a-f]{4,}|\+\s+[0-9a-f]{4,}\.\.\.[0-9a-f]{4,}|\*\s+\[new (?:branch|tag|reference)\]|\-\s+\[deleted\])\s+""",
        RegexOption.IGNORE_CASE,
    )
    private val FAILED_TO_PUSH_URL_REGEX = Regex(
        """error:\s*failed to push some refs to\s+['"]([^'"]+)['"]""",
        RegexOption.IGNORE_CASE,
    )
    private val GIT_EXIT_PREFIX_REGEX = Regex("""^git\s+.*?\s+exited with\s+\d+:\s*""")
    private val SCHEME_PREFIX_REGEX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://(.*)$""")
    private val SCHEME_USERINFO_REGEX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*://)[^/]+@""")
    private val SCP_USERINFO_REGEX = Regex("""^[^/:@]+@([^/:]+:)""")

    /**
     * Classifies [remoteUrl] strictly. Only HTTPS remotes targeting a supported GitHub host
     * (`https://github.com/<owner>/<repo>`) qualify for GitHub CLI credential injection.
     */
    fun classifyRemote(remoteUrl: String?): GitRemoteClassification {
        val raw = remoteUrl?.trim().orEmpty()
        if (raw.isBlank()) return GitRemoteClassification.InvalidOrEmpty

        // SCP-style SSH URL (e.g. git@github.com:owner/repo.git) is NOT HTTPS -> never inject gh HTTPS creds.
        if (raw.startsWith("git@", ignoreCase = true) ||
            (!raw.contains("://") && raw.contains(':') && !raw.startsWith('/'))
        ) {
            val host = raw.substringAfter('@', "").substringBefore(':').lowercase().takeIf { it.isNotBlank() }
            return GitRemoteClassification.NonGitHub(
                scheme = "ssh",
                host = host,
                sanitizedUrl = raw,
                hadEmbeddedCredentials = false,
            )
        }

        // Local filesystem path (e.g. /tmp/remote.git or relative path)
        if (!raw.contains("://")) {
            return GitRemoteClassification.NonGitHub(
                scheme = "file",
                host = null,
                sanitizedUrl = raw,
                hadEmbeddedCredentials = false,
            )
        }

        val uri = runCatching { URI(raw) }.getOrNull() ?: return GitRemoteClassification.InvalidOrEmpty
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() }
        val hadEmbeddedCreds = !uri.rawUserInfo.isNullOrBlank()
        val sanitizedUrl = stripCredentials(raw)

        if (scheme == "https" && host != null && host in SUPPORTED_GITHUB_HOSTS) {
            val validPort = uri.port == -1 || uri.port == 443
            val pathSegments = uri.path.orEmpty()
                .trim('/')
                .split('/')
                .filter { it.isNotBlank() }
            if (validPort && pathSegments.size >= 2) {
                val owner = pathSegments[0]
                val repo = pathSegments[1].removeSuffix(".git")
                val ownerRepo = if (owner.isNotBlank() && repo.isNotBlank()) "$owner/$repo" else null
                return GitRemoteClassification.SupportedGitHubHttps(
                    host = host,
                    ownerRepo = ownerRepo,
                    sanitizedUrl = sanitizedUrl,
                    hadEmbeddedCredentials = hadEmbeddedCreds,
                )
            }
        }

        return GitRemoteClassification.NonGitHub(
            scheme = scheme.ifBlank { "unknown" },
            host = host,
            sanitizedUrl = sanitizedUrl,
            hadEmbeddedCredentials = hadEmbeddedCreds,
        )
    }

    /**
     * Removes any embedded `user:pass@` or `token@` userinfo from an HTTP(S) URL so credentials
     * are never persisted in `.git/config`, passed in URLs, or printed to logs.
     */
    fun stripCredentials(remoteUrl: String): String {
        val trimmed = remoteUrl.trim()
        if (trimmed.isBlank()) return ""
        return EMBEDDED_URL_CREDS_REGEX.replace(trimmed, "$1")
    }

    /**
     * Extracts the first remote URL appearing in Git output (if any), stripped of credentials.
     */
    fun extractFirstRemoteUrl(rawOutput: String): String? {
        if (rawOutput.isBlank()) return null
        val match = URL_IN_LOG_REGEX.find(rawOutput)?.value?.trimEnd('.', ',', ';', ')', ']', '\'', '"') ?: return null
        return stripCredentials(match)
    }

    /**
     * Classifies the remote target for diagnostics. When [remoteUrl] is omitted, inspects all URLs
     * present in [rawOutput], recognizing both full repo URLs (`https://github.com/owner/repo.git`)
     * and Git's host-only credential prompts (`could not read Username for 'https://github.com'`).
     */
    fun classifyDiagnosticTarget(remoteUrl: String?, rawOutput: String): GitRemoteClassification {
        val explicit = remoteUrl?.trim()?.takeIf { it.isNotBlank() }
        if (explicit != null) {
            return classifyRemoteOrHost(explicit)
        }
        val urls = URL_IN_LOG_REGEX.findAll(rawOutput)
            .map { stripCredentials(it.value.trimEnd('.', ',', ';', ')', ']', '\'', '"')) }
            .toList()
        if (urls.isEmpty()) return GitRemoteClassification.InvalidOrEmpty

        val fullGitHub = urls.firstNotNullOfOrNull { classifyRemote(it) as? GitRemoteClassification.SupportedGitHubHttps }
        if (fullGitHub != null) return fullGitHub

        val hostOnlyGitHub = urls.firstNotNullOfOrNull { classifyRemoteOrHost(it) as? GitRemoteClassification.SupportedGitHubHttps }
        if (hostOnlyGitHub != null) return hostOnlyGitHub

        return classifyRemote(urls.first())
    }

    private fun classifyRemoteOrHost(url: String): GitRemoteClassification {
        val strict = classifyRemote(url)
        if (strict is GitRemoteClassification.SupportedGitHubHttps) return strict
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return strict
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() }
        val validPort = uri.port == -1 || uri.port == 443
        val emptyPath = uri.path.orEmpty().trim('/').isEmpty()
        if (scheme == "https" && host != null && host in SUPPORTED_GITHUB_HOSTS && validPort && emptyPath) {
            return GitRemoteClassification.SupportedGitHubHttps(
                host = host,
                ownerRepo = null,
                sanitizedUrl = stripCredentials(url),
                hadEmbeddedCredentials = !uri.rawUserInfo.isNullOrBlank(),
            )
        }
        return strict
    }

    /**
     * Classifies the effective push URLs returned by `git remote get-url --push --all <remote>`
     * (newline-separated). Accounts for `remote.<name>.pushurl`, fallback to `remote.<name>.url`,
     * and `url.<base>.pushInsteadOf` / `url.<base>.insteadOf` rewrites.
     */
    fun classifyEffectivePushUrls(rawPushUrlsOutput: String?): GitEffectivePushTarget {
        val urls = rawPushUrlsOutput.orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (urls.isEmpty()) {
            return GitEffectivePushTarget(emptyList(), emptyList())
        }
        val classifications = urls.map { classifyRemote(it) }
        val sanitizedUrls = classifications.mapNotNull { c ->
            when (c) {
                is GitRemoteClassification.SupportedGitHubHttps -> c.sanitizedUrl
                is GitRemoteClassification.NonGitHub -> c.sanitizedUrl
                GitRemoteClassification.InvalidOrEmpty -> null
            }
        }
        return GitEffectivePushTarget(
            effectiveUrls = sanitizedUrls,
            classifications = classifications,
        )
    }

    /**
     * Picks the most accurate remote classification and URL for a failed push against
     * [pushTarget]. When a remote pushes to both GitHub HTTPS and non-GitHub URLs, prefers the
     * host actually named in [rawOutput] so a non-GitHub failure is never misreported as GitHub.
     */
    fun resolveFailureClassification(
        pushTarget: GitEffectivePushTarget,
        rawOutput: String,
    ): Pair<GitRemoteClassification, String?> {
        if (pushTarget.isMixed) {
            val outputTarget = classifyDiagnosticTarget(remoteUrl = null, rawOutput = rawOutput)
            if (outputTarget !is GitRemoteClassification.InvalidOrEmpty) {
                val url = when (outputTarget) {
                    is GitRemoteClassification.SupportedGitHubHttps -> outputTarget.sanitizedUrl
                    is GitRemoteClassification.NonGitHub -> outputTarget.sanitizedUrl
                    GitRemoteClassification.InvalidOrEmpty -> null
                }
                return outputTarget to url
            }
        }
        val primary = pushTarget.primaryClassification
        val url = pushTarget.primarySanitizedUrl.takeIf { it.isNotBlank() }
        return primary to url
    }

    private data class ConfiguredPushCandidate(
        val endpoint: GitRejectingPushEndpoint,
        val normalizedWithUser: String,
        val normalizedWithoutUser: String,
    )

    /**
     * Resolves the concrete push endpoint that rejected a `git push` with a non-fast-forward error
     * so recovery `git fetch` targets the actual rejecting push URL instead of the remote's fetch
     * endpoint.
     *
     * Returns `null` when recovery cannot unambiguously target a single push endpoint (e.g. no
     * effective push URLs, multiple distinct push URLs rejected with non-fast-forward, another
     * push URL in a multi-pushurl remote already accepted a ref update during the same push, or
     * an anonymized rejecting URL matches multiple distinct configured push URLs such as ones
     * differing only by SSH username).
     */
    fun resolveRejectingPushEndpoint(
        rawEffectivePushUrls: String?,
        rawOutput: String,
    ): GitRejectingPushEndpoint? {
        val configuredCandidates = rawEffectivePushUrls.orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .mapNotNull { rawUrl ->
                val classification = classifyRemote(rawUrl)
                val endpoint = when (classification) {
                    is GitRemoteClassification.SupportedGitHubHttps -> GitRejectingPushEndpoint(
                        fetchUrl = classification.sanitizedUrl,
                        sanitizedUrl = classification.sanitizedUrl,
                        classification = classification,
                    )
                    is GitRemoteClassification.NonGitHub -> GitRejectingPushEndpoint(
                        fetchUrl = rawUrl,
                        sanitizedUrl = classification.sanitizedUrl,
                        classification = classification,
                    )
                    GitRemoteClassification.InvalidOrEmpty -> null
                } ?: return@mapNotNull null
                ConfiguredPushCandidate(
                    endpoint = endpoint,
                    normalizedWithUser = normalizeUrlPreservingUsername(rawUrl),
                    normalizedWithoutUser = normalizeUrlForMatching(rawUrl),
                )
            }
            .toList()
        if (configuredCandidates.isEmpty()) return null
        val distinctConfiguredEndpoints = configuredCandidates
            .map { it.endpoint }
            .distinctBy { it.fetchUrl }

        val rejectingTargets = mutableListOf<String>()
        var otherTargetUpdatedRef = false

        var currentTo: String? = null
        var currentFailedTo: String? = null
        var currentHasNff = false
        var currentUpdatedRef = false

        fun flushSection() {
            val target = currentTo?.takeIf { it.isNotBlank() } ?: return
            if (currentHasNff) {
                val refinedTarget = currentFailedTo?.takeIf { failed ->
                    val failedWithUser = normalizeUrlPreservingUsername(failed)
                    val failedWithoutUser = normalizeUrlForMatching(failed)
                    val targetWithUser = normalizeUrlPreservingUsername(target)
                    val targetWithoutUser = normalizeUrlForMatching(target)
                    failedWithUser != failedWithoutUser &&
                        targetWithUser == targetWithoutUser &&
                        failedWithoutUser == targetWithoutUser
                } ?: target
                rejectingTargets += refinedTarget
            } else if (currentUpdatedRef) {
                otherTargetUpdatedRef = true
            }
        }

        for (rawLine in rawOutput.lineSequence()) {
            val line = GIT_EXIT_PREFIX_REGEX.replaceFirst(rawLine.trimEnd('\r'), "")
            if (line.startsWith("To ")) {
                flushSection()
                currentTo = line.removePrefix("To ").trim()
                currentFailedTo = null
                currentHasNff = false
                currentUpdatedRef = false
            } else {
                if (NON_FAST_FORWARD_LINE_REGEX.containsMatchIn(line)) {
                    currentHasNff = true
                } else if (PUSH_REF_UPDATED_LINE_REGEX.containsMatchIn(line)) {
                    currentUpdatedRef = true
                }
                if (currentFailedTo == null) {
                    currentFailedTo = FAILED_TO_PUSH_URL_REGEX.find(line)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                }
            }
        }
        flushSection()

        if (rejectingTargets.isEmpty() && NON_FAST_FORWARD_LINE_REGEX.containsMatchIn(rawOutput)) {
            for (match in FAILED_TO_PUSH_URL_REGEX.findAll(rawOutput)) {
                val url = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (url.isNotBlank()) {
                    rejectingTargets += url
                }
            }
        }

        if (otherTargetUpdatedRef || rejectingTargets.size > 1) {
            return null
        }

        val rejectingTarget = rejectingTargets.singleOrNull()
        if (rejectingTarget != null) {
            val rejectingWithUser = normalizeUrlPreservingUsername(rejectingTarget)
            val rejectingWithoutUser = normalizeUrlForMatching(rejectingTarget)
            if (rejectingWithoutUser.isBlank()) {
                return if (distinctConfiguredEndpoints.size == 1) distinctConfiguredEndpoints.single() else null
            }
            val rejectingHasUser = rejectingWithUser != rejectingWithoutUser
            val matchedEndpoints = configuredCandidates
                .filter { candidate ->
                    if (rejectingHasUser) {
                        candidate.normalizedWithUser == rejectingWithUser
                    } else {
                        candidate.normalizedWithoutUser == rejectingWithoutUser
                    }
                }
                .map { it.endpoint }
                .distinctBy { it.fetchUrl }
            return when {
                matchedEndpoints.size == 1 -> matchedEndpoints.single()
                matchedEndpoints.size > 1 -> null
                !rejectingHasUser && distinctConfiguredEndpoints.size == 1 -> distinctConfiguredEndpoints.single()
                else -> null
            }
        }

        return if (distinctConfiguredEndpoints.size == 1) distinctConfiguredEndpoints.single() else null
    }

    internal fun normalizeUrlPreservingUsername(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val schemeMatch = SCHEME_PREFIX_REGEX.matchEntire(trimmed)
        if (schemeMatch != null) {
            val scheme = schemeMatch.groupValues[1].lowercase()
            val rest = schemeMatch.groupValues[2]
            val slashIdx = rest.indexOf('/')
            val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
            val path = if (slashIdx >= 0) rest.substring(slashIdx) else ""
            val atIdx = authority.lastIndexOf('@')
            if (atIdx >= 0) {
                val rawUserInfo = authority.substring(0, atIdx)
                val hostPort = authority.substring(atIdx + 1).lowercase()
                val username = rawUserInfo.substringBefore(':')
                return if (username.isNotEmpty()) {
                    "$scheme://$username@$hostPort$path"
                } else {
                    "$scheme://$hostPort$path"
                }
            }
            return "$scheme://${authority.lowercase()}$path"
        }
        return trimmed
    }

    internal fun normalizeUrlForMatching(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val withoutSchemeUser = SCHEME_USERINFO_REGEX.replace(trimmed, "$1")
        val withoutScpUser = SCP_USERINFO_REGEX.replace(withoutSchemeUser, "$1")
        val schemeMatch = SCHEME_PREFIX_REGEX.matchEntire(withoutScpUser)
        if (schemeMatch != null) {
            val scheme = schemeMatch.groupValues[1].lowercase()
            val rest = schemeMatch.groupValues[2]
            val slashIdx = rest.indexOf('/')
            return if (slashIdx >= 0) {
                val hostPort = rest.substring(0, slashIdx).lowercase()
                val path = rest.substring(slashIdx)
                "$scheme://$hostPort$path"
            } else {
                "$scheme://${rest.lowercase()}"
            }
        }
        return withoutScpUser
    }

    /**
     * Generates a unique synthetic URL token used as the target argument of a recovery `git fetch`.
     * Paired with [formatExactFetchUrlConfig] via `-c include.path=<file>`, Git rewrites this
     * synthetic token directly to the exact rejecting push URL once and stops (non-recursively),
     * preventing any configured `url.*.insteadOf` rules from rewriting the already-resolved push
     * URL a second time to a different repository.
     */
    internal fun createExactFetchAliasToken(): String =
        "orqen-exact-fetch-${UUID.randomUUID().toString().replace("-", "")}://target"

    /**
     * Formats a temporary Git config snippet mapping [aliasToken] to [exactUrl] via
     * `url.<exactUrl>.insteadOf`. Returns null when [exactUrl] is blank or contains control
     * characters that cannot be represented safely in a Git config subsection header.
     */
    internal fun formatExactFetchUrlConfig(
        exactUrl: String,
        aliasToken: String,
    ): String? {
        if (exactUrl.isBlank() || aliasToken.isBlank()) return null
        if (exactUrl.any { it == '\n' || it == '\r' || it == '\u0000' }) return null
        if (aliasToken.any { it == '\n' || it == '\r' || it == '\u0000' }) return null
        val escapedUrl = exactUrl
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return "[url \"$escapedUrl\"]\n\tinsteadOf = $aliasToken\n"
    }

    /**
     * Builds scoped Git `-c` arguments that wire GitHub CLI (`gh auth git-credential`) EXCLUSIVELY
     * for [GitRemoteClassification.SupportedGitHubHttps] remotes.
     *
     * Returns an empty list for any non-GitHub, SSH, plaintext HTTP, or local remote.
     */
    fun gitCredentialHelperArgs(
        remoteUrl: String?,
        profile: GitHubCliAuthProfile,
    ): List<String> {
        val target = classifyRemote(remoteUrl) as? GitRemoteClassification.SupportedGitHubHttps
            ?: return emptyList()
        val helperCommand = "!${quoteForShell(profile.ghExecutablePath)} auth git-credential"
        val hostScope = "credential.https://${target.host}.helper"
        return listOf(
            "-c", "credential.helper=",
            "-c", "$hostScope=",
            "-c", "$hostScope=$helperCommand",
        )
    }

    /**
     * Builds scoped Git `-c` credential helper arguments for a resolved [GitEffectivePushTarget].
     *
     * - Returns an empty list if none of the effective push URLs is a supported GitHub HTTPS URL.
     * - When pushing exclusively to GitHub HTTPS, clears global `credential.helper` and scopes
     *   `gh auth git-credential` to `https://<host>`.
     * - When pushing to mixed GitHub HTTPS + non-GitHub push URLs, resets ONLY the
     *   `https://<host>` helper chain so non-GitHub targets keep their own helpers while GitHub
     *   CLI credentials remain strictly scoped to GitHub.
     */
    fun gitCredentialHelperArgs(
        pushTarget: GitEffectivePushTarget,
        profile: GitHubCliAuthProfile,
    ): List<String> {
        val githubHosts = pushTarget.supportedGitHubHttpsTargets
            .map { it.host }
            .distinct()
        if (githubHosts.isEmpty()) return emptyList()
        val helperCommand = "!${quoteForShell(profile.ghExecutablePath)} auth git-credential"
        return buildList {
            if (!pushTarget.hasNonGitHub) {
                add("-c")
                add("credential.helper=")
            }
            for (host in githubHosts) {
                val hostScope = "credential.https://$host.helper"
                add("-c")
                add("$hostScope=")
                add("-c")
                add("$hostScope=$helperCommand")
            }
        }
    }

    /**
     * Builds the non-interactive process environment shared by Git and GitHub CLI so both tools
     * operate against the exact same login profile (`HOME`, `GH_CONFIG_DIR`, `PATH`).
     */
    fun buildProcessEnvironment(
        profile: GitHubCliAuthProfile,
        base: Map<String, String> = emptyMap(),
    ): Map<String, String> = buildMap {
        putAll(base)
        put("GIT_TERMINAL_PROMPT", "0")
        put("GCM_INTERACTIVE", "never")
        put("GH_PROMPT_DISABLED", "1")
        put("GH_NO_UPDATE_NOTIFIER", "1")
        put("BROWSER", "/bin/false")
        profile.homeDir?.takeIf { it.isNotBlank() }?.let { put("HOME", it) }
        profile.ghConfigDir?.takeIf { it.isNotBlank() }?.let { put("GH_CONFIG_DIR", it) }

        val ghParent = profile.ghExecutablePath.substringBeforeLast('/', "")
        if (ghParent.isNotBlank()) {
            val currentPath = this["PATH"].orEmpty()
            val pathParts = currentPath.split(':').filter { it.isNotBlank() }
            if (ghParent !in pathParts) {
                put("PATH", if (currentPath.isBlank()) ghParent else "$ghParent:$currentPath")
            }
        }
    }

    /**
     * Parses `gh auth status --hostname <host> --active` output and verifies that the active CLI
     * session is valid and matches [expectedLogin] when the app already knows the connected user.
     */
    fun parseAuthStatusOutput(
        exitCode: Int,
        output: String,
        expectedLogin: String? = null,
        hostname: String = GitHubCliAuthProfile.DEFAULT_GITHUB_HOST,
    ): GitHubCliAuthVerification {
        val clean = sanitizeSecrets(output).trim()
        val lower = clean.lowercase()
        val parsedLogin = AUTH_LOGIN_ACCOUNT_REGEX.find(clean)?.groupValues?.getOrNull(1)?.trim()

        if (exitCode != 0) {
            val invalidSession = lower.contains("token") && (
                lower.contains("invalid") ||
                    lower.contains("expired") ||
                    lower.contains("revoked") ||
                    lower.contains("failed to log in")
                ) || lower.contains("authentication failed") || lower.contains("bad credentials")
            return if (invalidSession) {
                GitHubCliAuthVerification.SessionInvalid(clean.take(240))
            } else {
                GitHubCliAuthVerification.NotAuthenticated(clean.take(240))
            }
        }

        if (parsedLogin.isNullOrBlank()) {
            return if (lower.contains("not logged into")) {
                GitHubCliAuthVerification.NotAuthenticated(clean.take(240))
            } else {
                GitHubCliAuthVerification.SessionInvalid(clean.take(240))
            }
        }

        val expected = expectedLogin?.trim()?.takeIf { it.isNotBlank() }
        if (expected != null && !parsedLogin.equals(expected, ignoreCase = true)) {
            return GitHubCliAuthVerification.ProfileMismatch(
                expectedLogin = expected,
                actualLogin = parsedLogin,
            )
        }

        return GitHubCliAuthVerification.Authenticated(
            login = parsedLogin,
            hostname = hostname,
        )
    }

    /**
     * Strips any embedded URL credentials, GitHub tokens, or explicitly supplied secret values
     * from logs and user-facing diagnostics.
     */
    fun sanitizeSecrets(
        raw: String,
        extraSecrets: Collection<String> = emptyList(),
    ): String {
        if (raw.isEmpty()) return ""
        var out = EMBEDDED_URL_CREDS_REGEX.replace(raw, "$1***@")
        out = X_ACCESS_TOKEN_REGEX.replace(out, "x-access-token:***")
        out = GITHUB_TOKEN_REGEX.replace(out, "***")
        out = BEARER_TOKEN_REGEX.replace(out, "$1***")
        for (secret in extraSecrets) {
            val trimmed = secret.trim()
            if (trimmed.length >= 4) {
                out = out.replace(trimmed, "***")
            }
        }
        return out
    }

    /**
     * Resolves the UI prompt & auth outcome for a push failure, enforcing:
     * - Manual push + GitHub auth problem -> show "เชื่อมต่อ GitHub" button (reusing existing login flow).
     * - Auto-Push + GitHub auth problem -> NEVER open login UI; keep local commit safely on disk.
     * - Connected account without write permission -> report permission issue SEPARATELY from login.
     * - Non-GitHub remote -> NEVER prompt to connect GitHub.
     */
    fun resolvePushPromptState(
        isAutoPush: Boolean,
        remoteClassification: GitRemoteClassification,
        diagnosis: GitPushDiagnosis,
        localCommitSha: String = "",
        localCommitPreserved: Boolean = localCommitSha.isNotBlank(),
    ): GitPushPromptState {
        val remoteUrl = when (remoteClassification) {
            is GitRemoteClassification.SupportedGitHubHttps -> remoteClassification.sanitizedUrl
            is GitRemoteClassification.NonGitHub -> remoteClassification.sanitizedUrl
            GitRemoteClassification.InvalidOrEmpty -> ""
        }

        return when {
            diagnosis.kind == GitPushFailureKind.PERMISSION_DENIED -> GitPushPromptState(
                visible = false,
                outcome = GitPushAuthOutcome.PERMISSION_DENIED,
                title = "ไม่มีสิทธิ์เขียนไปยัง Repository นี้",
                message = diagnosis.summary,
                remedy = diagnosis.remedy,
                remoteUrl = remoteUrl,
                localCommitSha = localCommitSha,
                localCommitPreserved = localCommitPreserved,
                showConnectGitHubAction = false,
                isAutoPush = isAutoPush,
            )

            diagnosis.requiresGitHubConnect && remoteClassification is GitRemoteClassification.SupportedGitHubHttps -> {
                GitPushPromptState(
                    visible = !isAutoPush,
                    outcome = GitPushAuthOutcome.GITHUB_CONNECT_REQUIRED,
                    title = "ต้องเชื่อมต่อบัญชี GitHub ก่อน Push",
                    message = diagnosis.summary,
                    remedy = if (isAutoPush) {
                        "ระบบเก็บ commit ไว้ในเครื่องให้แล้ว เชื่อมต่อบัญชี GitHub เมื่อพร้อมแล้วค่อยกด Push ภายหลัง"
                    } else {
                        "กดปุ่ม เชื่อมต่อ GitHub เพื่อล็อกอินบัญชี GitHub และใช้สิทธิ์นั้น Push โดยไม่ต้องกรอก PAT"
                    },
                    remoteUrl = remoteUrl,
                    localCommitSha = localCommitSha,
                    localCommitPreserved = localCommitPreserved,
                    showConnectGitHubAction = !isAutoPush,
                    isAutoPush = isAutoPush,
                )
            }

            diagnosis.kind == GitPushFailureKind.AUTHENTICATION && remoteClassification is GitRemoteClassification.NonGitHub -> {
                GitPushPromptState(
                    visible = false,
                    outcome = GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED,
                    title = "ยืนยันตัวตนกับ Remote ไม่สำเร็จ",
                    message = diagnosis.summary,
                    remedy = diagnosis.remedy,
                    remoteUrl = remoteUrl,
                    localCommitSha = localCommitSha,
                    localCommitPreserved = localCommitPreserved,
                    showConnectGitHubAction = false,
                    isAutoPush = isAutoPush,
                )
            }

            else -> GitPushPromptState(
                visible = false,
                outcome = GitPushAuthOutcome.NONE,
                remoteUrl = remoteUrl,
                localCommitSha = localCommitSha,
                localCommitPreserved = localCommitPreserved,
                showConnectGitHubAction = false,
                isAutoPush = isAutoPush,
            )
        }
    }

    /**
     * Generates the unified POSIX shell script shared by both manual push and Auto-Push in the
     * PRoot runtime.
     *
     * Guarantees:
     * 1. Never writes secrets/PATs into remote URLs, `.git/config`, or logs (and strips legacy
     *    embedded credentials from an existing GitHub HTTPS `origin` URL).
     * 2. Commits local changes BEFORE checking remote auth or pushing, so local commits are
     *    always preserved on disk when push fails (including Auto-Push).
     * 3. Uses GitHub CLI (`gh auth git-credential`) scoped strictly to `https://github.com` ONLY
     *    when `origin` is a supported GitHub HTTPS remote, verifying the active CLI profile first.
     * 4. Never sends GitHub CLI credentials to non-GitHub remotes.
     */
    fun buildGuestPushScript(
        remoteUrlToSet: String? = null,
        profile: GitHubCliAuthProfile = GitHubCliAuthProfile.forGuestProot(),
        commitMessage: String = "chore: sync from ORQEN AI Team",
        remoteName: String = "origin",
        maxAutoIntegrateCommits: Int = GitPushDiagnostics.MAX_AUTO_INTEGRATE_COMMITS,
    ): String {
        val cleanRemoteToSet = remoteUrlToSet?.trim()?.takeIf { it.isNotBlank() }?.let { stripCredentials(it) }
        val escCommitMsg = escapeSingleQuotes(commitMessage.trim().ifBlank { "chore: sync from ORQEN AI Team" })
        val escRemoteName = escapeSingleQuotes(remoteName.trim().ifBlank { "origin" })
        val escGhBin = escapeSingleQuotes(profile.ghExecutablePath)
        val escHome = escapeSingleQuotes(profile.homeDir ?: GitHubCliAuthProfile.GUEST_HOME_DIR)
        val escHost = escapeSingleQuotes(profile.hostname)
        val escExpectedLogin = escapeSingleQuotes(profile.expectedLogin.orEmpty())
        val ghDir = profile.ghExecutablePath.substringBeforeLast('/', "")
        val escGhDir = escapeSingleQuotes(ghDir)

        return buildString {
            appendLine("set -e")
            appendLine("export HOME='$escHome'")
            if (!profile.ghConfigDir.isNullOrBlank()) {
                appendLine("export GH_CONFIG_DIR='${escapeSingleQuotes(profile.ghConfigDir)}'")
            }
            if (ghDir.isNotBlank()) {
                appendLine("export PATH='$escGhDir':\"\$PATH\"")
            }
            appendLine("export GIT_TERMINAL_PROMPT=0")
            appendLine("export GCM_INTERACTIVE=never")
            appendLine("export GH_PROMPT_DISABLED=1")
            appendLine("export GH_NO_UPDATE_NOTIFIER=1")
            appendLine("export BROWSER=/bin/false")
            appendLine("GH_BIN='$escGhBin'")
            appendLine("EXPECTED_GH_LOGIN='$escExpectedLogin'")
            appendLine("REMOTE_NAME='$escRemoteName'")
            appendLine("if [ ! -d .git ]; then git init -b main || git init; fi")
            appendLine("git config user.name \"ORQEN AI Team\" || true")
            appendLine("git config user.email \"orqen@local\" || true")
            appendLine("if [ -n \"\$(git ls-files -u 2>/dev/null)\" ]; then echo 'Push blocked: unresolved merge conflicts exist.' >&2; exit 2; fi")
            if (!cleanRemoteToSet.isNullOrBlank()) {
                val escUrl = escapeSingleQuotes(cleanRemoteToSet)
                appendLine("if git remote get-url \"\$REMOTE_NAME\" >/dev/null 2>&1; then git remote set-url \"\$REMOTE_NAME\" '$escUrl'; else git remote add \"\$REMOTE_NAME\" '$escUrl'; fi")
            }
            // Strip legacy embedded credentials from any configured GitHub HTTPS pushurl / url entries
            // so secrets never stay persisted in .git/config or leak into git output.
            appendLine("GIT_DIR_PATH=\$(git rev-parse --git-dir 2>/dev/null || echo .git)")
            appendLine("RAW_CONFIG_PUSHURLS=\$(git config --get-all \"remote.\$REMOTE_NAME.pushurl\" 2>/dev/null || true)")
            appendLine("if [ -n \"\$RAW_CONFIG_PUSHURLS\" ] && printf '%s\\n' \"\$RAW_CONFIG_PUSHURLS\" | grep -qiE '^https://[^/@]+@github\\.com(:443)?/[^/]+/[^/]+'; then")
            appendLine("  PUSHURL_TMP=\"\$GIT_DIR_PATH/orqen-clean-pushurls.tmp\"")
            appendLine("  : > \"\$PUSHURL_TMP\"")
            appendLine("  printf '%s\\n' \"\$RAW_CONFIG_PUSHURLS\" | while IFS= read -r _u; do")
            appendLine("    [ -z \"\$_u\" ] && continue")
            appendLine("    _c=\$(printf '%s' \"\$_u\" | sed -E 's#^([Hh][Tt][Tt][Pp][Ss]?://)[^/@]+@#\\1#')")
            appendLine("    if [ \"\$_u\" != \"\$_c\" ] && printf '%s' \"\$_c\" | grep -qiE '^https://github\\.com(:443)?/[^/]+/[^/]+'; then")
            appendLine("      printf '%s\\n' \"\$_c\" >> \"\$PUSHURL_TMP\"")
            appendLine("    else")
            appendLine("      printf '%s\\n' \"\$_u\" >> \"\$PUSHURL_TMP\"")
            appendLine("    fi")
            appendLine("  done")
            appendLine("  git config --unset-all \"remote.\$REMOTE_NAME.pushurl\" 2>/dev/null || true")
            appendLine("  while IFS= read -r _u; do")
            appendLine("    [ -z \"\$_u\" ] && continue")
            appendLine("    git config --add \"remote.\$REMOTE_NAME.pushurl\" \"\$_u\"")
            appendLine("  done < \"\$PUSHURL_TMP\"")
            appendLine("  rm -f \"\$PUSHURL_TMP\"")
            appendLine("fi")
            appendLine("RAW_CONFIG_FETCH_URL=\$(git config --get \"remote.\$REMOTE_NAME.url\" 2>/dev/null || true)")
            appendLine("CLEAN_CONFIG_FETCH_URL=\$(printf '%s' \"\$RAW_CONFIG_FETCH_URL\" | sed -E 's#^([Hh][Tt][Tt][Pp][Ss]?://)[^/@]+@#\\1#')")
            appendLine("if [ -n \"\$RAW_CONFIG_FETCH_URL\" ] && [ \"\$RAW_CONFIG_FETCH_URL\" != \"\$CLEAN_CONFIG_FETCH_URL\" ]; then")
            appendLine("  if printf '%s' \"\$CLEAN_CONFIG_FETCH_URL\" | grep -qiE '^https://github\\.com(:443)?/[^/]+/[^/]+'; then")
            appendLine("    git remote set-url \"\$REMOTE_NAME\" \"\$CLEAN_CONFIG_FETCH_URL\"")
            appendLine("  fi")
            appendLine("fi")
            // Resolve the EFFECTIVE push URLs (honoring remote.<name>.pushurl, url.<base>.pushInsteadOf,
            // and url.<base>.insteadOf). Never use the named remote's fetch URL for push auth or recovery.
            appendLine("RAW_PUSH_URLS=\$(git remote get-url --push --all \"\$REMOTE_NAME\" 2>/dev/null || git remote get-url --push \"\$REMOTE_NAME\" 2>/dev/null || git remote get-url \"\$REMOTE_NAME\" 2>/dev/null || true)")
            appendLine("IS_GITHUB_HTTPS=0")
            appendLine("HAS_NON_GITHUB_PUSH=0")
            appendLine("PRIMARY_GITHUB_PUSH_URL=\"\"")
            appendLine("FIRST_PUSH_URL=\"\"")
            appendLine("FIRST_RAW_PUSH_URL=\"\"")
            appendLine("PUSH_URL_COUNT=0")
            appendLine("PUSHURL_SCAN_TMP=\"\$GIT_DIR_PATH/orqen-effective-pushurls.tmp\"")
            appendLine("printf '%s\\n' \"\$RAW_PUSH_URLS\" > \"\$PUSHURL_SCAN_TMP\"")
            appendLine("while IFS= read -r _rpu || [ -n \"\$_rpu\" ]; do")
            appendLine("  [ -z \"\$_rpu\" ] && continue")
            appendLine("  PUSH_URL_COUNT=\$((PUSH_URL_COUNT + 1))")
            appendLine("  _pu=\$(printf '%s' \"\$_rpu\" | sed -E 's#^([Hh][Tt][Tt][Pp][Ss]?://)[^/@]+@#\\1#')")
            appendLine("  if [ -z \"\$FIRST_PUSH_URL\" ]; then")
            appendLine("    FIRST_PUSH_URL=\"\$_pu\"")
            appendLine("    FIRST_RAW_PUSH_URL=\"\$_rpu\"")
            appendLine("  fi")
            appendLine("  echo \"ORQEN_PUSH_URL=\$_pu\"")
            appendLine("  if printf '%s' \"\$_pu\" | grep -qiE '^https://github\\.com(:443)?/[^/]+/[^/]+'; then")
            appendLine("    IS_GITHUB_HTTPS=1")
            appendLine("    if [ -z \"\$PRIMARY_GITHUB_PUSH_URL\" ]; then PRIMARY_GITHUB_PUSH_URL=\"\$_pu\"; fi")
            appendLine("  else")
            appendLine("    HAS_NON_GITHUB_PUSH=1")
            appendLine("  fi")
            appendLine("done < \"\$PUSHURL_SCAN_TMP\"")
            appendLine("rm -f \"\$PUSHURL_SCAN_TMP\"")
            appendLine("EFFECTIVE_REMOTE_URL=\"\${PRIMARY_GITHUB_PUSH_URL:-\$FIRST_PUSH_URL}\"")
            appendLine("echo \"ORQEN_REMOTE_URL=\$EFFECTIVE_REMOTE_URL\"")
            // Always commit locally FIRST so Auto-Push and Manual Push preserve the local commit on failure.
            appendLine("git add -A")
            appendLine("git diff --cached --quiet || git commit -m '$escCommitMsg'")
            appendLine("LOCAL_SHA=\$(git rev-parse --short HEAD 2>/dev/null || true)")
            appendLine("echo \"ORQEN_LOCAL_COMMIT_SHA=\$LOCAL_SHA\"")
            appendLine("BRANCH=\$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo main)")
            appendLine("PUSH_LOG=\"\$GIT_DIR_PATH/orqen-push.log\"")
            appendLine(": > \"\$PUSH_LOG\"")
            val quotedHelperCmd = escapeSingleQuotes("!${quoteForShell(profile.ghExecutablePath)} auth git-credential")
            appendLine("if [ \"\$IS_GITHUB_HTTPS\" = \"1\" ]; then")
            appendLine("  if [ ! -x \"\$GH_BIN\" ] && ! command -v \"\$GH_BIN\" >/dev/null 2>&1; then")
            appendLine("    echo 'GitHub CLI is not installed in this runtime profile.' >>\"\$PUSH_LOG\"")
            appendLine("    echo '${GitPushDiagnostics.MARKER_GITHUB_CLI_MISSING}' >>\"\$PUSH_LOG\"")
            appendLine("    cat \"\$PUSH_LOG\"")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("  set +e")
            appendLine("  GH_AUTH_OUT=\$(\"\$GH_BIN\" auth status --hostname '$escHost' --active 2>&1)")
            appendLine("  GH_AUTH_EXIT=\$?")
            appendLine("  set -e")
            appendLine("  if [ \"\$GH_AUTH_EXIT\" -ne 0 ]; then")
            appendLine("    if printf '%s' \"\$GH_AUTH_OUT\" | grep -qiE 'invalid|expired|revoked|bad credentials|authentication failed'; then")
            appendLine("      echo '${GitPushDiagnostics.MARKER_GITHUB_SESSION_INVALID}' >>\"\$PUSH_LOG\"")
            appendLine("    else")
            appendLine("      echo '${GitPushDiagnostics.MARKER_GITHUB_AUTH_REQUIRED}' >>\"\$PUSH_LOG\"")
            appendLine("    fi")
            appendLine("    cat \"\$PUSH_LOG\"")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("  GH_ACTIVE_LOGIN=\$(printf '%s\\n' \"\$GH_AUTH_OUT\" | sed -nE 's/.*[Ll]ogged in to [^ ]+ (account|as) ([A-Za-z0-9-]+).*/\\2/p' | head -n 1)")
            appendLine("  if [ -z \"\$GH_ACTIVE_LOGIN\" ]; then")
            appendLine("    echo '${GitPushDiagnostics.MARKER_GITHUB_SESSION_INVALID}' >>\"\$PUSH_LOG\"")
            appendLine("    cat \"\$PUSH_LOG\"")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("  echo \"ORQEN_GH_LOGIN=\$GH_ACTIVE_LOGIN\"")
            appendLine("  if [ -n \"\$EXPECTED_GH_LOGIN\" ]; then")
            appendLine("    EXPECTED_LC=\$(printf '%s' \"\$EXPECTED_GH_LOGIN\" | tr 'A-Z' 'a-z')")
            appendLine("    ACTUAL_LC=\$(printf '%s' \"\$GH_ACTIVE_LOGIN\" | tr 'A-Z' 'a-z')")
            appendLine("    if [ \"\$EXPECTED_LC\" != \"\$ACTUAL_LC\" ]; then")
            appendLine("      echo \"GitHub CLI profile mismatch: expected \$EXPECTED_GH_LOGIN, active \$GH_ACTIVE_LOGIN\" >>\"\$PUSH_LOG\"")
            appendLine("      echo '${GitPushDiagnostics.MARKER_GITHUB_PROFILE_MISMATCH}' >>\"\$PUSH_LOG\"")
            appendLine("      cat \"\$PUSH_LOG\"")
            appendLine("      exit 1")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("  if [ \"\$HAS_NON_GITHUB_PUSH\" = \"1\" ]; then")
            appendLine("    run_push_git() {")
            appendLine("      git -c credential.https://github.com.helper= -c 'credential.https://github.com.helper=$quotedHelperCmd' \"\$@\"")
            appendLine("    }")
            appendLine("  else")
            appendLine("    run_push_git() {")
            appendLine("      git -c credential.helper= -c credential.https://github.com.helper= -c 'credential.https://github.com.helper=$quotedHelperCmd' \"\$@\"")
            appendLine("    }")
            appendLine("  fi")
            appendLine("else")
            appendLine("  run_push_git() {")
            appendLine("    git \"\$@\"")
            appendLine("  }")
            appendLine("fi")
            appendLine("normalize_push_url_with_user() {")
            appendLine("  _nu=\$(printf '%s' \"\$1\" | sed -E -e 's/^[[:space:]]+//' -e 's/[[:space:]]+\$//' -e 's#/+\$##')")
            appendLine("  case \"\$_nu\" in")
            appendLine("    [A-Za-z]*://*)")
            appendLine("      _raw_scheme=\${_nu%%://*}")
            appendLine("      case \"\$_raw_scheme\" in")
            appendLine("        *[!A-Za-z0-9+.-]*)")
            appendLine("          printf '%s' \"\$_nu\"")
            appendLine("          ;;")
            appendLine("        *)")
            appendLine("          _scheme=\$(printf '%s' \"\$_raw_scheme\" | tr 'A-Z' 'a-z')")
            appendLine("          _rest=\${_nu#*://}")
            appendLine("          _auth=\${_rest%%/*}")
            appendLine("          case \"\$_rest\" in")
            appendLine("            */*) _path=\"/\${_rest#*/}\" ;;")
            appendLine("            *) _path=\"\" ;;")
            appendLine("          esac")
            appendLine("          case \"\$_auth\" in")
            appendLine("            *@*)")
            appendLine("              _uinfo=\${_auth%@*}")
            appendLine("              _host=\${_auth##*@}")
            appendLine("              _user=\${_uinfo%%:*}")
            appendLine("              _host_lc=\$(printf '%s' \"\$_host\" | tr 'A-Z' 'a-z')")
            appendLine("              if [ -n \"\$_user\" ]; then")
            appendLine("                printf '%s://%s@%s%s' \"\$_scheme\" \"\$_user\" \"\$_host_lc\" \"\$_path\"")
            appendLine("              else")
            appendLine("                printf '%s://%s%s' \"\$_scheme\" \"\$_host_lc\" \"\$_path\"")
            appendLine("              fi")
            appendLine("              ;;")
            appendLine("            *)")
            appendLine("              _host_lc=\$(printf '%s' \"\$_auth\" | tr 'A-Z' 'a-z')")
            appendLine("              printf '%s://%s%s' \"\$_scheme\" \"\$_host_lc\" \"\$_path\"")
            appendLine("              ;;")
            appendLine("          esac")
            appendLine("          ;;")
            appendLine("      esac")
            appendLine("      ;;")
            appendLine("    *)")
            appendLine("      printf '%s' \"\$_nu\"")
            appendLine("      ;;")
            appendLine("  esac")
            appendLine("}")
            appendLine("normalize_push_url_no_user() {")
            appendLine("  _nu=\$(printf '%s' \"\$1\" | sed -E -e 's/^[[:space:]]+//' -e 's/[[:space:]]+\$//' -e 's#^([A-Za-z][A-Za-z0-9+.-]*://)[^/]+@#\\1#' -e 's#^[^/:@]+@([^/:]+:)#\\1#' -e 's#/+\$##')")
            appendLine("  case \"\$_nu\" in")
            appendLine("    [A-Za-z]*://*)")
            appendLine("      _raw_scheme=\${_nu%%://*}")
            appendLine("      case \"\$_raw_scheme\" in")
            appendLine("        *[!A-Za-z0-9+.-]*)")
            appendLine("          printf '%s' \"\$_nu\"")
            appendLine("          ;;")
            appendLine("        *)")
            appendLine("          _scheme=\$(printf '%s' \"\$_raw_scheme\" | tr 'A-Z' 'a-z')")
            appendLine("          _rest=\${_nu#*://}")
            appendLine("          _host=\${_rest%%/*}")
            appendLine("          _host_lc=\$(printf '%s' \"\$_host\" | tr 'A-Z' 'a-z')")
            appendLine("          case \"\$_rest\" in")
            appendLine("            */*) _path=\"/\${_rest#*/}\" ;;")
            appendLine("            *) _path=\"\" ;;")
            appendLine("          esac")
            appendLine("          printf '%s://%s%s' \"\$_scheme\" \"\$_host_lc\" \"\$_path\"")
            appendLine("          ;;")
            appendLine("      esac")
            appendLine("      ;;")
            appendLine("    *)")
            appendLine("      printf '%s' \"\$_nu\"")
            appendLine("      ;;")
            appendLine("  esac")
            appendLine("}")
            appendLine("PUSHED=0")
            appendLine("if run_push_git push -u \"\$REMOTE_NAME\" \"\$BRANCH\" >>\"\$PUSH_LOG\" 2>&1; then")
            appendLine("  PUSHED=1")
            appendLine("elif grep -qiE 'fetch first|non-fast-forward|remote contains work|tip of your current branch is behind' \"\$PUSH_LOG\" 2>/dev/null; then")
            appendLine("  REJECT_PUSH_URL=\"\"")
            appendLine("  REJECT_AMBIGUOUS=0")
            appendLine("  OTHER_PUSH_UPDATED=0")
            appendLine("  REJECT_URLS_TMP=\"\$GIT_DIR_PATH/orqen-reject-urls.tmp\"")
            appendLine("  : > \"\$REJECT_URLS_TMP\"")
            appendLine("  CUR_TO=\"\"")
            appendLine("  CUR_FAILED_TO=\"\"")
            appendLine("  CUR_NFF=0")
            appendLine("  CUR_UPDATED=0")
            appendLine("  flush_reject_section() {")
            appendLine("    if [ -n \"\$CUR_TO\" ]; then")
            appendLine("      if [ \"\$CUR_NFF\" = \"1\" ]; then")
            appendLine("        _sec_target=\"\$CUR_TO\"")
            appendLine("        if [ -n \"\$CUR_FAILED_TO\" ]; then")
            appendLine("          _ft_wu=\$(normalize_push_url_with_user \"\$CUR_FAILED_TO\")")
            appendLine("          _ft_nu=\$(normalize_push_url_no_user \"\$CUR_FAILED_TO\")")
            appendLine("          _to_wu=\$(normalize_push_url_with_user \"\$CUR_TO\")")
            appendLine("          _to_nu=\$(normalize_push_url_no_user \"\$CUR_TO\")")
            appendLine("          if [ \"\$_ft_wu\" != \"\$_ft_nu\" ] && [ \"\$_to_wu\" = \"\$_to_nu\" ] && [ \"\$_ft_nu\" = \"\$_to_nu\" ]; then")
            appendLine("            _sec_target=\"\$CUR_FAILED_TO\"")
            appendLine("          fi")
            appendLine("        fi")
            appendLine("        printf '%s\\n' \"\$_sec_target\" >> \"\$REJECT_URLS_TMP\"")
            appendLine("      elif [ \"\$CUR_UPDATED\" = \"1\" ]; then")
            appendLine("        OTHER_PUSH_UPDATED=1")
            appendLine("      fi")
            appendLine("    fi")
            appendLine("  }")
            appendLine("  while IFS= read -r _line || [ -n \"\$_line\" ]; do")
            appendLine("    _line_clean=\$(printf '%s' \"\$_line\" | tr -d '\\r')")
            appendLine("    case \"\$_line_clean\" in")
            appendLine("      \"To \"*)")
            appendLine("        flush_reject_section")
            appendLine("        CUR_TO=\${_line_clean#To }")
            appendLine("        CUR_FAILED_TO=\"\"")
            appendLine("        CUR_NFF=0")
            appendLine("        CUR_UPDATED=0")
            appendLine("        ;;")
            appendLine("      *)")
            appendLine("        if printf '%s' \"\$_line_clean\" | grep -qiE 'fetch first|non-fast-forward|remote contains work|tip of your current branch is behind'; then")
            appendLine("          CUR_NFF=1")
            appendLine("        elif printf '%s' \"\$_line_clean\" | grep -qE '^[[:space:]]*([0-9a-fA-F]{4,}\\.\\.[0-9a-fA-F]{4,}|\\+[[:space:]]+[0-9a-fA-F]{4,}\\.\\.\\.[0-9a-fA-F]{4,}|\\*[[:space:]]+\\[new (branch|tag|reference)\\]|-[[:space:]]+\\[deleted\\])[[:space:]]+'; then")
            appendLine("          CUR_UPDATED=1")
            appendLine("        fi")
            appendLine("        if [ -z \"\$CUR_FAILED_TO\" ]; then")
            appendLine("          _failed_url=\$(printf '%s\\n' \"\$_line_clean\" | sed -nE \"s/.*[Ee]rror:[[:space:]]*failed to push some refs to ['\\\"]([^'\\\"]+)['\\\"].*/\\1/p\")")
            appendLine("          if [ -n \"\$_failed_url\" ]; then")
            appendLine("            CUR_FAILED_TO=\"\$_failed_url\"")
            appendLine("          fi")
            appendLine("        fi")
            appendLine("        ;;")
            appendLine("    esac")
            appendLine("  done < \"\$PUSH_LOG\"")
            appendLine("  flush_reject_section")
            appendLine("  if [ ! -s \"\$REJECT_URLS_TMP\" ]; then")
            appendLine("    sed -nE \"s/.*[Ee]rror:[[:space:]]*failed to push some refs to ['\\\"]([^'\\\"]+)['\\\"].*/\\1/p\" \"\$PUSH_LOG\" >> \"\$REJECT_URLS_TMP\" 2>/dev/null || true")
            appendLine("  fi")
            appendLine("  REJECT_SECTION_COUNT=0")
            appendLine("  RAW_PUSHURL_MATCH_TMP=\"\$GIT_DIR_PATH/orqen-match-pushurls.tmp\"")
            appendLine("  printf '%s\\n' \"\$RAW_PUSH_URLS\" > \"\$RAW_PUSHURL_MATCH_TMP\"")
            appendLine("  while IFS= read -r _rej || [ -n \"\$_rej\" ]; do")
            appendLine("    [ -z \"\$_rej\" ] && continue")
            appendLine("    _rej_wu=\$(normalize_push_url_with_user \"\$_rej\")")
            appendLine("    _rej_nu=\$(normalize_push_url_no_user \"\$_rej\")")
            appendLine("    [ -z \"\$_rej_nu\" ] && continue")
            appendLine("    REJECT_SECTION_COUNT=\$((REJECT_SECTION_COUNT + 1))")
            appendLine("    if [ \"\$REJECT_SECTION_COUNT\" -gt 1 ]; then")
            appendLine("      REJECT_AMBIGUOUS=1")
            appendLine("      REJECT_PUSH_URL=\"\"")
            appendLine("      break")
            appendLine("    fi")
            appendLine("    _rej_has_user=0")
            appendLine("    if [ \"\$_rej_wu\" != \"\$_rej_nu\" ]; then")
            appendLine("      _rej_has_user=1")
            appendLine("    fi")
            appendLine("    _matched=\"\"")
            appendLine("    _match_count=0")
            appendLine("    while IFS= read -r _cfg || [ -n \"\$_cfg\" ]; do")
            appendLine("      [ -z \"\$_cfg\" ] && continue")
            appendLine("      _cfg_is_match=0")
            appendLine("      if [ \"\$_rej_has_user\" = \"1\" ]; then")
            appendLine("        _cfg_wu=\$(normalize_push_url_with_user \"\$_cfg\")")
            appendLine("        if [ \"\$_cfg_wu\" = \"\$_rej_wu\" ]; then")
            appendLine("          _cfg_is_match=1")
            appendLine("        fi")
            appendLine("      else")
            appendLine("        _cfg_nu=\$(normalize_push_url_no_user \"\$_cfg\")")
            appendLine("        if [ \"\$_cfg_nu\" = \"\$_rej_nu\" ]; then")
            appendLine("          _cfg_is_match=1")
            appendLine("        fi")
            appendLine("      fi")
            appendLine("      if [ \"\$_cfg_is_match\" = \"1\" ]; then")
            appendLine("        if [ -z \"\$_matched\" ]; then")
            appendLine("          _matched=\"\$_cfg\"")
            appendLine("          _match_count=1")
            appendLine("        elif [ \"\$_cfg\" != \"\$_matched\" ]; then")
            appendLine("          _match_count=\$((_match_count + 1))")
            appendLine("        fi")
            appendLine("      fi")
            appendLine("    done < \"\$RAW_PUSHURL_MATCH_TMP\"")
            appendLine("    if [ \"\$_match_count\" -gt 1 ]; then")
            appendLine("      REJECT_AMBIGUOUS=1")
            appendLine("      REJECT_PUSH_URL=\"\"")
            appendLine("      break")
            appendLine("    elif [ \"\$_match_count\" -eq 1 ]; then")
            appendLine("      REJECT_PUSH_URL=\"\$_matched\"")
            appendLine("    elif [ \"\$_rej_has_user\" = \"0\" ] && [ \"\$PUSH_URL_COUNT\" = \"1\" ]; then")
            appendLine("      REJECT_PUSH_URL=\"\$FIRST_RAW_PUSH_URL\"")
            appendLine("    fi")
            appendLine("  done < \"\$REJECT_URLS_TMP\"")
            appendLine("  rm -f \"\$REJECT_URLS_TMP\" \"\$RAW_PUSHURL_MATCH_TMP\"")
            appendLine("  if [ \"\$REJECT_AMBIGUOUS\" = \"1\" ] || [ \"\$OTHER_PUSH_UPDATED\" = \"1\" ]; then")
            appendLine("    REJECT_PUSH_URL=\"\"")
            appendLine("  elif [ -z \"\$REJECT_PUSH_URL\" ] && [ \"\$REJECT_SECTION_COUNT\" -eq 0 ] && [ \"\$PUSH_URL_COUNT\" = \"1\" ]; then")
            appendLine("    REJECT_PUSH_URL=\"\$FIRST_RAW_PUSH_URL\"")
            appendLine("  fi")
            appendLine("  if [ -n \"\$REJECT_PUSH_URL\" ]; then")
            appendLine("    echo 'ORQEN_PUSH_RECOVERY=non-fast-forward' >>\"\$PUSH_LOG\"")
            appendLine("    REJECT_CLEAN_URL=\$(printf '%s' \"\$REJECT_PUSH_URL\" | sed -E 's#^([Hh][Tt][Tt][Pp][Ss]?://)[^/@]+@#\\1#')")
            appendLine("    if printf '%s' \"\$REJECT_CLEAN_URL\" | grep -qiE '^https://github\\.com(:443)?/[^/]+/[^/]+'; then")
            appendLine("      REJECT_FETCH_URL=\"\$REJECT_CLEAN_URL\"")
            appendLine("      run_recovery_fetch_git() {")
            appendLine("        git -c credential.helper= -c credential.https://github.com.helper= -c 'credential.https://github.com.helper=$quotedHelperCmd' \"\$@\"")
            appendLine("      }")
            appendLine("    else")
            appendLine("      REJECT_FETCH_URL=\"\$REJECT_PUSH_URL\"")
            appendLine("      run_recovery_fetch_git() {")
            appendLine("        git \"\$@\"")
            appendLine("      }")
            appendLine("    fi")
            appendLine("    RECOVERY_FETCH_EXIT=1")
            appendLine("    ABS_GIT_DIR=\$(git rev-parse --absolute-git-dir 2>/dev/null || (cd \"\$GIT_DIR_PATH\" 2>/dev/null && pwd) || true)")
            appendLine("    if [ -n \"\$ABS_GIT_DIR\" ]; then")
            appendLine("      EXACT_FETCH_TOKEN=\"orqen-exact-fetch-\$\$-\$(date +%s 2>/dev/null || echo 0)://target\"")
            appendLine("      EXACT_FETCH_CFG=\"\$ABS_GIT_DIR/orqen-exact-fetch-\$\$.gitconfig\"")
            appendLine("      REJECT_FETCH_URL_CFG=\$(printf '%s\\n' \"\$REJECT_FETCH_URL\" | sed -e 's/\\\\/\\\\\\\\/g' -e 's/\"/\\\\\"/g')")
            appendLine("      if printf '[url \"%s\"]\\n\\tinsteadOf = %s\\n' \"\$REJECT_FETCH_URL_CFG\" \"\$EXACT_FETCH_TOKEN\" > \"\$EXACT_FETCH_CFG\"; then")
            appendLine("        set +e")
            appendLine("        run_recovery_fetch_git -c \"include.path=\$EXACT_FETCH_CFG\" fetch --no-tags -- \"\$EXACT_FETCH_TOKEN\" \"refs/heads/\$BRANCH\" >>\"\$PUSH_LOG\" 2>&1")
            appendLine("        RECOVERY_FETCH_EXIT=\$?")
            appendLine("        set -e")
            appendLine("      fi")
            appendLine("      rm -f \"\$EXACT_FETCH_CFG\"")
            appendLine("    fi")
            appendLine("    if [ \"\$RECOVERY_FETCH_EXIT\" -eq 0 ]; then")
            appendLine("      if [ -n \"\$(git status --porcelain 2>/dev/null)\" ]; then")
            appendLine("        echo '${GitPushDiagnostics.MARKER_DIRTY_WORKTREE}' >>\"\$PUSH_LOG\"")
            appendLine("      else")
            appendLine("        AHEAD=\$(git rev-list --count \"FETCH_HEAD..HEAD\" 2>/dev/null || echo 0)")
            appendLine("        BEHIND=\$(git rev-list --count \"HEAD..FETCH_HEAD\" 2>/dev/null || echo 0)")
            appendLine("        AHEAD=\"\${AHEAD:-0}\"")
            appendLine("        BEHIND=\"\${BEHIND:-0}\"")
            appendLine("        if [ \"\$BEHIND\" -eq 0 ]; then")
            appendLine("          echo 'ORQEN_PUSH_FAILED=no-remote-commits' >>\"\$PUSH_LOG\"")
            appendLine("        elif [ \"\$AHEAD\" -gt 0 ] && [ \$((AHEAD + BEHIND)) -gt $maxAutoIntegrateCommits ]; then")
            appendLine("          echo '${GitPushDiagnostics.MARKER_DIVERGED_TOO_FAR}' >>\"\$PUSH_LOG\"")
            appendLine("        elif [ \"\$AHEAD\" = \"0\" ]; then")
            appendLine("          git merge --ff-only FETCH_HEAD >>\"\$PUSH_LOG\" 2>&1 || echo 'ORQEN_PUSH_FAILED=ff-merge' >>\"\$PUSH_LOG\"")
            appendLine("        elif ! git rebase FETCH_HEAD >>\"\$PUSH_LOG\" 2>&1; then")
            appendLine("          git rebase --abort >/dev/null 2>&1 || true")
            appendLine("          echo '${GitPushDiagnostics.MARKER_REBASE_CONFLICT}' >>\"\$PUSH_LOG\"")
            appendLine("        fi")
            appendLine("        if ! grep -q 'ORQEN_PUSH_FAILED=' \"\$PUSH_LOG\" 2>/dev/null; then")
            appendLine("          if run_push_git push -u \"\$REMOTE_NAME\" \"\$BRANCH\" >>\"\$PUSH_LOG\" 2>&1; then")
            appendLine("            PUSHED=1")
            appendLine("            echo 'ORQEN_PUSH_RECOVERED=1' >>\"\$PUSH_LOG\"")
            appendLine("          else")
            appendLine("            echo 'ORQEN_PUSH_FAILED=retry-rejected' >>\"\$PUSH_LOG\"")
            appendLine("          fi")
            appendLine("        fi")
            appendLine("      fi")
            appendLine("    else")
            appendLine("      echo 'ORQEN_PUSH_FAILED=fetch' >>\"\$PUSH_LOG\"")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("fi")
            appendLine("cat \"\$PUSH_LOG\"")
            appendLine("if [ \"\$PUSHED\" = \"1\" ]; then")
            appendLine("  echo \"ORQEN_PUSHED_SHA=\$(git rev-parse HEAD 2>/dev/null || true)\"")
            appendLine("else")
            appendLine("  exit 1")
            appendLine("fi")
        }
    }

    internal fun quoteForShell(value: String): String {
        if (value.matches(Regex("""^[A-Za-z0-9_./:-]+$"""))) return value
        return "'${escapeSingleQuotes(value)}'"
    }

    private fun escapeSingleQuotes(value: String): String =
        value.replace("'", "'\"'\"'")
}

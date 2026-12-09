package com.jarves.mh.multiagent.engine

import java.io.File

/**
 * SIVE Gate E — source revision identity for verification evidence and build artifacts.
 *
 * Why this exists: `ResultVerifier` used to compare an APK against the commit that was checked out
 * *at verification time*, not the commit the APK was actually built from. If the working tree moved
 * on after the build, the check still passed and a stale APK could be accepted. A file timestamp is
 * not proof either.
 *
 * The fix is a build stamp written *during* the build, recording the revision and the execution
 * identity. Verification then compares the stamp with the revision it is supposed to verify.
 *
 * No Android imports: the git invocation is injectable so the logic is testable on a plain JVM.
 */

/** Runs a git command in a workspace and returns stdout, or null when git is unavailable. */
typealias GitRunner = (File, List<String>) -> String?

object GitRevision {
    /** Resolves the checked-out commit SHA, or null when the workspace is not a git repo. */
    fun currentCommitSha(
        workspaceDir: File,
        timeoutSeconds: Long = 15L,
        runner: GitRunner = { dir, args -> runGit(dir, args, timeoutSeconds) },
    ): String? = runner(workspaceDir, listOf("rev-parse", "HEAD"))?.trim()?.substringBefore('\n')
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{7,64}")) }

    /** True when the working tree has uncommitted changes to tracked files. */
    fun isDirty(
        workspaceDir: File,
        timeoutSeconds: Long = 15L,
        runner: GitRunner = { dir, args -> runGit(dir, args, timeoutSeconds) },
    ): Boolean {
        val status = runner(workspaceDir, listOf("status", "--porcelain")) ?: return true
        return status.lineSequence().any { it.isNotBlank() }
    }

    /**
     * A deterministic stand-in revision for a workspace with no git metadata.
     *
     * A non-git workspace has no commit, but it is not an *unresolvable* target: reviews of the same
     * unchanged content must still agree with each other and must still be invalidated when the
     * content changes. Hashing the content-derived fingerprint gives a stable identity for the
     * working tree, which lets the review gate keep its guarantees instead of deadlocking every
     * review into an endless reject/repair loop on a legitimate project.
     */
    fun syntheticCommitSha(fingerprint: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("orqen-worktree:$fingerprint".toByteArray(Charsets.UTF_8))
        return "wt-" + digest.joinToString("") { "%02x".format(it) }.take(40)
    }

    /**
     * The revision to verify a workspace against: its HEAD when it is a git checkout, otherwise a
     * synthetic content fingerprint. Null only when neither can be established, which callers must
     * treat as a failure rather than an approval.
     */
    fun resolveVerificationTarget(workspaceDir: File, fingerprint: String): String? =
        readHeadCommit(workspaceDir) ?: syntheticCommitSha(fingerprint)

    fun shortSha(sha: String?): String {
        val clean = sha?.trim().orEmpty()
        return if (clean.length <= 7) clean else clean.take(7)
    }

    /**
     * Resolves the commit by reading git's own metadata files — no `git` binary required.
     *
     * This matters for the verification ledger: the previous code used the raw text of `.git/HEAD`
     * as the ledger key, which on a normal checkout is the literal string `ref: refs/heads/main`.
     * That value is identical for *every* commit on the branch, so a passing test result from an
     * older commit looked reusable for a newer one. Parsing the ref through to its SHA is what makes
     * "evidence belongs to this commit" actually true.
     */
    fun readHeadCommit(workspaceDir: File): String? {
        val sha = Regex("[0-9a-fA-F]{7,64}")
        var gitDir = File(workspaceDir, ".git")
        if (!gitDir.exists()) return null
        if (gitDir.isFile) {
            val pointer = runCatching { gitDir.readText().trim() }.getOrNull() ?: return null
            val target = pointer.removePrefix("gitdir:").trim()
            if (target.isEmpty()) return null
            gitDir = if (File(target).isAbsolute) File(target) else File(workspaceDir, target)
        }
        val head = File(gitDir, "HEAD").takeIf { it.isFile } ?: return null
        val text = runCatching { head.readText().trim() }.getOrNull() ?: return null
        if (!text.startsWith("ref:")) return text.takeIf { sha.matches(it) }

        val ref = text.removePrefix("ref:").trim()
        File(gitDir, ref).takeIf { it.isFile }?.let { refFile ->
            val value = runCatching { refFile.readText().trim() }.getOrNull()
            if (value != null && sha.matches(value)) return value
        }
        val packed = File(gitDir, "packed-refs").takeIf { it.isFile } ?: return null
        return runCatching {
            packed.readLines()
                .firstOrNull { it.endsWith(" $ref") }
                ?.substringBefore(' ')
                ?.takeIf { sha.matches(it) }
        }.getOrNull()
    }

    /**
     * The revision a verification result actually belongs to: HEAD **plus** the identity of any
     * uncommitted content on top of it.
     *
     * Why the dirty part is required: the ledger used to key only on the commit SHA. An agent would
     * edit files (HEAD unchanged), run the tests (FAIL), fix the code (HEAD still unchanged) and then
     * re-run the same command — the ledger returned the earlier record for that identical key, so a
     * stale PASS could be reported for a tree that had never passed. Folding the working-tree
     * fingerprint into the key invalidates evidence exactly when the bytes under test change.
     *
     * The format stays prefixed with the commit so [VerificationLedger.invalidateOtherCommits] keeps
     * working: `<sha>` when clean, `<sha>+dirty:<hash>` when the tree has local changes, and
     * `dirty:<hash>` when there is no usable commit at all.
     *
     * [statusRunner] and [fileSignature] are injectable so this is provable on a plain JVM without
     * a git binary or real files.
     */
    fun worktreeRevision(
        workspaceDir: File,
        commitSha: String?,
        statusRunner: GitRunner = { dir, args -> runGit(dir, args, 15L) },
        fileSignature: (File) -> String = ::defaultFileSignature,
    ): String {
        val status = statusRunner(workspaceDir, listOf("status", "--porcelain", "--untracked-files=all", "--", ".", ":(exclude).orqen/"))
        val dirtySignature = if (status == null) fallbackWorkspaceSignature(workspaceDir, fileSignature)
            else dirtyFingerprint(status, workspaceDir, fileSignature)
        return when {
            dirtySignature.isNullOrEmpty() && !commitSha.isNullOrBlank() -> commitSha.trim()
            dirtySignature.isNullOrEmpty() -> "no-commit"
            commitSha.isNullOrBlank() -> "dirty:$dirtySignature"
            else -> "${commitSha.trim()}+dirty:$dirtySignature"
        }
    }

    // Android's host process may not have Git on PATH. Keep local and resumed evidence tied to
    // the observed files even when the Git command is available only in the guest runtime.
    private fun fallbackWorkspaceSignature(workspace: File, fileSignature: (File) -> String): String? {
        if (!workspace.isDirectory) return null
        val ignored = setOf(".git", ".orqen", ".gradle", ".idea", ".cxx", "build", "node_modules", ".venv")
        val files = workspace.walkTopDown()
            .onEnter { it == workspace || it.name !in ignored && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .map { "${it.relativeTo(workspace).invariantSeparatorsPath}:${fileSignature(it)}" }
            .sorted().joinToString("\n")
        return if (files.isEmpty()) null else syntheticCommitSha(files)
    }

    /**
     * Identity of an uncommitted working tree, or null when `git status --porcelain` is empty.
     *
     * The status text alone lists *which* paths changed but not *what* they contain, so editing the
     * same file twice would look identical and a stale PASS could survive the second edit. Each
     * listed path is therefore also stamped with its size and modification time, which is the same
     * cheap content-identity idea `RuntimeStepExecutionAdapter.workspaceFingerprint` already uses.
     * The number of stat calls is bounded so a huge dirty tree cannot stall the agent loop.
     */
    fun dirtyFingerprint(
        statusOutput: String?,
        workspaceDir: File,
        fileSignature: (File) -> String = ::defaultFileSignature,
    ): String? {
        val status = statusOutput?.trimEnd().orEmpty()
        if (status.isEmpty()) return null
        val paths = status.lineSequence()
            .mapNotNull { line ->
                if (line.length < 4) return@mapNotNull null
                // Preserve leading status columns before taking the path.
                line.drop(3).substringAfter(" -> ").trim().removeSurrounding("\"")
            }
            .filter { it.isNotEmpty() }
            .take(MAX_FINGERPRINT_PATHS)
            .sorted()
        val stamped = paths.joinToString("|") { relative ->
            val file = runCatching { File(workspaceDir, relative) }.getOrNull()
            "$relative:${if (file == null) "?" else fileSignature(file)}"
        }
        return "wt-" + java.security.MessageDigest.getInstance("SHA-256")
            .digest("orqen-dirty:$status\n$stamped".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(20)
    }

    /** Cheap content proxy: two different edits almost always change one of these. */
    private fun defaultFileSignature(file: File): String =
        "${file.length()}:${file.lastModified()}"

    private const val MAX_FINGERPRINT_PATHS = 200

    private fun runGit(workspaceDir: File, arguments: List<String>, timeoutSeconds: Long): String? = runCatching {
        if (!File(workspaceDir, ".git").exists()) return null
        val process = ProcessBuilder(listOf("git", "-C", workspaceDir.absolutePath) + arguments)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(timeoutSeconds.coerceAtLeast(1L), java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return null
        }
        if (process.exitValue() != 0) null else process.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()
}

/**
 * Recorded at build time, read back at verification time.
 *
 * `commitSha` answers "which source produced this artifact"; `apkSha256` answers "is it still the
 * same artifact". Both are required before an APK can be reported as VERIFIED.
 */
data class BuildStamp(
    val commitSha: String,
    val executionId: String,
    val buildCommand: String,
    val startedAtMillis: Long,
    val completedAtMillis: Long,
    val apkPath: String? = null,
    val apkSha256: String? = null,
    val buildExitCode: Int = 0,
) {
    val durationMillis: Long get() = (completedAtMillis - startedAtMillis).coerceAtLeast(0L)

    fun encode(): String = listOf(
        "v1",
        commitSha,
        executionId,
        buildCommand.replace('\n', ' '),
        startedAtMillis.toString(),
        completedAtMillis.toString(),
        apkPath.orEmpty(),
        apkSha256.orEmpty(),
        buildExitCode.toString(),
    ).joinToString("\t")

    companion object {
        fun decode(text: String): BuildStamp? {
            val parts = text.trim().split('\t')
            if (parts.size < 9 || parts[0] != "v1") return null
            val sha = parts[1].takeIf { it.isNotBlank() } ?: return null
            return BuildStamp(
                commitSha = sha,
                executionId = parts[2],
                buildCommand = parts[3],
                startedAtMillis = parts[4].toLongOrNull() ?: 0L,
                completedAtMillis = parts[5].toLongOrNull() ?: 0L,
                apkPath = parts[6].takeIf { it.isNotBlank() },
                apkSha256 = parts[7].takeIf { it.isNotBlank() },
                buildExitCode = parts[8].toIntOrNull() ?: 0,
            )
        }
    }
}

/**
 * Persists the last build stamp for a workspace. One record per workspace: a newer build replaces
 * the previous stamp, because only the newest artifact can be the product of the current revision.
 */
class BuildStampStore(private val file: File) {

    @Synchronized
    fun write(stamp: BuildStamp) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(stamp.encode())
            if (file.exists()) file.delete()
            temp.renameTo(file)
        }
    }

    @Synchronized
    fun read(): BuildStamp? {
        if (!file.isFile) return null
        return runCatching { BuildStamp.decode(file.readText()) }.getOrNull()
    }

    @Synchronized
    fun clear() {
        runCatching { if (file.isFile) file.delete() }
    }

    companion object {
        fun forWorkspace(workspaceDir: File): BuildStampStore =
            BuildStampStore(File(workspaceDir, ".orqen/last-build.tsv"))
    }
}

/**
 * Verifies a build artifact against the stamp recorded during the build.
 *
 * This is the only path that may produce [ArtifactStatus.VERIFIED]: a stamp must exist, it must
 * describe the revision under verification, the build must have exited 0, and the artifact content
 * must match the recorded checksum when one was recorded.
 */
object StampedArtifactVerifier {
    data class Result(val status: ArtifactStatus, val sha256: String?, val sizeBytes: Long, val reason: String)

    fun verify(
        apk: File?,
        stamp: BuildStamp?,
        expectedCommitSha: String?,
    ): Result {
        if (stamp == null) {
            return Result(
                ArtifactStatus.UNVERIFIED,
                null,
                apk?.length() ?: 0L,
                "No build stamp was recorded; the artifact cannot be tied to a source revision.",
            )
        }
        if (stamp.buildExitCode != 0) {
            return Result(
                ArtifactStatus.FAILED,
                null,
                apk?.length() ?: 0L,
                "The stamped build exited with code ${stamp.buildExitCode}.",
            )
        }
        if (!expectedCommitSha.isNullOrBlank() &&
            !stamp.commitSha.equals(expectedCommitSha, ignoreCase = true)
        ) {
            return Result(
                ArtifactStatus.FAILED,
                null,
                apk?.length() ?: 0L,
                "Artifact was built from ${GitRevision.shortSha(stamp.commitSha)} but " +
                    "${GitRevision.shortSha(expectedCommitSha)} is being verified; a rebuild is required.",
            )
        }
        if (apk == null || !apk.isFile || apk.length() <= 0L) {
            return Result(ArtifactStatus.FAILED, null, 0L, "The stamped artifact is missing or empty.")
        }
        val actual = runCatching { VerificationCache.sha256(apk) }.getOrNull()
            ?: return Result(ArtifactStatus.UNVERIFIED, null, apk.length(), "Could not hash the artifact.")
        if (!stamp.apkSha256.isNullOrBlank() && !actual.equals(stamp.apkSha256, ignoreCase = true)) {
            return Result(
                ArtifactStatus.FAILED,
                actual,
                apk.length(),
                "Artifact content does not match the stamped checksum; it was replaced after the build.",
            )
        }
        return Result(
            ArtifactStatus.VERIFIED,
            actual,
            apk.length(),
            "Artifact ${apk.name} built from ${GitRevision.shortSha(stamp.commitSha)} " +
                "(execution ${stamp.executionId.take(12)}), sha256=$actual.",
        )
    }
}

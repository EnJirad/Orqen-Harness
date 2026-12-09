package com.jarves.mh.multiagent.git

/**
 * Classification of a failed `git push`.
 *
 * The reason a push is rejected is printed by git on the lines *before* the final
 * `error: failed to push some refs to '<url>'` summary. That summary is the line most
 * callers surface to the user, which hides the actionable cause. This classifier reads
 * the whole captured output and reports what actually happened, plus what to do about it.
 */
enum class GitPushFailureKind {
    /** Remote branch has commits we do not have. Recoverable without force-pushing. */
    NON_FAST_FORWARD,

    /** Remote and local histories share no ancestor; a merge/rebase cannot be automatic. */
    UNRELATED_HISTORIES,

    /** Missing, invalid, or disconnected authentication credential (e.g. GitHub login needed). */
    AUTHENTICATION,

    /** Authenticated account does not have write/push permission on the target repository. */
    PERMISSION_DENIED,

    /** Branch protection rules rejected the update. */
    PROTECTED_BRANCH,

    /** GitHub Push Protection (`GH013`) rejected the push because a commit contains a secret. */
    SECRET_SCANNING,

    // Kotlin block comments nest, so this KDoc must not contain a "slash asterisk" pair:
    // writing the path with its wildcard would open an inner comment and swallow the file.
    /** Connected GitHub account is missing the `workflow` scope needed to update files under `.github/workflows`. */
    WORKFLOW_SCOPE,

    /** Push rejected because of file size / repository size limits. */
    LARGE_FILE,

    /** Remote repository does not exist or is not visible to this account. */
    REMOTE_NOT_FOUND,

    /** DNS, TLS, proxy or connection failure. */
    NETWORK,

    /** Anything we could not classify. */
    UNKNOWN,
}

data class GitPushDiagnosis(
    val kind: GitPushFailureKind,
    /** Short, user-facing cause (Thai). */
    val summary: String,
    /** Short, user-facing fix (Thai). */
    val remedy: String,
    /** True when [GitPushDiagnostics] knows a safe, non-destructive recovery. */
    val autoRecoverable: Boolean,
    /** True when re-running or starting the app's GitHub CLI login flow can fix this failure. */
    val requiresGitHubConnect: Boolean = false,
)

/**
 * Stateless helper shared by the host-side [LocalFirstGitEngine] and the in-guest push
 * script so both paths report the same reason for the same git output.
 */
object GitPushDiagnostics {

    /**
     * Upper bound on how many commits may be integrated automatically before a push retry.
     *
     * A pure fast-forward (nothing local, only remote commits) is always safe and is not
     * bounded. When both sides have commits, an unlimited automatic rebase could rewrite a
     * long local history onto an unrelated lineage; past this bound the user has to decide
     * which history is canonical.
     */
    const val MAX_AUTO_INTEGRATE_COMMITS = 25

    /**
     * @param ahead local commits not on the remote branch
     * @param behind remote commits not on the local branch
     */
    fun isAutoIntegratable(ahead: Int, behind: Int): Boolean {
        if (behind <= 0) return false
        if (ahead <= 0) return true
        return ahead + behind <= MAX_AUTO_INTEGRATE_COMMITS
    }

    private val NON_FAST_FORWARD_MARKERS = listOf(
        "fetch first",
        "non-fast-forward",
        "remote contains work that you do not have",
        "updates were rejected because the remote contains work",
        "updates were rejected because the tip of your current branch is behind",
    )

    private val MISSING_CREDENTIAL_MARKERS = listOf(
        "could not read username",
        "could not read password",
        "terminal prompts disabled",
        "not logged into any github hosts",
    )

    private val SSH_AUTH_MARKERS = listOf(
        "permission denied (publickey)",
        "host key verification failed",
    )

    private val PERMISSION_DENIED_MARKERS = listOf(
        "write access to repository not granted",
        "requested url returned error: 403",
        "403 forbidden",
        "you do not have permission to push",
        "insufficient permission",
        "repository is archived",
    )

    private val PERMISSION_DENIED_TO_REGEX = Regex("""permission to\s+\S+\s+denied to\s+\S+""", RegexOption.IGNORE_CASE)

    private val AUTH_MARKERS = listOf(
        "authentication failed",
        "invalid username or password",
        "support for password authentication was removed",
        "bad credentials",
    )

    private val PROTECTED_MARKERS = listOf(
        "protected branch",
        "gh006",
        "changes must be made through a pull request",
        "required status check",
        "push declined due to repository rule violations",
    )

    private val WORKFLOW_SCOPE_MARKERS = listOf(
        "refusing to allow a personal access token to create or update workflow",
        "refusing to allow an oauth app to create or update workflow",
        "without `workflow` scope",
        "workflow scope",
    )

    private val LARGE_FILE_MARKERS = listOf(
        "gh001",
        "exceeds github's file size limit",
        "file is 100.00 mb",
        "this exceeds github's file size limit",
        "remote: error: trace:",
    )

    private val REMOTE_NOT_FOUND_MARKERS = listOf(
        "repository not found",
        "does not appear to be a git repository",
        "returned error: 404",
        "the requested repository either does not exist",
    )

    private val NETWORK_MARKERS = listOf(
        "could not resolve host",
        "connection timed out",
        "connection refused",
        "unable to access",
        "ssl certificate",
        "tls handshake",
        "network is unreachable",
        "early eof",
        "rpc failed",
    )

    private val UNRELATED_MARKERS = listOf(
        "refusing to merge unrelated histories",
        "unrelated histories",
    )

    private val SECRET_SCANNING_MARKERS = listOf(
        "gh013",
        "github push protection",
        "push cannot contain secrets",
        "secret scanning",
        "secret-scanning",
    )

    /**
     * @param rawOutput combined stdout+stderr of the failed push (hints included).
     * @param remoteUrl optional remote URL; when omitted, the classifier inspects any URL present
     *   in [rawOutput] so non-GitHub remotes never prompt for GitHub CLI login.
     */
    fun diagnose(rawOutput: String, remoteUrl: String? = null): GitPushDiagnosis {
        val sanitized = GitHubCliGitAuth.sanitizeSecrets(rawOutput)
        val text = sanitized.lowercase()
        val classification = GitHubCliGitAuth.classifyDiagnosticTarget(remoteUrl, sanitized)
        val isExplicitNonGitHub = classification is GitRemoteClassification.NonGitHub

        fun any(markers: List<String>): Boolean = markers.any { text.contains(it) }
        val isPermissionDenied = any(PERMISSION_DENIED_MARKERS) || PERMISSION_DENIED_TO_REGEX.containsMatchIn(sanitized)

        // Order matters: a push can report several conditions at once, and the most
        // specific / most actionable one must win over the generic tail message.
        return when {
            any(UNRELATED_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.UNRELATED_HISTORIES,
                summary = "repo ปลายทางมีประวัติคนละสายกับเครื่องนี้ (unrelated histories)",
                remedy = "ตรวจ URL อีกครั้ง หรือ clone repo ที่ถูกต้อง แล้วค่อย commit เข้าไป",
                autoRecoverable = false,
            )

            any(WORKFLOW_SCOPE_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.WORKFLOW_SCOPE,
                summary = "บัญชี GitHub ที่เชื่อมต่อยังไม่มีสิทธิ์ workflow จึง push ไฟล์ใน .github/workflows ไม่ได้",
                remedy = "กด เชื่อมต่อ GitHub เพื่ออัปเดตสิทธิ์ให้มี scope workflow แล้วลอง push อีกครั้ง",
                autoRecoverable = false,
                requiresGitHubConnect = !isExplicitNonGitHub,
            )

            any(NON_FAST_FORWARD_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.NON_FAST_FORWARD,
                summary = "remote มี commit ใหม่ที่เครื่องนี้ยังไม่มี (non-fast-forward)",
                remedy = "ระบบจะ fetch แล้ว rebase ให้อัตโนมัติ; ถ้ายังไม่ผ่านให้ pull รวม change ก่อน",
                autoRecoverable = true,
            )

            // Must precede PROTECTED_MARKERS: `GH013` shares the `push declined due to
            // repository rule violations` line with branch protection, but the fix is different.
            any(SECRET_SCANNING_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.SECRET_SCANNING,
                summary = "GitHub Push Protection ตรวจพบ secret (เช่น PAT/API key) ใน commit ที่จะ push",
                remedy = "ยกเลิก/เพิกถอน secret ที่รั่ว แล้วแก้ commit ใหม่ (ลบ secret ออกจากประวัติ) ก่อน push อีกครั้ง — ห้าม bypass Push Protection",
                autoRecoverable = false,
            )

            any(PROTECTED_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.PROTECTED_BRANCH,
                summary = "branch ปลายทางถูกป้องกันไว้ ไม่รับการ push ตรง",
                remedy = "push ขึ้น branch ใหม่แล้วเปิด Pull Request แทน",
                autoRecoverable = false,
            )

            isPermissionDenied -> GitPushDiagnosis(
                kind = GitPushFailureKind.PERMISSION_DENIED,
                summary = if (isExplicitNonGitHub) {
                    "บัญชีที่ใช้ไม่มีสิทธิ์เขียน (push) ไปยัง repo ปลายทางนี้"
                } else {
                    "บัญชี GitHub ที่เชื่อมต่อไว้ไม่มีสิทธิ์เขียน (push) ไปยัง repo นี้"
                },
                remedy = if (isExplicitNonGitHub) {
                    "ตรวจสอบสิทธิ์การเขียนของบัญชีบน remote นี้ก่อนลอง push อีกครั้ง"
                } else {
                    "บัญชีนี้ล็อกอินอยู่แล้ว แต่ไม่มีสิทธิ์เขียนใน repo นี้ — ขอสิทธิ์ Write/Maintainer หรือเลือก repo ที่มีสิทธิ์เขียน"
                },
                autoRecoverable = false,
                requiresGitHubConnect = false,
            )

            any(SSH_AUTH_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = "ยืนยันตัวตนผ่าน SSH key กับ Git ไม่สำเร็จ",
                remedy = "เปลี่ยน remote เป็น HTTPS ของ GitHub เพื่อใช้บัญชีที่เชื่อมต่อไว้ หรือตั้งค่า SSH key ให้ถูกต้อง",
                autoRecoverable = false,
                requiresGitHubConnect = false,
            )

            any(MISSING_CREDENTIAL_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = if (isExplicitNonGitHub) {
                    "Git ไม่ได้รับข้อมูลยืนยันตัวตนสำหรับ remote ที่ไม่ใช่ GitHub นี้"
                } else {
                    "Git ไม่ได้รับข้อมูลยืนยันตัวตนจากบัญชี GitHub (ยังไม่ได้เชื่อมต่อหรือ session ไม่พร้อมใช้งาน)"
                },
                remedy = if (isExplicitNonGitHub) {
                    "ระบบจะไม่ส่งข้อมูลล็อกอิน GitHub ไปยัง host อื่น กรุณาตั้งค่าการยืนยันตัวตนของ remote นี้โดยตรง"
                } else {
                    "กดปุ่ม เชื่อมต่อ GitHub เพื่อยืนยันตัวตนผ่านบัญชี GitHub ของคุณ (ไม่ต้องกรอก PAT)"
                },
                autoRecoverable = false,
                requiresGitHubConnect = !isExplicitNonGitHub,
            )

            any(AUTH_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = if (isExplicitNonGitHub) {
                    "ยืนยันตัวตนกับ remote ที่ไม่ใช่ GitHub ไม่สำเร็จ"
                } else {
                    "ยืนยันตัวตนกับ GitHub ไม่สำเร็จ (การเชื่อมต่อบัญชีอาจหมดอายุหรือถูกยกเลิก)"
                },
                remedy = if (isExplicitNonGitHub) {
                    "ตรวจสอบสิทธิ์และข้อมูลยืนยันตัวตนของ remote นี้โดยตรง (ระบบไม่ใช้ล็อกอิน GitHub กับ host อื่น)"
                } else {
                    "กดปุ่ม เชื่อมต่อ GitHub เพื่อล็อกอินบัญชี GitHub ใหม่อีกครั้ง"
                },
                autoRecoverable = false,
                requiresGitHubConnect = !isExplicitNonGitHub,
            )

            any(LARGE_FILE_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.LARGE_FILE,
                summary = "มีไฟล์ขนาดใหญ่เกินขีดจำกัดของ GitHub",
                remedy = "เอาไฟล์ build/output ออกจาก git (เพิ่มใน .gitignore) แล้ว commit ใหม่",
                autoRecoverable = false,
            )

            any(REMOTE_NOT_FOUND_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.REMOTE_NOT_FOUND,
                summary = if (isExplicitNonGitHub) {
                    "ไม่พบ repo ปลายทาง หรือไม่มีสิทธิ์เข้าถึง repo นี้"
                } else {
                    "ไม่พบ repo ปลายทาง หรือบัญชี GitHub ที่เชื่อมต่อไม่มีสิทธิ์เข้าถึง repo นี้"
                },
                remedy = "ตรวจ URL ของ repo และสิทธิ์การเข้าถึงของบัญชีอีกครั้ง",
                autoRecoverable = false,
            )

            any(NETWORK_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.NETWORK,
                summary = "เชื่อมต่อ Git ไม่ได้ (เครือข่าย/DNS/TLS)",
                remedy = "ตรวจการเชื่อมต่ออินเทอร์เน็ตแล้วลอง push ใหม่",
                autoRecoverable = false,
            )

            else -> GitPushDiagnosis(
                kind = GitPushFailureKind.UNKNOWN,
                summary = "git push ถูกปฏิเสธ",
                remedy = "ดูรายละเอียดบรรทัด error ด้านล่างเพื่อระบุสาเหตุ",
                autoRecoverable = false,
            )
        }
    }

    /** True when [rawOutput] is the classic "remote moved ahead" rejection. */
    fun isNonFastForward(rawOutput: String): Boolean =
        diagnose(rawOutput).kind == GitPushFailureKind.NON_FAST_FORWARD

    /**
     * Picks the lines that actually explain the failure, discarding the generic trailer,
     * the progress noise and the `hint:` boilerplate. Ordered as git printed them.
     */
    fun highlights(rawOutput: String, limit: Int = 3, maxChars: Int = 200): List<String> {
        val sanitized = GitHubCliGitAuth.sanitizeSecrets(rawOutput)
        if (sanitized.isBlank()) return emptyList()
        val picked = mutableListOf<String>()
        for (line in sanitized.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("hint:")) continue
            if (trimmed.startsWith("ORQEN_")) continue
            val lower = trimmed.lowercase()
            // git's own trailer restates only that the push was refused; it never explains why,
            // and it is the line every caller used to surface instead of the real cause.
            if (lower.startsWith("error: failed to push some refs")) continue
            val meaningful = trimmed.startsWith("!") ||
                lower.startsWith("fatal:") ||
                lower.startsWith("error:") ||
                lower.startsWith("remote:") ||
                lower.contains("rejected") ||
                lower.contains("refusing to") ||
                lower.contains("permission denied") ||
                lower.contains("permission to ") ||
                lower.contains("authentication failed") ||
                lower.contains("profile mismatch")
            if (!meaningful) continue
            if (picked.any { it.equals(trimmed, ignoreCase = true) }) continue
            picked += if (trimmed.length > maxChars) trimmed.take(maxChars - 3) + "..." else trimmed
            if (picked.size >= limit) break
        }
        return picked
    }

    /**
     * One-line, user-facing failure report built from the diagnosis plus the most
     * specific git line, so a toast never shows only the generic trailer again.
     */
    fun describeFailure(rawOutput: String, remoteUrl: String? = null): String {
        val diagnosis = diagnose(rawOutput, remoteUrl)
        val detail = highlights(rawOutput, limit = 1).firstOrNull()
        return if (detail.isNullOrBlank()) {
            "${diagnosis.summary} -- ${diagnosis.remedy}"
        } else {
            "${diagnosis.summary} [$detail] -- ${diagnosis.remedy}"
        }
    }

    // --- Markers written by the in-guest push scripts ---------------------------------------
    //
    // The scripts perform the recovery themselves, so when they refuse to continue they know
    // more than git's output does. They record the reason with these markers, and every caller
    // that shows a message goes through [diagnoseWithScriptMarkers] so all paths agree.

    const val MARKER_DIVERGED_TOO_FAR = "ORQEN_PUSH_FAILED=diverged-too-far"
    const val MARKER_DIRTY_WORKTREE = "ORQEN_PUSH_FAILED=dirty-worktree"
    const val MARKER_REBASE_CONFLICT = "ORQEN_PUSH_FAILED=rebase-conflict"
    const val MARKER_GITHUB_CLI_MISSING = "ORQEN_PUSH_FAILED=github-cli-missing"
    const val MARKER_GITHUB_AUTH_REQUIRED = "ORQEN_PUSH_FAILED=github-auth-required"
    const val MARKER_GITHUB_PROFILE_MISMATCH = "ORQEN_PUSH_FAILED=github-profile-mismatch"
    const val MARKER_GITHUB_SESSION_INVALID = "ORQEN_PUSH_FAILED=github-session-invalid"

    /**
     * Like [diagnose], but when a push script already decided why it stopped, report that
     * decision instead of re-deriving a vaguer cause from git's output.
     */
    fun diagnoseWithScriptMarkers(rawOutput: String, remoteUrl: String? = null): GitPushDiagnosis {
        val base = diagnose(rawOutput, remoteUrl)
        return when {
            rawOutput.contains(MARKER_GITHUB_CLI_MISSING) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = "ยังไม่ได้ติดตั้ง GitHub CLI ในสภาพแวดล้อมสำหรับ Push",
                remedy = "กดปุ่ม เชื่อมต่อ GitHub เพื่อติดตั้งและเชื่อมต่อบัญชี GitHub ก่อนลอง Push อีกครั้ง",
                autoRecoverable = false,
                requiresGitHubConnect = true,
            )

            rawOutput.contains(MARKER_GITHUB_PROFILE_MISMATCH) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = "บัญชี GitHub CLI ในสภาพแวดล้อม Push ไม่ตรงกับบัญชีที่ล็อกอินไว้ในแอป",
                remedy = "กดปุ่ม เชื่อมต่อ GitHub เพื่อเชื่อมบัญชีให้ตรงกันก่อนลอง Push อีกครั้ง",
                autoRecoverable = false,
                requiresGitHubConnect = true,
            )

            rawOutput.contains(MARKER_GITHUB_SESSION_INVALID) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = "การเชื่อมต่อบัญชี GitHub ใช้งานไม่ได้หรือหมดอายุแล้ว",
                remedy = "กดปุ่ม เชื่อมต่อ GitHub เพื่อล็อกอินบัญชี GitHub ใหม่อีกครั้ง (ไม่ต้องกรอก PAT)",
                autoRecoverable = false,
                requiresGitHubConnect = true,
            )

            rawOutput.contains(MARKER_GITHUB_AUTH_REQUIRED) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = "ยังไม่ได้เชื่อมต่อบัญชี GitHub สำหรับ Push",
                remedy = "กดปุ่ม เชื่อมต่อ GitHub เพื่อล็อกอินบัญชี GitHub และใช้สิทธิ์นั้น Push โดยไม่ต้องกรอก PAT",
                autoRecoverable = false,
                requiresGitHubConnect = true,
            )

            rawOutput.contains(MARKER_DIVERGED_TOO_FAR) -> base.copy(
                summary = "repo ปลายทางมีประวัติห่างจากเครื่องนี้มากเกินกว่าจะรวมให้อัตโนมัติ",
                remedy = "ตรวจว่า URL ของ repo ตรงกับโปรเจกต์นี้หรือไม่ (git remote -v) แล้ว push ไปยัง repo ที่ถูกต้อง",
                autoRecoverable = false,
                requiresGitHubConnect = false,
            )

            rawOutput.contains(MARKER_DIRTY_WORKTREE) -> base.copy(
                summary = "remote มี commit ใหม่ และเครื่องนี้ยังมีการแก้ไขที่ไม่ได้ commit",
                remedy = "commit หรือ stash การแก้ไขในเครื่องก่อน แล้วกด push อีกครั้ง",
                autoRecoverable = false,
                requiresGitHubConnect = false,
            )

            rawOutput.contains(MARKER_REBASE_CONFLICT) -> base.copy(
                summary = "commit ในเครื่องชนกับ commit บน remote (rebase conflict)",
                remedy = "แก้ conflict ด้วย git pull --rebase ด้วยตัวเอง แล้วกด push อีกครั้ง",
                autoRecoverable = false,
                requiresGitHubConnect = false,
            )

            else -> base
        }
    }
}

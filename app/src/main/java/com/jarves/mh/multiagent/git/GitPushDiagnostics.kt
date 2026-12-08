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

    /** Bad, expired or under-scoped credential (PAT / token / password prompt refusal). */
    AUTHENTICATION,

    /** Branch protection rules rejected the update. */
    PROTECTED_BRANCH,

    // Kotlin block comments nest, so this KDoc must not contain a "slash asterisk" pair:
    // writing the path with its wildcard would open an inner comment and swallow the file.
    /** PAT is missing the `workflow` scope needed to update files under `.github/workflows`. */
    WORKFLOW_SCOPE,

    /** Push rejected because of file size / repository size limits. */
    LARGE_FILE,

    /** Remote repository does not exist or is not visible to this credential. */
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

    private val AUTH_MARKERS = listOf(
        "authentication failed",
        "could not read username",
        "could not read password",
        "terminal prompts disabled",
        "invalid username or password",
        "support for password authentication was removed",
        "permission denied (publickey)",
        "403 forbidden",
        "bad credentials",
        "requested url returned error: 403",
        "host key verification failed",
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

    /**
     * @param rawOutput combined stdout+stderr of the failed push (hints included).
     */
    fun diagnose(rawOutput: String): GitPushDiagnosis {
        val text = rawOutput.lowercase()

        fun any(markers: List<String>): Boolean = markers.any { text.contains(it) }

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
                summary = "token ไม่มีสิทธิ์ workflow จึง push ไฟล์ใน .github/workflows ไม่ได้",
                remedy = "สร้าง PAT ใหม่ให้มี scope workflow (และ repo) แล้วใส่ key อีกครั้ง",
                autoRecoverable = false,
            )

            any(NON_FAST_FORWARD_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.NON_FAST_FORWARD,
                summary = "remote มี commit ใหม่ที่เครื่องนี้ยังไม่มี (non-fast-forward)",
                remedy = "ระบบจะ fetch แล้ว rebase ให้อัตโนมัติ; ถ้ายังไม่ผ่านให้ pull รวม change ก่อน",
                autoRecoverable = true,
            )

            any(PROTECTED_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.PROTECTED_BRANCH,
                summary = "branch ปลายทางถูกป้องกันไว้ ไม่รับการ push ตรง",
                remedy = "push ขึ้น branch ใหม่แล้วเปิด Pull Request แทน",
                autoRecoverable = false,
            )

            any(AUTH_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.AUTHENTICATION,
                summary = "ยืนยันตัวตนกับ Git ไม่สำเร็จ (token ผิด/หมดอายุ/ไม่มีสิทธิ์)",
                remedy = "ตรวจ Personal Access Token ว่ายังใช้ได้และมีสิทธิ์ repo นี้",
                autoRecoverable = false,
            )

            any(LARGE_FILE_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.LARGE_FILE,
                summary = "มีไฟล์ขนาดใหญ่เกินขีดจำกัดของ GitHub",
                remedy = "เอาไฟล์ build/output ออกจาก git (เพิ่มใน .gitignore) แล้ว commit ใหม่",
                autoRecoverable = false,
            )

            any(REMOTE_NOT_FOUND_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.REMOTE_NOT_FOUND,
                summary = "ไม่พบ repo ปลายทาง หรือ token ไม่มีสิทธิ์เห็น repo นี้",
                remedy = "ตรวจ URL ของ repo และสิทธิ์ของ token อีกครั้ง",
                autoRecoverable = false,
            )

            any(NETWORK_MARKERS) -> GitPushDiagnosis(
                kind = GitPushFailureKind.NETWORK,
                summary = "เชื่อมต่อ GitHub ไม่ได้ (เครือข่าย/DNS/TLS)",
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
        if (rawOutput.isBlank()) return emptyList()
        val picked = mutableListOf<String>()
        for (line in rawOutput.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("hint:")) continue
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
                lower.contains("authentication failed")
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
    fun describeFailure(rawOutput: String): String {
        val diagnosis = diagnose(rawOutput)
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

    /**
     * Like [diagnose], but when a push script already decided why it stopped, report that
     * decision instead of re-deriving a vaguer cause from git's output.
     */
    fun diagnoseWithScriptMarkers(rawOutput: String): GitPushDiagnosis {
        val base = diagnose(rawOutput)
        return when {
            rawOutput.contains(MARKER_DIVERGED_TOO_FAR) -> base.copy(
                summary = "repo ปลายทางมีประวัติห่างจากเครื่องนี้มากเกินกว่าจะรวมให้อัตโนมัติ",
                remedy = "ตรวจว่า URL ของ repo ตรงกับโปรเจกต์นี้หรือไม่ (git remote -v) แล้ว push ไปยัง repo ที่ถูกต้อง",
                autoRecoverable = false,
            )

            rawOutput.contains(MARKER_DIRTY_WORKTREE) -> base.copy(
                summary = "remote มี commit ใหม่ และเครื่องนี้ยังมีการแก้ไขที่ไม่ได้ commit",
                remedy = "commit หรือ stash การแก้ไขในเครื่องก่อน แล้วกด push อีกครั้ง",
                autoRecoverable = false,
            )

            rawOutput.contains(MARKER_REBASE_CONFLICT) -> base.copy(
                summary = "commit ในเครื่องชนกับ commit บน remote (rebase conflict)",
                remedy = "แก้ conflict ด้วย git pull --rebase ด้วยตัวเอง แล้วกด push อีกครั้ง",
                autoRecoverable = false,
            )

            else -> base
        }
    }
}

package com.jarves.mh.runtime

/**
 * "Build APK on GitHub" is exclusive. While it is enabled, no agent may compile, assemble,
 * bundle, lint, or test the Android project through the on-device Gradle toolchain — all Android
 * builds and verification happen on GitHub Actions (`.github/workflows/gradle-build.yml` or the
 * repository's Android workflow), where logs and errors are inspected and the resulting APK is
 * downloaded back.
 *
 * Even for older projects that previously ran local Gradle builds, enabling this switch takes
 * immediate precedence and blocks local Gradle execution on the device to protect phone CPU/RAM.
 */
object BuildModePolicy {
    @Volatile
    var fullOffload: Boolean = false

    @Volatile
    var projectOffloadOverride: (java.io.File) -> Boolean? = { null }

    fun fullOffloadFor(workspace: java.io.File): Boolean =
        projectOffloadOverride(workspace) ?: fullOffload

    fun githubOnlyFor(workspace: java.io.File): Boolean =
        projectOffloadOverride(workspace) ?: (fullOffload || githubOnly)

    fun offloadPrompt(): String = """
        Full GitHub Offload is active. Use workspace tools for inspection and editing.
        Build, install, and test commands are handled by the native GitHub Actions coordinator.
        Select project-specific commands from checked-in configuration. If no workflow covers
        the needed verification, propose or edit a workflow only within the user's task scope.
        GitHub Actions status and artifact links are resolved by the native backend.
    """.trimIndent()

    @Volatile
    var githubOnly: Boolean = false

    /**
     * True once an on-device Android build has failed on this phone and ORQEN automatically
     * switched to GitHub Actions permanently for all subsequent builds & tests.
     */
    @Volatile
    var deviceFallbackToGitHub: Boolean = false

    /** Diagnostic reason why this device was automatically moved to GitHub Actions. */
    @Volatile
    var deviceFallbackReason: String? = null

    fun markDeviceRequiresGitHubBuild(reason: String) {
        githubOnly = true
        deviceFallbackToGitHub = true
        deviceFallbackReason = reason.trim().take(240).ifBlank { "Local on-device build failed" }
    }

    fun clearDeviceFallback() {
        deviceFallbackToGitHub = false
        deviceFallbackReason = null
    }

    /**
     * Matches any invocation of `gradle` or `./gradlew` (including `bash gradlew`, `sh ./gradlew`,
     * `/usr/bin/gradle`, `timeout 15m gradle ...`, etc.) while never blocking `git`, `gh`, or file
     * inspection commands that merely mention `build.gradle.kts` as a filename.
     */
    private val LOCAL_GRADLE_INVOCATION = Regex(
        """(?i)(^|[\s;&|()'"`])((/[\w./-]+/)?(\./)?gradlew?)(?=\s|$|['"`])""",
    )

    fun blocksLocalAndroidBuild(command: String): Boolean {
        if (!githubOnly) return false
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return false
        // Split chained shell commands (&&, ||, ;, |, newline) so `cat app/build.gradle.kts` or
        // `git add gradle-build.yml` is never falsely blocked, while any actual `gradle` /
        // `./gradlew` command segment (including `timeout 15m gradle ...` or `bash ./gradlew ...`)
        // is strictly blocked.
        val segments = trimmed.split(Regex("""\s*(?:&&|\|\||;|\||\n)\s*"""))
        return segments.any { segment ->
            val cleaned = segment
                .replace(Regex("""^(?:timeout\s+\S+\s+|env\s+(?:\w+=\S+\s+)*|bash\s+-c\s+['"]?|sh\s+-c\s+['"]?|bash\s+|sh\s+)+""", RegexOption.IGNORE_CASE), "")
                .trim()
            LOCAL_GRADLE_INVOCATION.containsMatchIn(cleaned) &&
                !cleaned.startsWith("git ", ignoreCase = true) &&
                !cleaned.startsWith("gh ", ignoreCase = true) &&
                !cleaned.startsWith("cat ", ignoreCase = true) &&
                !cleaned.startsWith("ls ", ignoreCase = true) &&
                !cleaned.startsWith("grep ", ignoreCase = true) &&
                !cleaned.startsWith("rg ", ignoreCase = true) &&
                !cleaned.startsWith("echo ", ignoreCase = true) &&
                !cleaned.startsWith("head ", ignoreCase = true) &&
                !cleaned.startsWith("tail ", ignoreCase = true) &&
                !cleaned.startsWith("sed ", ignoreCase = true)
        }
    }

    fun githubOnlyPromptInstructions(): String = """
        STRICT BUILD POLICY — "Build APK on GitHub" IS ENABLED:
        - Check this setting FIRST before running any build or test command, including for existing/older projects that previously built locally.
        - NEVER run `gradle` or `./gradlew` on this device (not for assembleDebug, build, compile, lint, or unit tests). Local Gradle execution is strictly forbidden to protect device CPU/RAM.
        - ALL testing and APK building happen EXCLUSIVELY on GitHub Actions:
          1. Finish your code edits/fixes cleanly in the workspace.
          2. Ensure `.github/workflows/gradle-build.yml` (or the repository's existing Android Actions workflow) runs tests and builds the debug APK.
          3. Commit and push your changes to GitHub immediately so GitHub Actions runs ALL tests and builds remotely.
          4. Inspect the GitHub Actions run status, logs, and any build/test errors directly from GitHub Actions (`gh run list`, `gh run view --log-failed`, or GitHub REST API) and fix errors based on those remote CI logs.
          5. NEVER emit `REVIEW_REJECTED` merely because local Gradle is blocked on the device. Once code changes are verified and pushed for GitHub Actions CI, emit `REVIEW_APPROVED`.
    """.trimIndent()
}

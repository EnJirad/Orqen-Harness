package com.jarves.mh.runtime

/**
 * "Build APK on GitHub" is exclusive. While it is enabled, no agent may assemble or test the
 * Android project through the on-device toolchain — the build happens in GitHub Actions and the
 * APK is downloaded back. Without this guard an agent could simply run `./gradlew assembleDebug`
 * and bypass the Owner's choice entirely.
 */
object BuildModePolicy {
    @Volatile
    var githubOnly: Boolean = false

    private val LOCAL_ANDROID_BUILD = Regex(
        """(?i)(^|[\s;&|])(\./)?gradlew?\b.*\b(assemble\w*|bundle\w*|install\w*debug|test\w*|check|lint\w*)\b""",
    )

    fun blocksLocalAndroidBuild(command: String): Boolean = githubOnly && LOCAL_ANDROID_BUILD.containsMatchIn(command)
}

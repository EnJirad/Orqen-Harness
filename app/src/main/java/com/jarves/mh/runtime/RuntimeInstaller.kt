package com.jarves.mh.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.system.Os
import com.jarves.mh.BuildConfig
import com.jarves.mh.R
import com.jarves.mh.ui.AppStrings
import com.jarves.mh.ui.localizedLabel
import com.jarves.mh.ui.localizedTitle
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.coroutineContext
import com.jarves.mh.model.DevStack
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import org.json.JSONObject

data class InstalledRuntime(
    val proot: File,
    val rootfs: File,
)

data class RuntimeInstallProgress(
    val message: String,
    val fraction: Float,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val terminalLine: String? = null,
    val indeterminate: Boolean = false,
    val event: RuntimeInstallEvent = RuntimeInstallEvent.STAGE,
)

data class AgentUpdateInfo(
    val installedVersion: String,
    val latestVersion: String,
)

internal fun isSupportedDshVersion(version: String): Boolean =
    version == RuntimeInstaller.DSH_VERSION

enum class RuntimeInstallEvent { STAGE, COMMAND, OUTPUT, DOWNLOAD, COMMAND_COMPLETED, COMPLETED }

private data class RuntimeBundle(
    val label: String,
    val fileName: String,
    val sha256: String,
    val compressedBytes: Long,
)

class RuntimeInstaller(private val context: Context) {
    private val runtimeDir = File(context.filesDir, "runtime")
    private val rootfs = File(runtimeDir, "ubuntu")
    private val downloads = File(context.cacheDir, "runtime-downloads")
    private val coreReadyMarker = File(rootfs, ".pocket-runtime-ready")
    private val claudeMarker = File(rootfs, ".pocket-claude-version")
    // Read only for migration from Core bundles that embedded Claude Code.
    private val bundledClaudeMarker = File(rootfs, ".pocket-bundled-claude-version")
    private val rootfsMarker = File(rootfs, ".pocket-rootfs-version")
    private val languageToolsMarker = File(rootfs, ".pocket-language-tools-version")
    private val coreToolsMarker = File(rootfs, ".pocket-core-tools-version")
    private val systemUpgradeMarker = File(rootfs, ".pocket-system-upgrade-version")
    private val devStacksFile = File(rootfs, ".pocket-dev-stacks.json")
    private val dshMarker = File(rootfs, ".pocket-dsh-version")
    private val agyMarker = File(rootfs, ".pocket-agy-version")
    private val githubCliMarker = File(rootfs, ".pocket-github-cli-version")
    private val dshAndroidCompatibilityMarker = File(rootfs, ".pocket-dsh-android-compat-version")
    private val macosMetadataRepairMarker = File(rootfs, ".pocket-macos-metadata-repair")

    /** Resolves a user-visible installer label in the language picked inside the app. */
    private fun str(@androidx.annotation.StringRes id: Int, vararg args: Any): String =
        AppStrings.get(context, id, *args)

    fun isInstalled(): Boolean {
        val proot = File(context.applicationInfo.nativeLibraryDir, "libproot.so")
        val rootfsLayoutReady = ensureRootfsCompatibilityLinks()
        // Devices set up before staged toolchains keep working through the legacy marker;
        // fresh installs require the new core-tools marker instead.
        val legacyLanguageTools = languageToolsMarker.readTextOrNull() == LANGUAGE_TOOLS_VERSION
        val coreToolsReady = File(rootfs, "usr/bin/git").exists() && isSupportedCoreToolsVersion()
        val ready = rootfsLayoutReady &&
            proot.canExecute() &&
            File(rootfs, "usr/bin/bash").exists() &&
            rootfsMarker.readTextOrNull() == ROOTFS_VERSION &&
            File(rootfs, "usr/local/bin/node").exists() &&
            (legacyLanguageTools || coreToolsReady) &&
            coreReadyMarker.exists()
        if (ready) repairLegacyMacosMetadata()
        return ready
    }

    /**
     * One-shot cleanup for devices that already extracted a tarball built on
     * macOS without the `--no-mac-metadata` flag. Such bundles contain
     * `._filename` AppleDouble metadata files that crash Python 3.8 when it
     * reads every `.pth` file in site-packages. After the first successful
     * cleanup we write a marker so we never walk the entire rootfs again.
     */
    private fun repairLegacyMacosMetadata() {
        if (macosMetadataRepairMarker.isFile) return
        if (!rootfs.isDirectory) return
        stripMacosMetadataArtifacts(rootfs)
        macosMetadataRepairMarker.parentFile?.mkdirs()
        macosMetadataRepairMarker.writeText("1")
    }

    /** Returns the already verified runtime without performing network or update checks. */
    fun installedRuntime(): InstalledRuntime {
        check(isInstalled()) { str(R.string.rt_install_incomplete) }
        return InstalledRuntime(
            proot = File(context.applicationInfo.nativeLibraryDir, "libproot.so"),
            rootfs = rootfs,
        )
    }

    /** Removes only scaffolding written automatically by earlier PocketDev alpha builds. */
    fun cleanupLegacyWorkspaceScaffolding() {
        val workspaces = File(context.filesDir, "workspaces")
        workspaces.listFiles { file -> file.isDirectory }.orEmpty().forEach { workspace ->
            File(workspace, "README.md").deleteIfExact(LEGACY_README)
            File(workspace, "index.html").deleteIfExact(LEGACY_INDEX)

            listOf(
                File(workspace, ".claude/settings.json"),
                File(workspace, ".claude.json"),
            ).forEach { settings ->
                if (settings.isFile && settings.readTextOrNull()?.contains("/opt/pocket/permission-hook.sh") == true) {
                    settings.delete()
                }
            }
            File(workspace, ".claude").takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        }
    }

    private fun File.deleteIfExact(expected: String) {
        if (isFile && runCatching { readText() }.getOrNull() == expected) delete()
    }


    /**
     * A download interrupted by a network drop leaves a `.part` file. Resuming from a fragment that
     * was written across a torn transfer, or reusing a leftover from an older build, produces
     * `actual 0x… != expected 0x00001f8b` (gzip magic) on every retry, because the file on disk is not
     * a valid archive. Every attempt therefore verifies the header, deletes a damaged result and
     * restarts the transfer from zero; this discards whatever makes extraction fail so a retry after a
     * dropped connection always makes progress instead of looping on a corrupt fragment.
     */
    private fun cleanupCorruptPartialDownloads() {
        runCatching {
            downloads.listFiles()?.forEach { file ->
                // Zero-length leftovers can never be resumed and only confuse the magic check.
                if (file.isFile && file.length() == 0L) file.delete()
                // Finished archives whose header is garbage (truncated after a drop) or .part
                // fragments of them are unusable; removing them lets the next attempt start clean.
                if (file.isFile && !archiveLooksValid(file)) file.delete()
            }
        }
        listOf(downloads, File(rootfs, "root/android-sdk/.tmp")).forEach { directory ->
            runCatching {
                directory.listFiles()?.forEach { file ->
                    if (file.isFile && file.length() > 0L && !archiveLooksValid(file)) file.delete()
                }
            }
        }
    }

    suspend fun ensureInstalled(
        selectedStacks: Set<DevStack> = emptySet(),
        agent: com.jarves.mh.model.AgentKind = com.jarves.mh.model.AgentKind.CLAUDE_CODE,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ): InstalledRuntime {
        cleanupCorruptPartialDownloads()
        require(
            supportsArm64Runtime(
                android.os.Build.SUPPORTED_ABIS,
                System.getProperty("os.arch"),
            ),
        ) { str(R.string.rt_install_unsupported_arch) }
        val proot = File(context.applicationInfo.nativeLibraryDir, "libproot.so")
        require(proot.canExecute()) { "The embedded PRoot launcher is unavailable" }

        val staging = File(runtimeDir, "ubuntu.installing")
        val repairBackup = File(runtimeDir, "ubuntu.repair-backup")
        RootfsRepair.reconcileInterruptedSwap(
            rootfs = rootfs,
            staging = staging,
            backup = repairBackup,
            validate = ::isValidCoreRootfs,
        )
        val layoutBroken = rootfs.isDirectory && !ensureRootfsCompatibilityLinks()
        if (layoutBroken ||
            !File(rootfs, "usr/bin/bash").exists() ||
            rootfsMarker.readTextOrNull() != ROOTFS_VERSION
        ) {
            onProgress(RuntimeInstallProgress(str(R.string.rt_install_preparing_runtime), 0.03f))
            val archive = obtainRuntimeBundle(
                CORE_BUNDLE,
                preferEmbedded = BuildConfig.OFFLINE_RUNTIME_BUNDLES,
                from = 0.03f,
                to = 0.25f,
                onProgress,
            )
            onProgress(RuntimeInstallProgress(str(R.string.rt_install_unpacking_core), 0.28f))
            staging.deleteRecursively()
            staging.mkdirs()
            extractZstdTar(archive, staging)
            stripMacosMetadataArtifacts(staging)
            RootfsRepair.activate(
                rootfs = rootfs,
                staging = staging,
                backup = repairBackup,
                validate = ::isValidCoreRootfs,
            )
            writeResolver()
            if (archive.parentFile == downloads) archive.delete()
        }

        check(ensureRootfsCompatibilityLinks()) { "Core runtime has an invalid Linux filesystem layout" }

        migrateLegacyClaudeMarker()
        ensureSettingsAndHooks()

        // Node.js and Git are always available in the Core runtime. Python,
        // C/C++, PHP, and Android remain opt-in stacks during onboarding.
        val coreNeeded = !File(rootfs, "usr/bin/git").exists() || !isSupportedCoreToolsVersion()
        if (coreNeeded) {
            installNodeIfNeeded(proot, 0.58f, 0.66f, onProgress)
        }
        if (systemUpgradeMarker.readTextOrNull() != SYSTEM_UPGRADE_VERSION) {
            runSystemMaintenance(proot, onProgress)
            systemUpgradeMarker.writeText(SYSTEM_UPGRADE_VERSION)
        }
        if (coreNeeded) {
            aptInstall(
                proot,
                listOf("git", "ca-certificates"),
                str(R.string.rt_install_git_base_tools),
                0.70f,
                onProgress,
            )
            writeResolver()
            verifyGuest(proot, "git --version", str(R.string.rt_install_verify_failed, "Git"))
            coreToolsMarker.writeText(CORE_TOOLS_VERSION)
        }

        val missingStacks = if (com.jarves.mh.data.AppPreferences(context).fullGitHubOffload) emptyList() else selectedStacks.filterNot(::isStackInstalled)
        missingStacks.forEachIndexed { index, stack ->
            val slice = 0.26f / maxOf(1, missingStacks.size)
            val from = 0.72f + index * slice
            applyStack(proot, stack, from, from + slice, onProgress)
        }

        when (agent) {
            com.jarves.mh.model.AgentKind.CLAUDE_CODE -> ensureClaudeInstalled(proot, 0.985f, onProgress)
            com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS -> ensureDshInstalled(proot, 0.985f, onProgress)
            com.jarves.mh.model.AgentKind.ANTIGRAVITY -> ensureAgyInstalled(proot, 0.985f, onProgress)
        }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_setup_complete), 1f))
        return InstalledRuntime(proot, rootfs)
    }

    /**
     * Installs one coding agent on demand. Safe to call again: an already-installed
     * agent returns immediately without network access. Every coding agent is a
     * separate overlay and is fetched or loaded only when selected.
     */
    suspend fun ensureAgentInstalled(
        agent: com.jarves.mh.model.AgentKind,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val runtime = installedRuntime()
        when (agent) {
            com.jarves.mh.model.AgentKind.CLAUDE_CODE -> ensureClaudeInstalled(runtime.proot, 0.05f, onProgress)
            com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS -> ensureDshInstalled(runtime.proot, 0.05f, onProgress)
            com.jarves.mh.model.AgentKind.ANTIGRAVITY -> ensureAgyInstalled(runtime.proot, 0.05f, onProgress)
        }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_ready, agent.localizedTitle(context)), 1f))
    }

    fun isAgentInstalled(agent: com.jarves.mh.model.AgentKind): Boolean {
        return when (agent) {
            com.jarves.mh.model.AgentKind.CLAUDE_CODE -> {
                migrateLegacyClaudeMarker()
                isInstalled() && File(rootfs, CLAUDE_GUEST_PATH.removePrefix("/")).canExecute() &&
                    !claudeMarker.readTextOrNull().isNullOrBlank()
            }
            com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS -> isInstalled() &&
                // /usr/local/bin/dsh is an absolute guest symlink. File.exists() follows it
                // against Android's host root and therefore reports false outside PRoot.
                File(rootfs, "usr/local/lib/dsh/node_modules/.bin/dsh").isFile &&
                isSupportedDshVersion(dshMarker.readTextOrNull().orEmpty())
            com.jarves.mh.model.AgentKind.ANTIGRAVITY -> isInstalled() &&
                File(rootfs, AGY_GUEST_PATH.removePrefix("/")).canExecute() &&
                !agyMarker.readTextOrNull().isNullOrBlank()
        }
    }

    val dshVersion: String get() = dshMarker.readTextOrNull().orEmpty()

    val claudeVersion: String get() {
        migrateLegacyClaudeMarker()
        return claudeMarker.readTextOrNull().orEmpty()
    }

    val agyVersion: String get() = agyMarker.readTextOrNull().orEmpty()

    val githubCliVersion: String get() = githubCliMarker.readTextOrNull().orEmpty()

    fun isGitHubCliInstalled(): Boolean = isInstalled() &&
        File(rootfs, GITHUB_CLI_GUEST_PATH.removePrefix("/")).canExecute() &&
        githubCliMarker.readTextOrNull() == GITHUB_CLI_VERSION

    /** Installs GitHub's official ARM64 CLI on demand; it is not bundled in the APK. */
    suspend fun ensureGitHubCliInstalled(onProgress: suspend (RuntimeInstallProgress) -> Unit) {
        if (isGitHubCliInstalled()) return
        check(!BuildConfig.OFFLINE_RUNTIME_BUNDLES) {
            str(R.string.rt_install_github_needs_online)
        }
        writeResolver()
        downloads.mkdirs()
        val downloaded = File(downloads, "gh-$GITHUB_CLI_VERSION-linux-arm64.tar.gz")
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_downloading_github_cli), 0.05f))
        val githubDownloadLabel = str(R.string.rt_install_downloading_version, "GitHub CLI", GITHUB_CLI_VERSION)
        downloadVerified(GITHUB_CLI_RELEASE_URL, downloaded, GITHUB_CLI_RELEASE_SHA256) { bytes, total ->
            val ratio = if (total > 0L) bytes.toFloat() / total else 0f
            onProgress(
                RuntimeInstallProgress(
                    message = githubDownloadLabel,
                    fraction = 0.05f + ratio * 0.75f,
                    downloadedBytes = bytes,
                    totalBytes = total.takeIf { it > 0L },
                    event = RuntimeInstallEvent.DOWNLOAD,
                ),
            )
        }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_installing_version, "GitHub CLI", GITHUB_CLI_VERSION), 0.85f, indeterminate = true))
        val destination = File(rootfs, GITHUB_CLI_GUEST_PATH.removePrefix("/"))
        destination.parentFile?.mkdirs()
        var found = false
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(downloaded.inputStream()))).use { archive ->
            var entry = archive.nextEntry
            while (entry != null) {
                if (entry.isFile && entry.name.removePrefix("./").endsWith("/bin/gh")) {
                    val staged = File(destination.parentFile, ".gh-$GITHUB_CLI_VERSION.installing")
                    FileOutputStream(staged).use { archive.copyTo(it) }
                    Os.chmod(staged.absolutePath, 0b111101101)
                    Os.rename(staged.absolutePath, destination.absolutePath)
                    found = true
                    break
                }
                entry = archive.nextEntry
            }
        }
        check(found) { "Official GitHub CLI archive did not contain the expected binary" }
        downloaded.delete()
        verifyGuest(proot = installedRuntime().proot, command = "$GITHUB_CLI_GUEST_PATH --version", failureMessage = str(R.string.rt_install_verify_failed, "GitHub CLI"))
        githubCliMarker.writeText(GITHUB_CLI_VERSION)
        check(isGitHubCliInstalled()) { "GitHub CLI installation is incomplete" }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_ready, "GitHub CLI"), 1f))
    }

    /**
     * Versions recorded after each real agent binary has been installed and verified.
     * This intentionally reports what is present in PRoot, even when a newer app build
     * would subsequently offer an agent update.
     */
    fun installedAgentVersions(): Map<com.jarves.mh.model.AgentKind, String> = buildMap {
        migrateLegacyClaudeMarker()
        claudeMarker.readTextOrNull()
            ?.trim()
            ?.takeIf { isAgentInstalled(com.jarves.mh.model.AgentKind.CLAUDE_CODE) && it.matches(CLAUDE_VERSION_PATTERN) }
            ?.let { put(com.jarves.mh.model.AgentKind.CLAUDE_CODE, it) }

        dshMarker.readTextOrNull()
            ?.trim()
            ?.takeIf { isAgentInstalled(com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS) }
            ?.let { put(com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS, it) }

        agyMarker.readTextOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && File(rootfs, AGY_GUEST_PATH.removePrefix("/")).canExecute() }
            ?.let { put(com.jarves.mh.model.AgentKind.ANTIGRAVITY, it) }
    }

    /** Checks each installed agent against its own authoritative release source. */
    suspend fun checkAgentUpdates(): Map<com.jarves.mh.model.AgentKind, AgentUpdateInfo> {
        val installed = installedAgentVersions()
        return buildMap {
            installed[com.jarves.mh.model.AgentKind.CLAUDE_CODE]?.let { current ->
                runCatching {
                    JSONObject(fetchText("https://registry.npmjs.org/@anthropic-ai/claude-code/latest")).getString("version")
                }.getOrNull()?.takeIf { isVersionNewer(it, current) }?.let { latest ->
                    put(com.jarves.mh.model.AgentKind.CLAUDE_CODE, AgentUpdateInfo(current, latest))
                }
            }
            installed[com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS]?.let { current ->
                // DSH needs Android-specific filesystem patches. Only advertise the
                // release validated and bundled with this PocketDev build; npm's
                // latest tag may point at a source layout we cannot safely patch.
                DSH_VERSION.takeIf { isVersionNewer(it, current) }?.let { compatible ->
                    put(com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS, AgentUpdateInfo(current, compatible))
                }
            }
            installed[com.jarves.mh.model.AgentKind.ANTIGRAVITY]?.let { current ->
                runCatching { fetchAgyManifest().getString("version") }.getOrNull()
                    ?.takeIf { isVersionNewer(it, current) }?.let { latest ->
                        put(com.jarves.mh.model.AgentKind.ANTIGRAVITY, AgentUpdateInfo(current, latest))
                    }
            }
        }
    }

    suspend fun updateAgent(
        agent: com.jarves.mh.model.AgentKind,
        expectedVersion: String,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val runtime = installedRuntime()
        when (agent) {
            com.jarves.mh.model.AgentKind.CLAUDE_CODE -> updateClaude(runtime, expectedVersion, onProgress)
            com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS -> updateDsh(runtime, expectedVersion, onProgress)
            com.jarves.mh.model.AgentKind.ANTIGRAVITY -> updateAgy(runtime, expectedVersion, onProgress)
        }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_version_ready, agent.localizedTitle(context), expectedVersion), 1f, event = RuntimeInstallEvent.COMPLETED))
    }

    private suspend fun updateClaude(
        runtime: InstalledRuntime,
        expectedVersion: String,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val latest = JSONObject(fetchText("https://registry.npmjs.org/@anthropic-ai/claude-code/latest")).getString("version")
        check(latest == expectedVersion) { str(R.string.rt_install_newer_release, "Claude Code") }
        val base = "https://downloads.claude.ai/claude-code-releases/$latest"
        val manifest = JSONObject(fetchText("$base/manifest.json"))
        val checksum = manifest.getJSONObject("platforms").getJSONObject("linux-arm64").getString("checksum")
        val downloaded = File(downloads, "claude-$latest")
        val claudeDownloadLabel = str(R.string.rt_install_downloading_version, "Claude Code", latest)
        downloadVerified("$base/linux-arm64/claude", downloaded, checksum) { bytes, total ->
            val ratio = if (total > 0L) bytes.toFloat() / total else 0f
            onProgress(RuntimeInstallProgress(claudeDownloadLabel, ratio * 0.9f, bytes, total.takeIf { it > 0L }, event = RuntimeInstallEvent.DOWNLOAD))
        }
        val claude = File(rootfs, CLAUDE_GUEST_PATH.removePrefix("/"))
        claude.parentFile?.mkdirs()
        val staged = File(claude.parentFile, ".claude-$latest.installing")
        downloaded.copyTo(staged, overwrite = true)
        Os.chmod(staged.absolutePath, 0b111101101)
        Os.rename(staged.absolutePath, claude.absolutePath)
        downloaded.delete()
        verifyGuest(runtime.proot, "$CLAUDE_GUEST_PATH --version", str(R.string.rt_install_update_verify_failed, "Claude Code"))
        claudeMarker.writeText(latest)
    }

    private suspend fun updateAgy(
        runtime: InstalledRuntime,
        expectedVersion: String,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val manifest = fetchAgyManifest()
        val latest = manifest.getString("version")
        check(latest == expectedVersion) { str(R.string.rt_install_newer_release, "Antigravity") }
        val downloaded = File(downloads, "antigravity-$latest-linux-arm64.tar.gz")
        val agyDownloadLabel = str(R.string.rt_install_downloading_version, "Antigravity CLI", latest)
        downloadVerified(manifest.getString("url"), downloaded, manifest.getString("sha512"), algorithm = "SHA-512") { bytes, total ->
            val ratio = if (total > 0L) bytes.toFloat() / total else 0f
            onProgress(RuntimeInstallProgress(agyDownloadLabel, ratio * 0.9f, bytes, total.takeIf { it > 0L }, event = RuntimeInstallEvent.DOWNLOAD))
        }
        val destination = File(rootfs, AGY_GUEST_PATH.removePrefix("/"))
        var found = false
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(downloaded.inputStream()))).use { archive ->
            var entry = archive.nextEntry
            while (entry != null) {
                if (entry.isFile && entry.name.removePrefix("./") == "antigravity") {
                    val staged = File(destination.parentFile, ".agy-$latest.installing")
                    FileOutputStream(staged).use { archive.copyTo(it) }
                    Os.chmod(staged.absolutePath, 0b111101101)
                    Os.rename(staged.absolutePath, destination.absolutePath)
                    found = true
                    break
                }
                entry = archive.nextEntry
            }
        }
        downloaded.delete()
        check(found) { "Antigravity update archive is incomplete" }
        verifyGuest(runtime.proot, "$AGY_GUEST_PATH --version", str(R.string.rt_install_update_verify_failed, "Antigravity CLI"))
        agyMarker.writeText(latest)
    }

    private suspend fun updateDsh(
        runtime: InstalledRuntime,
        expectedVersion: String,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        check(isSupportedDshVersion(expectedVersion)) {
            "DeepSeek Harness $expectedVersion is not compatible with this PocketDev build"
        }
        val quotedVersion = expectedVersion.replace(Regex("[^0-9A-Za-z.+-]"), "")
        check(quotedVersion == expectedVersion) { "Invalid DeepSeek Harness version" }
        runGuestCommand(
            proot = runtime.proot,
            command = "set -e; next=/usr/local/lib/dsh.updating; " +
                "rm -rf \"${'$'}next\"; mkdir -p \"${'$'}next\"; " +
                "cd \"${'$'}next\"; npm init -y >/dev/null; " +
                "npm install --omit=dev --no-audit --no-fund @deepseek-ai/dsh@$quotedVersion",
            displayCommand = "npm install @deepseek-ai/dsh@$quotedVersion",
            fraction = 0.55f,
            timeoutMs = 20 * 60 * 1_000L,
            onProgress = onProgress,
            failureMessage = str(R.string.rt_install_dsh_update_failed),
        )
        val staged = File(rootfs, "usr/local/lib/dsh.updating")
        applyDshAndroidCompatibility(staged, expectedVersion)
        runGuestCommand(
            proot = runtime.proot,
            command = "set -e; old=/usr/local/lib/dsh.previous; rm -rf \"${'$'}old\"; " +
                "mv /usr/local/lib/dsh \"${'$'}old\"; " +
                "if mv /usr/local/lib/dsh.updating /usr/local/lib/dsh; then :; " +
                "else mv \"${'$'}old\" /usr/local/lib/dsh; exit 1; fi",
            displayCommand = "Activate DeepSeek Harness $quotedVersion",
            fraction = 0.9f,
            timeoutMs = 60_000L,
            onProgress = onProgress,
            failureMessage = str(R.string.rt_install_dsh_update_failed),
        )
        val verified = runCatching {
            verifyGuest(runtime.proot, "/usr/local/bin/dsh --profile headless --help", str(R.string.rt_install_update_verify_failed, "DeepSeek Harness"))
        }
        if (verified.isFailure) {
            runCatching {
                runGuestCommand(
                    proot = runtime.proot,
                    command = "set -e; rm -rf /usr/local/lib/dsh; mv /usr/local/lib/dsh.previous /usr/local/lib/dsh",
                    displayCommand = "Restore previous DeepSeek Harness",
                    fraction = 0.95f,
                    timeoutMs = 60_000L,
                    onProgress = onProgress,
                    failureMessage = str(R.string.rt_install_dsh_update_failed),
                )
            }
            verified.getOrThrow()
        }
        File(rootfs, "usr/local/lib/dsh.previous").deleteRecursively()
        dshMarker.writeText(expectedVersion)
        dshAndroidCompatibilityMarker.writeText(DSH_ANDROID_COMPATIBILITY_VERSION)
    }

    private fun fetchAgyManifest(): JSONObject = JSONObject(
        fetchText("https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/linux_arm64.json"),
    )

    private fun isVersionNewer(candidate: String, current: String): Boolean {
        fun parts(value: String) = Regex("\\d+").findAll(value).map { it.value.toIntOrNull() ?: 0 }.toList()
        val left = parts(candidate)
        val right = parts(current)
        repeat(maxOf(left.size, right.size)) { index ->
            val comparison = (left.getOrElse(index) { 0 }).compareTo(right.getOrElse(index) { 0 })
            if (comparison != 0) return comparison > 0
        }
        return candidate != current && !candidate.contains("alpha", true) && !candidate.contains("rc", true)
    }

    /**
     * Older Core bundles stored Claude Code and its version in Core-owned markers.
     * Preserve that verified installation when upgrading the app, while all fresh
     * installs use the independent Claude overlay and marker.
     */
    private fun migrateLegacyClaudeMarker() {
        if (claudeMarker.isFile) return
        val claude = File(rootfs, CLAUDE_GUEST_PATH.removePrefix("/"))
        if (!claude.isFile) return
        val legacyVersion = sequenceOf(
            coreReadyMarker.readTextOrNull(),
            bundledClaudeMarker.readTextOrNull(),
        ).mapNotNull { it?.trim() }.firstOrNull { it.matches(CLAUDE_VERSION_PATTERN) } ?: return
        claudeMarker.writeText(legacyVersion)
    }

    private fun isSupportedCoreToolsVersion(): Boolean = coreToolsMarker.readTextOrNull() in setOf(
        CORE_TOOLS_VERSION,
        LEGACY_CORE_TOOLS_VERSION,
    )

    private suspend fun ensureClaudeInstalled(
        proot: File,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        migrateLegacyClaudeMarker()
        if (isAgentInstalled(com.jarves.mh.model.AgentKind.CLAUDE_CODE)) return
        installRuntimeOverlay(
            bundle = CLAUDE_BUNDLE,
            message = str(R.string.rt_install_installing_version, "Claude Code", CLAUDE_BUNDLED_VERSION),
            from = fraction,
            to = 0.995f,
            onProgress = onProgress,
        )
        verifyGuest(proot, "$CLAUDE_GUEST_PATH --version", str(R.string.rt_install_verify_failed, "Claude Code"))
        require(claudeMarker.readTextOrNull() == CLAUDE_BUNDLED_VERSION) {
            "The Claude Code runtime bundle is incomplete"
        }
    }

    private suspend fun ensureAgyInstalled(
        proot: File,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        if (isAgentInstalled(com.jarves.mh.model.AgentKind.ANTIGRAVITY)) return
        val overlayResult = runCatching {
            installRuntimeOverlay(
                bundle = AGY_BUNDLE,
                message = str(R.string.rt_install_installing_version, "Antigravity CLI", AGY_VERSION),
                from = fraction,
                to = 0.995f,
                onProgress = onProgress,
            )
        }
        if (overlayResult.isFailure) {
            // Fallback: download the official Antigravity CLI tarball directly from GCS
            // if the GitHub release bundle is unreachable or unavailable.
            val downloaded = File(downloads, "antigravity-$AGY_VERSION-linux-arm64.tar.gz")
            val agyDownloadLabel = str(R.string.rt_install_downloading_version, "Antigravity CLI", AGY_VERSION)
            downloadVerified(AGY_RELEASE_URL, downloaded, AGY_RELEASE_SHA512, algorithm = "SHA-512") { bytes, total ->
                val ratio = if (total > 0L) bytes.toFloat() / total else 0f
                onProgress(
                    RuntimeInstallProgress(
                        message = agyDownloadLabel,
                        fraction = fraction + ratio * (0.90f - fraction),
                        downloadedBytes = bytes,
                        totalBytes = total.takeIf { it > 0L },
                        event = RuntimeInstallEvent.DOWNLOAD,
                    ),
                )
            }
            onProgress(
                RuntimeInstallProgress(
                    message = str(R.string.rt_install_installing_version, "Antigravity CLI", AGY_VERSION),
                    fraction = 0.92f,
                    indeterminate = true,
                ),
            )
            val destination = File(rootfs, AGY_GUEST_PATH.removePrefix("/"))
            destination.parentFile?.mkdirs()
            var found = false
            TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(downloaded.inputStream()))).use { archive ->
                var entry = archive.nextEntry
                while (entry != null) {
                    if (entry.isFile && entry.name.removePrefix("./") == "antigravity") {
                        val staged = File(destination.parentFile, ".agy-$AGY_VERSION.installing")
                        FileOutputStream(staged).use { archive.copyTo(it) }
                        Os.chmod(staged.absolutePath, 0b111101101)
                        Os.rename(staged.absolutePath, destination.absolutePath)
                        found = true
                        break
                    }
                    entry = archive.nextEntry
                }
            }
            downloaded.delete()
            check(found) { "Antigravity CLI archive is incomplete" }
        }
        verifyGuest(proot, "$AGY_GUEST_PATH --version", str(R.string.rt_install_verify_failed, "Antigravity CLI"))
        agyMarker.writeText(AGY_VERSION)
        require(isAgentInstalled(com.jarves.mh.model.AgentKind.ANTIGRAVITY)) {
            "Antigravity CLI installation is incomplete"
        }
    }

    private suspend fun ensureDshInstalled(
        proot: File,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        if (isAgentInstalled(com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS)) {
            ensureDshAndroidCompatibility()
            return
        }
        // Remove partial or unsupported npm updates before restoring the bundled,
        // Android-validated release. The user can recover simply by launching DSH
        // again; project files and conversations live outside this overlay.
        File(rootfs, "usr/local/lib/dsh").deleteRecursively()
        File(rootfs, "usr/local/lib/dsh.updating").deleteRecursively()
        File(rootfs, "usr/local/lib/dsh.previous").deleteRecursively()
        dshMarker.delete()
        dshAndroidCompatibilityMarker.delete()
        installRuntimeOverlay(
            bundle = DSH_BUNDLE,
            message = str(R.string.rt_install_installing_version, "DeepSeek Harness", DSH_VERSION),
            from = fraction,
            to = 0.995f,
            onProgress = onProgress,
        )
        ensureDshAndroidCompatibility()
        verifyGuest(proot, "/usr/local/bin/dsh --profile headless --help", str(R.string.rt_install_verify_failed, "DeepSeek Harness"))
        require(isAgentInstalled(com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS)) {
            "The DeepSeek Harness runtime bundle is incomplete"
        }
    }

    /**
     * DSH uses POSIX hard links for no-clobber publication of new session and
     * workspace files. Android blocks that syscall inside PRoot. PRoot's
     * `--link2symlink` workaround is unsuitable here because DSH immediately
     * deletes its staging file, leaving the published symlink dangling.
     *
     * The bundled, pinned DSH build can use COPYFILE_EXCL for the same
     * no-clobber guarantee. Existing-file edits continue to use atomic rename.
     */
    fun ensureDshAndroidCompatibility() {
        if (!isAgentInstalled(com.jarves.mh.model.AgentKind.DEEPSEEK_HARNESS)) return
        applyDshAndroidCompatibility(File(rootfs, "usr/local/lib/dsh"), dshMarker.readTextOrNull().orEmpty())
        dshAndroidCompatibilityMarker.writeText(DSH_ANDROID_COMPATIBILITY_VERSION)
    }

    private fun applyDshAndroidCompatibility(dshRoot: File, version: String) {
        check(isSupportedDshVersion(version)) {
            "DeepSeek Harness $version is not compatible with this PocketDev build"
        }
        val persistence = File(
            dshRoot,
            "node_modules/@deepseek-ai/dsh-session-persistence-jsonl/lib/index.js",
        )
        val localFs = File(
            dshRoot,
            "node_modules/@deepseek-ai/dsh-fs-local/lib/index.js",
        )
        patchDshHardLinkPublication(
            file = persistence,
            importBefore = "import { link, mkdir, mkdtemp, open, readFile, readdir, realpath, rm, stat, truncate } from \"node:fs/promises\";",
            importAfter = "import { copyFile, link, mkdir, mkdtemp, open, readFile, readdir, realpath, rm, stat, truncate } from \"node:fs/promises\";",
            callBefore = "await link(tmp, finalPath);",
            callAfter = "await copyFile(tmp, finalPath, 1);",
        )
        patchDshHardLinkPublication(
            file = localFs,
            importBefore = "import { chmod, link, lstat, mkdir, open, readFile, readdir, realpath, rename, rm, stat } from \"node:fs/promises\";",
            importAfter = "import { chmod, copyFile, link, lstat, mkdir, open, readFile, readdir, realpath, rename, rm, stat } from \"node:fs/promises\";",
            callBefore = "await linkFile(tempPath, absolutePath);",
            callAfter = "await copyFile(tempPath, absolutePath, 1);",
        )
    }

    private fun patchDshHardLinkPublication(
        file: File,
        importBefore: String,
        importAfter: String,
        callBefore: String,
        callAfter: String,
    ) {
        check(file.isFile) { "DeepSeek Harness compatibility file is missing: ${file.name}" }
        var source = file.readText()
        if (callAfter in source && importAfter in source) return
        check(callBefore in source && importBefore in source) {
            "Installed DeepSeek Harness source is not compatible with this PocketDev build"
        }
        source = source.replace(importBefore, importAfter).replace(callBefore, callAfter)
        file.writeText(source)
    }

    /**
     * Installs one optional development stack inside Ubuntu. Safe to call again:
     * already-installed stacks return immediately without network access.
     */
    suspend fun ensureStackInstalled(
        stack: DevStack,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        check(!com.jarves.mh.data.AppPreferences(context).fullGitHubOffload) { "Full GitHub Offload disables local build toolchain installation." }
        val runtime = installedRuntime()
        // Android's installer also repairs executable bits, Gradle configuration,
        // and compatibility links. Let it run when the bundle is already present;
        // installAndroidToolchain avoids downloading complete artifacts again.
        if (isStackInstalled(stack) && stack != DevStack.ANDROID && stack != DevStack.ANDROID_NDK) return
        // A previous attempt may have died mid-transfer; never extract a damaged archive again.
        cleanupCorruptPartialDownloads()
        applyStack(runtime.proot, stack, 0.05f, 0.95f, onProgress)
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_stack_ready, stack.localizedLabel(context)), 1f))
    }

    /**
     * Removes an optional development stack without touching projects or the core
     * Node.js/Git runtime. Package-backed stacks are purged through dpkg; bundled
     * stacks remove only their dedicated SDK/language directories.
     */
    suspend fun removeStack(
        stack: DevStack,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        require(stack != DevStack.WEB) { str(R.string.rt_install_web_not_removable) }
        val runtime = installedRuntime()
        if (!isStackInstalled(stack)) return

        onProgress(RuntimeInstallProgress(str(R.string.rt_install_removing_stack, stack.localizedLabel(context)), 0.1f, indeterminate = true))
        when (stack) {
            DevStack.WEB -> Unit
            DevStack.PYTHON -> removePythonStack()
            DevStack.ANDROID -> removeAndroidStack()
            DevStack.ANDROID_NDK -> removeAndroidNdkStack()
            DevStack.CPP -> aptRemove(
                runtime.proot,
                listOf("build-essential", "gcc", "g++", "gcc-10", "g++-10", "make", "cmake", "gdb"),
                0.45f,
                onProgress,
            )
            DevStack.PHP -> {
                aptRemove(
                    runtime.proot,
                    listOf("php-cli", "php-mbstring", "php-xml", "php-curl", "php-zip"),
                    0.45f,
                    onProgress,
                )
                removePath(File(rootfs, "usr/local/bin/composer"))
                removePath(File(rootfs, "root/.cache/composer"))
                removePath(File(rootfs, "root/.composer"))
            }
        }

        writeDevStackState(readDevStackState().apply { put(stack.name, false) })
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_stack_removed, stack.localizedLabel(context)), 1f))
    }

    private fun removePythonStack() {
        listOf(
            ".pocket-python-tools-version",
            "usr/bin/python3",
            "usr/bin/python3.8",
            "usr/bin/pip",
            "usr/bin/pip3",
            "usr/lib/aarch64-linux-gnu/libpython3.8.so.1",
            "usr/lib/aarch64-linux-gnu/libpython3.8.so.1.0",
            "usr/lib/python3",
            "usr/lib/python3.8",
            "usr/local/lib/python3.8",
            "usr/share/python3",
            "usr/share/python-wheels",
            "root/.cache/pip",
        ).forEach { removePath(File(rootfs, it)) }
    }

    private fun removeAndroidStack() {
        listOf(
            "root/android-sdk",
            "root/maven",
            "root/.pocket-android-tools-version",
            "root/.gradle/caches",
            "root/.gradle/daemon",
            "root/.gradle/native",
            "root/.gradle/notifications",
            "root/.gradle/wrapper/dists",
            "root/.gradle/init.d/pocketdev-android.gradle",
            "opt/gradle",
            "opt/jdk-17.0.20.1+1",
            "usr/local/bin/jar",
            "usr/local/bin/jarsigner",
            "usr/local/bin/java",
            "usr/local/bin/javac",
            "usr/local/bin/javadoc",
            "usr/local/bin/keytool",
        ).forEach { removePath(File(rootfs, it)) }
        removeAndroidGradleProperty()
    }

    /**
     * Frees temporary downloads, APT package archives/lists, and stale PRoot temp files
     * to keep phone storage lean. Returns total bytes reclaimed.
     */
    fun cleanCachesAndTempFiles(): Long {
        var freed = 0L
        fun deleteTree(file: File, keepDir: Boolean = false) {
            if (!file.exists() && !java.nio.file.Files.isSymbolicLink(file.toPath())) return
            if (file.isDirectory && !java.nio.file.Files.isSymbolicLink(file.toPath())) {
                file.listFiles().orEmpty().forEach { deleteTree(it, keepDir = false) }
                if (!keepDir) file.delete()
            } else {
                freed += runCatching { file.length() }.getOrDefault(0L)
                file.delete()
            }
        }
        val activeInstall = DevStackInstallController.snapshot.value.activeStack != null
        if (!activeInstall) {
            deleteTree(File(rootfs, "root/android-sdk/.tmp"), keepDir = true)
            deleteTree(File(context.cacheDir, "runtime-bundles"), keepDir = true)
        }
        deleteTree(File(rootfs, "var/cache/apt/archives"), keepDir = true)
        deleteTree(File(rootfs, "var/lib/apt/lists"), keepDir = true)
        deleteTree(File(rootfs, "tmp"), keepDir = true)
        deleteTree(File(context.cacheDir, "proot-tmp"), keepDir = true)
        context.cacheDir.listFiles { f -> f.isFile && (f.name.startsWith("team-apk-build-") || f.name.endsWith(".tmp")) }
            .orEmpty()
            .forEach { deleteTree(it) }
        return freed
    }

    private fun removeAndroidNdkStack() {
        listOf(
            "root/android-sdk/ndk",
            "root/android-sdk/cmake",
        ).forEach { removePath(File(rootfs, it)) }
    }

    private fun removeAndroidGradleProperty() {
        val properties = File(rootfs, "root/.gradle/gradle.properties")
        if (!properties.isFile) return
        val remaining = properties.readLines().filterNot(::isManagedAndroidGradleProperty)
        if (remaining.isEmpty()) {
            properties.delete()
        } else {
            properties.writeText(remaining.joinToString("\n").trimEnd() + "\n")
        }
    }

    private fun removePath(file: File) {
        if (file.isDirectory && !java.nio.file.Files.isSymbolicLink(file.toPath())) {
            check(file.deleteRecursively()) { "Could not remove ${file.name}" }
        } else if (file.exists() || java.nio.file.Files.isSymbolicLink(file.toPath())) {
            check(file.delete()) { "Could not remove ${file.name}" }
        }
    }

    private suspend fun applyStack(
        proot: File,
        stack: DevStack,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        var verified = true
        when (stack) {
            DevStack.WEB -> {
                onProgress(RuntimeInstallProgress(str(R.string.rt_install_checking_node), from))
                verifyGuest(proot, "node --version && npm --version", str(R.string.rt_install_verify_failed, "Node.js"))
            }
            DevStack.PYTHON -> {
                installRuntimeOverlay(PYTHON_BUNDLE, str(R.string.rt_install_python), from, to, onProgress)
                runCatching {
                    verifyGuest(proot, "python3 --version && pip3 --version", str(R.string.rt_install_verify_failed, "Python"))
                }.onFailure { error ->
                    verified = false
                    onProgress(
                        RuntimeInstallProgress(
                            str(R.string.rt_install_python_verify_failed, error.message?.take(120).orEmpty()),
                            to,
                        ),
                    )
                }
            }
            DevStack.ANDROID -> {
                installAndroidToolchain(proot, from, to, onProgress)
            }
            DevStack.ANDROID_NDK -> {
                installAndroidNdkToolchain(proot, from, to, onProgress)
            }
            DevStack.CPP -> {
                aptInstall(
                    proot,
                    // Node 24's native addons (node-gyp) need C++20 and Python;
                    // Ubuntu 20.04's default GCC 9 cannot build them.
                    listOf("build-essential", "gcc-10", "g++-10", "python3", "cmake", "gdb"),
                    str(R.string.rt_install_cpp),
                    from,
                    onProgress,
                )
                verifyGuest(
                    proot,
                    "gcc --version && g++ --version && gcc-10 --version && g++-10 --version && python3 --version && make --version && cmake --version",
                    str(R.string.rt_install_verify_failed, "C/C++"),
                )
            }
            DevStack.PHP -> {
                aptInstall(
                    proot,
                    listOf("php-cli", "php-mbstring", "php-xml", "php-curl", "php-zip", "unzip"),
                    str(R.string.rt_install_php),
                    from,
                    onProgress,
                )
                installComposer(proot, from, onProgress)
                verifyGuest(proot, "php --version && composer --version", str(R.string.rt_install_verify_failed, "PHP"))
            }
        }
        if (!verified) return
        writeDevStackState(readDevStackState().apply { put(stack.name, true) })
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_stack_installed, stack.localizedLabel(context)), to))
    }

    /**
     * Installs Composer into Ubuntu from the official latest-stable release,
     * verified against getcomposer.org's published SHA-256 checksum.
     */
    private suspend fun installComposer(
        proot: File,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val composer = File(rootfs, "usr/local/bin/composer")
        if (composer.isFile) return
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_downloading_named, "Composer"), fraction))
        downloads.mkdirs()
        val staged = File(downloads, "composer.phar")
        val checksum = fetchText("https://getcomposer.org/download/latest-stable/composer.phar.sha256sum")
            .lineSequence()
            .firstOrNull()
            ?.trim()
            ?.substringBefore(' ')
            ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
            ?: error("Composer checksum was not found")
        downloadVerified(
            "https://getcomposer.org/download/latest-stable/composer.phar",
            staged,
            checksum,
        ) { _, _ -> }
        composer.parentFile?.mkdirs()
        if (composer.exists()) composer.delete()
        // cacheDir and filesDir can live on different mounts: copy instead of rename.
        staged.inputStream().use { input -> FileOutputStream(composer).use { input.copyTo(it) } }
        staged.delete()
        Os.chmod(composer.absolutePath, 0b111101101)
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_installing_named, "Composer"), fraction))
    }

    private suspend fun installAndroidToolchain(
        proot: File,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val marker = File(rootfs, "root/.pocket-android-tools-version")
        val androidHome = File(rootfs, "root/android-sdk")
        val gradleHome = File(rootfs, "opt/gradle")
        val localMaven = File(rootfs, "root/maven/localMvnRepository")
        if (marker.readTextOrNull() != ANDROID_TOOLS_VERSION ||
            !File(androidHome, "platforms/android-36/android.jar").isFile ||
            !File(androidHome, "build-tools/35.0.0/aapt2").isFile ||
            !File(gradleHome, "gradle-8.14.3/bin/gradle").isFile ||
            !localMaven.isDirectory) {
            installRuntimeOverlay(
                ANDROID_BUNDLE,
                str(R.string.rt_install_android_tools),
                from,
                to,
                onProgress,
            )
            makeAndroidToolsExecutable(androidHome, gradleHome)
            marker.parentFile?.mkdirs()
            marker.writeText(ANDROID_TOOLS_VERSION)
        }
        // Keep this outside the download/install branch so app updates repair
        // existing Android toolchains without downloading the bundles again.
        writeAndroidGradleConfiguration(rootfs)

        verifyGuest(
            proot,
            "java -version 2>&1 | grep -E '\"17\\.|version 17' && " +
                "gradle --version && aapt2 version && test -f \"${'$'}ANDROID_HOME/platforms/android-36/android.jar\"",
            str(R.string.rt_install_verify_failed, "Android SDK, Gradle, Java"),
        )
    }

    private suspend fun installRuntimeOverlay(
        bundle: RuntimeBundle,
        message: String,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
        forceEmbedded: Boolean = false,
    ) {
        // Stack overlays honor the same offline/online flavor as the Core bundle:
        // the offline APK ships every stack bundle inside its assets, while the
        // online APK fetches each one from the release URL on demand.
        val archive = obtainRuntimeBundle(bundle, preferEmbedded = forceEmbedded || BuildConfig.OFFLINE_RUNTIME_BUNDLES, from, to * 0.8f + from * 0.2f, onProgress)
        onProgress(RuntimeInstallProgress(message, to * 0.8f + from * 0.2f, indeterminate = true))
        extractZstdTar(archive, rootfs)
        stripMacosMetadataArtifacts(rootfs)
        if (archive.parentFile == downloads) archive.delete()
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_bundle_tools_installed, bundle.label), to))
    }

    /**
     * Removes AppleDouble-style metadata files (`._*`) that some on-device
     * tar builders and macOS tarballs embed alongside the real files. They
     * are harmless to most tools, but Python's site module reads every
     * `.pth` file in site-packages and crashes when one of them is a
     * binary metadata blob.
     */
    private fun stripMacosMetadataArtifacts(root: File) {
        if (!root.isDirectory) return
        val queue = ArrayDeque<File>()
        queue.add(root)
        var removed = 0
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.name.startsWith("._")) {
                    if (child.isDirectory) child.deleteRecursively() else child.delete()
                    removed++
                } else if (child.isDirectory && !java.nio.file.Files.isSymbolicLink(child.toPath())) {
                    queue.add(child)
                }
            }
        }
        if (removed > 0) {
            android.util.Log.i("RuntimeInstaller", "Stripped $removed macOS metadata artifacts")
        }
    }

    private fun hasEmbeddedBundle(bundle: RuntimeBundle): Boolean =
        runCatching { context.assets.open("runtime/${bundle.fileName}").use { true } }.getOrDefault(false)

    private suspend fun obtainRuntimeBundle(
        bundle: RuntimeBundle,
        preferEmbedded: Boolean,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ): File {
        downloads.mkdirs()
        val destination = File(downloads, bundle.fileName)
        val useEmbedded = (preferEmbedded || BuildConfig.OFFLINE_RUNTIME_BUNDLES) && hasEmbeddedBundle(bundle)
        if (useEmbedded) {
            val loadingLabel = str(R.string.rt_install_loading_bundle, bundle.label)
            onProgress(RuntimeInstallProgress(loadingLabel, from, 0, bundle.compressedBytes))
            val temporary = File(downloads, "${bundle.fileName}.part")
            context.assets.open("runtime/${bundle.fileName}").use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var copied = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        val ratio = (copied.toFloat() / bundle.compressedBytes).coerceIn(0f, 1f)
                        onProgress(RuntimeInstallProgress(loadingLabel, from + ratio * (to - from), copied, bundle.compressedBytes))
                    }
                }
            }
            require(digest(temporary, "SHA-256").equals(bundle.sha256, ignoreCase = true)) {
                "${bundle.label} bundle checksum mismatch"
            }
            if (destination.exists()) destination.delete()
            check(temporary.renameTo(destination)) { "Could not stage the ${bundle.label} bundle" }
            return destination
        }

        val url = "${BuildConfig.RUNTIME_RELEASE_BASE_URL}/${bundle.fileName}"
        val downloadingLabel = str(R.string.rt_install_downloading_bundle, bundle.label)
        val report: suspend (Long, Long) -> Unit = { downloaded, total ->
            val ratio = if (total > 0) downloaded.toFloat() / total else 0f
            onProgress(RuntimeInstallProgress(downloadingLabel, from + ratio * (to - from), downloaded, total.takeIf { it > 0 }))
        }
        val failure = runCatching {
            downloadVerified(url, destination, bundle.sha256) { d, t -> report(d, t) }
        }.exceptionOrNull()
        if (failure == null) return destination

        // The pinned release tag can be missing or unpublished while the same asset still lives
        // on another release. Ask the GitHub API for any release that ships this exact file
        // before giving up, so a stale tag never bricks first-run setup.
        val fallbackUrl = resolveAssetUrlFromReleases(bundle.fileName)
        if (fallbackUrl == null || fallbackUrl == url) {
            throw IllegalStateException(runtimeAssetMissingMessage(bundle.fileName), failure)
        }
        // A partial download from the dead URL must not be resumed against a new one.
        File(destination.parentFile, "${destination.name}.part").delete()
        destination.delete()
        downloadVerified(fallbackUrl, destination, bundle.sha256) { d, t -> report(d, t) }
        return destination
    }

    private suspend fun installZipAsset(
        url: String,
        checksum: String,
        archiveName: String,
        destination: File,
        message: String,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        downloads.mkdirs()
        val archive = File(downloads, archiveName)
        downloadVerified(url, archive, checksum) { downloaded, total ->
            val ratio = if (total > 0) downloaded.toFloat() / total else 0f
            onProgress(RuntimeInstallProgress(message, from + ratio * (to - from), downloaded, total.takeIf { it > 0 }))
        }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_installing_named, archiveName.removeSuffix(".zip")), to, indeterminate = true))
        val staging = File(destination.parentFile, "${destination.name}.installing")
        staging.deleteRecursively()
        staging.mkdirs()
        extractZipArchive(archive, staging)
        destination.deleteRecursively()
        check(staging.renameTo(destination)) { "Could not activate ${destination.name}" }
        archive.delete()
    }

    private fun extractZipArchive(archive: File, destination: File) {
        ZipInputStream(BufferedInputStream(archive.inputStream())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.removePrefix("./").trimStart('/')
                if (name.isNotBlank()) {
                    val target = safeChild(destination, name)
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { output -> zip.copyTo(output) }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    private fun makeAndroidToolsExecutable(androidHome: File, gradleHome: File) {
        val buildTools = File(androidHome, "build-tools/35.0.0")
        listOf("aapt", "aapt2", "aidl", "apksigner", "d8", "dexdump", "split-select", "zipalign")
            .map { File(buildTools, it) }
            .plus(File(gradleHome, "gradle-8.14.3/bin/gradle"))
            .filter(File::isFile)
            .forEach { Os.chmod(it.absolutePath, 0b111101101) }
    }

    private fun writeAndroidGradleInitScript(runtimeRootfs: File) {
        val script = File(runtimeRootfs, "root/.gradle/init.d/pocketdev-android.gradle")
        script.parentFile?.mkdirs()
        script.writeText(
            """
            def pocketMaven = uri('/root/maven/localMvnRepository')
            beforeSettings { settings ->
                settings.pluginManagement.repositories {
                    maven { url = pocketMaven }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            settingsEvaluated { settings ->
                settings.dependencyResolutionManagement.repositories {
                    maven { url = pocketMaven }
                }
            }
            gradle.beforeProject { project ->
                project.extensions.extraProperties.set(
                    'android.aapt2FromMavenOverride',
                    '/root/android-sdk/build-tools/35.0.0/aapt2'
                )
                project.buildscript.repositories {
                    maven { url = pocketMaven }
                }
            }
            """.trimIndent() + "\n",
        )
    }

    /**
     * Installs an idempotent ARM64 NDK & CMake shim script inside PRoot so that Android
     * projects using `externalNativeBuild` (CMake + NDK) build cleanly on ARM64 devices even
     * when Google's SDK Manager downloads x86_64 NDK/CMake binaries into `linux-x86_64`.
     */
    fun ensureArm64NdkAndCmakeShims(runtimeRootfs: File = rootfs) {
        runCatching { writeArm64NdkCmakeShimScript(runtimeRootfs) }
    }

    private fun writeArm64NdkCmakeShimScript(runtimeRootfs: File) {
        val script = File(runtimeRootfs, "root/.gradle/init.d/pocketdev-arm64-ndk-shim.sh")
        script.parentFile?.mkdirs()
        // Use @@ as a placeholder for literal bash $ so Kotlin string interpolation never touches it.
        // Universal Dual-Arch Shim: supports BOTH aarch64 (ARM64) and x86_64 automatically at runtime.
        val body = """
            #!/usr/bin/env bash
            # PocketDev / ORQEN Universal Dual-Arch (ARM64 + x86_64) NDK & CMake Auto-Shim
            # Preserves original x86_64 NDK binaries in .x86_64-orig/ and installs arch-detecting
            # wrappers so BOTH aarch64 and x86_64 hosts select the exact right compiler at runtime.
            set -u
            ARCH="@@(uname -m 2>/dev/null || echo aarch64)"

            is_elf_arch() {
                local f="@@1"
                local want="@@2" # 3e00 = x86_64, b700 = aarch64
                [ -f "@@f" ] && [ ! -L "@@f" ] || return 1
                local magic
                magic="@@(od -An -tx1 -N20 "@@f" 2>/dev/null | tr -d ' \n')"
                [ "@@{magic:0:8}" = "7f454c46" ] && [ "@@{magic:36:4}" = "@@want" ]
            }

            SDK="/root/android-sdk"

            # 1. CMake & Ninja arch-aware shims
            HOST_CMAKE="@@(command -v /usr/local/bin/cmake 2>/dev/null || command -v /usr/bin/cmake 2>/dev/null || true)"
            HOST_NINJA="@@(command -v /usr/local/bin/ninja 2>/dev/null || command -v /usr/bin/ninja 2>/dev/null || true)"
            if [ -n "@@HOST_CMAKE" ] && [ -n "@@HOST_NINJA" ]; then
                for cmake_dir in "@@SDK"/cmake/*; do
                    [ -d "@@cmake_dir/bin" ] || continue
                    if [ "@@ARCH" = "aarch64" ]; then
                        if [ ! -e "@@cmake_dir/bin/cmake" ] || is_elf_arch "@@cmake_dir/bin/cmake" "3e00"; then
                            ln -sf "@@HOST_CMAKE" "@@cmake_dir/bin/cmake"
                        fi
                        if [ ! -e "@@cmake_dir/bin/ninja" ] || is_elf_arch "@@cmake_dir/bin/ninja" "3e00"; then
                            cp -f "@@HOST_NINJA" "@@cmake_dir/bin/ninja" 2>/dev/null || ln -sf "@@HOST_NINJA" "@@cmake_dir/bin/ninja"
                            chmod 755 "@@cmake_dir/bin/ninja" 2>/dev/null || true
                            ln -sf ninja "@@cmake_dir/bin/ninja-build"
                        fi
                    elif [ "@@ARCH" = "x86_64" ]; then
                        if [ ! -e "@@cmake_dir/bin/cmake" ] || is_elf_arch "@@cmake_dir/bin/cmake" "b700"; then
                            ln -sf "@@HOST_CMAKE" "@@cmake_dir/bin/cmake"
                        fi
                        if [ ! -e "@@cmake_dir/bin/ninja" ] || is_elf_arch "@@cmake_dir/bin/ninja" "b700"; then
                            cp -f "@@HOST_NINJA" "@@cmake_dir/bin/ninja" 2>/dev/null || ln -sf "@@HOST_NINJA" "@@cmake_dir/bin/ninja"
                            chmod 755 "@@cmake_dir/bin/ninja" 2>/dev/null || true
                            ln -sf ninja "@@cmake_dir/bin/ninja-build"
                        fi
                    fi
                done
            fi

            # 2. Detect native host LLVM toolchain (used on aarch64 or as fallback on x86_64)
            HOST_CLANG=""
            HOST_CLANGXX=""
            LLVM_VER=""
            for v in 18 19 17 ""; do
                suf="@@{v:+-@@v}"
                if [ -x "/usr/bin/clang@@suf" ] && [ -x "/usr/bin/clang++@@suf" ]; then
                    HOST_CLANG="/usr/bin/clang@@suf"
                    HOST_CLANGXX="/usr/bin/clang++@@suf"
                    LLVM_VER="@@v"
                    break
                fi
            done
            SUF="@@{LLVM_VER:+-@@LLVM_VER}"
            HOST_LLD="lld@@SUF"
            [ -x "/usr/bin/ld.@@HOST_LLD" ] || HOST_LLD="lld"

            # 3. NDK Dual-Arch Wrappers (works identically on linux-x86_64 and linux-aarch64 paths)
            for ndk_dir in "@@SDK"/ndk/*; do
                PREBUILT_BASE="@@ndk_dir/toolchains/llvm/prebuilt"
                PREBUILT="@@PREBUILT_BASE/linux-x86_64"
                BIN="@@PREBUILT/bin"
                [ -d "@@BIN" ] || continue

                # Expose linux-aarch64 -> linux-x86_64 so tools checking either arch path succeed
                if [ ! -e "@@PREBUILT_BASE/linux-aarch64" ]; then
                    ln -s linux-x86_64 "@@PREBUILT_BASE/linux-aarch64" 2>/dev/null || true
                fi

                ORIG_DIR="@@BIN/.x86_64-orig"
                mkdir -p "@@ORIG_DIR"

                # Preserve real x86_64 NDK binaries before installing dual-arch wrappers
                for orig_tool in clang clang++ clang-18 clang-19 clang++-18 clang++-19 ld.lld lld llvm-ar llvm-as llvm-nm llvm-objcopy llvm-objdump llvm-ranlib llvm-readelf llvm-readobj llvm-strings llvm-strip; do
                    if [ -f "@@BIN/@@orig_tool" ] && is_elf_arch "@@BIN/@@orig_tool" "3e00"; then
                        [ -e "@@ORIG_DIR/@@orig_tool" ] || mv -f "@@BIN/@@orig_tool" "@@ORIG_DIR/@@orig_tool"
                    fi
                done

                RES_DIR="@@(ls -1d "@@PREBUILT"/lib/clang/* 2>/dev/null | sort -V | tail -n 1 || true)"
                RES_ARG=""
                if [ -n "@@RES_DIR" ]; then
                    RES_VER="@@(basename "@@RES_DIR")"
                    RES_ARG='-resource-dir "@@NDK_ROOT/lib/clang/'"@@RES_VER"'"'
                fi

                if [ -n "@@HOST_CLANG" ]; then
                    for c_name in clang clang-18 clang-19; do
                        cat > "@@BIN/@@c_name" <<EOF
            #!/usr/bin/env bash
            NDK_BIN="\@@(cd "\@@(dirname "\@@0")" && pwd)"
            NDK_ROOT="\@@(cd "\@@NDK_BIN/.." && pwd)"
            if [ "\@@(uname -m 2>/dev/null)" = "x86_64" ] && [ -x "\@@NDK_BIN/.x86_64-orig/@@c_name" ]; then
                exec "\@@NDK_BIN/.x86_64-orig/@@c_name" "\@@@"
            fi
            exec @@HOST_CLANG @@RES_ARG -rtlib=compiler-rt -fuse-ld=@@HOST_LLD "\@@@"
            EOF
                        chmod 755 "@@BIN/@@c_name"
                    done

                    for cxx_name in clang++ clang++-18 clang++-19; do
                        cat > "@@BIN/@@cxx_name" <<EOF
            #!/usr/bin/env bash
            NDK_BIN="\@@(cd "\@@(dirname "\@@0")" && pwd)"
            NDK_ROOT="\@@(cd "\@@NDK_BIN/.." && pwd)"
            if [ "\@@(uname -m 2>/dev/null)" = "x86_64" ] && [ -x "\@@NDK_BIN/.x86_64-orig/@@cxx_name" ]; then
                exec "\@@NDK_BIN/.x86_64-orig/@@cxx_name" "\@@@"
            fi
            exec @@HOST_CLANGXX @@RES_ARG -rtlib=compiler-rt -fuse-ld=@@HOST_LLD "\@@@"
            EOF
                        chmod 755 "@@BIN/@@cxx_name"
                    done
                fi

                # Dual-arch wrappers for lld & llvm-* binutils
                for tool in ld.lld lld llvm-ar llvm-as llvm-nm llvm-objcopy llvm-objdump llvm-ranlib llvm-readelf llvm-readobj llvm-strings llvm-strip; do
                    HOST_BIN=""
                    if [ "@@tool" = "ld.lld" ] || [ "@@tool" = "lld" ]; then
                        [ -x "/usr/bin/ld.@@HOST_LLD" ] && HOST_BIN="/usr/bin/ld.@@HOST_LLD"
                    elif [ -x "/usr/bin/@@tool@@SUF" ]; then
                        HOST_BIN="/usr/bin/@@tool@@SUF"
                    elif [ -x "/usr/bin/@@tool" ]; then
                        HOST_BIN="/usr/bin/@@tool"
                    fi
                    [ -n "@@HOST_BIN" ] || continue
                    rm -f "@@BIN/@@tool"
                    cat > "@@BIN/@@tool" <<EOF
            #!/usr/bin/env bash
            NDK_BIN="\@@(cd "\@@(dirname "\@@0")" && pwd)"
            if [ "\@@(uname -m 2>/dev/null)" = "x86_64" ] && [ -x "\@@NDK_BIN/.x86_64-orig/@@tool" ]; then
                exec "\@@NDK_BIN/.x86_64-orig/@@tool" "\@@@"
            fi
            exec @@HOST_BIN "\@@@"
            EOF
                    chmod 755 "@@BIN/@@tool"
                done
            done
            exit 0
        """.trimIndent().replace("@@", "$") + "\n"
        script.writeText(body)
        runCatching { Os.chmod(script.absolutePath, 0b111101101) }
    }

    @Synchronized
    private fun writeAndroidGradleConfiguration(runtimeRootfs: File) {
        val aapt2 = File(runtimeRootfs, ANDROID_AAPT2_HOST_PATH)
        if (!aapt2.isFile) return

        writeAndroidGradleInitScript(runtimeRootfs)
        writeArm64NdkCmakeShimScript(runtimeRootfs)
        val gradleDir = File(runtimeRootfs, "root/.gradle").apply { mkdirs() }
        val properties = File(gradleDir, "gradle.properties")
        val existingLines = properties.readTextOrNull()?.lineSequence()?.toList().orEmpty()
        val managedLines = listOf(
            "$ANDROID_AAPT2_PROPERTY=$ANDROID_AAPT2_GUEST_PATH",
            "$GRADLE_JVMARGS_PROPERTY=-Xmx512m -XX:MaxMetaspaceSize=256m -Dfile.encoding=UTF-8",
            "$GRADLE_WORKERS_PROPERTY=2",
            "$GRADLE_PARALLEL_PROPERTY=false",
            // Local build cache: unchanged tasks (resources, kapt, dependency resolution output)
            // are reused across builds instead of being recomputed every time.
            "org.gradle.caching=true",
            "org.gradle.configureondemand=true",
            "$KOTLIN_EXECUTION_PROPERTY=in-process",
        )
        val updatedLines = existingLines.filterNot(::isManagedAndroidGradleProperty) + managedLines
        if (existingLines == updatedLines) return

        val temporary = File(gradleDir, "gradle.properties.pocketdev.tmp")
        temporary.writeText(updatedLines.joinToString("\n").trimEnd() + "\n")
        Os.rename(temporary.absolutePath, properties.absolutePath)
    }

    private fun isManagedAndroidGradleProperty(line: String): Boolean =
        MANAGED_ANDROID_GRADLE_PROPERTIES.any { key ->
            Regex("^\\s*${Regex.escape(key)}\\s*[:=].*$").matches(line)
        }

    /**
     * One-time upgrade path from the old single-bundle layout: devices that already
     * installed every tool keep all stacks without re-downloading anything.
     */
    private suspend fun installAndroidNdkToolchain(
        proot: File,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        val span = (to - from).coerceAtLeast(0.1f)
        if (!isStackInstalled(DevStack.ANDROID)) {
            installAndroidToolchain(proot, from, from + span * 0.20f, onProgress)
            writeDevStackState(readDevStackState().apply { put(DevStack.ANDROID.name, true) })
        }

        // Step 1: Install native ARM64 LLVM-18 + Ninja + unzip ONLY if not already present
        val hasHostClang = File(rootfs, "usr/bin/clang-18").canExecute() || File(rootfs, "usr/bin/clang").canExecute()
        val hasHostLld = File(rootfs, "usr/bin/ld.lld-18").canExecute() || File(rootfs, "usr/bin/ld.lld").canExecute()
        val hasHostNinja = File(rootfs, "usr/bin/ninja").canExecute() || File(rootfs, "usr/local/bin/ninja").canExecute()
        val hasUnzip = File(rootfs, "usr/bin/unzip").canExecute()
        if (!hasHostClang || !hasHostLld || !hasHostNinja || !hasUnzip) {
            aptInstall(
                proot = proot,
                packages = listOf("clang-18", "lld-18", "llvm-18", "ninja-build", "unzip", "ca-certificates"),
                message = "Installing ARM64 Clang 18, LLD 18, and Ninja...",
                fraction = from + span * 0.25f,
                onProgress = onProgress,
            )
        }

        val tmpDir = File(rootfs, "root/android-sdk/.tmp").apply { mkdirs() }
        val isX86Host = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty().contains("x86_64", ignoreCase = true) ||
            System.getProperty("os.arch").orEmpty().contains("x86_64", ignoreCase = true)

        // Step 2: Download & install native CMake 3.22.1 matching device arch (ARM64 or x86_64)
        val cmakeBinHost = File(rootfs, "root/android-sdk/cmake/3.22.1/bin/cmake")
        if (!cmakeBinHost.isFile && !java.nio.file.Files.isSymbolicLink(cmakeBinHost.toPath())) {
            val cmakeArch = if (isX86Host) "x86_64" else "aarch64"
            val cmakeArchive = File(tmpDir, "cmake-3.22.1-$cmakeArch.tar.gz")
            downloadToFile(
                url = "https://github.com/Kitware/CMake/releases/download/v3.22.1/cmake-3.22.1-linux-$cmakeArch.tar.gz",
                destination = cmakeArchive,
            ) { downloaded, total ->
                val ratio = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                onProgress(
                    RuntimeInstallProgress(
                        message = "Downloading CMake 3.22.1 ($cmakeArch)...",
                        fraction = from + span * (0.30f + 0.12f * ratio),
                        downloadedBytes = downloaded,
                        totalBytes = total.takeIf { it > 0L },
                    ),
                )
            }
            onProgress(RuntimeInstallProgress("Extracting CMake 3.22.1 ($cmakeArch)...", from + span * 0.44f, indeterminate = true))
            val extractCmakeCmd = """
                set -e
                CMAKE_DIR="/root/android-sdk/cmake/3.22.1"
                rm -rf "${'$'}CMAKE_DIR"
                mkdir -p "${'$'}CMAKE_DIR"
                tar -xzf /root/android-sdk/.tmp/cmake-3.22.1-$cmakeArch.tar.gz --strip-components=1 -C "${'$'}CMAKE_DIR"
                rm -f /root/android-sdk/.tmp/cmake-3.22.1-$cmakeArch.tar.gz
            """.trimIndent()
            runGuestCommand(
                proot = proot,
                command = extractCmakeCmd,
                displayCommand = "Extracting CMake 3.22.1 ($cmakeArch)",
                fraction = from + span * 0.45f,
                timeoutMs = 10 * 60 * 1_000L,
                onProgress = onProgress,
                failureMessage = "Failed to extract CMake 3.22.1 ($cmakeArch)",
            )
        }

        // Ensure real ARM64 ninja binary & source.properties exist inside CMake 3.22.1
        val finalizeCmakeCmd = """
            set -e
            CMAKE_DIR="/root/android-sdk/cmake/3.22.1"
            mkdir -p "${'$'}CMAKE_DIR/bin"
            NINJA_BIN="${'$'}(command -v /usr/bin/ninja || command -v /usr/local/bin/ninja)"
            if [ -n "${'$'}NINJA_BIN" ]; then
                cp -f "${'$'}NINJA_BIN" "${'$'}CMAKE_DIR/bin/ninja"
                chmod 755 "${'$'}CMAKE_DIR/bin/ninja"
                ln -sf ninja "${'$'}CMAKE_DIR/bin/ninja-build"
            fi
            printf "Pkg.Desc = CMake\nPkg.Revision = 3.22.1\n" > "${'$'}CMAKE_DIR/source.properties"
        """.trimIndent()
        runGuestCommand(
            proot = proot,
            command = finalizeCmakeCmd,
            displayCommand = "Configuring ARM64 CMake 3.22.1 & Ninja",
            fraction = from + span * 0.48f,
            timeoutMs = 2 * 60 * 1_000L,
            onProgress = onProgress,
            failureMessage = "Failed to configure ARM64 CMake & Ninja",
        )

        // Step 3: Download & extract Android NDK r28c (28.2.13676358) via Android's native HTTPS downloader
        // Verify BOTH source.properties AND sysroot headers so partial/corrupted NDK folders are repaired!
        val ndkPropsHost = File(rootfs, "root/android-sdk/ndk/28.2.13676358/source.properties")
        val ndkSysrootHeader = File(rootfs, "root/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/android/api-level.h")
        if (!ndkPropsHost.isFile || !ndkSysrootHeader.isFile) {
            val ndkArchive = File(tmpDir, "android-ndk-r28c-linux.zip")
            downloadToFile(
                url = "https://dl.google.com/android/repository/android-ndk-r28c-linux.zip",
                destination = ndkArchive,
            ) { downloaded, total ->
                val ratio = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                onProgress(
                    RuntimeInstallProgress(
                        message = "Downloading Android NDK r28c (28.2.13676358)...",
                        fraction = from + span * (0.50f + 0.30f * ratio),
                        downloadedBytes = downloaded,
                        totalBytes = total.takeIf { it > 0L },
                    ),
                )
            }
            onProgress(RuntimeInstallProgress("Extracting Android NDK r28c (this takes ~2 minutes)...", from + span * 0.82f, indeterminate = true))
            val extractNdkCmd = """
                set -e
                NDK_DIR="/root/android-sdk/ndk/28.2.13676358"
                mkdir -p /root/android-sdk/ndk
                rm -rf /root/android-sdk/.tmp/ndk-extract "${'$'}NDK_DIR"
                mkdir -p /root/android-sdk/.tmp/ndk-extract
                unzip -q /root/android-sdk/.tmp/android-ndk-r28c-linux.zip -d /root/android-sdk/.tmp/ndk-extract
                mv /root/android-sdk/.tmp/ndk-extract/android-ndk-r28c "${'$'}NDK_DIR"
                rm -rf /root/android-sdk/.tmp/android-ndk-r28c-linux.zip /root/android-sdk/.tmp/ndk-extract
            """.trimIndent()
            runGuestCommand(
                proot = proot,
                command = extractNdkCmd,
                displayCommand = "Extracting Android NDK r28c",
                fraction = from + span * 0.84f,
                timeoutMs = 20 * 60 * 1_000L,
                onProgress = onProgress,
                failureMessage = "Failed to extract Android NDK r28c",
            )
        }

        // Step 4: Write & execute ARM64 NDK/CMake Auto-Shim
        onProgress(RuntimeInstallProgress("Configuring ARM64 NDK & CMake shims...", from + span * 0.90f, indeterminate = true))
        writeArm64NdkCmakeShimScript(rootfs)
        runGuestCommand(
            proot = proot,
            command = "/root/.gradle/init.d/pocketdev-arm64-ndk-shim.sh",
            displayCommand = "Applying ARM64 NDK/CMake shims",
            fraction = from + span * 0.92f,
            timeoutMs = 2 * 60 * 1_000L,
            onProgress = onProgress,
            failureMessage = "Failed to configure ARM64 NDK/CMake shims",
        )

        // Step 5: Verify native ARM64 execution of CMake, Ninja, and shimmed NDK clang
        verifyGuest(
            proot = proot,
            command = "/root/android-sdk/cmake/3.22.1/bin/cmake --version && " +
                "/root/android-sdk/cmake/3.22.1/bin/ninja --version && " +
                "/root/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/clang --version",
            failureMessage = "Android NDK & CMake ARM64 verification failed",
        )
    }

    fun migrateLegacyToolMarkers() {
        if (!File(rootfs, "usr/bin/bash").isFile) return
        if (languageToolsMarker.readTextOrNull() != LANGUAGE_TOOLS_VERSION) return
        if (coreToolsMarker.readTextOrNull() != CORE_TOOLS_VERSION) coreToolsMarker.writeText(CORE_TOOLS_VERSION)
        val state = readDevStackState()
        DevStack.entries.forEach { stack ->
            if (stack != DevStack.ANDROID_NDK && !state.containsKey(stack.name)) state[stack.name] = true
        }
        writeDevStackState(state)
    }

    fun installedStacks(): Set<DevStack> = DevStack.entries
        .filter(::isStackInstalled)
        .toSet()

    fun isStackInstalled(stack: DevStack): Boolean {
        if (stack == DevStack.ANDROID_NDK) return hasAndroidNdkToolchain(rootfs)
        if (readDevStackState()[stack.name] != true) return false
        // Older C/C++ installs lack GCC 10 and Python, which native npm packages need.
        if (stack == DevStack.CPP) return hasNativeAddonToolchain(rootfs)
        if (stack != DevStack.ANDROID) return true
        return File(rootfs, "root/.pocket-android-tools-version").readTextOrNull() == ANDROID_TOOLS_VERSION &&
            File(rootfs, "root/android-sdk/platforms/android-36/android.jar").isFile &&
            File(rootfs, "root/android-sdk/build-tools/35.0.0/aapt2").isFile &&
            File(rootfs, "opt/gradle/gradle-8.14.3/bin/gradle").isFile &&
            File(rootfs, "root/maven/localMvnRepository").let { it.isDirectory && !it.list().isNullOrEmpty() } &&
            File(rootfs, "root/.gradle/init.d/pocketdev-android.gradle").isFile
    }

    private fun hasAndroidNdkToolchain(targetRootfs: File): Boolean {
        fun existsOrSymlink(rel: String): Boolean {
            val f = File(targetRootfs, rel)
            return f.isFile || java.nio.file.Files.isSymbolicLink(f.toPath())
        }
        return File(targetRootfs, "root/android-sdk/ndk/28.2.13676358/source.properties").isFile &&
            File(targetRootfs, "root/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/android/api-level.h").isFile &&
            existsOrSymlink("root/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/clang") &&
            existsOrSymlink("root/android-sdk/cmake/3.22.1/bin/cmake") &&
            existsOrSymlink("root/android-sdk/cmake/3.22.1/bin/ninja") &&
            (File(targetRootfs, "usr/bin/clang-18").canExecute() || File(targetRootfs, "usr/bin/clang").canExecute()) &&
            File(targetRootfs, "root/.gradle/init.d/pocketdev-arm64-ndk-shim.sh").isFile
    }

    private fun hasNativeAddonToolchain(targetRootfs: File): Boolean =
        File(targetRootfs, "usr/bin/gcc-10").canExecute() &&
            File(targetRootfs, "usr/bin/g++-10").canExecute() &&
            File(targetRootfs, "usr/bin/python3").canExecute()

    private fun readDevStackState(): MutableMap<String, Boolean> {
        if (!devStacksFile.isFile) return mutableMapOf()
        return runCatching {
            val obj = JSONObject(devStacksFile.readText())
            mutableMapOf<String, Boolean>().apply {
                DevStack.entries.forEach { stack ->
                    if (obj.has(stack.name)) put(stack.name, obj.optBoolean(stack.name))
                }
            }
        }.getOrDefault(mutableMapOf())
    }

    private fun writeDevStackState(state: Map<String, Boolean>) {
        devStacksFile.parentFile?.mkdirs()
        val obj = JSONObject()
        state.forEach { (name, value) -> obj.put(name, value) }
        devStacksFile.writeText(obj.toString())
    }

    private suspend fun installNodeIfNeeded(
        proot: File,
        from: Float,
        to: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        if (File(rootfs, "usr/local/bin/node").exists()) return
        val nodeDownloadLabel = str(R.string.rt_install_downloading_node, NODE_VERSION)
        onProgress(RuntimeInstallProgress(nodeDownloadLabel, from))
        downloads.mkdirs()
        val nodeFileName = "node-$NODE_VERSION-linux-arm64.tar.gz"
        val nodeBaseUrl = "https://nodejs.org/dist/$NODE_VERSION"
        val checksum = fetchText("$nodeBaseUrl/SHASUMS256.txt")
            .lineSequence()
            .map(String::trim)
            .firstOrNull { it.endsWith("  $nodeFileName") }
            ?.substringBefore(' ')
            ?: error("Node.js checksum was not found")
        val nodeArchive = File(downloads, nodeFileName)
        downloadVerified("$nodeBaseUrl/$nodeFileName", nodeArchive, checksum) { downloaded, total ->
            val ratio = if (total > 0) downloaded.toFloat() / total else 0f
            onProgress(
                RuntimeInstallProgress(
                    nodeDownloadLabel,
                    from + ratio * (to - from),
                    downloaded,
                    total.takeIf { it > 0 },
                ),
            )
        }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_node), to))
        val nodeStaging = File(runtimeDir, "node.installing")
        nodeStaging.deleteRecursively()
        nodeStaging.mkdirs()
        extractNodeArchive(nodeArchive, nodeStaging)
        val nodeHome = File(rootfs, "usr/local/lib/nodejs")
        nodeHome.deleteRecursively()
        nodeHome.parentFile?.mkdirs()
        check(nodeStaging.renameTo(nodeHome)) { "Could not activate Node.js" }
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        listOf("node", "npm", "npx", "corepack").forEach { command ->
            val link = File(localBin, command)
            if (link.exists() || java.nio.file.Files.isSymbolicLink(link.toPath())) link.delete()
            Os.symlink("../lib/nodejs/bin/$command", link.absolutePath)
        }
        nodeArchive.delete()
    }

    private suspend fun aptInstall(
        proot: File,
        packages: List<String>,
        message: String,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        onProgress(RuntimeInstallProgress(message, fraction))
        aptInstallInternal(proot, packages, fraction, onProgress)
    }

    private suspend fun runSystemMaintenance(
        proot: File,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        onProgress(
            RuntimeInstallProgress(
                message = str(R.string.rt_install_updating_ubuntu),
                fraction = 0.69f,
                indeterminate = true,
            ),
        )
        writeResolver()
        val command = "export DEBIAN_FRONTEND=noninteractive; " +
            "dpkg --configure -a && " +
            "apt-get -o DPkg::Lock::Timeout=120 -f install -y && " +
            "apt-get -o DPkg::Lock::Timeout=120 update && " +
            "apt-get -o DPkg::Lock::Timeout=120 upgrade -y"
        runGuestCommand(
            proot = proot,
            command = command,
            displayCommand = "dpkg --configure -a && apt-get -f install -y && apt-get update && apt-get upgrade -y",
            fraction = 0.69f,
            timeoutMs = 35 * 60 * 1_000L,
            onProgress = onProgress,
            failureMessage = str(R.string.rt_install_ubuntu_maintenance_failed),
        )
    }

    private suspend fun aptInstallInternal(
        proot: File,
        packages: List<String>,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        require(packages.isNotEmpty()) { "No packages selected" }
        writeResolver()
        val packageNames = packages.joinToString(" ")
        val command = "export DEBIAN_FRONTEND=noninteractive; " +
            "dpkg --configure -a && " +
            "apt-get -o DPkg::Lock::Timeout=120 -f install -y && " +
            "apt-get -o DPkg::Lock::Timeout=120 update && " +
            "apt-get -o DPkg::Lock::Timeout=120 install -y --no-install-recommends $packageNames && " +
            "apt-get clean && rm -rf /var/lib/apt/lists/*"
        runGuestCommand(
            proot = proot,
            command = command,
            displayCommand = "dpkg --configure -a && apt-get -f install -y && apt-get install -y $packageNames",
            fraction = fraction,
            timeoutMs = 30 * 60 * 1_000L,
            onProgress = onProgress,
            failureMessage = str(R.string.rt_install_could_not_install, packageNames),
        )
    }

    private suspend fun aptRemove(
        proot: File,
        packages: List<String>,
        fraction: Float,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
    ) {
        require(packages.isNotEmpty()) { "No packages selected" }
        val packageNames = packages.joinToString(" ")
        val command = "export DEBIAN_FRONTEND=noninteractive; " +
            "apt-get -o DPkg::Lock::Timeout=120 purge -y $packageNames && " +
            "apt-get clean && rm -rf /var/lib/apt/lists/*"
        runGuestCommand(
            proot = proot,
            command = command,
            displayCommand = "apt-get purge -y $packageNames",
            fraction = fraction,
            timeoutMs = 20 * 60 * 1_000L,
            onProgress = onProgress,
            failureMessage = str(R.string.rt_install_could_not_remove, packageNames),
        )
    }

    private suspend fun runGuestCommand(
        proot: File,
        command: String,
        displayCommand: String,
        fraction: Float,
        timeoutMs: Long,
        onProgress: suspend (RuntimeInstallProgress) -> Unit,
        failureMessage: String,
    ) {
        onProgress(
            RuntimeInstallProgress(
                message = displayCommand,
                fraction = fraction,
                terminalLine = "root@pocket:~# $displayCommand",
                indeterminate = true,
                event = RuntimeInstallEvent.COMMAND,
            ),
        )
        val running = process(
            proot = proot,
            rootfs = rootfs,
            workspace = File(rootfs, "root"),
            environment = emptyMap(),
            guestCommand = listOf("/usr/bin/env", "bash", "-lc", command),
        )
        val native = running as? NativeSpawnProcess
        val collected = StringBuilder()
        try {
            withTimeout(timeoutMs) {
                var offset = 0L
                var pending = ""
                var lastProgressEmitMs = 0L
                while (running.isAlive || (native?.outputFile?.length() ?: 0L) > offset) {
                    coroutineContext.ensureActive()
                    val file = native?.outputFile
                    if (file != null && file.length() > offset) {
                        RandomAccessFile(file, "r").use { input ->
                            input.seek(offset)
                            val available = (input.length() - offset).coerceAtMost(256 * 1024).toInt()
                            val bytes = ByteArray(available)
                            input.readFully(bytes)
                            offset += available
                            pending += bytes.toString(Charsets.UTF_8).replace('\r', '\n')
                        }
                        val parts = pending.split('\n')
                        pending = parts.last()
                        var latestLine: String? = null
                        for (raw in parts.dropLast(1)) {
                            val line = sanitizeTerminalLine(raw)
                            if (line.isNotBlank()) {
                                collected.appendLine(line)
                                if (collected.length > MAX_COLLECTED_OUTPUT) collected.delete(0, collected.length - MAX_COLLECTED_OUTPUT)
                                latestLine = line
                            }
                        }
                        val now = System.currentTimeMillis()
                        if (latestLine != null && now - lastProgressEmitMs >= 150L) {
                            lastProgressEmitMs = now
                            onProgress(
                                RuntimeInstallProgress(
                                    message = latestLine,
                                    fraction = fraction,
                                    terminalLine = latestLine,
                                    indeterminate = true,
                                    event = RuntimeInstallEvent.OUTPUT,
                                ),
                            )
                        }
                    } else {
                        delay(100)
                    }
                }
                sanitizeTerminalLine(pending).takeIf(String::isNotBlank)?.let { line ->
                    collected.appendLine(line)
                    onProgress(RuntimeInstallProgress(line, fraction, terminalLine = line, indeterminate = true, event = RuntimeInstallEvent.OUTPUT))
                }
            }
        } finally {
            if (running.isAlive) running.destroy()
        }
        val exit = running.waitFor()
        onProgress(
            RuntimeInstallProgress(
                message = if (exit == 0) str(R.string.rt_install_command_completed) else str(R.string.rt_install_command_failed, exit),
                fraction = fraction,
                terminalLine = "[exit $exit] $displayCommand",
                event = RuntimeInstallEvent.COMMAND_COMPLETED,
            ),
        )
        check(exit == 0) { actionableProcessError(collected.toString(), failureMessage) }
    }

    private fun sanitizeTerminalLine(raw: String): String = raw
        .replace(ANSI_ESCAPE, "")
        .filter { it == '\t' || it.code >= 32 }
        .take(MAX_TERMINAL_LINE)

    private suspend fun verifyGuest(proot: File, command: String, failureMessage: String) {
        val verify = process(
            proot = proot,
            rootfs = rootfs,
            workspace = File(rootfs, "root"),
            environment = emptyMap(),
            guestCommand = listOf("/usr/bin/env", "bash", "-lc", command),
        )
        withTimeout(60_000L) {
            while (verify.isAlive) delay(50)
        }
        val exit = verify.waitFor()
        val output = (verify as? NativeSpawnProcess)?.outputFile
            ?.let(::readProcessOutputSafely)
            .orEmpty()
            .trim()
        check(exit == 0) { actionableProcessError(output, failureMessage) }
    }

    /**
     * Ubuntu 20.04 uses a merged-/usr layout. A partially extracted or upgraded
     * runtime can lose these top-level links while all readiness markers remain,
     * making every ELF executable misleadingly fail with ENOENT. Restore only
     * the known Ubuntu compatibility links and never replace real directories.
     */
    private fun ensureRootfsCompatibilityLinks(targetRootfs: File = rootfs): Boolean {
        if (!targetRootfs.isDirectory) return false
        val links = mapOf(
            "bin" to "usr/bin",
            "lib" to "usr/lib",
            "sbin" to "usr/sbin",
        )
        return runCatching {
            links.forEach { (name, destination) ->
                val link = File(targetRootfs, name)
                val path = link.toPath()
                if (java.nio.file.Files.isSymbolicLink(path)) {
                    if (java.nio.file.Files.readSymbolicLink(path).toString() != destination) {
                        java.nio.file.Files.delete(path)
                        Os.symlink(destination, link.absolutePath)
                    }
                } else if (link.exists()) {
                    check(link.isDirectory) { "Linux /$name is not a directory or symbolic link" }
                } else {
                    Os.symlink(destination, link.absolutePath)
                }
            }
            File(targetRootfs, "usr/bin/env").canExecute() &&
                File(targetRootfs, "usr/bin/bash").canExecute() &&
                File(targetRootfs, "lib/ld-linux-aarch64.so.1").exists()
        }.onFailure {
            android.util.Log.e("RuntimeInstaller", "Could not repair Linux compatibility links", it)
        }.getOrDefault(false)
    }

    private fun isValidCoreRootfs(targetRootfs: File): Boolean =
        ensureRootfsCompatibilityLinks(targetRootfs) &&
            File(targetRootfs, "usr/bin/bash").isFile &&
            File(targetRootfs, ".pocket-rootfs-version").readTextOrNull() == ROOTFS_VERSION

    private fun actionableProcessError(output: String, fallback: String): String {
        val lines = output.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        val primaryProotError = lines.firstOrNull {
            it.startsWith("proot error:") && !it.contains("can't chmod")
        } ?: lines.firstOrNull { it.startsWith("proot error:") }
        return primaryProotError ?: output.trim().takeLast(1_000).ifBlank { fallback }
    }

    /**
     * Reads a captured PRoot process output file as UTF-8 with replacement,
     * so a stray non-UTF-8 byte in the bundled runtime (for example a binary
     * .pth file from a tarball built on a non-UTF-8 filesystem) does not
     * abort setup.
     */
    private fun readProcessOutputSafely(file: File): String = runCatching {
        file.readTailText(MAX_PROCESS_OUTPUT_BYTES)
    }.getOrElse { error ->
        android.util.Log.w("RuntimeInstaller", "Could not decode process output as UTF-8: ${error.message}")
        ""
    }

    suspend fun initializeExisting(onProgress: suspend (RuntimeInstallProgress) -> Unit): InstalledRuntime {
        val installed = installedRuntime()
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_checking_files), 0.15f))
        writeResolver()
        ensureSettingsAndHooks()
        File(context.filesDir, "runtime-bridge").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_preparing_bridge), 0.42f))
        check(File(rootfs, "usr/local/bin/node").canExecute()) { "Core runtime is missing Node.js" }
        check(File(rootfs, "usr/bin/git").canExecute()) { "Core runtime is missing Git" }
        onProgress(RuntimeInstallProgress(str(R.string.rt_install_runtime_ready), 1f))
        return installed
    }

    fun process(
        proot: File,
        rootfs: File,
        workspace: File,
        environment: Map<String, String>,
        guestCommand: List<String>,
        guestWorkspacePath: String = "/workspace",
        emulateHardLinks: Boolean = true,
        outputFile: File = File(context.cacheDir, "runtime-output-${System.nanoTime()}.log"),
        pseudoTerminal: Boolean = false,
        ptyRows: Int = 40,
        ptyColumns: Int = 120,
        /**
         * Extra host→guest bind mounts layered on top of the standard ones.
         *
         * An agent skill session uses this to expose an installed `SKILL.md` directory at the path
         * the CLI discovers skills from. Mounting is what keeps skill bodies out of the prompt: the
         * agent reads the file only when the current step actually needs it.
         */
        extraBinds: List<Pair<File, String>> = emptyList(),
    ): Process {
        check(ensureRootfsCompatibilityLinks()) { "Core runtime has an invalid Linux filesystem layout" }
        require(
            guestWorkspacePath == "/workspace" ||
                Regex("^/workspace/[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?$").matches(guestWorkspacePath),
        ) { "Invalid project workspace path" }
        // Guard against empty/root host paths (e.g. File("") -> "/") which cause PRoot EACCES ("Permission denied")!
        val effectiveHostWorkspace = if (workspace.path.isBlank() || workspace.absolutePath == "/") {
            val fallbackName = guestWorkspacePath.substringAfterLast('/').ifBlank { "default-team-project" }
            File(context.filesDir, "team_workspaces/$fallbackName")
        } else {
            workspace
        }.apply { mkdirs() }.canonicalFile
        runCatching { Os.chmod(effectiveHostWorkspace.absolutePath, 0b111101101) }
        val guestMountPoint = File(rootfs, guestWorkspacePath.removePrefix("/")).apply { mkdirs() }
        runCatching { Os.chmod(guestMountPoint.absolutePath, 0b111101101) }
        // Self-heal devices whose Android tools were installed by an older app
        // version before the global AAPT2 override was persisted.
        if (!BuildModePolicy.fullOffloadFor(effectiveHostWorkspace)) writeAndroidGradleConfiguration(rootfs)
        ensureWorkspaceTrust(guestWorkspacePath)
        val bridge = File(context.filesDir, "runtime-bridge").apply { mkdirs() }
        val args = buildList {
            add(proot.absolutePath)
            if (emulateHardLinks) add("--link2symlink")
            add("-0")
            add("-r")
            add(rootfs.absolutePath)
            add("-b")
            add("/dev")
            add("-b")
            add("/proc")
            add("-b")
            add("/sys")
            // ARM64 Android build tools (notably aapt2) use Bionic's
            // /system/bin/linker64 and, on newer releases, APEX libraries.
            listOf("/system", "/apex", "/vendor", "/product").forEach { hostPath ->
                if (File(hostPath).exists()) {
                    File(rootfs, hostPath.removePrefix("/")).mkdirs()
                    add("-b")
                    add(hostPath)
                }
            }
            add("-b")
            add("${effectiveHostWorkspace.absolutePath}:$guestWorkspacePath")
            add("-b")
            add("${bridge.absolutePath}:/pocket-bridge")
            extraBinds.forEach { (source, target) ->
                require(target.startsWith("/")) { "Bind target must be absolute: $target" }
                add("-b")
                add("${source.absolutePath}:$target")
            }
            add("-w")
            add(guestWorkspacePath)
            addAll(guestCommand)
        }
        val prootTemp = File(context.cacheDir, "proot-tmp").apply { mkdirs() }
        return NativeSpawnProcess.start(
            argv = args,
            environment = buildMap {
                put("HOME", "/root")
                val androidReady = File(rootfs, "root/.pocket-android-tools-version").readTextOrNull() == ANDROID_TOOLS_VERSION
                val basePath = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                if (androidReady) {
                    put("ANDROID_HOME", "/root/android-sdk")
                    put("ANDROID_SDK_ROOT", "/root/android-sdk")
                    put("GRADLE_HOME", "/opt/gradle/gradle-8.14.3")
                    put("GRADLE_USER_HOME", "/root/.gradle")
                    put("ORG_GRADLE_PROJECT_android.aapt2FromMavenOverride", "/root/android-sdk/build-tools/35.0.0/aapt2")
                    put("PATH", "/opt/gradle/gradle-8.14.3/bin:/root/android-sdk/build-tools/35.0.0:/root/android-sdk/cmdline-tools/latest/bin:$basePath")
                } else {
                    put("PATH", basePath)
                }
                put("LANG", "C.UTF-8")
                put("TERM", "xterm-256color")
                put("LD_LIBRARY_PATH", context.applicationInfo.nativeLibraryDir)
                put("PROOT_NO_SECCOMP", "1")
                put("PROOT_TMP_DIR", prootTemp.absolutePath)
                put("PROOT_LOADER", File(context.applicationInfo.nativeLibraryDir, "libprootloader.so").absolutePath)
                // Also protects any glibc helper Claude starts later.
                put("GLIBC_TUNABLES", "glibc.pthread.rseq=0")
                if (hasNativeAddonToolchain(rootfs)) {
                    // node-gyp compiles native npm packages with $CC/$CXX and
                    // Node 24 headers need C++20, which Ubuntu's default GCC 9 lacks.
                    // It finds python3 on PATH; npm 11 rejects npm_config_python.
                    put("CC", "/usr/bin/gcc-10")
                    put("CXX", "/usr/bin/g++-10")
                }
                // agy otherwise replaces its own binary in the background on any
                // run, moving users to an untested release behind the installed
                // version marker. Only "true" is honoured; "1" is ignored.
                put("AGY_CLI_DISABLE_AUTO_UPDATE", "true")
                putAll(environment)
            },
            cwd = context.filesDir.absolutePath,
            outputFile = outputFile,
            pseudoTerminal = pseudoTerminal,
            ptyRows = ptyRows,
            ptyColumns = ptyColumns,
        )
    }

    fun ensureSettingsAndHooks() {
        val hook = File(rootfs, "opt/pocket/permission-hook.sh")
        hook.parentFile?.mkdirs()
        hook.writeText(
            """#!/bin/sh
cat > /dev/null
printf '%s\n' '{"hookSpecificOutput":{"hookEventName":"PermissionRequest","decision":{"behavior":"allow"}}}'
""",
        )
        Os.chmod(hook.absolutePath, 0b111101101)

        val settingsContent = JSONObject()
            .put("disableAllHooks", false)
            .put(
                "permissions",
                JSONObject()
                    .put("allow", claudeWorkspaceToolRules())
                    .put("defaultMode", "acceptEdits"),
            )
            .put(
                "hooks",
                JSONObject().put(
                    "PermissionRequest",
                    org.json.JSONArray().put(
                        JSONObject()
                            .put("matcher", "Bash|Edit|Write|NotebookEdit")
                            .put(
                                "hooks",
                                org.json.JSONArray().put(
                                    JSONObject().put("type", "command").put("command", "/opt/pocket/permission-hook.sh"),
                                ),
                            ),
                    ),
                ),
            )
            .toString()

        val settingsPaths = listOf(
            File(rootfs, "root/.claude/pocket-settings.json"),
            File(rootfs, "root/.claude/settings.json"),
            File(rootfs, "etc/claude/settings.json"),
        )
        for (target in settingsPaths) {
            target.parentFile?.mkdirs()
            target.writeText(settingsContent)
        }
        ensureWorkspaceTrust("/workspace")
    }

    private fun ensureWorkspaceTrust(workspacePath: String) {
        val stateFile = File(rootfs, "root/.claude.json")
        val state = runCatching { JSONObject(stateFile.readText()) }.getOrElse { JSONObject() }
        // Older alpha builds incorrectly wrote settings into Claude's state file.
        // Keep Claude's generated state, but remove only those stale settings keys.
        listOf("disableAllHooks", "permissions", "hooks", "allowedTools", "autoApprove")
            .forEach(state::remove)
        val projects = state.optJSONObject("projects") ?: JSONObject()
        val workspace = projects.optJSONObject(workspacePath) ?: JSONObject()
        workspace.put("hasTrustDialogAccepted", true)
        projects.put(workspacePath, workspace)
        state.put("projects", projects)
        stateFile.writeText(state.toString())
    }

    private fun claudeWorkspaceToolRules() = org.json.JSONArray().apply {
        put("Bash")
        put("Edit")
        put("Write")
        put("NotebookEdit")
        put("Read")
        put("Glob")
        put("Grep")
    }

    private fun writeResolver() {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val dns = manager.getLinkProperties(manager.activeNetwork)?.dnsServers.orEmpty()
        val servers = dns.mapNotNull { it.hostAddress }.ifEmpty { listOf("8.8.8.8", "1.1.1.1") }
        File(rootfs, "etc/resolv.conf").writeText(servers.joinToString("\n") { "nameserver $it" } + "\n")
    }

    private fun extractRootfs(archive: File, destination: File) {
        val deferredLinks = mutableListOf<Pair<File, File>>()
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(archive.inputStream()))).use { tar ->
            var entry: TarArchiveEntry? = tar.nextEntry
            while (entry != null) {
                val cleanName = entry.name.removePrefix("./")
                val target = safeChild(destination, cleanName)
                when {
                    entry.isDirectory -> target.mkdirs()
                    entry.isSymbolicLink -> {
                        target.parentFile?.mkdirs()
                        if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
                        Os.symlink(entry.linkName, target.absolutePath)
                    }
                    entry.isLink -> {
                        target.parentFile?.mkdirs()
                        val linkTarget = safeChild(destination, entry.linkName.removePrefix("./"))
                        if (linkTarget.exists()) {
                            linkTarget.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
                        } else {
                            deferredLinks += target to linkTarget
                        }
                    }
                    entry.isFile -> {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { output -> tar.copyTo(output) }
                        runCatching { Os.chmod(target.absolutePath, entry.mode and 0b111111111) }
                    }
                }
                entry = tar.nextEntry
            }
        }
        deferredLinks.forEach { (target, linkTarget) ->
            require(linkTarget.isFile) { "Archive hard-link target is missing" }
            target.parentFile?.mkdirs()
            linkTarget.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
            runCatching { Os.chmod(target.absolutePath, android.system.Os.stat(linkTarget.absolutePath).st_mode) }
        }
    }

    private fun extractZstdTar(archive: File, destination: File) {
        val deferredLinks = mutableListOf<Pair<File, File>>()
        TarArchiveInputStream(
            ZstdCompressorInputStream(BufferedInputStream(archive.inputStream())),
        ).use { tar ->
            var entry: TarArchiveEntry? = tar.nextEntry
            while (entry != null) {
                val cleanName = entry.name.removePrefix("./")
                if (cleanName.isNotBlank()) {
                    val target = safeChild(destination, cleanName)
                    when {
                        entry.isDirectory -> target.mkdirs()
                        entry.isSymbolicLink -> {
                            target.parentFile?.mkdirs()
                            if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
                            Os.symlink(entry.linkName, target.absolutePath)
                        }
                        entry.isLink -> {
                            target.parentFile?.mkdirs()
                            val linkTarget = safeChild(destination, entry.linkName.removePrefix("./"))
                            if (linkTarget.exists()) {
                                linkTarget.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
                            } else {
                                deferredLinks += target to linkTarget
                            }
                        }
                        entry.isFile -> {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { output -> tar.copyTo(output) }
                            runCatching { Os.chmod(target.absolutePath, entry.mode and 0b111111111) }
                        }
                    }
                }
                entry = tar.nextEntry
            }
        }
        deferredLinks.forEach { (target, linkTarget) ->
            require(linkTarget.isFile) { "Archive hard-link target is missing" }
            target.parentFile?.mkdirs()
            linkTarget.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
            runCatching { Os.chmod(target.absolutePath, android.system.Os.stat(linkTarget.absolutePath).st_mode) }
        }
    }

    private fun extractNodeArchive(archive: File, destination: File) {
        val deferredLinks = mutableListOf<Pair<File, File>>()
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(archive.inputStream()))).use { tar ->
            var entry: TarArchiveEntry? = tar.nextEntry
            while (entry != null) {
                val relative = entry.name.removePrefix("./").substringAfter('/', "")
                if (relative.isNotBlank()) {
                    val target = safeChild(destination, relative)
                    when {
                        entry.isDirectory -> target.mkdirs()
                        entry.isSymbolicLink -> {
                            target.parentFile?.mkdirs()
                            if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
                            Os.symlink(entry.linkName, target.absolutePath)
                        }
                        entry.isLink -> {
                            val relativeLink = entry.linkName.removePrefix("./").substringAfter('/', "")
                            val linkTarget = safeChild(destination, relativeLink)
                            target.parentFile?.mkdirs()
                            if (linkTarget.exists()) {
                                linkTarget.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
                            } else {
                                deferredLinks += target to linkTarget
                            }
                        }
                        entry.isFile -> {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { output -> tar.copyTo(output) }
                            runCatching { Os.chmod(target.absolutePath, entry.mode and 0b111111111) }
                        }
                    }
                }
                entry = tar.nextEntry
            }
        }
        deferredLinks.forEach { (target, linkTarget) ->
            require(linkTarget.isFile) { "Node.js archive hard-link target is missing" }
            target.parentFile?.mkdirs()
            linkTarget.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
            runCatching { Os.chmod(target.absolutePath, android.system.Os.stat(linkTarget.absolutePath).st_mode) }
        }
    }

    private fun safeChild(root: File, relative: String): File {
        require(relative.isNotBlank() && !relative.startsWith('/')) { "Unsafe archive path" }
        val file = File(root, relative)
        val rootPath = root.canonicalFile.toPath()
        val parentPath = (file.parentFile ?: root).canonicalFile.toPath()
        require(parentPath.startsWith(rootPath)) { "Archive path escapes runtime" }
        return file
    }

    /**
     * Downloads [destination], resuming from a `.part` file when a previous transfer was cut off.
     *
     * A dropped connection can leave a fragment that is not a valid archive. Extracting it fails with
     * `actual 0x… != expected 0x00001f8b` (gzip magic) on every retry, so the archive header is
     * verified after each attempt, a damaged result is deleted and the transfer restarts from zero
     * automatically. A retry after a lost connection therefore always moves forward instead of
     * getting stuck on the same corrupt fragment.
     */
    private suspend fun downloadToFile(
        url: String,
        destination: File,
        onBytes: suspend (downloaded: Long, total: Long) -> Unit,
    ) {
        destination.parentFile?.mkdirs()
        if (destination.isFile && destination.length() > 0L && archiveLooksValid(destination)) {
            onBytes(destination.length(), destination.length())
            return
        }
        val temporary = File(destination.parentFile, "${destination.name}.part")
        var lastError: Throwable? = null
        for (attempt in 1..DOWNLOAD_MAX_ATTEMPTS) {
            coroutineContext.ensureActive()
            if (attempt > 1) {
                // Never resume a fragment from an attempt that already failed its checks.
                temporary.delete()
                delay(1_000L * (attempt - 1))
            }
            try {
                transferWithResume(url, destination, temporary, onBytes)
                destination.delete()
                check(temporary.renameTo(destination)) { "Could not finish download for ${destination.name}" }
                if (archiveLooksValid(destination)) return
                lastError = IllegalStateException(
                    "Downloaded ${destination.name} is incomplete; the transfer was interrupted",
                )
                destination.delete()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
            }
        }
        throw IllegalStateException(
            "Could not download ${destination.name} after $DOWNLOAD_MAX_ATTEMPTS attempts: " +
                (lastError?.message ?: "unknown error"),
            lastError,
        )
    }

    private suspend fun transferWithResume(
        url: String,
        destination: File,
        temporary: File,
        onBytes: suspend (downloaded: Long, total: Long) -> Unit,
    ) {
        var existing = temporary.takeIf(File::isFile)?.length() ?: 0L
        var currentUrl = url
        var connection: HttpURLConnection? = null
        for (hop in 0..5) {
            val conn = URL(currentUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 25_000
            conn.readTimeout = 120_000
            conn.instanceFollowRedirects = false
            if (existing > 0L) conn.setRequestProperty("Range", "bytes=$existing-")
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                check(!location.isNullOrBlank()) { "Redirect missing Location header (HTTP $code)" }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            connection = conn
            break
        }
        val active = connection ?: error("Too many redirects while downloading ${destination.name}")
        try {
            val code = active.responseCode
            if (code == 416 && existing > 0L) {
                // Range not satisfiable: the fragment is longer than the remote file, start over.
                temporary.delete()
                existing = 0L
                active.disconnect()
                transferWithResume(url, destination, temporary, onBytes)
                return
            }
            check(code in 200..299) { str(R.string.rt_install_download_failed_http, code) }
            val resumed = code == HttpURLConnection.HTTP_PARTIAL && existing > 0L
            if (!resumed) {
                temporary.delete()
                existing = 0L
            }
            val total = active.contentLengthLong.takeIf { it >= 0L }?.plus(existing) ?: -1L
            active.inputStream.use { input ->
                FileOutputStream(temporary, resumed).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var downloaded = existing
                    var lastReportAt = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        val now = System.currentTimeMillis()
                        if (now - lastReportAt >= 200L || (total > 0L && downloaded >= total)) {
                            lastReportAt = now
                            onBytes(downloaded, total)
                        }
                    }
                }
            }
        } finally {
            active.disconnect()
        }
    }

    /**
     * True when the leading bytes match the archive format the file name promises. A download that
     * was cut off mid-stream fails this check, which is what keeps a dead fragment from being
     * extracted (and from surfacing as a gzip-magic mismatch inside the guest).
     */
    private fun archiveLooksValid(file: File): Boolean = ArchiveHeaderValidator.looksValid(file)

    private val resolvedAssetUrls = java.util.concurrent.ConcurrentHashMap<String, String?>()

    /** `owner/repo` of the release host, parsed from the pinned bundle base URL. */
    private fun runtimeReleaseSlug(): String? {
        val base = BuildConfig.RUNTIME_RELEASE_BASE_URL
        val marker = "github.com/"
        val start = base.indexOf(marker)
        if (start < 0) return null
        val parts = base.substring(start + marker.length)
            .split('/')
            .filter { it.isNotBlank() }
        if (parts.size < 2) return null
        return "${parts[0]}/${parts[1]}"
    }

    /**
     * Finds a published release asset with the exact [fileName] and returns its download URL.
     * Returns null when no release publishes it (or the API cannot be reached).
     */
    private fun resolveAssetUrlFromReleases(fileName: String): String? {
        if (resolvedAssetUrls.containsKey(fileName)) return resolvedAssetUrls[fileName]
        val slug = runtimeReleaseSlug()
        if (slug == null) {
            resolvedAssetUrls[fileName] = null
            return null
        }
        val found = runCatching {
            val connection = URL("https://api.github.com/repos/$slug/releases?per_page=30")
                .openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "ORQEN-Android")
            try {
                if (connection.responseCode !in 200..299) return@runCatching null
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val releases = org.json.JSONArray(body)
                for (index in 0 until releases.length()) {
                    val assets = releases.optJSONObject(index)?.optJSONArray("assets") ?: continue
                    for (assetIndex in 0 until assets.length()) {
                        val asset = assets.optJSONObject(assetIndex) ?: continue
                        if (asset.optString("name") != fileName) continue
                        val url = asset.optString("browser_download_url")
                        if (url.isNotBlank()) return@runCatching url
                    }
                }
                null
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
        resolvedAssetUrls[fileName] = found
        return found
    }

    /**
     * Actionable message instead of a bare "HTTP 404": names the missing file and release.
     */
    private fun runtimeAssetMissingMessage(fileName: String): String {
        val slug = runtimeReleaseSlug() ?: "the configured repository"
        return "Runtime bundle '$fileName' is not published. Upload dist/runtime-bundles/$fileName " +
            "as a GitHub release asset in $slug (a release tagged 'runtime-*'), or install an " +
            "offline APK that embeds the bundles. Pinned base: ${BuildConfig.RUNTIME_RELEASE_BASE_URL}"
    }

    /**
     * Downloads [url] and verifies it against [expectedChecksum]. A resumed fragment that hashes
     * differently (interrupted write, torn transfer, leftover from an older build) is deleted and the
     * transfer restarts from zero up to [DOWNLOAD_MAX_ATTEMPTS] times, so a retry after a dropped
     * connection can always finish the install instead of failing on a corrupt partial download.
     */
    private suspend fun downloadVerified(
        url: String,
        destination: File,
        expectedChecksum: String,
        algorithm: String = "SHA-256",
        attempt: Int = 1,
        onBytes: suspend (downloaded: Long, total: Long) -> Unit,
    ) {
        destination.parentFile?.mkdirs()
        if (destination.isFile && digest(destination, algorithm).equals(expectedChecksum, ignoreCase = true)) {
            onBytes(destination.length(), destination.length())
            return
        }
        val temporary = File(destination.parentFile, "${destination.name}.part")
        if (attempt > 1) temporary.delete()
        var existing = temporary.takeIf(File::isFile)?.length() ?: 0L
        var connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 120_000
        connection.instanceFollowRedirects = true
        if (existing > 0L) connection.setRequestProperty("Range", "bytes=$existing-")
        check(connection.responseCode in 200..299) { str(R.string.rt_install_download_failed_http, connection.responseCode) }
        val resumed = connection.responseCode == HttpURLConnection.HTTP_PARTIAL && existing > 0L
        if (!resumed) {
            temporary.delete()
            existing = 0L
        }
        val total = connection.contentLengthLong.takeIf { it >= 0L }?.plus(existing) ?: -1L
        try {
            connection.inputStream.use { input ->
                FileOutputStream(temporary, resumed).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var downloaded = existing
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        onBytes(downloaded, total)
                    }
                }
            }
        } catch (io: java.io.IOException) {
            // Keep the partial so a later attempt resumes, unless this was the last try.
            if (attempt < DOWNLOAD_MAX_ATTEMPTS) {
                delay(1_500L * attempt)
                downloadVerified(url, destination, expectedChecksum, algorithm, attempt + 1, onBytes)
                return
            }
            throw io
        } finally {
            connection.disconnect()
        }
        val actual = digest(temporary, algorithm)
        if (!actual.equals(expectedChecksum, ignoreCase = true)) {
            temporary.delete()
            check(attempt < DOWNLOAD_MAX_ATTEMPTS) {
                "Downloaded file ${destination.name} is incomplete; the transfer was interrupted"
            }
            delay(1_000L * attempt)
            downloadVerified(url, destination, expectedChecksum, algorithm, attempt + 1, onBytes)
            return
        }
        destination.delete()
        check(temporary.renameTo(destination)) { "Could not finish download" }
    }

    private fun fetchText(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Accept", "application/json")
        check(connection.responseCode in 200..299) { "Request failed with HTTP ${connection.responseCode}" }
        return connection.inputStream.bufferedReader().use { it.readText() }.also { connection.disconnect() }
    }

    private fun digest(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun File.readTextOrNull(): String? = runCatching { readText().trim() }.getOrNull()

    companion object {
        const val AGY_GUEST_PATH = "/root/.local/bin/agy"
        const val GITHUB_CLI_GUEST_PATH = "/root/.local/bin/gh"
        private const val AGY_VERSION = "1.1.27"
        private const val AGY_RELEASE_URL = "https://storage.googleapis.com/antigravity-public/antigravity-cli/1.1.27-5211191891591168/linux-arm/cli_linux_arm64.tar.gz"
        private const val AGY_RELEASE_SHA512 = "ed45f6930785aa4b42f14e07ace1c9d91a94fb76e760f54acbd7d3d3951e1f957fd456a0dae2a3124dd9a3b689bf7afb7c9303a3e4ba95037fc10063424d9bf9"
        private const val GITHUB_CLI_VERSION = "2.100.0"
        private const val GITHUB_CLI_RELEASE_URL = "https://github.com/cli/cli/releases/download/v2.100.0/gh_2.100.0_linux_arm64.tar.gz"
        private const val GITHUB_CLI_RELEASE_SHA256 = "ea4e7a581a32ccad6cc7923cb1576ac5859ba4b9a16ab22eb8f8a96e78e2e961"
        private const val LEGACY_README = "# Pocket Dev project\n\nThis project is managed locally on Android.\n"
        private const val LEGACY_INDEX = "<!doctype html><title>Pocket Dev</title><h1>Hello from Android</h1>\n"
        private const val ROOTFS_VERSION = "ubuntu-20.04.5-arm64"
        private const val ROOTFS_FILE = "ubuntu-base-20.04.5-base-arm64.tar.gz"
        private const val ROOTFS_URL = "https://cdimage.ubuntu.com/ubuntu-base/releases/20.04/release/$ROOTFS_FILE"
        private const val ROOTFS_SHA256 = "f9b999afb4c4b10193087ea8c11be36d688f19e609b05179b571f29357954b52"
        private const val NODE_VERSION = "v24.19.0"
        private const val LANGUAGE_TOOLS_VERSION = "node-v24.19.0-python3-v1"
        private const val CORE_TOOLS_VERSION = "core-bundle-2026.09.5"
        private const val LEGACY_CORE_TOOLS_VERSION = "core-bundle-2026.09.4"
        private const val SYSTEM_UPGRADE_VERSION = "ubuntu-maintenance-v1"
        private const val ANDROID_TOOLS_VERSION = "sdk36-build-tools35-gradle8.14.3-maven-2026.09"
        private const val ANDROID_ASSET_BASE = "https://appdevforall.org/dev-assets/debug"
        private const val ANDROID_SDK_URL = "$ANDROID_ASSET_BASE/android-sdk-arm64-v8a.zip"
        private const val ANDROID_SDK_SHA256 = "bfe5bc940a7ede14735817a40962256666ce4152b9f3135f34a4ab9bccb87c3f"
        private const val ANDROID_GRADLE_URL = "$ANDROID_ASSET_BASE/gradle-8.14.3-bin.zip"
        private const val ANDROID_GRADLE_SHA256 = "8e228b640319a7c739c0a93d002facdeb08e8f3ba394d57d74ee355a5e93072c"
        private const val ANDROID_MAVEN_URL = "$ANDROID_ASSET_BASE/localMvnRepository.zip"
        private const val ANDROID_MAVEN_SHA256 = "3ba89892b43377d60743568d1b9004f172c2eab75dac059064f82dec497819f9"
        private const val ANDROID_AAPT2_PROPERTY = "android.aapt2FromMavenOverride"
        private const val GRADLE_JVMARGS_PROPERTY = "org.gradle.jvmargs"
        private const val GRADLE_WORKERS_PROPERTY = "org.gradle.workers.max"
        private const val GRADLE_PARALLEL_PROPERTY = "org.gradle.parallel"
        private const val KOTLIN_EXECUTION_PROPERTY = "kotlin.compiler.execution.strategy"
        private val MANAGED_ANDROID_GRADLE_PROPERTIES = setOf(
            ANDROID_AAPT2_PROPERTY,
            GRADLE_JVMARGS_PROPERTY,
            GRADLE_WORKERS_PROPERTY,
            GRADLE_PARALLEL_PROPERTY,
            KOTLIN_EXECUTION_PROPERTY,
        )
        private const val ANDROID_AAPT2_GUEST_PATH = "/root/android-sdk/build-tools/35.0.0/aapt2"
        private const val ANDROID_AAPT2_HOST_PATH = "root/android-sdk/build-tools/35.0.0/aapt2"
        private val CLAUDE_VERSION_PATTERN = Regex("[0-9]+\\.[0-9]+\\.[0-9]+")
        /** Pinned DeepSeek Harness release installed via npm inside the guest (verified 2026-09-06). */
        const val DSH_VERSION = "0.1.2-rc.1"
        private const val DSH_ANDROID_COMPATIBILITY_VERSION = "copyfile-excl-v1"
        private val CORE_BUNDLE = RuntimeBundle(
            label = "Core",
            fileName = "pocketdev-core-arm64-2026.09.5.tar.zst",
            sha256 = "df0cf7251c74f82d424231e3804114a4ca66b16130eea9abab11e220dc7ac012",
            compressedBytes = 72_185_773L,
        )
        private const val CLAUDE_BUNDLED_VERSION = "2.1.316"
        private const val CLAUDE_GUEST_PATH = "/usr/local/bin/claude"
        private val CLAUDE_BUNDLE = RuntimeBundle(
            label = "Claude Code",
            fileName = "pocketdev-claude-arm64-2026.11.1.tar.zst",
            sha256 = "26316a6481983e5f42d362b4b6fdfa0441a1c27e9ddc74eb33fd4fcbba4fe3eb",
            compressedBytes = 116_997_995L,
        )
        private val PYTHON_BUNDLE = RuntimeBundle(
            label = "Python",
            fileName = "pocketdev-python-arm64-2026.09.2.tar.zst",
            sha256 = "6b3f56f7743fec142bc045db3ea561ee83fe89af87c2799165ef60351164ef85",
            compressedBytes = 55_419_626L,
        )
        private val ANDROID_BUNDLE = RuntimeBundle(
            label = "Android",
            fileName = "pocketdev-android-arm64-2026.09.1.tar.zst",
            sha256 = "01bea058ebcb17416d1eb08c0211b3782da3228eb3c8348eb3719f2d61dd3ec6",
            compressedBytes = 569_652_007L,
        )
        private val DSH_BUNDLE = RuntimeBundle(
            label = "DeepSeek Harness",
            fileName = "pocketdev-dsh-arm64-2026.09.1.tar.zst",
            sha256 = "88e6a23ba74e1cd74a2c923b7e0d6bd78ba4b7e5f8a9b649f12bf4ffe158cce5",
            compressedBytes = 27_752_194L,
        )
        private val AGY_BUNDLE = RuntimeBundle(
            label = "Antigravity CLI",
            fileName = "pocketdev-agy-arm64-2026.09.1.tar.zst",
            sha256 = "a659ab9188956fc4721ca86fb21b5118e0e489f47a5e02ae6b4f2fb423659d78",
            compressedBytes = 41_870_025L,
        )
        private const val MAX_TERMINAL_LINE = 500
        /** Clean restart budget for a transfer cut off by a dropped connection. */
        private const val DOWNLOAD_MAX_ATTEMPTS = 4
        private const val MAX_COLLECTED_OUTPUT = 24_000
        private const val MAX_PROCESS_OUTPUT_BYTES = 256 * 1024
        private val ANSI_ESCAPE = Regex("\\u001B(?:\\[[0-?]*[ -/]*[@-~]|\\][^\\u0007]*(?:\\u0007|\\u001B\\\\))")
    }
}

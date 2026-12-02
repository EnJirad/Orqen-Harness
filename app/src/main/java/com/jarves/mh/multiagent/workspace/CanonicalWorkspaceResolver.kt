package com.jarves.mh.multiagent.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File

/**
 * Canonical binding between an Android host workspace directory and its PRoot Linux guest mount.
 * Every subsystem (agents, terminal, editor, file browser, preview, Git) must resolve through
 * this contract so no split-brain directories (project.id vs project.slug vs cache) can occur.
 */
data class CanonicalWorkspace(
    val projectId: String,
    val hostDir: File,
    val guestSlug: String,
    val guestMountPath: String,
)

data class RemoteArtifactFile(
    val relativePath: String,
    val content: ByteArray,
)

data class RemoteArtifactApplyResult(
    val appliedPaths: List<String>,
    val rejectedPaths: Map<String, String>,
) {
    val allSucceeded: Boolean get() = rejectedPaths.isEmpty()
}

object CanonicalWorkspaceResolver {

    const val TEAM_WORKSPACES_ROOT_NAME: String = "team_workspaces"
    private val PROOT_SLUG_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?$")

    /**
     * Produces a PRoot-valid guest slug matching RuntimeInstaller.process() validation.
     */
    fun sanitizeGuestSlug(rawSlug: String): String {
        val cleaned = rawSlug
            .trim()
            .lowercase()
            .replace(Regex("[^a-z0-9-]"), "-")
            .replace(Regex("-+"), "-")
            .trim('-')
            .take(60)
            .ifBlank { "team-project" }
        return if (PROOT_SLUG_REGEX.matches(cleaned)) cleaned else "team-project"
    }

    /**
     * Sanitizes a projectId for safe directory naming without losing uniqueness.
     */
    fun sanitizeProjectDirId(projectId: String): String {
        val cleaned = projectId
            .trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .trim('.', '-', '_')
        require(cleaned.isNotBlank() && cleaned != "." && cleaned != "..") {
            "Invalid projectId for workspace resolution: '$projectId'"
        }
        return cleaned
    }

    /**
     * Resolves the single canonical local workspace directory for a team project.
     * Always anchored at `<appFilesDir>/team_workspaces/<projectId>`.
     */
    fun resolveForProject(
        appFilesDir: File,
        projectId: String,
        projectSlug: String = projectId,
        ensureCreated: Boolean = true,
    ): CanonicalWorkspace {
        val safeId = sanitizeProjectDirId(projectId)
        val guestSlug = sanitizeGuestSlug(projectSlug.ifBlank { safeId })
        val rawDir = File(File(appFilesDir, TEAM_WORKSPACES_ROOT_NAME), safeId)
        if (ensureCreated) {
            rawDir.mkdirs()
        }
        val canonicalHost = rawDir.canonicalFile
        return CanonicalWorkspace(
            projectId = safeId,
            hostDir = canonicalHost,
            guestSlug = guestSlug,
            guestMountPath = "/workspace/$guestSlug",
        )
    }

    /**
     * Resolves a caller-supplied host directory while self-healing bogus/empty/guest paths
     * (`/`, blank, `/workspace/...`) back to the canonical `team_workspaces/<projectId>` directory
     * instead of creating a duplicate `team_workspaces/<slug>` directory.
     */
    fun resolveSafeHostWorkspace(
        appFilesDir: File,
        requestedDir: File,
        projectId: String?,
        projectSlug: String,
    ): CanonicalWorkspace {
        val guestSlug = sanitizeGuestSlug(projectSlug.ifBlank { projectId.orEmpty() })
        val fallbackKey = projectId?.takeIf { it.isNotBlank() }
            ?.let { runCatching { sanitizeProjectDirId(it) }.getOrNull() }
            ?: guestSlug

        val rawPath = requestedDir.path.trim()
        val isBogusRoot = rawPath.isBlank() ||
            requestedDir.absolutePath == "/" ||
            rawPath == "/workspace" ||
            rawPath.startsWith("/workspace/")

        val candidate = if (isBogusRoot) {
            File(File(appFilesDir, TEAM_WORKSPACES_ROOT_NAME), fallbackKey)
        } else {
            requestedDir
        }
        candidate.mkdirs()
        val resolvedHost = if (candidate.isDirectory && candidate.canRead() && candidate.canWrite()) {
            candidate.canonicalFile
        } else {
            File(File(appFilesDir, TEAM_WORKSPACES_ROOT_NAME), fallbackKey)
                .apply { mkdirs() }
                .canonicalFile
        }
        val effectiveProjectId = projectId?.takeIf { it.isNotBlank() } ?: resolvedHost.name
        return CanonicalWorkspace(
            projectId = effectiveProjectId,
            hostDir = resolvedHost,
            guestSlug = guestSlug,
            guestMountPath = "/workspace/$guestSlug",
        )
    }

    /**
     * Verifies two File references resolve to the exact same canonical local workspace.
     */
    fun isSameCanonicalWorkspace(dirA: File, dirB: File): Boolean = runCatching {
        dirA.canonicalFile.toPath() == dirB.canonicalFile.toPath()
    }.getOrDefault(false)

    /**
     * Translates an Android host file inside [workspace.hostDir] to its PRoot guest path
     * (`/workspace/<guestSlug>/<relativePath>`). Returns null if outside workspace root.
     */
    fun hostFileToGuestPath(workspace: CanonicalWorkspace, hostFile: File): String? {
        val rootCanonical = workspace.hostDir.canonicalFile
        val targetCanonical = hostFile.canonicalFile
        if (!WorkspacePathValidator.isPathInsideRoot(rootCanonical, targetCanonical.absolutePath)) {
            return null
        }
        val rel = runCatching { targetCanonical.relativeTo(rootCanonical).path }.getOrNull() ?: return null
        val normalizedRel = rel.replace('\\', '/').trim('/')
        return if (normalizedRel.isEmpty()) {
            workspace.guestMountPath
        } else {
            "${workspace.guestMountPath}/$normalizedRel"
        }
    }

    /**
     * Translates a PRoot guest path (`/workspace/<guestSlug>/...` or relative path) back to
     * its canonical Android host [File]. Returns null if path traversal or outside mount.
     */
    fun guestPathToHostFile(workspace: CanonicalWorkspace, guestPath: String): File? {
        val normalized = guestPath.trim().replace('\\', '/')
        if (normalized.isBlank()) return null
        val rel = when {
            normalized == workspace.guestMountPath -> ""
            normalized.startsWith("${workspace.guestMountPath}/") ->
                normalized.removePrefix("${workspace.guestMountPath}/")
            !normalized.startsWith("/") -> normalized
            else -> return null
        }
        if (rel.isEmpty()) return workspace.hostDir.canonicalFile
        if (!WorkspacePathValidator.isPathInsideRoot(workspace.hostDir, rel)) return null
        return File(workspace.hostDir, rel).canonicalFile
    }

    /**
     * Safely transfers and atomically applies Remote Execution output artifacts into the local
     * canonical workspace so the Files tab, editor, and Git always inspect real local files.
     */
    fun applyRemoteArtifacts(
        workspace: CanonicalWorkspace,
        artifacts: List<RemoteArtifactFile>,
        allowGitMetadataOverwrite: Boolean = false,
    ): RemoteArtifactApplyResult {
        val applied = mutableListOf<String>()
        val rejected = linkedMapOf<String, String>()
        for (artifact in artifacts) {
            val cleanRel = artifact.relativePath.trim().replace('\\', '/').removePrefix("/")
            if (cleanRel.isBlank()) {
                rejected[artifact.relativePath] = "Blank artifact path"
                continue
            }
            if (!allowGitMetadataOverwrite && (cleanRel == ".git" || cleanRel.startsWith(".git/"))) {
                rejected[cleanRel] = "Refusing to overwrite .git metadata from remote artifact"
                continue
            }
            if (!WorkspacePathValidator.isPathInsideRoot(workspace.hostDir, cleanRel)) {
                rejected[cleanRel] = "Path traversal outside canonical workspace blocked"
                continue
            }
            val result = runCatching {
                WorkspaceAtomicIo.writeBytesAtomic(workspace.hostDir, cleanRel, artifact.content)
            }
            if (result.isSuccess) {
                applied += cleanRel
            } else {
                rejected[cleanRel] = result.exceptionOrNull()?.message ?: "Write failed"
            }
        }
        return RemoteArtifactApplyResult(
            appliedPaths = applied,
            rejectedPaths = rejected,
        )
    }
}

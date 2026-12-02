package com.jarves.mh.multiagent.ui.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import com.jarves.mh.multiagent.workspace.WorkspaceAtomicIo
import java.io.File

data class WorkspaceFileNode(
    val file: File,
    val relPath: String,
    val name: String,
    val isDirectory: Boolean,
    val depth: Int,
    val childCount: Int,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class WorkspaceTreeSnapshot(
    val nodes: List<WorkspaceFileNode>,
    val totalEntryCount: Int,
    val hasMore: Boolean,
    val prunedExpandedDirs: List<String>,
    val scannedAtMs: Long,
)

/**
 * Disk-backed file tree loader, full-workspace signature calculator, and deep search helper.
 *
 * Removes the legacy 400-file/entry ceiling from both workspace fingerprinting and file browsing,
 * while keeping UI memory bounded via lazy directory expansion and incremental pagination.
 */
object WorkspaceFileTreeLoader {
    const val DEFAULT_PAGE_SIZE: Int = 200
    const val MAX_TREE_DEPTH: Int = 32

    fun resolveRelativePath(workspaceDir: File, file: File): String {
        val rootCanonical = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        val fileCanonical = runCatching { file.canonicalFile }.getOrDefault(file)
        val rel = runCatching { fileCanonical.relativeTo(rootCanonical).path }.getOrElse {
            file.path.removePrefix(workspaceDir.path).trimStart('/', '\\')
        }
        return rel.replace('\\', '/').trimStart('/')
    }

    /**
     * Computes a deterministic 64-bit signature across ALL non-ignored files and directories in
     * [workspaceDir] up to [maxDepth], with NO arbitrary file count limit.
     */
    fun computeFullWorkspaceSignature(
        workspaceDir: File,
        ignoredDirs: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_DIRS,
        ignoredFiles: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_FILES,
        maxDepth: Int = MAX_TREE_DEPTH,
    ): Long {
        val root = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        if (!root.isDirectory) return 0L

        var hash = 1125899906842597L
        var count = 0

        fun visit(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val children = dir.listFiles()
                ?.filter { !shouldIgnoreEntry(it, ignoredDirs, ignoredFiles) }
                ?.sortedBy { it.name }
                ?: return

            for (child in children) {
                val rel = resolveRelativePath(root, child)
                val isDir = child.isDirectory
                hash = 31L * hash + rel.hashCode()
                hash = 31L * hash + (if (isDir) 1L else 2L)
                hash = 31L * hash + (if (isDir) 0L else child.length())
                hash = 31L * hash + child.lastModified()
                count++
                if (isDir) {
                    visit(child, depth + 1)
                }
            }
        }

        visit(root, 0)
        return hash xor (count.toLong() shl 17) xor count.toLong()
    }

    /**
     * Loads the visible tree for [workspaceDir] with only [expandedDirs] expanded.
     * Supports workspaces with >400 entries via [visibleLimit] pagination while returning the
     * exact [WorkspaceTreeSnapshot.totalEntryCount] across all currently expanded directories.
     */
    fun loadVisibleTree(
        workspaceDir: File,
        expandedDirs: List<String>,
        visibleLimit: Int = DEFAULT_PAGE_SIZE,
        ignoredDirs: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_DIRS,
        ignoredFiles: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_FILES,
        maxDepth: Int = MAX_TREE_DEPTH,
    ): WorkspaceTreeSnapshot {
        val root = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        if (!root.isDirectory) {
            return WorkspaceTreeSnapshot(
                nodes = emptyList(),
                totalEntryCount = 0,
                hasMore = false,
                prunedExpandedDirs = emptyList(),
                scannedAtMs = System.currentTimeMillis(),
            )
        }

        val effectiveLimit = visibleLimit.coerceAtLeast(1)
        val validExpanded = expandedDirs.distinct().filter { rel ->
            rel.isNotBlank() &&
                WorkspacePathValidator.isPathInsideRoot(root, rel) &&
                File(root, rel).isDirectory
        }
        val expandedSet = validExpanded.toSet()

        val nodes = ArrayList<WorkspaceFileNode>(minOf(effectiveLimit, 256))
        var totalVisibleCount = 0

        fun collect(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val children = dir.listFiles()
                ?.filter { !shouldIgnoreEntry(it, ignoredDirs, ignoredFiles) }
                ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                ?: return

            for (child in children) {
                val rel = resolveRelativePath(root, child)
                val isDir = child.isDirectory
                totalVisibleCount++
                if (nodes.size < effectiveLimit) {
                    val immediateChildren = if (isDir) {
                        child.listFiles()?.filter { !shouldIgnoreEntry(it, ignoredDirs, ignoredFiles) }.orEmpty()
                    } else {
                        emptyList()
                    }
                    val dirLatestMod = if (isDir) {
                        var latest = child.lastModified()
                        for (grandChild in immediateChildren) {
                            val m = grandChild.lastModified()
                            if (m > latest) latest = m
                        }
                        latest
                    } else {
                        child.lastModified()
                    }
                    nodes += WorkspaceFileNode(
                        file = child,
                        relPath = rel,
                        name = child.name,
                        isDirectory = isDir,
                        depth = depth,
                        childCount = immediateChildren.size,
                        sizeBytes = if (isDir) 0L else child.length(),
                        lastModifiedMs = dirLatestMod,
                    )
                }
                if (isDir && rel in expandedSet) {
                    collect(child, depth + 1)
                }
            }
        }

        collect(root, 0)
        return WorkspaceTreeSnapshot(
            nodes = nodes,
            totalEntryCount = totalVisibleCount,
            hasMore = totalVisibleCount > effectiveLimit,
            prunedExpandedDirs = validExpanded,
            scannedAtMs = System.currentTimeMillis(),
        )
    }

    /**
     * Recursively searches all non-ignored entries in [workspaceDir] (including collapsed
     * directories, >400 files, and >7 directory levels).
     */
    fun searchWorkspaceFiles(
        workspaceDir: File,
        query: String,
        maxResults: Int = 500,
        ignoredDirs: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_DIRS,
        ignoredFiles: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_FILES,
        maxDepth: Int = MAX_TREE_DEPTH,
    ): List<WorkspaceFileNode> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val root = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        if (!root.isDirectory) return emptyList()

        val results = mutableListOf<WorkspaceFileNode>()
        fun visit(dir: File, depth: Int) {
            if (depth > maxDepth || results.size >= maxResults) return
            val children = dir.listFiles()
                ?.filter { !shouldIgnoreEntry(it, ignoredDirs, ignoredFiles) }
                ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                ?: return

            for (child in children) {
                if (results.size >= maxResults) break
                val rel = resolveRelativePath(root, child)
                val isDir = child.isDirectory
                if (child.name.contains(q, ignoreCase = true) || rel.contains(q, ignoreCase = true)) {
                    val count = if (isDir) {
                        child.listFiles()?.count { !shouldIgnoreEntry(it, ignoredDirs, ignoredFiles) } ?: 0
                    } else {
                        0
                    }
                    results += WorkspaceFileNode(
                        file = child,
                        relPath = rel,
                        name = child.name,
                        isDirectory = isDir,
                        depth = depth,
                        childCount = count,
                        sizeBytes = if (isDir) 0L else child.length(),
                        lastModifiedMs = child.lastModified(),
                    )
                }
                if (isDir) {
                    visit(child, depth + 1)
                }
            }
        }

        visit(root, 0)
        return results
    }

    private fun shouldIgnoreEntry(
        entry: File,
        ignoredDirs: Set<String>,
        ignoredFiles: Set<String>,
    ): Boolean {
        val name = entry.name
        if (entry.isDirectory) return name in ignoredDirs
        if (name in ignoredFiles) return true
        if (name.contains(LocalWorkspaceFileWatcher.TEMP_FILE_MARKER) || WorkspaceAtomicIo.isInternalTempFile(name)) return true
        return false
    }
}

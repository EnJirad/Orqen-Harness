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
    val latestModifiedDescendantRelPath: String? = null,
)

data class DirectoryModificationSummary(
    val latestModifiedMs: Long,
    val latestModifiedRelPath: String?,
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
    const val RECENTLY_MODIFIED_WINDOW_MS: Long = 15L * 60_000L

    fun isRecentlyModified(
        lastModifiedMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = RECENTLY_MODIFIED_WINDOW_MS,
    ): Boolean {
        if (lastModifiedMs <= 0L) return false
        val diff = nowMs - lastModifiedMs
        return diff in 0L..windowMs
    }

    /**
     * Counts how many local Git-modified files live under [folderRelPath] (recursively).
     */
    fun countModifiedDescendants(
        folderRelPath: String,
        changes: List<LocalGitFileChange>,
    ): Int {
        val normalizedFolder = folderRelPath.replace('\\', '/').trim('/')
        if (normalizedFolder.isEmpty() || changes.isEmpty()) return 0
        val prefix = "$normalizedFolder/"
        return changes.count { change ->
            val p = change.relPath.replace('\\', '/').trimStart('/')
            p == normalizedFolder || p.startsWith(prefix)
        }
    }

    /**
     * Recursively computes the latest modification timestamp across [dir] and all non-ignored
     * nested descendants so top-level folders accurately reflect edits made deep inside them.
     */
    fun computeRecursiveLastModified(
        workspaceRoot: File,
        dir: File,
        ignoredDirs: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_DIRS,
        ignoredFiles: Set<String> = LocalWorkspaceFileWatcher.DEFAULT_IGNORED_FILES,
        maxDepth: Int = MAX_TREE_DEPTH,
        currentDepth: Int = 0,
        cache: MutableMap<String, DirectoryModificationSummary>? = null,
    ): DirectoryModificationSummary {
        val key = dir.path
        cache?.get(key)?.let { return it }

        var latestMs = dir.lastModified()
        var latestRel: String? = null
        if (dir.isDirectory && currentDepth < maxDepth) {
            val children = dir.listFiles()
                ?.filter { !shouldIgnoreEntry(it, ignoredDirs, ignoredFiles) }
                .orEmpty()
            for (child in children) {
                if (child.isDirectory) {
                    val nested = computeRecursiveLastModified(
                        workspaceRoot = workspaceRoot,
                        dir = child,
                        ignoredDirs = ignoredDirs,
                        ignoredFiles = ignoredFiles,
                        maxDepth = maxDepth,
                        currentDepth = currentDepth + 1,
                        cache = cache,
                    )
                    if (nested.latestModifiedMs > latestMs) {
                        latestMs = nested.latestModifiedMs
                        latestRel = nested.latestModifiedRelPath ?: resolveRelativePath(workspaceRoot, child)
                    }
                } else {
                    val m = child.lastModified()
                    if (m > latestMs) {
                        latestMs = m
                        latestRel = resolveRelativePath(workspaceRoot, child)
                    }
                }
            }
        }
        val summary = DirectoryModificationSummary(
            latestModifiedMs = latestMs,
            latestModifiedRelPath = latestRel,
        )
        cache?.put(key, summary)
        return summary
    }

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
        val dirModCache = HashMap<String, DirectoryModificationSummary>(64)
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
                    val recursiveSummary = if (isDir) {
                        computeRecursiveLastModified(
                            workspaceRoot = root,
                            dir = child,
                            ignoredDirs = ignoredDirs,
                            ignoredFiles = ignoredFiles,
                            maxDepth = maxDepth,
                            currentDepth = depth,
                            cache = dirModCache,
                        )
                    } else {
                        null
                    }
                    nodes += WorkspaceFileNode(
                        file = child,
                        relPath = rel,
                        name = child.name,
                        isDirectory = isDir,
                        depth = depth,
                        childCount = immediateChildren.size,
                        sizeBytes = if (isDir) 0L else child.length(),
                        lastModifiedMs = recursiveSummary?.latestModifiedMs ?: child.lastModified(),
                        latestModifiedDescendantRelPath = recursiveSummary?.latestModifiedRelPath,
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
        val dirModCache = HashMap<String, DirectoryModificationSummary>(32)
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
                    val recursiveSummary = if (isDir) {
                        computeRecursiveLastModified(
                            workspaceRoot = root,
                            dir = child,
                            ignoredDirs = ignoredDirs,
                            ignoredFiles = ignoredFiles,
                            maxDepth = maxDepth,
                            currentDepth = depth,
                            cache = dirModCache,
                        )
                    } else {
                        null
                    }
                    results += WorkspaceFileNode(
                        file = child,
                        relPath = rel,
                        name = child.name,
                        isDirectory = isDir,
                        depth = depth,
                        childCount = count,
                        sizeBytes = if (isDir) 0L else child.length(),
                        lastModifiedMs = recursiveSummary?.latestModifiedMs ?: child.lastModified(),
                        latestModifiedDescendantRelPath = recursiveSummary?.latestModifiedRelPath,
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

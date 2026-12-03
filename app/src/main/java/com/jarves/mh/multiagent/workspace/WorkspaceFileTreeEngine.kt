package com.jarves.mh.multiagent.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File

data class WorkspaceFileNode(
    val file: File,
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val depth: Int,
    val childCount: Int,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class WorkspaceFilePage(
    val nodes: List<WorkspaceFileNode>,
    val totalVisibleCount: Int,
    val offset: Int,
    val limit: Int,
    val hasMore: Boolean,
)

data class WorkspaceFileMeta(
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class WorkspaceSnapshot(
    val rootPath: String,
    val capturedAtMs: Long,
    val entries: Map<String, WorkspaceFileMeta>,
    val fingerprint: Long,
)

data class WorkspaceChangeDelta(
    val created: Set<String> = emptySet(),
    val modified: Set<String> = emptySet(),
    val deleted: Set<String> = emptySet(),
    val renamed: Map<String, String> = emptyMap(),
    val directoriesChanged: Set<String> = emptySet(),
) {
    val hasChanges: Boolean
        get() = created.isNotEmpty() ||
            modified.isNotEmpty() ||
            deleted.isNotEmpty() ||
            renamed.isNotEmpty() ||
            directoriesChanged.isNotEmpty()
}

/**
 * Pure, unbounded local workspace file tree & snapshot engine.
 * Removes the legacy 400-file fingerprint and browsing limits, supports deep nesting (>7 levels),
 * lazy directory listing, safe pagination for large workspaces, and exact change delta detection.
 */
object WorkspaceFileTreeEngine {

    val DEFAULT_IGNORED_NAMES: Set<String> = setOf(
        ".git",
        "node_modules",
        "build",
        ".gradle",
        ".orqen_chat.json",
    )

    const val DEFAULT_MAX_DEPTH: Int = 64
    private const val SAFETY_MAX_ENTRIES: Int = 250_000

    fun isIgnoredName(name: String, ignoredNames: Set<String> = DEFAULT_IGNORED_NAMES): Boolean {
        return name in ignoredNames || WorkspaceAtomicIo.isInternalTempFile(name)
    }

    /**
     * Captures a complete snapshot of all non-ignored files and directories inside [workspaceDir]
     * with no arbitrary 400-file truncation. Guards against symlink cycles via canonical dir tracking.
     */
    fun captureSnapshot(
        workspaceDir: File,
        ignoredNames: Set<String> = DEFAULT_IGNORED_NAMES,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): WorkspaceSnapshot {
        val now = System.currentTimeMillis()
        if (!workspaceDir.exists() || !workspaceDir.isDirectory) {
            return WorkspaceSnapshot(
                rootPath = workspaceDir.absolutePath,
                capturedAtMs = now,
                entries = emptyMap(),
                fingerprint = 0L,
            )
        }
        val canonicalRoot = workspaceDir.canonicalFile
        val entries = linkedMapOf<String, WorkspaceFileMeta>()
        val visitedDirs = hashSetOf<String>()
        var hash = 1125899906842597L

        fun scan(dir: File, depth: Int): Long {
            var maxDirMtime = dir.lastModified()
            if (depth > maxDepth || entries.size >= SAFETY_MAX_ENTRIES) return maxDirMtime
            val canonicalPath = runCatching { dir.canonicalPath }.getOrNull() ?: return maxDirMtime
            if (!visitedDirs.add(canonicalPath)) return maxDirMtime

            val children = dir.listFiles()
                ?.filter { !isIgnoredName(it.name, ignoredNames) }
                ?.sortedBy { it.name }
                ?: return maxDirMtime

            for (child in children) {
                if (entries.size >= SAFETY_MAX_ENTRIES) break
                val rel = runCatching {
                    child.relativeTo(canonicalRoot).path.replace('\\', '/')
                }.getOrNull() ?: continue
                val isDir = child.isDirectory
                val size = if (isDir) 0L else child.length()
                val rawMtime = child.lastModified()
                entries[rel] = WorkspaceFileMeta(
                    relativePath = rel,
                    isDirectory = isDir,
                    sizeBytes = size,
                    lastModifiedMs = rawMtime,
                )
                val effectiveMtime = if (isDir) {
                    val nestedMax = scan(child, depth + 1)
                    if (nestedMax > rawMtime) {
                        entries[rel] = WorkspaceFileMeta(
                            relativePath = rel,
                            isDirectory = true,
                            sizeBytes = 0L,
                            lastModifiedMs = nestedMax,
                        )
                    }
                    nestedMax
                } else {
                    rawMtime
                }
                if (effectiveMtime > maxDirMtime) {
                    maxDirMtime = effectiveMtime
                }
                hash = 31L * hash + rel.hashCode()
                hash = 31L * hash + (if (isDir) 1L else 2L)
                hash = 31L * hash + size
                hash = 31L * hash + effectiveMtime
            }
            return maxDirMtime
        }

        scan(canonicalRoot, 0)
        return WorkspaceSnapshot(
            rootPath = canonicalRoot.absolutePath,
            capturedAtMs = now,
            entries = entries,
            fingerprint = hash xor entries.size.toLong(),
        )
    }

    /**
     * Computes a full unbounded workspace fingerprint (no 400-file or depth-7 cap).
     */
    fun computeFullFingerprint(
        workspaceDir: File,
        ignoredNames: Set<String> = DEFAULT_IGNORED_NAMES,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): Long = captureSnapshot(workspaceDir, ignoredNames, maxDepth).fingerprint

    /**
     * Computes the exact file and directory delta between two workspace snapshots, including
     * rename pairing for files moved within the workspace.
     */
    fun diffSnapshots(
        previous: WorkspaceSnapshot,
        current: WorkspaceSnapshot,
    ): WorkspaceChangeDelta {
        val rawCreated = linkedSetOf<String>()
        val rawDeleted = linkedSetOf<String>()
        val modified = linkedSetOf<String>()
        val directoriesChanged = linkedSetOf<String>()

        for ((path, curMeta) in current.entries) {
            val prevMeta = previous.entries[path]
            if (prevMeta == null) {
                rawCreated += path
                parentDirOf(path)?.let { directoriesChanged += it }
                if (curMeta.isDirectory) directoriesChanged += path
            } else if (prevMeta.isDirectory != curMeta.isDirectory ||
                prevMeta.sizeBytes != curMeta.sizeBytes ||
                prevMeta.lastModifiedMs != curMeta.lastModifiedMs
            ) {
                if (curMeta.isDirectory) {
                    directoriesChanged += path
                } else {
                    modified += path
                    parentDirOf(path)?.let { directoriesChanged += it }
                }
            }
        }

        for ((path, prevMeta) in previous.entries) {
            if (path !in current.entries) {
                rawDeleted += path
                parentDirOf(path)?.let { directoriesChanged += it }
                if (prevMeta.isDirectory) directoriesChanged += path
            }
        }

        // Pair obvious single-file renames (same size and non-zero size, or same basename/mtime)
        val renamed = linkedMapOf<String, String>()
        val remainingCreated = rawCreated.toMutableSet()
        val remainingDeleted = rawDeleted.toMutableSet()

        val deletedFiles = rawDeleted.filter { previous.entries[it]?.isDirectory == false }
        val createdFiles = rawCreated.filter { current.entries[it]?.isDirectory == false }
        val matchedCreated = hashSetOf<String>()

        for (oldPath in deletedFiles) {
            val oldMeta = previous.entries[oldPath] ?: continue
            val candidate = createdFiles.firstOrNull { newPath ->
                if (newPath in matchedCreated) return@firstOrNull false
                val newMeta = current.entries[newPath] ?: return@firstOrNull false
                val sameSize = oldMeta.sizeBytes == newMeta.sizeBytes && oldMeta.sizeBytes > 0L
                val closeTime = kotlin.math.abs(oldMeta.lastModifiedMs - newMeta.lastModifiedMs) <= 2_000L
                val sameNameMovedDir = oldPath.substringAfterLast('/') == newPath.substringAfterLast('/')
                (sameSize && closeTime) || (sameSize && sameNameMovedDir)
            }
            if (candidate != null) {
                renamed[oldPath] = candidate
                matchedCreated += candidate
                remainingDeleted.remove(oldPath)
                remainingCreated.remove(candidate)
            }
        }

        return WorkspaceChangeDelta(
            created = remainingCreated,
            modified = modified,
            deleted = remainingDeleted,
            renamed = renamed,
            directoriesChanged = directoriesChanged,
        )
    }

    /**
     * Lazy listing of immediate children for a single directory inside [workspaceDir].
     */
    fun listDirectoryChildren(
        workspaceDir: File,
        relativeDirPath: String = "",
        ignoredNames: Set<String> = DEFAULT_IGNORED_NAMES,
    ): List<WorkspaceFileNode> {
        val canonicalRoot = workspaceDir.canonicalFile
        val cleanRel = relativeDirPath.trim().replace('\\', '/').trim('/')
        val targetDir = if (cleanRel.isEmpty()) {
            canonicalRoot
        } else {
            if (!WorkspacePathValidator.isPathInsideRoot(canonicalRoot, cleanRel)) return emptyList()
            File(canonicalRoot, cleanRel).canonicalFile
        }
        if (!targetDir.isDirectory) return emptyList()
        val depth = if (cleanRel.isEmpty()) 0 else cleanRel.count { it == '/' } + 1

        return targetDir.listFiles()
            ?.filter { !isIgnoredName(it.name, ignoredNames) }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?.map { child ->
                val childRel = child.relativeTo(canonicalRoot).path.replace('\\', '/')
                val isDir = child.isDirectory
                val childCount = if (isDir) {
                    child.listFiles()?.count { !isIgnoredName(it.name, ignoredNames) } ?: 0
                } else 0
                WorkspaceFileNode(
                    file = child,
                    relativePath = childRel,
                    name = child.name,
                    isDirectory = isDir,
                    depth = depth,
                    childCount = childCount,
                    sizeBytes = if (isDir) 0L else child.length(),
                    lastModifiedMs = if (isDir) {
                        computeRecursiveLastModifiedMs(child, ignoredNames)
                    } else {
                        child.lastModified()
                    },
                )
            }
            .orEmpty()
    }

    /**
     * Builds the expanded file tree with safe pagination (no arbitrary 400-file truncation).
     */
    fun listVisibleTreeNodes(
        workspaceDir: File,
        expandedDirs: Set<String>,
        ignoredNames: Set<String> = DEFAULT_IGNORED_NAMES,
        offset: Int = 0,
        limit: Int = Int.MAX_VALUE,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): WorkspaceFilePage {
        val canonicalRoot = workspaceDir.canonicalFile
        if (!canonicalRoot.isDirectory) {
            return WorkspaceFilePage(emptyList(), 0, offset.coerceAtLeast(0), limit.coerceAtLeast(0), false)
        }
        val normalizedExpanded = expandedDirs.map { it.replace('\\', '/').trim('/') }.toSet()
        val allNodes = mutableListOf<WorkspaceFileNode>()
        val visitedDirs = hashSetOf<String>()

        fun collect(dir: File, depth: Int) {
            if (depth > maxDepth || allNodes.size >= SAFETY_MAX_ENTRIES) return
            val canonicalPath = runCatching { dir.canonicalPath }.getOrNull() ?: return
            if (!visitedDirs.add(canonicalPath)) return

            val children = dir.listFiles()
                ?.filter { !isIgnoredName(it.name, ignoredNames) }
                ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                .orEmpty()

            for (child in children) {
                if (allNodes.size >= SAFETY_MAX_ENTRIES) break
                val rel = child.relativeTo(canonicalRoot).path.replace('\\', '/')
                val isDir = child.isDirectory
                val childCount = if (isDir) {
                    child.listFiles()?.count { !isIgnoredName(it.name, ignoredNames) } ?: 0
                } else 0
                allNodes += WorkspaceFileNode(
                    file = child,
                    relativePath = rel,
                    name = child.name,
                    isDirectory = isDir,
                    depth = depth,
                    childCount = childCount,
                    sizeBytes = if (isDir) 0L else child.length(),
                    lastModifiedMs = if (isDir) {
                        computeRecursiveLastModifiedMs(child, ignoredNames, maxDepth = (maxDepth - depth).coerceAtLeast(1))
                    } else {
                        child.lastModified()
                    },
                )
                if (isDir && rel in normalizedExpanded) {
                    collect(child, depth + 1)
                }
            }
        }

        collect(canonicalRoot, 0)
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceAtLeast(0)
        val paged = if (safeOffset >= allNodes.size || safeLimit == 0) {
            emptyList()
        } else {
            val endExclusive = (safeOffset.toLong() + safeLimit.toLong()).coerceAtMost(allNodes.size.toLong()).toInt()
            allNodes.subList(safeOffset, endExclusive).toList()
        }
        return WorkspaceFilePage(
            nodes = paged,
            totalVisibleCount = allNodes.size,
            offset = safeOffset,
            limit = safeLimit,
            hasMore = safeOffset + paged.size < allNodes.size,
        )
    }

    /**
     * Computes the effective latest modification timestamp of [dir] by propagating the maximum
     * `lastModified()` across all non-ignored descendant files and subdirectories.
     * Ensures top-level folders accurately show "recently modified" when deeply nested files change.
     */
    fun computeRecursiveLastModifiedMs(
        dir: File,
        ignoredNames: Set<String> = DEFAULT_IGNORED_NAMES,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): Long {
        if (!dir.exists()) return 0L
        var maxMtime = dir.lastModified()
        if (!dir.isDirectory) return maxMtime
        val visited = hashSetOf<String>()
        var scanned = 0

        fun walk(current: File, depth: Int) {
            if (depth > maxDepth || scanned >= SAFETY_MAX_ENTRIES) return
            val canonical = runCatching { current.canonicalPath }.getOrNull() ?: return
            if (!visited.add(canonical)) return
            val children = current.listFiles() ?: return
            for (child in children) {
                if (scanned >= SAFETY_MAX_ENTRIES) break
                if (isIgnoredName(child.name, ignoredNames)) continue
                scanned++
                val m = child.lastModified()
                if (m > maxMtime) maxMtime = m
                if (child.isDirectory) {
                    walk(child, depth + 1)
                }
            }
        }

        walk(dir, 0)
        return maxMtime
    }

    private fun parentDirOf(relPath: String): String? {
        val idx = relPath.lastIndexOf('/')
        return if (idx > 0) relPath.substring(0, idx) else ""
    }
}

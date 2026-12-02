package com.jarves.mh.multiagent.ui.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import com.jarves.mh.multiagent.workspace.WorkspaceAtomicIo
import java.io.Closeable
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class WatchChangeKind {
    CREATED,
    MODIFIED,
    DELETED,
    OVERFLOW,
    POLL_SYNC,
}

enum class WatcherTransportMode {
    WATCH_SERVICE_ACTIVE,
    POLLING_FALLBACK,
    STOPPED,
}

data class WorkspaceWatchEvent(
    val sequence: Long,
    val changedRelPaths: Set<String>,
    val kinds: Set<WatchChangeKind>,
    val transportMode: WatcherTransportMode,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Production recursive filesystem watcher for local ORQEN project workspaces.
 *
 * Uses `java.nio.file.WatchService` with recursive directory registration, automatic registration
 * of newly created subdirectories, burst debouncing/coalescing, ignored build/VCS directory pruning,
 * and a bounded signature-based polling fallback when `WatchService` is unavailable or exceeds
 * directory limits.
 */
class LocalWorkspaceFileWatcher(
    workspaceDir: File,
    private val ignoredDirs: Set<String> = DEFAULT_IGNORED_DIRS,
    private val ignoredFiles: Set<String> = DEFAULT_IGNORED_FILES,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val maxCoalesceMs: Long = DEFAULT_MAX_COALESCE_MS,
    private val fallbackPollIntervalMs: Long = DEFAULT_FALLBACK_POLL_MS,
    private val reconcileIntervalMs: Long = DEFAULT_RECONCILE_MS,
    private val maxWatchedDirs: Int = MAX_WATCHED_DIRS,
    private val forcePollingFallback: Boolean = false,
) : Closeable {

    companion object {
        val DEFAULT_IGNORED_DIRS: Set<String> = setOf(
            ".git",
            "node_modules",
            "build",
            ".gradle",
            ".cxx",
            "intermediates",
            ".idea",
        )
        val DEFAULT_IGNORED_FILES: Set<String> = setOf(".orqen_chat.json")
        const val TEMP_FILE_MARKER: String = ".orqen-tmp-"
        const val DEFAULT_DEBOUNCE_MS: Long = 120L
        const val DEFAULT_MAX_COALESCE_MS: Long = 400L
        const val DEFAULT_FALLBACK_POLL_MS: Long = 3_000L
        const val DEFAULT_RECONCILE_MS: Long = 10_000L
        const val MAX_WATCHED_DIRS: Int = 2_048
        private const val MAX_WATCH_DEPTH: Int = 32
    }

    val rootDir: File = workspaceDir.apply { mkdirs() }.canonicalFile
    private val rootPath: Path = rootDir.toPath()

    private val _events = MutableSharedFlow<WorkspaceWatchEvent>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<WorkspaceWatchEvent> = _events.asSharedFlow()

    private val _mode = MutableStateFlow(WatcherTransportMode.STOPPED)
    val mode: StateFlow<WatcherTransportMode> = _mode.asStateFlow()

    private val keyToDir = ConcurrentHashMap<WatchKey, Path>()
    private val dirToKey = ConcurrentHashMap<Path, WatchKey>()
    private val sequenceCounter = AtomicLong(0L)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val immediateResyncRequested = AtomicBoolean(false)

    @Volatile
    private var watchService: WatchService? = null

    @Volatile
    private var watcherJob: Job? = null

    val watchedDirectoryCount: Int
        get() = dirToKey.size

    val isRunning: Boolean
        get() = started.get() && !closed.get() && watcherJob?.isActive == true

    /**
     * Starts observing [rootDir] on [Dispatchers.IO] within [scope].
     * Calling [start] on an already running or closed watcher is a safe no-op.
     */
    fun start(scope: CoroutineScope) {
        if (closed.get() || !started.compareAndSet(false, true)) return
        watcherJob = scope.launch(Dispatchers.IO) {
            try {
                if (forcePollingFallback) {
                    runPollingFallbackLoop()
                } else {
                    val initialSignature = runCatching { initWatchService() }.getOrNull()
                    if (initialSignature != null) {
                        runWatchServiceLoop(initialSignature)
                    } else {
                        closeWatchServiceOnly()
                        if (!closed.get() && isActive) {
                            runPollingFallbackLoop()
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (!closed.get() && isActive) {
                    closeWatchServiceOnly()
                    runPollingFallbackLoop()
                }
            } finally {
                closeWatchServiceOnly()
                _mode.value = WatcherTransportMode.STOPPED
            }
        }
    }

    /**
     * Triggers an immediate signature check / directory reconciliation (e.g. on ON_RESUME or
     * manual refresh fallback) without restarting the watcher.
     */
    fun requestImmediateResync() {
        immediateResyncRequested.set(true)
    }

    private fun initWatchService(): Long? {
        val service = FileSystems.getDefault().newWatchService()
        watchService = service
        val ok = registerTree(rootPath, service, collectDescendants = null)
        if (!ok || closed.get()) return null
        val initialSignature = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(
            workspaceDir = rootDir,
            ignoredDirs = ignoredDirs,
            ignoredFiles = ignoredFiles,
        )
        if (closed.get()) return null
        _mode.value = WatcherTransportMode.WATCH_SERVICE_ACTIVE
        return initialSignature
    }

    private fun registerTree(
        startDir: Path,
        service: WatchService,
        collectDescendants: MutableSet<String>?,
    ): Boolean {
        if (!Files.isDirectory(startDir, LinkOption.NOFOLLOW_LINKS)) return true
        var limitExceeded = false
        runCatching {
            Files.walkFileTree(
                startDir,
                emptySet(),
                MAX_WATCH_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (closed.get()) return FileVisitResult.TERMINATE
                        val canonicalDir = runCatching { dir.toFile().canonicalFile }.getOrNull()
                            ?: return FileVisitResult.SKIP_SUBTREE
                        if (canonicalDir != rootDir &&
                            !WorkspacePathValidator.isPathInsideRoot(rootDir, canonicalDir.absolutePath)
                        ) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dirName = canonicalDir.name
                        if (canonicalDir != rootDir && dirName in ignoredDirs) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        if (!dirToKey.containsKey(canonicalDir.toPath())) {
                            if (dirToKey.size >= maxWatchedDirs) {
                                limitExceeded = true
                                return FileVisitResult.TERMINATE
                            }
                            registerSingleDir(canonicalDir.toPath(), service)
                        }
                        if (collectDescendants != null && canonicalDir != rootDir) {
                            val rel = WorkspaceFileTreeLoader.resolveRelativePath(rootDir, canonicalDir)
                            if (rel.isNotBlank()) collectDescendants.add(rel)
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (collectDescendants != null) {
                            val rel = WorkspaceFileTreeLoader.resolveRelativePath(rootDir, file.toFile())
                            if (rel.isNotBlank() && !shouldIgnoreRelativePath(rel)) {
                                collectDescendants.add(rel)
                            }
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: java.io.IOException?): FileVisitResult {
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
        return !limitExceeded
    }

    private fun registerSingleDir(dir: Path, service: WatchService) {
        if (dirToKey.containsKey(dir)) return
        val key = dir.register(
            service,
            StandardWatchEventKinds.ENTRY_CREATE,
            StandardWatchEventKinds.ENTRY_MODIFY,
            StandardWatchEventKinds.ENTRY_DELETE,
            StandardWatchEventKinds.OVERFLOW,
        )
        keyToDir[key] = dir
        dirToKey[dir] = key
    }

    private fun unregisterSubtree(deletedPath: Path) {
        val toRemove = dirToKey.keys.filter { it == deletedPath || it.startsWith(deletedPath) }
        for (path in toRemove) {
            val key = dirToKey.remove(path)
            if (key != null) {
                keyToDir.remove(key)
                runCatching { key.cancel() }
            }
        }
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.runWatchServiceLoop(initialSignature: Long) {
        val pendingPaths = LinkedHashSet<String>()
        val pendingKinds = LinkedHashSet<WatchChangeKind>()
        var firstPendingAtMs = 0L
        var lastEventAtMs = 0L
        var lastSignature = initialSignature
        var lastReconcileAtMs = System.currentTimeMillis()

        while (isActive && !closed.get()) {
            val service = watchService ?: break
            val key = runCatching { service.poll(100L, TimeUnit.MILLISECONDS) }.getOrNull()
            val now = System.currentTimeMillis()

            if (key != null) {
                val watchedDir = keyToDir[key]
                for (event in key.pollEvents()) {
                    val kind = event.kind()
                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        pendingKinds.add(WatchChangeKind.OVERFLOW)
                        val overflowDescendants = LinkedHashSet<String>()
                        val ok = registerTree(rootPath, service, overflowDescendants)
                        pendingPaths.addAll(overflowDescendants)
                        if (!ok) {
                            closeWatchServiceOnly()
                            runPollingFallbackLoop()
                            return
                        }
                        if (firstPendingAtMs == 0L) firstPendingAtMs = now
                        lastEventAtMs = now
                        continue
                    }
                    @Suppress("UNCHECKED_CAST")
                    val namePath = (event as? WatchEvent<Path>)?.context() ?: continue
                    val fullPath = watchedDir?.resolve(namePath) ?: continue
                    val fullFile = fullPath.toFile()
                    val rel = WorkspaceFileTreeLoader.resolveRelativePath(rootDir, fullFile)
                    if (rel.isBlank() || shouldIgnoreRelativePath(rel)) continue

                    when (kind) {
                        StandardWatchEventKinds.ENTRY_CREATE -> {
                            pendingPaths.add(rel)
                            pendingKinds.add(WatchChangeKind.CREATED)
                            if (Files.isDirectory(fullPath, LinkOption.NOFOLLOW_LINKS)) {
                                val descendants = LinkedHashSet<String>()
                                val ok = registerTree(fullPath, service, descendants)
                                pendingPaths.addAll(descendants)
                                if (!ok) {
                                    closeWatchServiceOnly()
                                    runPollingFallbackLoop()
                                    return
                                }
                            }
                        }

                        StandardWatchEventKinds.ENTRY_MODIFY -> {
                            pendingPaths.add(rel)
                            pendingKinds.add(WatchChangeKind.MODIFIED)
                        }

                        StandardWatchEventKinds.ENTRY_DELETE -> {
                            pendingPaths.add(rel)
                            pendingKinds.add(WatchChangeKind.DELETED)
                            unregisterSubtree(fullPath)
                        }
                    }
                    if (firstPendingAtMs == 0L) firstPendingAtMs = now
                    lastEventAtMs = now
                }
                val valid = key.reset()
                if (!valid) {
                    val staleDir = keyToDir.remove(key)
                    if (staleDir != null) dirToKey.remove(staleDir)
                }
            }

            if (pendingPaths.isNotEmpty() || pendingKinds.isNotEmpty()) {
                val quietElapsed = now - lastEventAtMs
                val totalElapsed = now - firstPendingAtMs
                if (quietElapsed >= debounceMs || totalElapsed >= maxCoalesceMs) {
                    lastSignature = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(
                        workspaceDir = rootDir,
                        ignoredDirs = ignoredDirs,
                        ignoredFiles = ignoredFiles,
                    )
                    lastReconcileAtMs = now
                    emitEvent(
                        changedRelPaths = pendingPaths.toSet(),
                        kinds = pendingKinds.toSet(),
                        transportMode = WatcherTransportMode.WATCH_SERVICE_ACTIVE,
                    )
                    pendingPaths.clear()
                    pendingKinds.clear()
                    firstPendingAtMs = 0L
                    lastEventAtMs = 0L
                }
            } else if (immediateResyncRequested.getAndSet(false) || (now - lastReconcileAtMs) >= reconcileIntervalMs) {
                lastReconcileAtMs = now
                // Ensure any subdirectories missed during rapid creation are registered.
                val newlyFound = LinkedHashSet<String>()
                val ok = registerTree(rootPath, service, null)
                if (!ok) {
                    closeWatchServiceOnly()
                    runPollingFallbackLoop()
                    return
                }
                val nextSignature = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(
                    workspaceDir = rootDir,
                    ignoredDirs = ignoredDirs,
                    ignoredFiles = ignoredFiles,
                )
                if (nextSignature != lastSignature) {
                    lastSignature = nextSignature
                    emitEvent(
                        changedRelPaths = newlyFound,
                        kinds = setOf(WatchChangeKind.POLL_SYNC),
                        transportMode = WatcherTransportMode.WATCH_SERVICE_ACTIVE,
                    )
                }
            }
        }
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.runPollingFallbackLoop() {
        var lastSignature = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(
            workspaceDir = rootDir,
            ignoredDirs = ignoredDirs,
            ignoredFiles = ignoredFiles,
        )
        if (!isActive || closed.get()) return
        _mode.value = WatcherTransportMode.POLLING_FALLBACK
        while (isActive && !closed.get()) {
            val sliceMs = 150L
            var waited = 0L
            while (waited < fallbackPollIntervalMs && isActive && !closed.get()) {
                if (immediateResyncRequested.getAndSet(false)) break
                val step = minOf(sliceMs, fallbackPollIntervalMs - waited)
                delay(step)
                waited += step
            }
            if (!isActive || closed.get()) break
            val nextSignature = WorkspaceFileTreeLoader.computeFullWorkspaceSignature(
                workspaceDir = rootDir,
                ignoredDirs = ignoredDirs,
                ignoredFiles = ignoredFiles,
            )
            if (nextSignature != lastSignature) {
                lastSignature = nextSignature
                emitEvent(
                    changedRelPaths = emptySet(),
                    kinds = setOf(WatchChangeKind.POLL_SYNC),
                    transportMode = WatcherTransportMode.POLLING_FALLBACK,
                )
            }
        }
    }

    private fun emitEvent(
        changedRelPaths: Set<String>,
        kinds: Set<WatchChangeKind>,
        transportMode: WatcherTransportMode,
    ) {
        _events.tryEmit(
            WorkspaceWatchEvent(
                sequence = sequenceCounter.incrementAndGet(),
                changedRelPaths = changedRelPaths,
                kinds = kinds,
                transportMode = transportMode,
            ),
        )
    }

    private fun shouldIgnoreRelativePath(relPath: String): Boolean {
        val segments = relPath.split('/')
        if (segments.any { it in ignoredDirs }) return true
        val leaf = segments.lastOrNull().orEmpty()
        if (leaf in ignoredFiles) return true
        if (leaf.contains(TEMP_FILE_MARKER) || WorkspaceAtomicIo.isInternalTempFile(leaf)) return true
        return false
    }

    private fun closeWatchServiceOnly() {
        keyToDir.keys.forEach { key -> runCatching { key.cancel() } }
        keyToDir.clear()
        dirToKey.clear()
        runCatching { watchService?.close() }
        watchService = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        watcherJob?.cancel()
        watcherJob = null
        closeWatchServiceOnly()
        _mode.value = WatcherTransportMode.STOPPED
    }
}

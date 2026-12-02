package com.jarves.mh.multiagent.workspace

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class WatchEventSource {
    WATCH_SERVICE,
    POLL_FALLBACK,
    MANUAL_REFRESH,
}

data class WorkspaceWatchEvent(
    val workspaceRoot: String,
    val timestampMs: Long,
    val delta: WorkspaceChangeDelta,
    val rawPaths: Set<String> = emptySet(),
    val source: WatchEventSource,
)

/**
 * Production-ready real-time recursive local filesystem watcher using java.nio.file.WatchService
 * (supported natively on Android API 28+ and JVM) with:
 * - Recursive directory registration (handles newly created nested subdirectories dynamically)
 * - Ignored directory exclusion (.git, node_modules, build, .gradle)
 * - Event burst debouncing & deduplication
 * - Bounded polling fallback when WatchService is unavailable or misses rapid nested events
 * - Clean lifecycle for project switching, screen navigation, and process recovery
 */
class LocalWorkspaceWatcher(
    initialWorkspaceDir: File,
    private val ignoredNames: Set<String> = WorkspaceFileTreeEngine.DEFAULT_IGNORED_NAMES,
    private val debounceMs: Long = 120L,
    private val fallbackPollIntervalMs: Long = 3_000L,
    private val maxDepth: Int = WorkspaceFileTreeEngine.DEFAULT_MAX_DEPTH,
) {
    @Volatile
    private var workspaceDir: File = initialWorkspaceDir.canonicalFile

    private val running = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private val snapshotMutex = Mutex()

    private var watchService: WatchService? = null
    private var watchLoopJob: Job? = null
    private var pollFallbackJob: Job? = null
    private var debounceJob: Job? = null

    private val keyToDir = ConcurrentHashMap<WatchKey, Path>()
    private val dirToKey = ConcurrentHashMap<Path, WatchKey>()
    private val pendingRawPaths = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var lastSnapshot: WorkspaceSnapshot =
        WorkspaceFileTreeEngine.captureSnapshot(workspaceDir, ignoredNames, maxDepth)

    private val _events = MutableSharedFlow<WorkspaceWatchEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<WorkspaceWatchEvent> = _events.asSharedFlow()

    val currentWorkspaceDir: File get() = workspaceDir

    fun isRunning(): Boolean = running.get()

    fun watchedDirectoryCount(): Int = dirToKey.size

    fun currentSnapshot(): WorkspaceSnapshot = lastSnapshot

    fun start(scope: CoroutineScope) {
        synchronized(lifecycleLock) {
            if (running.get()) return
            running.set(true)
            workspaceDir.mkdirs()
            lastSnapshot = WorkspaceFileTreeEngine.captureSnapshot(workspaceDir, ignoredNames, maxDepth)

            val service = runCatching { FileSystems.getDefault().newWatchService() }.getOrNull()
            watchService = service
            if (service != null) {
                registerRecursive(workspaceDir.toPath(), service, 0)
                watchLoopJob = scope.launch(Dispatchers.IO) {
                    runWatchLoop(scope, service)
                }
            }

            if (fallbackPollIntervalMs > 0L) {
                pollFallbackJob = scope.launch(Dispatchers.IO) {
                    runPollFallbackLoop()
                }
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (!running.getAndSet(false)) return
            debounceJob?.cancel()
            debounceJob = null
            watchLoopJob?.cancel()
            watchLoopJob = null
            pollFallbackJob?.cancel()
            pollFallbackJob = null
            pendingRawPaths.clear()

            keyToDir.keys.forEach { key -> runCatching { key.cancel() } }
            keyToDir.clear()
            dirToKey.clear()

            val service = watchService
            watchService = null
            runCatching { service?.close() }
        }
    }

    fun restart(scope: CoroutineScope) {
        stop()
        start(scope)
    }

    fun switchWorkspace(newWorkspaceDir: File, scope: CoroutineScope) {
        stop()
        workspaceDir = newWorkspaceDir.canonicalFile
        start(scope)
    }

    /**
     * Manual refresh fallback: immediately diffs disk state against the last known snapshot
     * and emits a [WorkspaceWatchEvent] even if no delta was detected (so UI can force-sync).
     */
    suspend fun triggerManualRefresh(): WorkspaceWatchEvent {
        return snapshotMutex.withLock {
            val next = WorkspaceFileTreeEngine.captureSnapshot(workspaceDir, ignoredNames, maxDepth)
            val delta = WorkspaceFileTreeEngine.diffSnapshots(lastSnapshot, next)
            lastSnapshot = next
            val event = WorkspaceWatchEvent(
                workspaceRoot = workspaceDir.absolutePath,
                timestampMs = System.currentTimeMillis(),
                delta = delta,
                rawPaths = delta.created + delta.modified + delta.deleted + delta.renamed.values,
                source = WatchEventSource.MANUAL_REFRESH,
            )
            _events.tryEmit(event)
            event
        }
    }

    private suspend fun runWatchLoop(scope: CoroutineScope, service: WatchService) {
        while (running.get() && scope.isActive) {
            val key = try {
                service.poll(200L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                break
            } ?: continue

            val dir = keyToDir[key]
            if (dir == null) {
                key.reset()
                continue
            }

            var sawRelevantEvent = false
            for (watchEvent in key.pollEvents()) {
                val kind = watchEvent.kind()
                if (kind == StandardWatchEventKinds.OVERFLOW) {
                    sawRelevantEvent = true
                    continue
                }
                val relName = (watchEvent.context() as? Path)?.fileName?.toString() ?: continue
                if (WorkspaceFileTreeEngine.isIgnoredName(relName, ignoredNames)) {
                    continue
                }
                val childPath = dir.resolve(relName)
                val relToRoot = runCatching {
                    workspaceDir.toPath().relativize(childPath).toString().replace('\\', '/')
                }.getOrDefault(relName)

                pendingRawPaths.add(relToRoot)
                sawRelevantEvent = true

                if (kind == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(childPath)) {
                    val depth = relToRoot.count { it == '/' } + 1
                    registerRecursive(childPath, service, depth)
                }
            }

            val valid = key.reset()
            if (!valid) {
                keyToDir.remove(key)
                dirToKey.remove(dir)
            }

            if (sawRelevantEvent) {
                scheduleDebouncedFlush(scope)
            }
        }
    }

    private fun scheduleDebouncedFlush(scope: CoroutineScope) {
        synchronized(lifecycleLock) {
            if (!running.get()) return
            debounceJob?.cancel()
            debounceJob = scope.launch(Dispatchers.IO) {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                flushPendingChanges(WatchEventSource.WATCH_SERVICE)
            }
        }
    }

    private suspend fun runPollFallbackLoop() {
        while (running.get()) {
            delay(fallbackPollIntervalMs)
            if (!running.get()) break
            // Also ensure any unregistered directories created during rapid bursts get registered
            val service = watchService
            if (service != null) {
                registerRecursive(workspaceDir.toPath(), service, 0)
            }
            flushPendingChanges(WatchEventSource.POLL_FALLBACK)
        }
    }

    private suspend fun flushPendingChanges(source: WatchEventSource) {
        if (!running.get()) return
        snapshotMutex.withLock {
            val rawSnapshot = pendingRawPaths.toSet()
            pendingRawPaths.clear()

            val next = WorkspaceFileTreeEngine.captureSnapshot(workspaceDir, ignoredNames, maxDepth)
            val delta = WorkspaceFileTreeEngine.diffSnapshots(lastSnapshot, next)
            if (!delta.hasChanges && (source == WatchEventSource.POLL_FALLBACK || rawSnapshot.isEmpty())) {
                return
            }
            lastSnapshot = next
            val event = WorkspaceWatchEvent(
                workspaceRoot = workspaceDir.absolutePath,
                timestampMs = System.currentTimeMillis(),
                delta = delta,
                rawPaths = rawSnapshot,
                source = source,
            )
            _events.emit(event)
        }
    }

    private fun registerRecursive(dir: Path, service: WatchService, startDepth: Int) {
        if (startDepth > maxDepth) return
        if (!Files.isDirectory(dir)) return
        val name = dir.fileName?.toString()
        if (startDepth > 0 && name != null && WorkspaceFileTreeEngine.isIgnoredName(name, ignoredNames)) {
            return
        }
        val canonicalPath = runCatching { dir.toRealPath() }.getOrElse { dir.toAbsolutePath().normalize() }
        if (!dirToKey.containsKey(canonicalPath)) {
            runCatching {
                val key = canonicalPath.register(
                    service,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE,
                )
                keyToDir[key] = canonicalPath
                dirToKey[canonicalPath] = key
            }
        }
        val children = runCatching { canonicalPath.toFile().listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (child.isDirectory && !WorkspaceFileTreeEngine.isIgnoredName(child.name, ignoredNames)) {
                registerRecursive(child.toPath(), service, startDepth + 1)
            }
        }
    }
}

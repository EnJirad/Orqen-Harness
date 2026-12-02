package com.jarves.mh.multiagent.workspace

import com.jarves.mh.multiagent.persistence.WorkspacePathValidator
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Immutable disk version stamp for detecting external modifications even when filesystem
 * mtime granularity is coarse (1-second resolution on some Android/Linux filesystems).
 */
data class FileVersionStamp(
    val lastModifiedMs: Long,
    val sizeBytes: Long,
    val contentSha256: String,
) {
    companion object {
        fun capture(file: File): FileVersionStamp? {
            if (!file.isFile) return null
            val mtime = file.lastModified()
            val size = file.length()
            val hash = WorkspaceAtomicIo.computeSha256(file) ?: return null
            return FileVersionStamp(
                lastModifiedMs = mtime,
                sizeBytes = size,
                contentSha256 = hash,
            )
        }
    }
}

/**
 * Atomic, path-validated file I/O utilities shared across agent tools, live editor saves,
 * and remote artifact application.
 */
object WorkspaceAtomicIo {

    const val TEMP_FILE_PREFIX: String = ".orqen.tmp."

    fun isInternalTempFile(fileName: String): Boolean =
        fileName.startsWith(TEMP_FILE_PREFIX) || fileName.contains(".orqen-tmp-")

    fun computeSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun writeTextAtomic(workspaceRoot: File, relativePath: String, content: String): File {
        val cleanRel = relativePath.trim().removePrefix("/")
        require(WorkspacePathValidator.isPathInsideRoot(workspaceRoot, cleanRel)) {
            "Path outside workspace root blocked: $relativePath"
        }
        val target = File(workspaceRoot, cleanRel).canonicalFile
        return writeBytesAtomicFile(target, content.toByteArray(Charsets.UTF_8))
    }

    fun writeBytesAtomic(workspaceRoot: File, relativePath: String, bytes: ByteArray): File {
        val cleanRel = relativePath.trim().removePrefix("/")
        require(WorkspacePathValidator.isPathInsideRoot(workspaceRoot, cleanRel)) {
            "Path outside workspace root blocked: $relativePath"
        }
        val target = File(workspaceRoot, cleanRel).canonicalFile
        return writeBytesAtomicFile(target, bytes)
    }

    fun writeTextAtomicFile(targetFile: File, content: String): File =
        writeBytesAtomicFile(targetFile, content.toByteArray(Charsets.UTF_8))

    fun writeBytesAtomicFile(targetFile: File, bytes: ByteArray): File {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpDir = parent ?: targetFile.absoluteFile.parentFile
        val tmpFile = File(tmpDir, "$TEMP_FILE_PREFIX${UUID.randomUUID()}")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            return targetFile
        } catch (err: Throwable) {
            runCatching { tmpFile.delete() }
            throw err
        }
    }

    fun computeSha256(file: File): String? = runCatching {
        if (!file.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun computeSha256(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(content.toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

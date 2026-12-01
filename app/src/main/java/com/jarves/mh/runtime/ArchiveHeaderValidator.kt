package com.jarves.mh.runtime

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Cheap, deterministic "is this really the archive the file name promises" check.
 *
 * A download that a network drop cut off, or a `.part` fragment left behind by an older build, is
 * not a valid archive. Passing such a file to the guest extraction surfaces as
 * `actual Oxffffc84c != expected 0x00001f8b` (gzip magic) and every retry fails the same way, so the
 * installer verifies the header after each transfer and discards anything that does not match.
 *
 * Only the leading bytes are read, so this stays cheap even for multi-hundred-megabyte bundles.
 */
object ArchiveHeaderValidator {

    /** Magic bytes for each archive type the installer downloads, keyed by file-name suffix. */
    private val MAGIC = listOf(
        listOf(".tar.gz", ".tgz") to byteArrayOf(0x1f, 0x8b.toByte()),
        listOf(".tar.zst", ".zst") to byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte()),
        listOf(".zip", ".apk", ".jar") to byteArrayOf(0x50, 0x4b),
        listOf(".xz") to byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0x00),
    )

    /** The bytes a valid header must start with for [fileName], or null when the type is unknown. */
    fun expectedMagic(fileName: String): ByteArray? {
        val name = fileName.lowercase(Locale.US)
        return MAGIC.firstOrNull { (suffixes, _) -> suffixes.any(name::endsWith) }?.second
    }

    /**
     * True when [file] exists, is non-empty and starts with the magic bytes its extension promises.
     * Unknown extensions are accepted: there is nothing to verify, and they were accepted before.
     */
    fun looksValid(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        val expected = expectedMagic(file.name) ?: return true
        val head = ByteArray(expected.size)
        val read = runCatching {
            RandomAccessFile(file, "r").use { archive -> archive.readFully(head) }
        }.isSuccess
        return read && head.contentEquals(expected)
    }
}

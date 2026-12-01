package com.jarves.mh.runtime

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the "actual 0x… != expected 0x00001f8b" install failure.
 *
 * A network drop left a truncated archive behind; every retry extracted it again and failed the same
 * way. The header check is what tells a real bundle from a dead fragment, so a retry restarts the
 * transfer instead of looping on the corrupt file.
 */
class ArchiveHeaderValidatorTest {

    private fun tempFile(name: String, content: ByteArray): File =
        File(System.getProperty("java.io.tmpdir"), "orqen-archive-$name").apply {
            delete()
            writeBytes(content)
            deleteOnExit()
        }

    @Test
    fun gzipMagicIsRequiredForGzipNames() {
        val gzip = tempFile("ok.tar.gz", byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 0x11))
        assertTrue(ArchiveHeaderValidator.looksValid(gzip))

        // A truncated/HTML error page starts with something else: this is the exact shape that used
        // to reach the guest and fail with a gzip-magic mismatch.
        val broken = tempFile("broken.tar.gz", byteArrayOf(0x3c, 0x21, 0x44, 0x4f))
        assertFalse(ArchiveHeaderValidator.looksValid(broken))
    }

    @Test
    fun zstdMagicIsRequiredForZstdNames() {
        val zst = tempFile("ok.tar.zst", byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 0x00))
        assertTrue(ArchiveHeaderValidator.looksValid(zst))
        assertFalse(ArchiveHeaderValidator.looksValid(tempFile("bad.tar.zst", byteArrayOf(0x00, 0x00))))
    }

    @Test
    fun zipAndApkUseTheZipMagic() {
        assertTrue(ArchiveHeaderValidator.looksValid(tempFile("ok.apk", byteArrayOf(0x50, 0x4b, 0x03, 0x04))))
        assertFalse(ArchiveHeaderValidator.looksValid(tempFile("bad.apk", byteArrayOf(0x1f, 0x8b.toByte()))))
    }

    @Test
    fun emptyAndMissingFilesAreNeverValid() {
        assertFalse(ArchiveHeaderValidator.looksValid(tempFile("empty.tar.gz", ByteArray(0))))
        assertFalse(ArchiveHeaderValidator.looksValid(File(System.getProperty("java.io.tmpdir"), "does-not-exist.tar.gz")))
    }

    @Test
    fun fileShorterThanTheMagicIsNotValid() {
        assertFalse(ArchiveHeaderValidator.looksValid(tempFile("short.tar.gz", byteArrayOf(0x1f))))
    }

    @Test
    fun unknownExtensionsStayAccepted() {
        val file = tempFile("plain.bin", byteArrayOf(0x00, 0x01, 0x02))
        assertTrue(ArchiveHeaderValidator.looksValid(file))
        assertNull(ArchiveHeaderValidator.expectedMagic("plain.bin"))
    }

    @Test
    fun magicLookupIsCaseInsensitive() {
        val upper = tempFile("BUNDLE.TAR.GZ", byteArrayOf(0x1f, 0x8b.toByte()))
        assertNotNull(ArchiveHeaderValidator.expectedMagic("BUNDLE.TAR.GZ"))
        assertTrue(ArchiveHeaderValidator.looksValid(upper))
    }
}

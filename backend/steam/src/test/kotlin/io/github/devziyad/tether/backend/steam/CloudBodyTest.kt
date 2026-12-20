// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CloudBodyTest {
    private val content = ByteArray(5000) { (it % 7).toByte() }
    private val sha = CloudBody.sha1Hex(content)

    private fun zipped(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry("file"))
            it.write(bytes)
            it.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun aPlainBodyThatMatchesIsReturnedAsIs() {
        assertArrayEquals(content, CloudBody.decode(content, sha, content.size.toLong()))
    }

    @Test
    fun aZippedBodyIsUnzippedWhenTheResultMatches() {
        assertArrayEquals(content, CloudBody.decode(zipped(content), sha, content.size.toLong()))
    }

    @Test
    fun aBodyThatMatchesNothingIsRefused() {
        assertNull(CloudBody.decode(content, "0".repeat(40), content.size.toLong()))
        assertNull(CloudBody.decode(zipped(content), "0".repeat(40), content.size.toLong()))
    }

    @Test
    fun aZipLargerThanTheListedSizeIsRefused() {
        assertNull(CloudBody.decode(zipped(content), sha, content.size - 1L))
    }

    @Test
    fun brokenZipBytesAreRefusedNotThrown() {
        assertNull(CloudBody.decode(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 1, 2, 3), sha, 10))
    }
}

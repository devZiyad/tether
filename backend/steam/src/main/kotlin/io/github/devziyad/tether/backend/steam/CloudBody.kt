// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Turns what Steam's download URL returned into the file's bytes.
 *
 * Observed on a real account (ADR 0007): a small file arrives as is; a larger one arrives as a zip with one entry
 * (the response's `fileSize` is the zip's size, `rawFileSize` the file's). Either way the result is accepted only if
 * its SHA-1 equals the one Steam listed, so a wrong guess never reaches a save folder.
 */
internal object CloudBody {
    /** The file's bytes, or null when neither the body nor its single zip entry matches [sha1]. */
    fun decode(
        body: ByteArray,
        sha1: String,
        rawSize: Long,
    ): ByteArray? {
        if (sha1Hex(body) == sha1) return body
        val unzipped = if (looksZipped(body)) unzip(body, rawSize) else null
        return unzipped?.takeIf { sha1Hex(it) == sha1 }
    }

    private fun looksZipped(body: ByteArray) =
        body.size > 1 && body[0] == 'P'.code.toByte() && body[1] == 'K'.code.toByte()

    /** The first entry's bytes, read up to [rawSize] plus one so an oversized entry is seen but never fully loaded. */
    private fun unzip(
        body: ByteArray,
        rawSize: Long,
    ): ByteArray? =
        try {
            ZipInputStream(ByteArrayInputStream(body)).use { zip ->
                if (zip.nextEntry == null) {
                    null
                } else {
                    zip.readNBytes((rawSize + 1).toInt()).takeIf { it.size.toLong() <= rawSize }
                }
            }
        } catch (_: IOException) {
            null
        }

    fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}

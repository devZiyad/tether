// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Canonical hashing of save sets (SPEC section 2: "sorted relative paths + file SHA-256").
 *
 * The **set hash** is the SHA-256 of the concatenation, for every file sorted by the unsigned byte order of its
 * UTF-8 path, of: the path length as a 4-byte big-endian integer, the UTF-8 path bytes, and the 32 raw bytes of
 * the file's SHA-256. The encoding is length-prefixed so no path can be confused with another. Sizes and
 * modification times are deliberately **not** part of the hash. The empty set hashes to SHA-256 of nothing.
 *
 * This encoding is a compatibility contract: remote heads and sync base hashes depend on it never changing.
 */
public object CanonicalHash {
    /** Streams [input] to the end and returns its lower-case hex SHA-256. Does not close the stream. */
    public fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().toHex()
    }

    public fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    /** Canonical hash of a set given as (relative path → file SHA-256 hex). Input order is irrelevant. */
    public fun setHash(fileHashes: Map<String, String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val entries = fileHashes.entries.map { it.key.toByteArray(Charsets.UTF_8) to it.value }
        for ((path, hash) in entries.sortedWith { a, b -> compareUnsigned(a.first, b.first) }) {
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(path.size).array())
            digest.update(path)
            digest.update(hash.hexToBytes())
        }
        return digest.digest().toHex()
    }

    private fun compareUnsigned(
        a: ByteArray,
        b: ByteArray,
    ): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i].toInt() and BYTE_MASK) - (b[i].toInt() and BYTE_MASK)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    private fun String.hexToBytes(): ByteArray {
        require(length == SHA256_HEX_LENGTH && all { it in HEX_CHARS }) { "Not a lower-case SHA-256 hex string" }
        return chunked(2).map { it.toInt(HEX_RADIX).toByte() }.toByteArray()
    }

    private const val HEX_CHARS = "0123456789abcdef"
    private const val HEX_RADIX = 16
    private const val BYTE_MASK = 0xff
    private const val BUFFER_SIZE = 64 * 1024
    private const val SHA256_HEX_LENGTH = 64
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

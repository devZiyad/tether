// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import java.io.InputStream
import java.security.MessageDigest

/** SHA-1 of ROM files (registry `romSha1` identities use No-Intro style SHA-1). */
public object RomHash {
    /** Streams [input] to the end and returns the lower-case hex SHA-1. Does not close the stream. */
    public fun sha1(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(BUFFER_SIZE)
        var n = input.read(buffer)
        while (n >= 0) {
            digest.update(buffer, 0, n)
            n = input.read(buffer)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private const val BUFFER_SIZE = 64 * 1024
}

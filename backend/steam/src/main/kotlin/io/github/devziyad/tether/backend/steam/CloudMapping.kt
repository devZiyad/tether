// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import io.github.devziyad.tether.core.model.Glob
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Which cloud files belong to one game's save set, and under what local path (a registry `steamCloud` profile).
 *
 * A cloud file belongs to the set when its root token equals [root] **exactly** and its path matches [patterns]. The
 * local path is the cloud path. Everything else in the app's cloud (other roots, other files) is invisible: never
 * downloaded, never compared, never deleted (ADR 0007).
 */
public class CloudMapping(
    public val root: String,
    public val patterns: List<String>,
) {
    private val globs = patterns.map(Glob::compile)

    /** The local path for [file], or null if the file is not part of this game's save set or its name is unsafe. */
    public fun localPath(file: CloudFile): String? =
        file.path.takeIf { file.root == root && isSafe(it) && Glob.matchesAny(globs, it) }

    /** Whether Tether may write or delete a local file with this relative [path] in the cloud. */
    public fun covers(path: String): Boolean = isSafe(path) && Glob.matchesAny(globs, path)

    /** The part of [listing] that belongs to this game, by local path. */
    public fun select(listing: CloudListing): Map<String, CloudFile> =
        buildMap { listing.files.forEach { file -> localPath(file)?.let { put(it, file) } } }

    private fun isSafe(path: String): Boolean =
        path.isNotEmpty() &&
            !path.startsWith("/") &&
            !path.contains('\\') &&
            path.split('/').none { it.isEmpty() || it == "." || it == ".." }
}

/** SHA-1 and the set hash over SHA-1 values: the Steam engine's equality test (Steam reports SHA-1, ADR 0007). */
public object SteamHashes {
    public fun sha1(bytes: ByteArray): String = MessageDigest.getInstance("SHA-1").digest(bytes).toHex()

    public fun sha1(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().toHex()
    }

    /**
     * Canonical hash of a set given as (local path to SHA-1 hex). The order of [sha1ByPath] is irrelevant. It is a
     * SHA-256 over a domain tag and, for every file sorted by the UTF-8 bytes of its path, the length-prefixed path
     * and hash. It is stored as the Steam base (`steam_sync_state`), so the encoding must never change.
     */
    public fun setHash(sha1ByPath: Map<String, String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(DOMAIN_TAG.toByteArray(Charsets.UTF_8))
        val entries =
            sha1ByPath.entries.map {
                it.key.toByteArray(Charsets.UTF_8) to
                    it.value.toByteArray(Charsets.UTF_8)
            }
        for ((path, sha1) in entries.sortedWith { a, b -> compareUnsigned(a.first, b.first) }) {
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(path.size).array())
            digest.update(path)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(sha1.size).array())
            digest.update(sha1)
        }
        return digest.digest().toHex()
    }

    private fun compareUnsigned(
        a: ByteArray,
        b: ByteArray,
    ): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and BYTE_MASK) - (b[i].toInt() and BYTE_MASK)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private const val BUFFER_SIZE = 8192
    private const val BYTE_MASK = 0xff
    private const val DOMAIN_TAG = "tether-steam-set-v1"
}

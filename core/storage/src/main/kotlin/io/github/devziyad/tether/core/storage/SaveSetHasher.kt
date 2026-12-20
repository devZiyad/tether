// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.ManifestFile

/** Result of hashing every file of a [SaveTree]. */
public data class HashedSet(
    val setHash: String,
    val files: List<ManifestFile>,
) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

/** Reads a whole [SaveTree] and computes its canonical hash. */
public object SaveSetHasher {
    public fun hash(tree: SaveTree): HashedSet {
        val files =
            tree.list().sortedBy { it.path }.map { f ->
                var size = 0L
                val sha =
                    tree.openRead(f.path).use { input ->
                        val counting = CountingInputStream(input)
                        CanonicalHash.sha256(counting).also { size = counting.count }
                    }
                ManifestFile(f.path, sha, size, f.mtime)
            }
        return HashedSet(CanonicalHash.setHash(files.associate { it.path to it.sha256 }), files)
    }
}

internal class CountingInputStream(
    private val delegate: java.io.InputStream,
) : java.io.InputStream() {
    var count: Long = 0
        private set

    override fun read(): Int = delegate.read().also { if (it >= 0) count++ }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int = delegate.read(b, off, len).also { if (it > 0) count += it }
}

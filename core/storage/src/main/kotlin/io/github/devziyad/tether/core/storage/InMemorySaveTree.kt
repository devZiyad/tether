// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.SaveFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException

/** In-memory [SaveTree] for tests and fakes. Not thread-safe. */
public class InMemorySaveTree(
    initial: Map<String, ByteArray> = emptyMap(),
) : SaveTree {
    private val files = LinkedHashMap<String, ByteArray>(initial)
    private var clock = 0L

    /** Returns a copy of the current content, keyed by path. */
    public fun snapshot(): Map<String, ByteArray> = files.mapValues { it.value.copyOf() }

    override fun list(): List<SaveFile> =
        files.filterKeys { !StagedNames.isStaged(it) }.map { (p, b) -> SaveFile(p, b.size.toLong(), clock) }

    override fun openRead(path: String): InputStream =
        ByteArrayInputStream(files[path] ?: throw FileNotFoundException(path))

    override fun openWrite(path: String): OutputStream {
        files[path] = ByteArray(0) // truncate immediately, like opening a file with O_TRUNC
        clock++
        return object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                files[path] = toByteArray()
            }
        }
    }

    override fun delete(path: String) {
        files.remove(path)
    }

    override fun exists(path: String): Boolean = path in files

    override fun rename(
        from: String,
        to: String,
    ) {
        if (to in files) throw FileAlreadyExistsException(to)
        files[to] = files.remove(from) ?: throw FileNotFoundException(from)
        clock++
    }

    override fun flush(path: String) {
        if (path !in files) throw FileNotFoundException(path)
    }
}

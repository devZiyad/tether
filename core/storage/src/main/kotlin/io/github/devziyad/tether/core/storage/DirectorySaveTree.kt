// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.SaveFile
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.isRegularFile

/** [SaveTree] backed by a normal directory. Used on the JVM (tests, tooling); Android uses SAF instead. */
public class DirectorySaveTree(
    private val root: Path,
) : SaveTree {
    override fun list(): List<SaveFile> {
        if (!Files.isDirectory(root)) return emptyList()
        Files.walk(root).use { stream ->
            return stream
                .iterator()
                .asSequence()
                .filter { it.isRegularFile() }
                .map { p ->
                    SaveFile(
                        path = root.relativize(p).joinToString("/") { it.toString() },
                        size = Files.size(p),
                        mtime = Files.getLastModifiedTime(p).toMillis(),
                    )
                }.filterNot { StagedNames.isStaged(it.path) }
                .toList()
        }
    }

    override fun openRead(path: String): InputStream = Files.newInputStream(resolve(path))

    override fun openWrite(path: String): OutputStream {
        val target = resolve(path)
        Files.createDirectories(target.parent)
        return Files.newOutputStream(
            target,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING,
        )
    }

    override fun delete(path: String) {
        Files.deleteIfExists(resolve(path))
    }

    override fun exists(path: String): Boolean = Files.isRegularFile(resolve(path))

    override fun rename(
        from: String,
        to: String,
    ) {
        Files.move(resolve(from), resolve(to)) // never over an existing file
    }

    override fun flush(path: String) {
        val file = resolve(path)
        FileChannel.open(file, StandardOpenOption.WRITE).use { it.force(true) }
        flushFolder(file.parent)
    }

    private fun resolve(path: String): Path {
        val resolved = root.resolve(path).normalize()
        if (!resolved.startsWith(root.normalize())) throw IOException("Path escapes the tree root: $path")
        return resolved
    }
}

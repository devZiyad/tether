// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.Glob
import io.github.devziyad.tether.core.model.SaveFile
import java.io.InputStream
import java.io.OutputStream

/**
 * A directory of files that holds (part of) a save set. Implementations: a plain directory ([DirectorySaveTree]),
 * an in-memory tree for tests ([InMemorySaveTree]) and the SAF-backed tree in `:core:saf`.
 *
 * All paths are relative to the tree root and use `/` as the separator. Empty directories are not modelled:
 * a save set is a set of files.
 */
public interface SaveTree {
    /** Lists every regular file below the root, recursively. Order is unspecified. */
    public fun list(): List<SaveFile>

    /** Opens [path] for reading. Throws [java.io.IOException] if it does not exist. */
    public fun openRead(path: String): InputStream

    /**
     * Opens [path] for writing, creating missing parent directories and the file itself.
     * Existing content **must be truncated** (SAF implementations must use mode `"wt"`, never `"w"`).
     */
    public fun openWrite(path: String): OutputStream

    /** Deletes the file at [path]. Deleting a file that does not exist is not an error. */
    public fun delete(path: String)
}

/**
 * Restricts a [SaveTree] to the files matching [patterns] (a location's registry `files` globs).
 * Files outside the patterns are invisible and are never read, written or deleted through this view.
 */
public class FilteredSaveTree(
    private val delegate: SaveTree,
    patterns: List<String>,
) : SaveTree {
    private val globs = patterns.map(Glob::compile)

    override fun list(): List<SaveFile> = delegate.list().filter { Glob.matchesAny(globs, it.path) }

    override fun openRead(path: String): InputStream = delegate.openRead(requireMatch(path))

    override fun openWrite(path: String): OutputStream = delegate.openWrite(requireMatch(path))

    override fun delete(path: String): Unit = delegate.delete(requireMatch(path))

    private fun requireMatch(path: String): String {
        require(Glob.matchesAny(globs, path)) { "Path is outside this location's file patterns: $path" }
        return path
    }
}

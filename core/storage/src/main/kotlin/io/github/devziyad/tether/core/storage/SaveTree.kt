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
    /**
     * Lists every regular file below the root, recursively. Order is unspecified. Tether's own temporary files
     * ([StagedNames]) are never listed: they are not part of any save.
     */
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

    /** True if there is a file at [path], also for a temporary one that [list] leaves out. */
    public fun exists(path: String): Boolean

    /**
     * Gives the file [from] the name [to] in the same folder, without copying it, so it needs no free space. Throws
     * [java.io.IOException] if [from] does not exist, [to] already does, or the storage cannot rename; then nothing
     * was changed.
     */
    public fun rename(
        from: String,
        to: String,
    )

    /**
     * Makes the content of the file at [path], and the name it has now, survive a power cut, as far as the storage can.
     * Throws [java.io.IOException] if writing it out failed. Storage that has no such operation (a cloud drive) is not
     * an error: nobody can do better there.
     */
    public fun flush(path: String)
}

/** The names of the files Tether puts next to a save file for the moment in which it replaces it. */
public object StagedNames {
    private const val NEW = ".tether-new"
    private const val OLD = ".tether-old"

    /** The complete new content, before it takes the place of [path]. */
    public fun new(path: String): String = path + NEW

    /** The previous file, until the whole save set has been replaced. */
    public fun old(path: String): String = path + OLD

    public fun isStaged(path: String): Boolean = path.endsWith(NEW) || path.endsWith(OLD)

    /** The save file that [path] belongs to: itself, unless it is a temporary name. */
    public fun saveFileOf(path: String): String = path.removeSuffix(NEW).removeSuffix(OLD)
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

    override fun exists(path: String): Boolean = delegate.exists(requireMatch(path))

    override fun rename(
        from: String,
        to: String,
    ): Unit = delegate.rename(requireMatch(from), requireMatch(to))

    override fun flush(path: String): Unit = delegate.flush(requireMatch(path))

    private fun requireMatch(path: String): String {
        val file = StagedNames.saveFileOf(path)
        require(Glob.matchesAny(globs, file)) { "Path is outside this location's file patterns: $path" }
        return path
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

/** A file in the ROM folder (path relative to the granted ROM folder). */
public data class RomFile(
    val path: String,
    val size: Long,
    val mtime: Long,
)

/**
 * ROMs known to the scanner, indexed by file name without extension (emulators name saves after the ROM).
 *
 * @param sha1Of computes the SHA-1 of a ROM, or returns null if it cannot/should not be hashed (too large,
 * unreadable). It is called lazily, only for ROMs that have a save with the same basename, so large ROM
 * collections are not hashed wholesale. Implementations should cache by (path, size, mtime).
 */
public class RomIndex(
    roms: List<RomFile>,
    private val sha1Of: (RomFile) -> String?,
) {
    private val byBase: Map<String, List<RomFile>> = roms.groupBy { baseName(it.path) }

    internal fun candidates(baseName: String): List<RomFile> = byBase[baseName].orEmpty()

    internal fun sha1(rom: RomFile): String? = sha1Of(rom)

    public companion object {
        public val EMPTY: RomIndex = RomIndex(emptyList()) { null }

        /** Archive containers are not hashed in Phase 1 (see docs/PROGRESS.md follow-ups). */
        internal val ARCHIVE_EXTENSIONS = setOf("zip", "7z", "rar")
    }
}

internal fun fileName(path: String): String = path.substringAfterLast('/')

internal fun baseName(path: String): String = fileName(path).let { it.substringBeforeLast('.', it) }

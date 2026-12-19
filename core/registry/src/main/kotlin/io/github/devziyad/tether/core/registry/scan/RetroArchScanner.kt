// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.GameProfile
import io.github.devziyad.tether.core.registry.RUNNER_RETROARCH
import io.github.devziyad.tether.core.registry.RegistryCatalog

/** A file in the ROM folder (path relative to the granted ROM folder). */
public data class RomFile(
    val path: String,
    val size: Long,
    val mtime: Long,
)

/**
 * ROMs known to the scanner, indexed by file name without extension (RetroArch names saves after the ROM).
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

/**
 * Finds games in a RetroArch saves folder.
 *
 * - Every file is a save except save states (`.state`, `.state1`, `.state.auto`, thumbnails) and hidden files.
 * - Files are grouped by (directory, basename); the saves directory itself and one level of subfolders
 *   (RetroArch's "sort saves by core / content directory") are supported, deeper levels are ignored.
 * - A group is matched to a ROM with the same basename; if that ROM's SHA-1 is in the registry the game is
 *   matched to its profile, otherwise it is reported as an unmatched local game.
 */
public object RetroArchScanner {
    private val STATE = Regex("""\.state\d*(\.auto)?(\.png)?$""", RegexOption.IGNORE_CASE)

    public fun scan(
        files: List<SaveFile>,
        roms: RomIndex,
        catalog: RegistryCatalog,
    ): List<DetectedGame> =
        files
            .filter { isSave(it.path) && it.path.count { c -> c == '/' } <= 1 }
            .groupBy { dir(it.path) to baseName(it.path) }
            .toSortedMap(compareBy({ it.first }, { it.second }))
            .map { (key, group) ->
                detect(key.first, key.second, group.map { fileName(it.path) }.sorted(), roms, catalog)
            }

    private fun isSave(path: String): Boolean {
        val name = fileName(path)
        return !name.startsWith('.') && !STATE.containsMatchIn(name)
    }

    private fun dir(path: String): String = path.substringBeforeLast('/', "")

    private fun detect(
        dir: String,
        base: String,
        names: List<String>,
        roms: RomIndex,
        catalog: RegistryCatalog,
    ): DetectedGame {
        val rom = identifyRom(roms.candidates(base), roms, catalog)
        val profile = rom.profile
        val identities = listOfNotNull(rom.sha1?.let { Identity.of(IdentityType.ROM_SHA1, it) })
        val key = "retroarch:" + if (dir.isEmpty()) base else "$dir/$base"
        val location = locationFor(dir, names.map(::exactPattern), profile)
        return if (profile != null) {
            DetectedGame(profile.name, profile, key, identities, location, MatchKind.ROM_HASH, rom.notes)
        } else {
            DetectedGame(base, null, key, identities, location, MatchKind.UNMATCHED, rom.notes)
        }
    }

    private class RomIdentification(
        val sha1: String?,
        val profile: GameProfile?,
        val notes: List<String>,
    )

    /** Hashes candidate ROMs until one is in the registry; remembers the first hash even if nothing matches. */
    private fun identifyRom(
        candidates: List<RomFile>,
        roms: RomIndex,
        catalog: RegistryCatalog,
    ): RomIdentification {
        val (archives, plain) =
            candidates.partition {
                it.path.substringAfterLast('.', "").lowercase() in
                    RomIndex.ARCHIVE_EXTENSIONS
            }
        val notes = archives.map { "ROM '${fileName(it.path)}' is an archive; archive ROMs are not matched yet." }
        var firstSha: String? = null
        for (rom in plain) {
            val sha = roms.sha1(rom)
            firstSha = firstSha ?: sha
            val profile = sha?.let(catalog::byRomSha1)
            if (profile != null) return RomIdentification(sha, profile, notes)
        }
        return RomIdentification(firstSha, null, notes)
    }

    private fun locationFor(
        dir: String,
        patterns: List<String>,
        profile: GameProfile?,
    ): DetectedLocation {
        val fromProfile = profile?.locations?.firstOrNull { it.runner == RUNNER_RETROARCH }
        return DetectedLocation(
            rootPath = dir,
            patterns = patterns,
            runner = RUNNER_RETROARCH,
            core = fromProfile?.core,
            format = fromProfile?.format ?: UNKNOWN_FORMAT,
        )
    }

    /** A glob that matches exactly [name]. Glob wildcards inside file names are replaced by `?` (one char). */
    internal fun exactPattern(name: String): String = name.replace('*', '?')
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Glob
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.RegistryCatalog

/**
 * Matches a granted folder against registry location hints (e.g. `Android/media/<package>/save/`).
 *
 * [folderPath] is the folder's path on its storage volume without the volume (`Android/media/com.x/save`).
 * A profile location matches if the hint points at the folder itself, or at a directory inside it (then the
 * location's root is that subdirectory), **and** at least one file below that root matches the location's
 * `files` globs. Hints with `<placeholders>` are never matched, nor are locations of runners that have a
 * runner profile (the runner profile governs those).
 */
public object HintMatcher {
    public fun scan(
        folderPath: String,
        files: List<SaveFile>,
        catalog: RegistryCatalog,
    ): List<DetectedGame> {
        val folder = normalise(folderPath)
        return catalog.games.flatMap { game ->
            game.locations
                .filter { catalog.runner(it.runner) == null && !it.hint.isNullOrBlank() && '<' !in it.hint }
                .mapNotNull { loc ->
                    val root = rootWithin(folder, normalise(loc.hint.orEmpty())) ?: return@mapNotNull null
                    val globs = loc.files.map(Glob::compile)
                    val inRoot =
                        files.mapNotNull { f -> relativeTo(f.path, root) }
                    if (inRoot.none { Glob.matchesAny(globs, it) }) return@mapNotNull null
                    DetectedGame(
                        name = game.name,
                        profile = game,
                        stableKey = "hint:${game.gameId}:${loc.runner}",
                        identities = game.identityList(),
                        location = DetectedLocation(root, loc.files, loc.runner, loc.core, loc.format),
                        matchedBy = MatchKind.PATH_HINT,
                    )
                }
        }
    }

    /** `""` if the hint equals the folder, the remaining sub-path if the hint is inside it, else null. */
    private fun rootWithin(
        folder: String,
        hint: String,
    ): String? =
        when {
            hint == folder -> ""
            folder.isEmpty() -> hint
            hint.startsWith("$folder/") -> hint.removePrefix("$folder/")
            else -> null
        }

    private fun relativeTo(
        path: String,
        root: String,
    ): String? =
        when {
            root.isEmpty() -> path
            path.startsWith("$root/") -> path.removePrefix("$root/")
            else -> null
        }

    private fun normalise(path: String): String = path.trim().trim('/').replace(Regex("/+"), "/")
}

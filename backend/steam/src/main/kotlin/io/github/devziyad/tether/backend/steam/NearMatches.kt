// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/**
 * A local file that Tether ignores because its name does not match the game's patterns, but that looks like a save
 * the user meant to put there.
 *
 * @property path the file's path relative to the game's folder.
 * @property looksLike the name it would have without the duplicate suffix, which does match.
 */
public data class NearMatch(
    val path: String,
    val looksLike: String,
)

/**
 * Finds the one near-miss that is easy to make: Android's file picker saves a file over an existing one under a new
 * name, such as `user1 (1).dat`, which does not match `user?.dat`, so the sync ignores it and says "Already in sync"
 * (`docs/steam.md`). Only that exact pattern is reported: a space and a number in parentheses just before the
 * extension. Nothing here changes a file; it only lets the game page say so.
 */
public object NearMatches {
    private val DUPLICATE_SUFFIX = Regex("""^(.*?)\s*\(\d+\)(\.[^./]*)?$""")

    /** The near-matches among [localPaths] (relative to the folder). A file the mapping covers is never one. */
    public fun find(
        localPaths: Collection<String>,
        mapping: CloudMapping,
    ): List<NearMatch> =
        localPaths
            .filterNot(mapping::covers)
            .mapNotNull { path -> withoutSuffix(path)?.takeIf(mapping::covers)?.let { NearMatch(path, it) } }
            .sortedBy { it.path }

    /** The text for the game page, or null when [found] is empty. */
    public fun warning(found: List<NearMatch>): String? =
        if (found.isEmpty()) {
            null
        } else {
            val names = found.joinToString { "\"${it.path}\" (looks like \"${it.looksLike}\")" }
            "Not synced: $names. The name does not match, so Tether ignores it. Delete the old file or replace it " +
                "(choose Replace in the file picker), then the right name is the only one."
        }

    private fun withoutSuffix(path: String): String? {
        val slash = path.lastIndexOf('/')
        val folder = path.substring(0, slash + 1)
        val name = path.substring(slash + 1)
        val match = DUPLICATE_SUFFIX.matchEntire(name) ?: return null
        val base = match.groupValues[1]
        return if (base.isEmpty()) null else folder + base + match.groupValues[2]
    }
}

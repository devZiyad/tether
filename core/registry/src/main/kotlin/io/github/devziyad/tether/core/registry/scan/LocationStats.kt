// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Glob
import io.github.devziyad.tether.core.model.SaveFile

/** Size and recency of the files a location covers; cached in the database for the library screen. */
public data class LocationStats(
    val totalBytes: Long,
    val fileCount: Int,
    val newestMtime: Long?,
) {
    public companion object {
        /** Stats of the files under [rootPath] (relative to the folder listing) that match [patterns]. */
        public fun of(
            folderFiles: List<SaveFile>,
            rootPath: String,
            patterns: List<String>,
        ): LocationStats {
            val globs = patterns.map(Glob::compile)
            val prefix = if (rootPath.isEmpty()) "" else "$rootPath/"
            val matching =
                folderFiles.filter {
                    it.path.startsWith(prefix) && Glob.matchesAny(globs, it.path.removePrefix(prefix))
                }
            return LocationStats(matching.sumOf { it.size }, matching.size, matching.maxOfOrNull { it.mtime })
        }
    }
}

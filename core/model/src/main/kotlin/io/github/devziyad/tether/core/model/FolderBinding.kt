// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

/**
 * What the user told us a granted folder is, which decides how it is scanned. There is no per-runner code:
 * a [Runner] binding just names a runner profile from the registry.
 */
public sealed interface FolderBinding {
    /** The folder holds the saves of the runner whose profile id is [runnerId]. */
    public data class Runner(
        val runnerId: String,
    ) : FolderBinding

    /** A ROM folder, only read to identify games for runners whose profile `needs` ROMs. */
    public data object Roms : FolderBinding

    /** Any other folder: matched against registry location hints, or used for games added by hand. */
    public data object Other : FolderBinding

    /** Stable text form stored in the database. */
    public fun encode(): String =
        when (this) {
            is Runner -> "runner:$runnerId"
            Roms -> "roms"
            Other -> "other"
        }

    public companion object {
        /** Reads [text] written by [encode]; anything unrecognised becomes [Other]. */
        public fun decode(text: String): FolderBinding =
            when {
                text == "roms" -> Roms
                text.startsWith("runner:") && text.length > "runner:".length -> Runner(text.removePrefix("runner:"))
                else -> Other
            }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

/** What the user told us a granted folder contains; decides how it is scanned. */
public enum class FolderRole {
    /** RetroArch's save directory (`.srm` and friends; save states are ignored). */
    RETROARCH_SAVES,

    /** A ROM directory, only read to identify the games whose saves are in a [RETROARCH_SAVES] folder. */
    RETROARCH_ROMS,

    /** The shared "Saves folder" of Peanuts Native: one subfolder per Switch title ID. */
    PEANUTS_SAVES,

    /** Any other folder: matched against registry location hints, or added manually. */
    OTHER,
}

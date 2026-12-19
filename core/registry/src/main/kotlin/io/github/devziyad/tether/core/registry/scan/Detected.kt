// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.registry.GameProfile

/** Format tag used when nothing (registry or user) says what the save format is. Never guessed. */
public const val UNKNOWN_FORMAT: String = "unknown"

/**
 * Logical runner label for saves found in a Peanuts Native "Saves folder" when no registry profile names the
 * runner. This is an internal label, **not** an Android package name.
 */
public const val RUNNER_PEANUTS_NATIVE: String = "peanuts-native"

/** How a [DetectedGame] was recognised. */
public enum class MatchKind {
    /** SHA-1 of the ROM equals a registry identity. */
    ROM_HASH,

    /** Folder name equals a registry Switch title ID. */
    TITLE_ID,

    /** The granted folder is where a registry location's `hint` says saves live. */
    PATH_HINT,

    /** Found on disk but not in the registry: shown as a local, unmatched game. */
    UNMATCHED,
}

/** Where a game's saves are, relative to the granted folder. */
public data class DetectedLocation(
    /** Directory relative to the granted folder, `""` for the folder itself. */
    val rootPath: String,
    /** Globs relative to [rootPath]. */
    val patterns: List<String>,
    val runner: String,
    val core: String?,
    val format: String,
)

/**
 * One game found by a scanner.
 *
 * @property profile the registry profile if matched, otherwise null (then [name] is derived from file names).
 * @property stableKey identifies this game across rescans when [profile] is null, e.g. `retroarch:Core/My Game`.
 */
public data class DetectedGame(
    val name: String,
    val profile: GameProfile?,
    val stableKey: String,
    val identities: List<Identity>,
    val location: DetectedLocation,
    val matchedBy: MatchKind,
    val notes: List<String> = emptyList(),
)

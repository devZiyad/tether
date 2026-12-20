// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.registry.GameProfile
import io.github.devziyad.tether.core.registry.LockEffect

/** Format tag used when nothing (registry or user) says what the save format is. Never guessed. */
public const val UNKNOWN_FORMAT: String = "unknown"

/** How a [DetectedGame] was recognised. */
public enum class MatchKind {
    /** SHA-1 of the ROM equals a registry identity. */
    ROM_HASH,

    /** A Switch title ID derived by the runner profile equals a registry identity. */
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
    /** Id of the runner profile (or, for hint matches, the registry location's runner). */
    val runner: String,
    val core: String?,
    val format: String,
)

/** A runner's "may be in use" signal found next to a save set. */
public data class DetectedLock(
    /** Path of the signalling file, relative to the granted folder. */
    val path: String,
    val effect: LockEffect,
    /** What the runner profile says the signal means, if known. */
    val meaning: String?,
)

/**
 * One game found by a scanner.
 *
 * @property profile the registry profile if matched, otherwise null (then [name] comes from the runner profile).
 * @property stableKey identifies this game across rescans, e.g. `retroarch:Core/My Game`.
 * @property lock set if the runner's lock signal exists for this game.
 */
public data class DetectedGame(
    val name: String,
    val profile: GameProfile?,
    val stableKey: String,
    val identities: List<Identity>,
    val location: DetectedLocation,
    val matchedBy: MatchKind,
    val notes: List<String> = emptyList(),
    val lock: DetectedLock? = null,
)

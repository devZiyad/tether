// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How one runner (an emulator, a port, Peanuts Native, ...) lays out its saves, as registry data
 * (`runners/<runnerId>.json`, SPEC section 4). The app has no runner-specific code: it only interprets this.
 * Schema: `:registry-schema`. All `match` patterns are RE2 regular expressions (linear time, see ADR 0004).
 */
@Serializable
public data class RunnerProfile(
    val runnerId: String,
    val name: String,
    /** Path on the storage volume the folder picker opens at, for example `Penuts/Saves`. Informational. */
    val suggestedFolder: String? = null,
    /**
     * Android package names of the runner's app(s). Session detection watches them and "sync then launch" forwards
     * only to them. Empty means the runner is synced but not session-detected.
     */
    val packages: List<String> = emptyList(),
    /** Extra folders the runner needs for identification. Only `"roms"` is defined. */
    val needs: List<String> = emptyList(),
    /** Default save-format tag of this runner, if it is known. Absent means unknown, never guessed. */
    val format: String? = null,
    val unit: UnitSpec,
    val rules: List<Rule>,
    val notes: String? = null,
)

/** What one game ("unit") of this runner looks like and how it is named and identified. */
@Serializable
public data class UnitSpec(
    /** Stable key of the unit across rescans, a template over the rules' named groups. */
    val key: String,
    /** Display name used when no game profile matches, a template. */
    val name: String,
    val identity: List<IdentitySpec> = emptyList(),
)

/**
 * One way to derive an identity for a unit: exactly one of [value] (a template giving the identity itself,
 * for `switchTitleId`) or [romWithBasename] (a template naming a ROM file without extension, whose SHA-1
 * becomes a `romSha1` identity; needs the `"roms"` folder).
 */
@Serializable
public data class IdentitySpec(
    val type: String,
    val value: String? = null,
    val romWithBasename: String? = null,
)

@Serializable
public enum class RuleKind {
    /** The file is not part of any save set. */
    @SerialName("ignore")
    IGNORE,

    /** The file belongs to the save set of the unit named by the rule's groups. */
    @SerialName("save")
    SAVE,

    /** The file signals that the unit may be in use by the runner. */
    @SerialName("lock")
    LOCK,
}

@Serializable
public enum class LockEffect {
    /** Ask for explicit confirmation before touching the save set. */
    @SerialName("warn")
    WARN,

    /** Refuse to restore while the lock exists. */
    @SerialName("block")
    BLOCK,
}

/**
 * Rules are tried in order against each path (relative to the granted folder); the first one whose [match]
 * is found in the path decides. A file that matches no rule is ignored.
 */
@Serializable
public data class Rule(
    /** RE2 regular expression with named groups, written `(?<name>...)`. Anchor it with `^`/`$` yourself. */
    val match: String,
    @SerialName("as") val kind: RuleKind,
    /** `save` rules only: glob template added to the unit's save set. Without it, the matched file itself is. */
    val include: String? = null,
    /** `lock` rules only; defaults to [LockEffect.WARN]. */
    val effect: LockEffect? = null,
    /** `lock` rules only: what the signal means, once known. Documentation. */
    val meaning: String? = null,
)

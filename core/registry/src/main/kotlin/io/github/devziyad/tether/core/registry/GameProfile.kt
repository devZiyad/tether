// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import kotlinx.serialization.Serializable

/** One game of the registry (`games/<gameId>.json`, SPEC section 4). Schema: `:registry-schema`. */
@Serializable
public data class GameProfile(
    val gameId: String,
    val name: String,
    val identities: ProfileIdentities = ProfileIdentities(),
    val locations: List<ProfileLocation>,
    val transforms: List<TransformRef> = emptyList(),
    val steamCloud: SteamCloud? = null,
    val notes: String? = null,
) {
    /** All identities of this game as normalised [Identity] values. Throws if any value is malformed. */
    public fun identityList(): List<Identity> =
        buildList {
            identities.romSha1.forEach { add(Identity.of(IdentityType.ROM_SHA1, it)) }
            identities.steamAppId?.let { add(Identity.of(IdentityType.STEAM_APP_ID, it.toString())) }
            identities.switchTitleId?.let { add(Identity.of(IdentityType.SWITCH_TITLE_ID, it)) }
        }
}

@Serializable
public data class ProfileIdentities(
    val romSha1: List<String> = emptyList(),
    val steamAppId: Long? = null,
    val switchTitleId: String? = null,
)

@Serializable
public data class ProfileLocation(
    /** A runner id from `runners/`, or an Android package name for runners without a profile (hint matching). */
    val runner: String,
    val core: String? = null,
    val format: String,
    val hint: String? = null,
    val files: List<String>,
)

/** Phase 4: parsed but unused in Phase 1. */
@Serializable
public data class TransformRef(
    val from: String,
    val to: String,
    val module: String,
)

/** Phase 3: parsed but unused in Phase 1. */
@Serializable
public data class SteamCloud(
    val appId: Long,
    val format: String,
    val root: String,
    val files: List<String>,
)

/**
 * A request for a game that the registry does not have yet, published in the registry's own index so the app can say
 * "already requested" without asking anyone anything. Matched by [steamAppId], never by name.
 */
@Serializable
public data class GameRequest(
    val steamAppId: Long,
    val name: String,
    /** The GitHub issue of the request, so the user can add evidence or a thumbs-up. */
    val issue: String,
    /** `requested` (nobody has started) or `in-progress`. Unknown values read as `requested`. */
    val state: String = STATE_REQUESTED,
) {
    public companion object {
        public const val STATE_REQUESTED: String = "requested"
        public const val STATE_IN_PROGRESS: String = "in-progress"
    }
}

/** The distributable registry (`registry.json`): every runner and game profile in one file. */
@Serializable
public data class RegistryDocument(
    val schemaVersion: Int,
    val version: String,
    val generatedAt: String? = null,
    val runners: List<RunnerProfile> = emptyList(),
    val games: List<GameProfile>,
    /** Open requests for games not in the registry yet (optional; an older registry has none). */
    val requests: List<GameRequest> = emptyList(),
)

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.devziyad.tether.core.data.repo.ScannedGame
import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.registry.GameProfile
import io.github.devziyad.tether.core.registry.ProfileIdentities
import io.github.devziyad.tether.core.registry.ProfileLocation
import io.github.devziyad.tether.core.registry.scan.DetectedGame
import io.github.devziyad.tether.core.registry.scan.DetectedLocation
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.registry.scan.MatchKind

// Synthetic data only.
internal fun inMemoryDb(): TetherDatabase =
    Room
        .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TetherDatabase::class.java)
        .allowMainThreadQueries()
        .build()

internal val SHA = "ab".repeat(20)

internal fun profile(id: String) =
    GameProfile(
        gameId = id,
        name = "Profile $id",
        identities = ProfileIdentities(romSha1 = listOf(SHA)),
        locations = listOf(ProfileLocation("retroarch", null, "fmt-$id", null, listOf("*.srm"))),
    )

internal fun unmatched(
    key: String,
    root: String = "",
    patterns: List<String> = listOf("$key.srm"),
) = ScannedGame(
    DetectedGame(
        name = key,
        profile = null,
        stableKey = "retroarch:$key",
        identities = emptyList(),
        location = DetectedLocation(root, patterns, "retroarch", null, "unknown"),
        matchedBy = MatchKind.UNMATCHED,
    ),
    LocationStats(100, 1, 5),
)

internal fun matched(
    key: String,
    id: String,
) = ScannedGame(
    DetectedGame(
        name = "Profile $id",
        profile = profile(id),
        stableKey = "retroarch:$key",
        identities = listOf(Identity(IdentityType.ROM_SHA1, SHA)),
        location = DetectedLocation("", listOf("$key.srm"), "retroarch", null, "fmt-$id"),
        matchedBy = MatchKind.ROM_HASH,
    ),
    LocationStats(100, 1, 7),
)

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.GameProfile
import io.github.devziyad.tether.core.registry.ProfileLocation
import io.github.devziyad.tether.core.registry.RegistryCatalog

/**
 * Finds games in a Peanuts Native "Saves folder": every top-level subfolder whose name is a 16-digit hex
 * Switch title ID is one game, and everything inside it is its save set. Other entries are ignored.
 */
public object PeanutsScanner {
    public fun scan(
        files: List<SaveFile>,
        catalog: RegistryCatalog,
    ): List<DetectedGame> =
        files
            .filter { '/' in it.path }
            .groupBy { it.path.substringBefore('/') }
            .filterKeys(Identity::isSwitchTitleId)
            .toSortedMap()
            .map { (folder, _) -> detect(folder, catalog) }

    private fun detect(
        folder: String,
        catalog: RegistryCatalog,
    ): DetectedGame {
        val titleId = Identity.of(IdentityType.SWITCH_TITLE_ID, folder)
        val profile = catalog.bySwitchTitleId(titleId.value)
        val fromProfile = profile?.let(::pickLocation)
        val location =
            DetectedLocation(
                rootPath = folder,
                patterns = listOf("**"),
                runner = fromProfile?.runner ?: RUNNER_PEANUTS_NATIVE,
                core = null,
                format = fromProfile?.format ?: UNKNOWN_FORMAT,
            )
        return if (profile != null) {
            DetectedGame(
                profile.name,
                profile,
                "switch:${titleId.value}",
                listOf(titleId),
                location,
                MatchKind.TITLE_ID,
            )
        } else {
            DetectedGame(
                "Switch title ${titleId.value}",
                null,
                "switch:${titleId.value}",
                listOf(titleId),
                location,
                MatchKind.UNMATCHED,
            )
        }
    }

    /** The profile's only location, or (if several) the one whose runner mentions Peanuts; never a guess. */
    private fun pickLocation(profile: GameProfile): ProfileLocation? =
        profile.locations.singleOrNull()
            ?: profile.locations.firstOrNull { it.runner.contains("peanuts", ignoreCase = true) }
}

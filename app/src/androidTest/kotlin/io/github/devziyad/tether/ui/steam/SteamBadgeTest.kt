// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import io.github.devziyad.tether.backend.steam.SteamAccess
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SteamBadgeTest {
    @Test
    fun aFailedOwnershipReadShowsItsReasonInsteadOfNothing() {
        assertEquals(
            "Could not check whether you own this game: Steam refused the logon (AccessDenied)",
            steamBadge(null, "Steam refused the logon (AccessDenied)"),
        )
    }

    @Test
    fun notBeingSignedInSaysNothing() {
        assertNull(steamBadge(null, null))
    }

    @Test
    fun aKnownAccessWinsOverAStaleProblem() {
        assertEquals("On Steam: available through family sharing", steamBadge(SteamAccess.BORROWED, "old problem"))
    }
}

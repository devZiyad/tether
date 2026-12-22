// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import io.github.devziyad.tether.core.sync.SyncOutcome
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SyncTextTest {
    @Test
    fun aResultNamesTheRemoteItHappenedWith() {
        assertEquals("Already in sync with Steam Cloud.", SyncText.outcome(SyncOutcome.UpToDate, "Steam Cloud"))
        assertEquals("Already in sync with your server.", SyncText.outcome(SyncOutcome.UpToDate, "your server"))
    }

    @Test
    fun theConflictBannerNamesTheRemote() {
        assertEquals(
            "The saves on this device and Steam Cloud differ. Nothing was overwritten.",
            SyncText.conflictBanner("Steam Cloud"),
        )
    }

    @Test
    fun eachRemoteGetsItsOwnStatusLineAndANeverSyncedOneGetsNone() {
        assertEquals(
            "Steam Cloud: last checked 5 minutes ago: Pulled the newer save",
            SyncText.statusLine("Steam Cloud", "5 minutes ago", "Pulled the newer save"),
        )
        assertEquals("Your server: last checked yesterday", SyncText.statusLine("your server", "yesterday", null))
        assertNull(SyncText.statusLine("Steam Cloud", null, "x"))
    }
}

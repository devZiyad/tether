// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.devziyad.tether.MainActivity
import io.github.devziyad.tether.backend.steam.SteamAccess
import org.junit.Rule
import org.junit.Test

/** Presence was never sent to Steam, so the switch must say so where it can be switched on. */
class PresenceNoteTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun thePresenceSwitchSaysItWasNeverTested() {
        val owned = GameSteamUi(1, enabled = false, presence = false, access = SteamAccess.OWNED, manual = false)
        compose.runOnUiThread { compose.activity.setContent { Column { PresenceRows(owned) {} } } }
        compose.onNodeWithText("Show on Steam that I'm playing this game").assertIsEnabled()
        compose.onNodeWithText("Never tested with Steam", substring = true).assertIsDisplayed()
    }
}

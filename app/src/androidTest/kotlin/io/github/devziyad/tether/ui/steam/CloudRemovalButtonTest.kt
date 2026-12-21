// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.devziyad.tether.MainActivity
import org.junit.Rule
import org.junit.Test

/** Removing files was never tried against Steam and is always refused, so it must not look available. */
class CloudRemovalButtonTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun removingCloudFilesIsDisabledAndSaysWhy() {
        compose.runOnUiThread { compose.activity.setContent { Column { CloudRemovalButton(onClick = {}) } } }

        compose.onNodeWithText("Remove files from Steam Cloud…").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Not available yet", substring = true).assertIsDisplayed()
    }
}

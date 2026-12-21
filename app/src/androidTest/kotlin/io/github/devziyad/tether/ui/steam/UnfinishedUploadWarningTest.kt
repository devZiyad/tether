// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.devziyad.tether.MainActivity
import org.junit.Rule
import org.junit.Test

class UnfinishedUploadWarningTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun itSaysToLetThePcFinishUploadingFirst() {
        compose.runOnUiThread { compose.activity.setContent { UnfinishedUploadWarning() } }

        compose.onNodeWithText("let Steam on your PC finish uploading", substring = true).assertIsDisplayed()
    }
}

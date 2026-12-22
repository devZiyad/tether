// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.common

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.devziyad.tether.MainActivity
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/** What a screen reader such as TalkBack gets to say. */
class ScreenReaderTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun aSwitchIsReadTogetherWithItsText() {
        var changed: Boolean? = null
        compose.runOnUiThread {
            compose.activity.setContent { LabelledSwitch("Example setting", false, { changed = it }) }
        }
        compose
            .onNode(isToggleable())
            .assertIsOff()
        compose.onNodeWithText("Example setting").assertIsOff().performClick()
        compose.runOnIdle { assertEquals(true, changed) }
    }

    @Test
    fun theAddButtonHasAName() {
        compose.runOnUiThread { compose.activity.setContent { AddButton("Add folder") {} } }
        compose.onNode(hasClickAction()).assertContentDescriptionEquals("Add folder")
    }
}

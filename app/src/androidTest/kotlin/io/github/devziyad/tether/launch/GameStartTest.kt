// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// Another app chooses the intent, so whatever Android answers must never crash Tether.
@RunWith(AndroidJUnit4::class)
class GameStartTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun answering(answer: () -> Unit) =
        object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) = answer()
        }

    @Test
    fun aStartThatAndroidRefusesIsReportedInsteadOfCrashing() {
        val refusing = answering { throw SecurityException("Permission Denial: not exported") }
        assertNotNull(startGame(refusing, Intent()))
    }

    @Test
    fun aMissingActivityIsReported() {
        val missing = answering { throw ActivityNotFoundException("example") }
        assertNotNull(startGame(missing, Intent()))
    }

    @Test
    fun aFileAddressThatAndroidDoesNotLetAppsPassOnIsReportedInsteadOfCrashing() {
        // The real context: Android itself refuses file:// addresses that leave the app.
        val target =
            Intent(Intent.ACTION_VIEW, Uri.parse("file:///example/example.rom"))
                .setPackage("example.notinstalled")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNotNull(startGame(context, target))
    }

    @Test
    fun anAcceptedStartReportsNothing() {
        assertNull(startGame(answering { }, Intent()))
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The real activity with requests that are always refused, so nothing is synced or started.
@RunWith(AndroidJUnit4::class)
class LaunchActivityTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun request(configure: Intent.() -> Unit) =
        Intent(SyncThenLaunch.ACTION).setClass(context, LaunchActivity::class.java).apply(configure)

    private fun ActivityScenario<LaunchActivity>.reason(): String? {
        var reason: String? = null
        onActivity { reason = (it.viewModel.ui.value as? LaunchUi.Refused)?.reason }
        return reason
    }

    /** Waits until the refusal shown contains [text], and returns the last one seen. */
    private fun ActivityScenario<LaunchActivity>.awaitReason(text: String): String? {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (reason()?.contains(text) != true && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MILLIS)
        return reason()
    }

    @Test
    fun aSecondRequestReplacesTheOneOnScreen() {
        val first = request { putExtra(SyncThenLaunch.EXTRA_GAME_ID, "example-unknown") }
        ActivityScenario.launch<LaunchActivity>(first).use { scenario ->
            assertEquals("Tether does not know that game.", scenario.awaitReason("does not know"))

            val notARunner = Intent("example.action.VIEW").setPackage("example.notarunner")
            context.startActivity(
                request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, notARunner) }
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            val second = scenario.awaitReason("listed in the registry")
            assertTrue(second.orEmpty().contains("listed in the registry"), "still showing: $second")
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val POLL_MILLIS = 100L
    }
}

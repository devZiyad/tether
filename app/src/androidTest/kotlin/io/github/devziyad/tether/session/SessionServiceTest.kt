// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import android.app.ActivityManager
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Starts the real service in the app process. It needs usage access, which the test grants to itself with `appops`
// (works on an emulator / debuggable build only). Run on the emulator, not on a phone with real data.
@RunWith(AndroidJUnit4::class)
class SessionServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // Reads the output to the end, which is how to wait for the command to finish (closing the stream straight away
    // lets the test race the command: seen once as "usage access not granted yet").
    private fun shell(command: String) {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private fun waitForUsageAccess(granted: Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (UsageAccess.isGranted(context) != granted && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    @Suppress("DEPRECATION") // still reports this app's own services, which is all we ask
    private fun running(): Boolean =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == SessionService::class.java.name }

    private fun waitFor(
        want: Boolean,
        millis: Long = 8_000,
    ): Boolean {
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end) {
            if (running() == want) return true
            Thread.sleep(100)
        }
        return running() == want
    }

    @After
    fun after() {
        SessionService.stop(context)
        shell("appops set ${context.packageName} GET_USAGE_STATS default")
    }

    @Test
    fun withoutUsageAccessTheServiceStopsItselfInsteadOfRunningForNothing() {
        shell("appops set ${context.packageName} GET_USAGE_STATS deny")
        waitForUsageAccess(granted = false)
        assertFalse(UsageAccess.isGranted(context))
        SessionService.start(context)
        assertTrue(waitFor(false), "service must not stay running without usage access")
    }

    // Android itself answers "no events", which would read as "the game was never opened".
    @Test
    fun withoutUsageAccessAskingForEventsFailsInsteadOfFindingNone() {
        // "default": never granted. "ignore": switched off again in the settings.
        for (mode in listOf("default", "ignore")) {
            shell("appops set ${context.packageName} GET_USAGE_STATS $mode")
            waitForUsageAccess(granted = false)
            assertFailsWith<SecurityException>(mode) {
                runBlocking { UsageStatsSource(context, setOf("example.app")).events(0, System.currentTimeMillis()) }
            }
        }
    }

    @Test
    fun withUsageAccessTheServiceRunsAsAForegroundServiceAndStopsOnRequest() {
        shell("appops set ${context.packageName} GET_USAGE_STATS allow")
        waitForUsageAccess(granted = true)
        assertTrue(UsageAccess.isGranted(context))
        SessionService.start(context)
        assertTrue(waitFor(true), "service should be running")
        Thread.sleep(3_000) // survives its first polls (reads UsageStats, the registry and the database)
        assertTrue(running(), "service should still be running after polling")
        SessionService.stop(context)
        assertTrue(waitFor(false), "service should stop")
    }

    @Test
    fun reconcileFollowsTheSettingAndThePermission() {
        shell("appops set ${context.packageName} GET_USAGE_STATS allow")
        waitForUsageAccess(granted = true)
        SessionService.reconcile(context, enabled = true)
        assertTrue(waitFor(true))
        SessionService.reconcile(context, enabled = false)
        assertTrue(waitFor(false))
    }
}

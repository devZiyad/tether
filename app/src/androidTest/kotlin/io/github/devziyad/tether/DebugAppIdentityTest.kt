// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import kotlin.test.assertEquals

/** A debug build must install next to Tether, never over it: installing over it would expose the user's data to it. */
class DebugAppIdentityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun theDebugBuildIsASeparateAppWithItsOwnName() {
        assertEquals("io.github.devziyad.tether.debug", context.packageName)
        assertEquals("Tether Debug", context.applicationInfo.loadLabel(context.packageManager).toString())
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.session

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenCheckTest {
    private val boot = 100_000_000L
    private val minute = 60_000L

    private fun resumed(at: Long) = UsageEvent("example.app", foreground = true, time = at)

    private fun paused(at: Long) = UsageEvent("example.app", foreground = false, time = at)

    private fun mayBeOpen(
        events: List<UsageEvent>?,
        closedAt: Long? = null,
        coveredFrom: Long = 0,
    ) = OpenCheck.mayBeOpen(events, coveredFrom, boot, closedAt)

    @Test
    fun `an app that was left but not closed may be open, however long ago`() {
        assertTrue(mayBeOpen(listOf(resumed(boot + minute))))
        assertTrue(mayBeOpen(listOf(resumed(boot + minute), paused(boot + 2 * minute))))
    }

    @Test
    fun `an app that was not opened since the device started is closed`() {
        assertFalse(mayBeOpen(emptyList()))
        assertFalse(mayBeOpen(listOf(resumed(boot - 60 * minute), paused(boot - 50 * minute))))
    }

    @Test
    fun `what cannot be seen may be open`() {
        assertTrue(mayBeOpen(null))
        assertTrue(mayBeOpen(emptyList(), coveredFrom = boot + minute))
    }

    @Test
    fun `the user's word counts until the app is opened again`() {
        val closedAt = boot + 10 * minute
        assertFalse(mayBeOpen(null, closedAt))
        assertFalse(mayBeOpen(listOf(resumed(closedAt - minute), paused(closedAt - 1)), closedAt))
        assertTrue(mayBeOpen(listOf(resumed(closedAt + 1), paused(closedAt + 2)), closedAt))
    }
}

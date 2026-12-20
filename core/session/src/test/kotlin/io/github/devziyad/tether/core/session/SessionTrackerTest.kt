// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.session

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Invented package names and times.
class SessionTrackerTest {
    private val packages = mapOf("com.example.alpha" to "alpha", "com.example.beta" to "beta")
    private val grace = 20_000L

    private fun tracker() = SessionTracker(packages, grace)

    private fun fg(
        pkg: String,
        t: Long,
    ) = UsageEvent(pkg, true, t)

    private fun bg(
        pkg: String,
        t: Long,
    ) = UsageEvent(pkg, false, t)

    private val alpha = "com.example.alpha"
    private val beta = "com.example.beta"

    @Test
    fun aSessionStartsAndEndsWithTheTimesTheAppActuallyLeftAndEntered() {
        val t = tracker()
        val started = t.onEvents(listOf(fg(alpha, 1_000)), now = 2_000)
        assertEquals(listOf(SessionEvent.Started(ActiveSession("alpha", alpha, 1_000))), started)
        assertTrue(t.runnerInForeground())
        // Noticed 60 s late; the end time is still when the app left.
        val ended = t.onEvents(listOf(bg(alpha, 100_000)), now = 160_000)
        assertEquals(listOf(SessionEvent.Ended(ActiveSession("alpha", alpha, 1_000), 100_000)), ended)
        assertNull(t.active())
    }

    @Test
    fun theSessionStaysOpenDuringTheGracePeriodAndEndsAfterIt() {
        val t = tracker()
        t.onEvents(listOf(fg(alpha, 0)), now = 0)
        assertEquals(emptyList(), t.onEvents(listOf(bg(alpha, 10_000)), now = 10_000))
        assertTrue(!t.runnerInForeground(), "in the background but not yet ended")
        assertEquals(emptyList(), t.onEvents(emptyList(), now = 29_000))
        val ended = t.onEvents(emptyList(), now = 30_000)
        assertEquals(10_000L, (ended.single() as SessionEvent.Ended).endedAt)
    }

    @Test
    fun anAppsOwnScreenChangesAndShortTripsDoNotSplitTheSession() {
        val t = tracker()
        val events =
            listOf(fg(alpha, 0), bg(alpha, 50_000), fg(alpha, 50_100), bg(alpha, 90_000), fg(alpha, 100_000))
        val out = t.onEvents(events, now = 100_000)
        assertEquals(listOf(SessionEvent.Started(ActiveSession("alpha", alpha, 0))), out)
        assertTrue(t.runnerInForeground())
    }

    @Test
    fun comingBackAfterTheGracePeriodIsANewSession() {
        val t = tracker()
        val out = t.onEvents(listOf(fg(alpha, 0), bg(alpha, 10_000), fg(alpha, 200_000)), now = 200_000)
        assertEquals(3, out.size)
        assertEquals(10_000L, (out[1] as SessionEvent.Ended).endedAt)
        assertEquals(200_000L, (out[2] as SessionEvent.Started).session.startedAt)
    }

    @Test
    fun switchingStraightToAnotherWatchedRunnerEndsTheFirstAtThatMoment() {
        val t = tracker()
        val out = t.onEvents(listOf(fg(alpha, 0), fg(beta, 5_000)), now = 5_000)
        assertEquals(listOf("Started", "Ended", "Started"), out.map { it.javaClass.simpleName })
        assertEquals(5_000L, (out[1] as SessionEvent.Ended).endedAt)
        assertEquals("beta", t.active()?.runnerId)
    }

    @Test
    fun appsThatAreNotWatchedAreIgnoredCompletely() {
        val t = tracker()
        assertEquals(emptyList(), t.onEvents(listOf(fg("com.other.app", 0), bg("com.other.app", 99)), now = 100_000))
        assertNull(t.active())
        // An unwatched app taking over does not end a session by itself; the watched app's own background event does.
        t.onEvents(listOf(fg(alpha, 0), fg("com.other.app", 10), bg(alpha, 11)), now = 12)
        assertEquals(emptyList(), t.onEvents(emptyList(), now = 20))
        assertEquals(11L, (t.onEvents(emptyList(), now = 40_000).single() as SessionEvent.Ended).endedAt)
    }

    @Test
    fun eventsInAnyOrderGiveTheSameResultAsInOrder() {
        val ordered = listOf(fg(alpha, 0), bg(alpha, 1_000), fg(alpha, 2_000), bg(alpha, 90_000))
        val a = tracker().onEvents(ordered, now = 200_000)
        val b = tracker().onEvents(ordered.reversed(), now = 200_000)
        assertEquals(a, b)
        assertEquals(90_000L, (a.last() as SessionEvent.Ended).endedAt)
    }

    @Test
    fun aSessionOpenWhenTheProcessDiedIsClosedFromTheEventsReplayedAfterRestart() {
        val t = tracker()
        t.restore(ActiveSession("alpha", alpha, 1_000))
        assertTrue(t.runnerInForeground())
        val out = t.onEvents(listOf(bg(alpha, 70_000)), now = 500_000)
        assertEquals(listOf(SessionEvent.Ended(ActiveSession("alpha", alpha, 1_000), 70_000)), out)
    }

    @Test
    fun aRestoredSessionWithNoNewEventsStaysOpen() {
        val t = tracker()
        t.restore(ActiveSession("alpha", alpha, 1_000))
        assertEquals(emptyList(), t.onEvents(emptyList(), now = 9_999_999))
        assertTrue(t.runnerInForeground())
    }

    @Test
    fun attributionNeedsExactlyOneChangedGame() {
        assertEquals("g1", Attribution.gameFor(setOf("g1")))
        assertNull(Attribution.gameFor(emptySet()))
        assertNull(Attribution.gameFor(setOf("g1", "g2")))
    }

    @Test
    fun pollingIsFastWhileARunnerIsUpAndBacksOffWhenNothingIs() {
        val p = PollPolicy()
        assertEquals(5_000L, p.next(runnerInForeground = true))
        val idle = List(6) { p.next(runnerInForeground = false) }
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 30_000L, 30_000L, 30_000L), idle)
        assertEquals(5_000L, p.next(runnerInForeground = true))
        assertEquals(5_000L, p.next(runnerInForeground = false), "back-off restarts after activity")
        p.next(false)
        p.reset()
        assertEquals(5_000L, p.next(false))
    }
}

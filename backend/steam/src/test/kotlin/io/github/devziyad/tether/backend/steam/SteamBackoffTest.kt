// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stands for the file on disk: it outlives the objects that use it. */
internal class FakePauseStore : SteamPauseStore {
    override val pause = MutableStateFlow<SteamPause?>(null)

    override suspend fun savePause(pause: SteamPause) {
        this.pause.value = pause
    }
}

// Fakes only: nothing here connects to Steam.
class SteamBackoffTest {
    private val throttled = SteamPauseReason.THROTTLED.durationMillis
    private val taken = SteamPauseReason.SESSION_TAKEN.durationMillis
    private var clock = 1_000_000L
    private var logons = 0
    private val store = FakePauseStore()
    private val backoff = SteamBackoff(store) { clock }

    private suspend fun logOn(
        refusal: SteamUnavailableException? = null,
        with: SteamBackoff = backoff,
    ) = with.guard {
        logons++
        refusal?.let { throw it }
        "ok"
    }

    @Test
    fun throttlingPausesEveryLogonForHalfAnHour() =
        runBlocking<Unit> {
            assertFailsWith<SteamThrottledException> { logOn(SteamThrottledException("slow down")) }
            clock += throttled - 1
            assertFailsWith<SteamThrottledException> { logOn() }
            assertEquals(1, logons)
            clock += 1
            assertEquals("ok", logOn())
        }

    @Test
    fun aTakenSessionPausesForAFewMinutes() =
        runBlocking<Unit> {
            assertFailsWith<SteamSessionTakenException> { logOn(SteamSessionTakenException("elsewhere")) }
            assertFailsWith<SteamThrottledException> { logOn() }
            clock += taken
            assertEquals("ok", logOn())
        }

    @Test
    fun aRestartOfTheAppDoesNotEndThePause() =
        runBlocking<Unit> {
            assertFailsWith<SteamThrottledException> { logOn(SteamThrottledException("slow down")) }
            assertFailsWith<SteamThrottledException> { logOn(with = SteamBackoff(store) { clock }) }
            assertEquals(1, logons)
            clock += throttled
            assertEquals("ok", logOn(with = SteamBackoff(store) { clock }))
        }

    @Test
    fun everyRefusalSaysWhyAndUntilWhen() =
        runBlocking<Unit> {
            val first =
                assertFailsWith<SteamThrottledException> { logOn(SteamThrottledException("RateLimitExceeded")) }
            val later = assertFailsWith<SteamThrottledException> { logOn() }
            val expected = SteamPause(SteamPauseReason.THROTTLED, clock + throttled).describe()
            assertEquals(expected, first.message)
            assertEquals(expected, later.message)
        }

    @Test
    fun aClockThatWasSetBackDoesNotMakeThePauseLonger() =
        runBlocking<Unit> {
            clock = 500 * DAY_MS
            assertFailsWith<SteamThrottledException> { logOn(SteamThrottledException("slow down")) }
            clock -= 365 * DAY_MS
            val restarted = SteamBackoff(store) { clock }
            assertFailsWith<SteamThrottledException> { logOn(with = restarted) }
            clock += throttled
            assertEquals("ok", logOn(with = restarted))
        }

    @Test
    fun aPauseThatCannotBeWrittenStillHoldsUntilTheAppStops() =
        runBlocking<Unit> {
            val full =
                object : SteamPauseStore {
                    override val pause: Flow<SteamPause?> = flowOf(null)

                    override suspend fun savePause(pause: SteamPause) = throw IOException("disk full")
                }
            val unsaved = SteamBackoff(full) { clock }
            assertFailsWith<SteamThrottledException> { logOn(SteamThrottledException("slow down"), unsaved) }
            assertFailsWith<SteamThrottledException> { logOn(with = unsaved) }
            assertEquals(1, logons)
        }

    @Test
    fun aShorterPauseNeverCutsALongerOneShort() =
        runBlocking<Unit> {
            // Two logons were under way at once: one is throttled, then the other loses the session.
            assertFailsWith<SteamSessionTakenException> {
                backoff.guard {
                    runCatching { logOn(SteamThrottledException("slow down")) }
                    throw SteamSessionTakenException("elsewhere")
                }
            }
            clock += taken
            assertFailsWith<SteamThrottledException> { logOn() }
        }

    @Test
    fun anOrdinaryNetworkFailureDoesNotPauseAnything() =
        runBlocking<Unit> {
            assertFailsWith<SteamUnavailableException> { logOn(SteamUnavailableException("no network")) }
            assertEquals("ok", logOn())
            assertNull(store.pause.value)
        }

    @Test
    fun thePauseIsDescribedWithItsReasonAndTime() {
        val at1435 = SteamPause(SteamPauseReason.SESSION_TAKEN, (14 * 60 + 35) * 60_000L)
        val text = at1435.describe(ZoneOffset.UTC)
        assertTrue("35" in text && "logged on somewhere else" in text, text)
    }

    @Test
    fun aScreenStopsShowingThePauseWhenItEnds() =
        runBlocking<Unit> {
            val pause = SteamPause(SteamPauseReason.THROTTLED, System.currentTimeMillis() + 200)
            assertEquals(listOf(pause, null), flowOf(pause).whileItLasts().toList())
            assertEquals(listOf<SteamPause?>(null), flowOf(pause).whileItLasts().toList())
        }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}

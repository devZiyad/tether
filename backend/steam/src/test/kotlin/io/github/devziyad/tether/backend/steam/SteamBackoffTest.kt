// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Fakes only: nothing here connects to Steam.
class SteamBackoffTest {
    private var clock = 1_000_000L
    private var logons = 0
    private val backoff = SteamBackoff { clock }

    private suspend fun logOn(refusal: SteamUnavailableException? = null) =
        backoff.guard {
            logons++
            refusal?.let { throw it }
            "ok"
        }

    @Test
    fun throttlingPausesEveryLogonForHalfAnHour() =
        runBlocking<Unit> {
            assertFailsWith<SteamThrottledException> { logOn(SteamThrottledException("slow down")) }
            clock += SteamBackoff.THROTTLED_MS - 1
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
            clock += SteamBackoff.SESSION_TAKEN_MS
            assertEquals("ok", logOn())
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
            clock += SteamBackoff.SESSION_TAKEN_MS
            assertFailsWith<SteamThrottledException> { logOn() }
        }

    @Test
    fun anOrdinaryNetworkFailureDoesNotPauseAnything() =
        runBlocking<Unit> {
            assertFailsWith<SteamUnavailableException> { logOn(SteamUnavailableException("no network")) }
            assertEquals("ok", logOn())
        }
}

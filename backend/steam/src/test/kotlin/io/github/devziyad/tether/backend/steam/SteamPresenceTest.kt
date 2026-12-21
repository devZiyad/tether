// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNull

// Every id here is made up.
class SteamPresenceTest {
    private class FakePort : SteamPresencePort {
        var blocked: Boolean? = null
        var down = false
        var playFails = false
        val calls = mutableListOf<String>()
        override val blockedChanges: Flow<Boolean> = emptyFlow()

        override suspend fun playingBlocked(): Boolean? {
            if (down) throw IOException("down")
            return blocked
        }

        override suspend fun play(appId: Long) {
            if (playFails) throw IOException("send failed")
            calls += "play $appId"
        }

        override suspend fun stopPlaying() {
            calls += "stop"
        }

        override suspend fun disconnect() {
            calls += "disconnect"
        }
    }

    private val own = 1000L
    private val lender = 2000L
    private val owned = 111L
    private val borrowed = 222L

    private fun ownership() =
        SteamOwnership(
            ownAccountId = own,
            licenses =
                listOf(
                    SteamLicense(1, 0, own),
                    SteamLicense(2, LicenseFlags.BORROWED, lender),
                ),
            appsByPackage = mapOf(1 to setOf(owned), 2 to setOf(borrowed)),
        )

    private fun controller(port: FakePort) = PresenceController(port) { ownership() }

    @Test
    fun anOwnedGameStartsAndThenStopsAndLogsOff() =
        runBlocking {
            val port = FakePort()
            val c = controller(port)
            assertEquals(PresenceResult.Started, c.begin(owned))
            assertEquals(PresenceState.Playing(owned), c.state.value)
            c.end()
            assertEquals(listOf("play $owned", "stop", "disconnect"), port.calls)
            assertEquals(PresenceState.Idle, c.state.value)
        }

    @Test
    fun aBorrowedGameNeverGetsPresence() =
        runBlocking {
            val port = FakePort()
            val result = controller(port).begin(borrowed)
            assertEquals(PresenceResult.Refused(PresenceRefusal.NOT_OWNED), result)
            assertEquals(listOf("disconnect"), port.calls)
        }

    @Test
    fun aGameTheAccountDoesNotHaveNeverGetsPresence() =
        runBlocking {
            val result = controller(FakePort()).begin(999L)
            assertEquals(PresenceResult.Refused(PresenceRefusal.NOT_OWNED), result)
        }

    @Test
    fun noPresenceWhileSteamSaysThePcIsPlaying() =
        runBlocking {
            val port = FakePort().apply { blocked = true }
            val result = controller(port).begin(owned)
            assertEquals(PresenceResult.Refused(PresenceRefusal.PLAYING_ELSEWHERE), result)
            assertEquals(listOf("disconnect"), port.calls)
        }

    @Test
    fun beingBlockedMidSessionSendsNothingMore() =
        runBlocking {
            val port = FakePort()
            val c = controller(port)
            c.begin(owned)
            c.onBlockedChanged(true)
            assertEquals(PresenceState.Yielded(owned), c.state.value)
            c.end()
            // No "stop": a games-played message while blocked logs this session off.
            assertEquals(listOf("play $owned", "disconnect"), port.calls)
        }

    @Test
    fun unreachableSteamMeansNoPresenceAndNoError() =
        runBlocking {
            val port = FakePort().apply { down = true }
            val result = controller(port).begin(owned)
            assertEquals(PresenceResult.Refused(PresenceRefusal.UNAVAILABLE), result)
        }

    @Test
    fun aFailedSendIsRefusedNotThrown() =
        runBlocking {
            val port = FakePort().apply { playFails = true }
            val c = controller(port)
            assertEquals(PresenceResult.Refused(PresenceRefusal.UNAVAILABLE), c.begin(owned))
            assertEquals(PresenceState.Idle, c.state.value)
        }

    @Test
    fun aSecondSessionWhileOneRunsIsRefusedAndTheFirstIsLeftAlone() =
        runBlocking {
            val port = FakePort()
            val c = controller(port)
            c.begin(owned)
            assertEquals(PresenceResult.Refused(PresenceRefusal.BUSY), c.begin(owned))
            assertEquals(PresenceState.Playing(owned), c.state.value)
            assertEquals(listOf("play $owned"), port.calls)
        }

    @Test
    fun endingWithNothingRunningOnlyClosesTheConnection() =
        runBlocking {
            val port = FakePort()
            controller(port).end()
            assertEquals(listOf("disconnect"), port.calls)
        }

    @Test
    fun attributionFollowsThePlayButton() {
        assertEquals("a", PresenceAttribution.gameFor("a", setOf("a", "b")))
        // The user started "a", which has presence off: not "b", the other game on the runner.
        assertNull(PresenceAttribution.gameFor("a", setOf("b")))
    }

    @Test
    fun withoutAPlayButtonTheRunnerMustHostExactlyOneEnabledGame() {
        assertEquals("a", PresenceAttribution.gameFor(null, setOf("a")))
        assertNull(PresenceAttribution.gameFor(null, setOf("a", "b")))
        assertNull(PresenceAttribution.gameFor(null, emptySet()))
    }
}

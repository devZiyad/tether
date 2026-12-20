// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.backend.steam.SteamAuthPort
import io.github.devziyad.tether.backend.steam.SteamCloudPort
import io.github.devziyad.tether.backend.steam.SteamLicense
import io.github.devziyad.tether.backend.steam.SteamOwnership
import io.github.devziyad.tether.backend.steam.SteamPresencePort
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.backend.steam.UnavailableSteamServices
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Made-up ids and a fake Steam: no network, no account.
@RunWith(AndroidJUnit4::class)
class SteamSessionPresenceTest {
    private lateinit var db: TetherDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var clock = 0L
    private val own = 1000L
    private val gameA = "example-game-a"
    private val gameB = "example-game-b"
    private val appA = 111L
    private val appB = 222L

    private class Port : SteamPresencePort {
        val calls = mutableListOf<String>()
        override val blockedChanges: Flow<Boolean> = emptyFlow()

        override suspend fun playingBlocked(): Boolean? = null

        override suspend fun play(appId: Long) {
            calls += "play $appId"
        }

        override suspend fun stopPlaying() {
            calls += "stop"
        }

        override suspend fun disconnect() {
            calls += "disconnect"
        }
    }

    private class Services(
        val port: Port?,
        val owns: Set<Long>,
        val own: Long,
    ) : SteamServices {
        override val auth: SteamAuthPort = UnavailableSteamServices.auth

        override suspend fun cloud(): SteamCloudPort? = null

        override suspend fun ownership() = SteamOwnership(own, listOf(SteamLicense(1, 0, own)), mapOf(1 to owns))

        override suspend fun presence(): SteamPresencePort? = port
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private suspend fun game(
        id: String,
        app: Long,
        presence: Boolean,
    ) {
        db.gameDao().insertGame(GameEntity(id, id, GameOrigin.LOCAL, 0))
        db.steamDao().putGame(SteamGameEntity(id, app, false, presence))
    }

    private fun presence(
        port: Port?,
        requests: PlayRequests = PlayRequests(now = { clock }),
        onRunner: Set<String> = setOf(gameA, gameB),
    ) = SteamSessionPresence(Services(port, setOf(appA, appB), own), db, { onRunner }, requests, scope)

    private suspend fun session(p: SteamSessionPresence) {
        p.started("runner-x")
        p.ended("runner-x")
    }

    @Test
    fun theGameTheUserStartedIsReportedAndThenStopped() =
        runBlocking {
            game(gameA, appA, true)
            game(gameB, appB, true)
            val port = Port()
            val requests = PlayRequests(now = { clock }).also { it.record("runner-x", gameA) }
            session(presence(port, requests))
            assertEquals(listOf("play $appA", "stop", "disconnect"), port.calls)
        }

    @Test
    fun nothingIsReportedWhenPresenceIsOffForEveryGame() =
        runBlocking {
            game(gameA, appA, false)
            val port = Port()
            session(presence(port, onRunner = setOf(gameA)))
            assertTrue(port.calls.isEmpty(), "presence is off by default: ${port.calls}")
        }

    @Test
    fun twoEnabledGamesOnARunnerWithoutAPlayPressReportNothing() =
        runBlocking {
            game(gameA, appA, true)
            game(gameB, appB, true)
            val port = Port()
            session(presence(port))
            assertTrue(port.calls.isEmpty(), "which one is being played is unknown: ${port.calls}")
        }

    @Test
    fun theOnlyEnabledGameOnARunnerIsReportedWithoutAPlayPress() =
        runBlocking {
            game(gameA, appA, true)
            game(gameB, appB, false)
            val port = Port()
            session(presence(port))
            assertEquals(listOf("play $appA", "stop", "disconnect"), port.calls)
        }

    @Test
    fun aPlayPressForAGameWithPresenceOffReportsNoneEvenIfAnotherIsOn() =
        runBlocking {
            game(gameA, appA, false)
            game(gameB, appB, true)
            val port = Port()
            val requests = PlayRequests(now = { clock }).also { it.record("runner-x", gameA) }
            session(presence(port, requests))
            assertTrue(port.calls.isEmpty(), "the user started game A: ${port.calls}")
        }

    @Test
    fun aStalePlayPressIsIgnored() {
        val requests = PlayRequests(windowMillis = 1_000, now = { clock })
        requests.record("runner-x", gameA)
        clock = 5_000
        assertNull(requests.take("runner-x"))
    }

    @Test
    fun aPlayPressIsUsedOnce() {
        val requests = PlayRequests(now = { clock })
        requests.record("runner-x", gameA)
        assertEquals(gameA, requests.take("runner-x"))
        assertNull(requests.take("runner-x"))
    }

    @Test
    fun notBeingSignedInIsNotAnError() =
        runBlocking {
            game(gameA, appA, true)
            session(presence(port = null, onRunner = setOf(gameA)))
        }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.steam.handlers.steamapps.GamePlayedInfo
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.PlayingSessionStateCallback
import `in`.dragonbra.javasteam.util.Utils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Presence through JavaSteam: one connection for one play session (ADR 0007). The connection is opened by the first
 * call that needs it and closed by [disconnect].
 *
 * **Unverified against Steam** (the read-only session sent no presence): the games-played message and the playing
 * session state callback follow JavaSteam's API and the ADR's reading of it. Presence is only ever started for games
 * the account owns (see `SteamOwnership.presenceAllowed`) and never while Steam says playing is blocked.
 */
internal class JavaSteamPresence(
    session: SteamSession,
    private val renewer: SessionRenewer,
    private val backoff: SteamBackoff,
) : SteamPresencePort {
    @Volatile private var session: SteamSession = session
    private var link: SteamLink? = null
    private val blocked = MutableSharedFlow<Boolean>(extraBufferCapacity = BUFFER)
    private val firstState = CompletableDeferred<Boolean>()

    override val blockedChanges: Flow<Boolean> = blocked.asSharedFlow()

    private suspend fun open(): SteamLink {
        link?.let { return it }
        val fresh = SteamLink()
        link = fresh
        fresh.listen<PlayingSessionStateCallback> {
            firstState.complete(it.isPlayingBlocked)
            blocked.tryEmit(it.isPlayingBlocked)
        }
        backoff.guard {
            fresh.connect()
            session = fresh.logOn(session, renewer)
        }
        return fresh
    }

    /** Steam sends the state after logon; if it says nothing within a few seconds it is treated as "not blocked". */
    override suspend fun playingBlocked(): Boolean? {
        open()
        return withTimeoutOrNull(STATE_WAIT_MS) { firstState.await() }
    }

    override suspend fun play(appId: Long) {
        val steam = open()
        steam.apps.notifyGamesPlayed(
            listOf(
                GamePlayedInfo(
                    gameId = appId,
                    processId = 0,
                    ownerId = (session.steamId and ACCOUNT_ID_MASK).toInt(),
                    gameBuildId = 0,
                ),
            ),
            Utils.getOSType(),
        )
    }

    override suspend fun stopPlaying() {
        link?.apps?.notifyGamesPlayed(emptyList(), Utils.getOSType())
    }

    override suspend fun disconnect() {
        link?.finish()
        link = null
    }

    private companion object {
        const val BUFFER = 8
        const val STATE_WAIT_MS = 3_000L
        const val ACCOUNT_ID_MASK = 0xFFFFFFFFL
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which game, if any, a play session reports to Steam (ADR 0007, decision 6). Sessions are per runner, not per game,
 * until the Phase 5 SDK, so presence needs a rule that never reports a game the user did not start.
 */
public object PresenceAttribution {
    /**
     * @param startedByPlay the game whose Play button in Tether opened this session, or null if the runner was opened
     * some other way.
     * @param enabledOnRunner the games on this runner whose presence switch is on.
     * @return the game to report, or null for no presence.
     *
     * A Play button names its game, so that game alone decides: reported if its switch is on, otherwise nothing is
     * (even if the runner hosts another game with presence on). Without a Play button the runner must host exactly
     * one presence-enabled game, because with two there is no telling which one is being played.
     */
    public fun gameFor(
        startedByPlay: String?,
        enabledOnRunner: Set<String>,
    ): String? =
        when {
            startedByPlay != null -> startedByPlay.takeIf { it in enabledOnRunner }
            enabledOnRunner.size == 1 -> enabledOnRunner.first()
            else -> null
        }
}

/** The connection Tether holds to Steam only while a presence session is running (ADR 0007, decision 5). */
public interface SteamPresencePort {
    /**
     * Whether Steam says the account is playing somewhere else and so blocks this session (`PlayingSessionState`),
     * or null if Steam has not said. While blocked, sending a games-played message logs this session off.
     */
    public suspend fun playingBlocked(): Boolean?

    /** Changes of the blocked state while connected. */
    public val blockedChanges: Flow<Boolean>

    /** Reports "playing [appId]". */
    public suspend fun play(appId: Long)

    /** Reports that nothing is being played any more. */
    public suspend fun stopPlaying()

    /** Logs off and closes the connection. */
    public suspend fun disconnect()
}

public sealed interface PresenceState {
    public data object Idle : PresenceState

    public data class Playing(
        val appId: Long,
    ) : PresenceState

    /** Steam reports the account as playing elsewhere. Nothing is sent until this session ends. */
    public data class Yielded(
        val appId: Long,
    ) : PresenceState
}

public enum class PresenceRefusal {
    /** Only games the account owns qualify; borrowed ones wait for V9, and not owned ones never do. */
    NOT_OWNED,

    /** Steam said the account is playing elsewhere before presence began. */
    PLAYING_ELSEWHERE,

    /** Steam could not be reached. Presence is best effort and never delays the game. */
    UNAVAILABLE,

    /** A presence session is already running. */
    BUSY,
}

public sealed interface PresenceResult {
    public data object Started : PresenceResult

    public data class Refused(
        val reason: PresenceRefusal,
    ) : PresenceResult
}

/**
 * Runs one presence session: "playing [appId]" from the start of the game session to its end.
 *
 * Presence never competes with the Steam client on the PC: it is not started when Steam says the account is playing
 * elsewhere, and if that appears mid-session it yields and sends nothing more, not even the final "stopped" message,
 * because a games-played message while blocked logs this session off with `LoggedInElsewhere`. The connection is
 * always closed at the end. Every failure here is swallowed into a result: presence must never get in the way of
 * playing or syncing.
 */
public class PresenceController(
    private val port: SteamPresencePort,
    private val ownership: suspend () -> SteamOwnership?,
) {
    private val _state = MutableStateFlow<PresenceState>(PresenceState.Idle)
    public val state: StateFlow<PresenceState> = _state.asStateFlow()

    public suspend fun begin(appId: Long): PresenceResult {
        val refusal = refusal(appId)
        return if (refusal != null) {
            if (refusal != PresenceRefusal.BUSY) closeQuietly()
            PresenceResult.Refused(refusal)
        } else {
            send(appId)
        }
    }

    private suspend fun refusal(appId: Long): PresenceRefusal? =
        when {
            _state.value != PresenceState.Idle -> PresenceRefusal.BUSY
            ownership()?.presenceAllowed(appId) != true -> PresenceRefusal.NOT_OWNED
            else -> blockedRefusal()
        }

    /** Steam not saying anything about a block counts as free; Steam being unreachable does not. */
    private suspend fun blockedRefusal(): PresenceRefusal? {
        val answer = attempt { Answer(port.playingBlocked()) }
        return when {
            answer == null -> PresenceRefusal.UNAVAILABLE
            answer.blocked == true -> PresenceRefusal.PLAYING_ELSEWHERE
            else -> null
        }
    }

    private class Answer(
        val blocked: Boolean?,
    )

    private suspend fun send(appId: Long): PresenceResult {
        val sent = attempt { port.play(appId) }
        return if (sent == null) {
            closeQuietly()
            PresenceResult.Refused(PresenceRefusal.UNAVAILABLE)
        } else {
            _state.value = PresenceState.Playing(appId)
            PresenceResult.Started
        }
    }

    /** Steam's blocked state changed while connected. Call from the collector of [SteamPresencePort.blockedChanges]. */
    public fun onBlockedChanged(blocked: Boolean) {
        val now = _state.value
        _state.value =
            when {
                blocked && now is PresenceState.Playing -> PresenceState.Yielded(now.appId)
                else -> now
            }
    }

    /** The game session ended. Safe to call when nothing runs. */
    public suspend fun end() {
        val was = _state.value
        _state.value = PresenceState.Idle
        if (was is PresenceState.Playing) attempt { port.stopPlaying() }
        closeQuietly()
    }

    private suspend fun closeQuietly() {
        attempt { port.disconnect() }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun <T : Any> attempt(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.backend.steam.PresenceAttribution
import io.github.devziyad.tether.backend.steam.PresenceController
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.core.data.TetherDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** What a play session tells Steam about (ADR 0007). Never throws: presence must not get in the way of playing. */
interface SessionPresence {
    suspend fun started(runnerId: String)

    suspend fun ended(runnerId: String)
}

/** Does nothing. For tests and for builds without Steam. */
object NoPresence : SessionPresence {
    override suspend fun started(runnerId: String) = Unit

    override suspend fun ended(runnerId: String) = Unit
}

/**
 * Which game each runner was just started for with Tether's Play button. [record] is called when the launch screen
 * hands over to the game; [take] is read once, when session detection sees the runner open. Entries older than
 * [windowMillis] are ignored: a runner that opened later was opened some other way.
 */
class PlayRequests(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Entry(
        val gameId: String,
        val at: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun record(
        runnerId: String,
        gameId: String,
    ) {
        entries[runnerId] = Entry(gameId, now())
    }

    fun take(runnerId: String): String? = entries.remove(runnerId)?.takeIf { now() - it.at <= windowMillis }?.gameId

    private companion object {
        const val DEFAULT_WINDOW_MILLIS = 120_000L
    }
}

/**
 * Reports "playing" to Steam for the game a session is attributed to: the game whose Play button started the runner,
 * or the only presence-enabled game the runner hosts ([PresenceAttribution]). One connection per session, closed when
 * the session ends. Needs a signed-in Steam and a game with its presence switch on and an owned app id.
 */
class SteamSessionPresence(
    private val services: SteamServices,
    private val db: TetherDatabase,
    private val gamesOn: suspend (runnerId: String) -> Set<String>,
    private val requests: PlayRequests,
    private val scope: CoroutineScope,
) : SessionPresence {
    private val running = ConcurrentHashMap<String, Job>()
    private val controllers = ConcurrentHashMap<String, PresenceController>()
    private val watchers = ConcurrentHashMap<String, Job>()

    // Runs off the session queue: Steam can be slow, and the session listener must not wait for it.
    override suspend fun started(runnerId: String) {
        val fromPlay = requests.take(runnerId)
        running[runnerId] =
            scope.launch {
                runCatchingPresence { begin(runnerId, fromPlay) }
            }
    }

    override suspend fun ended(runnerId: String) {
        running.remove(runnerId)?.join()
        watchers.remove(runnerId)?.cancel()
        val controller = controllers.remove(runnerId) ?: return
        runCatchingPresence { controller.end() }
    }

    private suspend fun begin(
        runnerId: String,
        fromPlay: String?,
    ) {
        val enabled = db.steamDao().presenceGames().filter { it.appId != null }
        val onRunner = gamesOn(runnerId)
        val gameId = PresenceAttribution.gameFor(fromPlay, enabled.map { it.gameId }.filter { it in onRunner }.toSet())
        val appId = enabled.firstOrNull { it.gameId == gameId }?.appId
        val port = if (appId == null) null else services.presence()
        if (appId != null && port != null) {
            val controller = PresenceController(port) { services.ownership() }
            controllers[runnerId] = controller
            // Steam can say "playing elsewhere" mid-session: the controller then goes quiet (see PresenceController).
            watchers[runnerId] = scope.launch { port.blockedChanges.collect(controller::onBlockedChanged) }
            controller.begin(appId)
        }
    }

    // Presence is best effort by design: a failure here is dropped, never shown, never retried in a loop.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun runCatchingPresence(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
    }
}

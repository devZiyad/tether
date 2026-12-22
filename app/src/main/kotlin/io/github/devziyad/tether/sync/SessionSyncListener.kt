// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.util.Log
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SyncLogEntity
import io.github.devziyad.tether.core.data.entity.SyncLogKind.ERROR
import io.github.devziyad.tether.core.session.ActiveSession
import io.github.devziyad.tether.core.session.Attribution
import io.github.devziyad.tether.core.session.SessionListener
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.core.sync.UnitResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * What happens around a play session (ADR 0006):
 *
 * - **start**: remember the runner is open (nothing of it is synced now), take a content hash of its games, and do a
 *   read-only look at the server so a newer save is noticed (and logged) while nothing is written;
 * - **end**: hash again, credit the session to a game only if exactly one game's save changed, then sync the runner's
 *   games.
 *
 * Start and end work is queued and runs one item at a time in order, off the polling loop, so a slow network can never
 * delay session detection. If the process died during a session the "before" hashes are gone and the session stays
 * unattributed; it is still recorded and still synced.
 */
class SessionSyncListener(
    /** Content hash per game of a runner's save sets (see [AppSyncPorts.hashes]). */
    private val hashes: suspend (runnerId: String) -> Map<GameKey, String>,
    private val coordinator: Syncer,
    private val active: ActiveRunners,
    private val db: TetherDatabase,
    private val scope: CoroutineScope,
    private val effects: SessionEffects,
    /** Tells Steam what is being played, for games with presence switched on. Never delays anything here. */
    private val presence: SessionPresence = NoPresence,
) : SessionListener {
    private val before = ConcurrentHashMap<String, Map<GameKey, String>>()
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (job in queue) runIsolated(job) }
    }

    /**
     * Returns when every job queued so far (the "before" hashing, the attribution and the session-end sync) has run.
     * The queue is sequential, so a marker job that has run means the ones before it are finished. For tests, which
     * must not guess how long that takes.
     */
    internal suspend fun awaitIdle() {
        val done = CompletableDeferred<Unit>()
        queue.send { done.complete(Unit) }
        done.await()
    }

    // One failed job must not stop the queue, but the user must be able to see that it failed.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun runIsolated(job: suspend () -> Unit) {
        try {
            job()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Something went wrong around a play session: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @Suppress("TooGenericExceptionCaught") // the log itself failed; there is nowhere left to say so but logcat
    private suspend fun report(text: String) {
        try {
            val line = SyncLogEntity(at = System.currentTimeMillis(), gameId = null, kind = ERROR, detail = text)
            db.syncLogDao().insert(line)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tether", "$text (and the sync log could not be written)", e)
        }
    }

    override suspend fun onStarted(session: ActiveSession) {
        active.started(session.runnerId)
        presence.started(session.runnerId)
        queue.send {
            // The server look starts first: hashing the save folder must not delay the "newer save" notice.
            checkServer(session.runnerId)
            before[session.runnerId] = hashes(session.runnerId)
        }
    }

    // The restarted service lost the "before" hashes, so the session stays unattributed (see the class comment), but
    // the runner is open and the user should still be told about a newer save.
    override suspend fun onResumed(session: ActiveSession) {
        active.started(session.runnerId)
        presence.started(session.runnerId)
        queue.send { checkServer(session.runnerId) }
    }

    private fun checkServer(runnerId: String) {
        scope.launch {
            runIsolated {
                val newer = coordinator.preview(runnerId)
                if (newer.isNotEmpty()) effects.newerSaveOnServer(runnerId, newer.map { it.name })
            }
        }
    }

    override suspend fun onEnded(
        session: ActiveSession,
        endedAt: Long,
        rowId: Long,
    ) {
        active.ended(session.runnerId)
        scope.launch { presence.ended(session.runnerId) }
        queue.send {
            attribute(session, rowId)
            val results = coordinator.syncRunner(session.runnerId, SyncTrigger.SESSION_END)
            if (results.any { it is UnitResult.Failed && it.retryable }) effects.retryWhenOnline()
        }
    }

    private suspend fun attribute(
        session: ActiveSession,
        rowId: Long,
    ) {
        val start = before.remove(session.runnerId) ?: return
        val end = hashes(session.runnerId)
        val changed =
            end
                .filter { (game, hash) ->
                    start[game]?.let { it != hash } ?: false
                }.keys
                .map { it.gameId }
                .toSet()
        Attribution.gameFor(changed)?.let { db.playSessionDao().attribute(rowId, it) }
    }
}

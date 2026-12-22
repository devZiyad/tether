// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.storage.SaveSetHasher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Limits how often "before launch" syncs reach [delegate]. Any app may send the sync-then-launch intent, and on Steam
 * every sync is a logon, which ADR 0007 wants to be rare. Per game (or runner):
 *
 * - a clean answer (in sync, moved, or a conflict to show) is given again for [REUSE_MILLIS] without a new sync, but
 *   **only while the save files on this device are the ones that answer was about** (compared by content);
 * - after a failure, an unfinished remote or a cancelled request, the next sync waits until [GAP_MILLIS] have passed.
 *   The wait is part of the request, so "Try again" still tries again.
 *
 * Every other sync (above all the one after a game closes) and resolving a conflict pass straight through and end the
 * reuse, also for a launch sync that is still running at that moment. [units] are the save sets [delegate] syncs.
 * [clock] is in milliseconds and only has to be steady.
 */
public class LaunchCooldown(
    private val delegate: Syncer,
    private val units: suspend () -> List<SyncUnit>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) : Syncer by delegate {
    /** The last request for one key: [clean] is its answer if that can be given again, for the files of [local]. */
    private class Attempt(
        val at: Long,
        val local: Map<GameKey, String>?,
        val clean: List<UnitResult>? = null,
    )

    private sealed interface Turn {
        class Go(
            val attempt: Attempt,
        ) : Turn

        class Wait(
            val millis: Long,
        ) : Turn

        class Reuse(
            val results: List<UnitResult>,
        ) : Turn
    }

    private val attempts = ConcurrentHashMap<String, Attempt>()

    override suspend fun syncAll(trigger: SyncTrigger): List<UnitResult> =
        limited("all", trigger, { true }) { delegate.syncAll(trigger) }

    override suspend fun syncRunner(
        runnerId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> =
        limited("runner:$runnerId", trigger, { it.runner == runnerId }) { delegate.syncRunner(runnerId, trigger) }

    override suspend fun syncGame(
        game: GameKey,
        trigger: SyncTrigger,
    ): List<UnitResult> = limited("key:$game", trigger, { it.game == game }) { delegate.syncGame(game, trigger) }

    override suspend fun syncGameId(
        gameId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> =
        limited("game:$gameId", trigger, { it.game.gameId == gameId }) { delegate.syncGameId(gameId, trigger) }

    override suspend fun resolve(
        game: GameKey,
        resolution: Resolution,
    ): UnitResult? {
        attempts.clear()
        return delegate.resolve(game, resolution)
    }

    override fun forgetPending(gameId: String) {
        attempts.clear()
        delegate.forgetPending(gameId)
    }

    private suspend fun limited(
        key: String,
        trigger: SyncTrigger,
        filter: (SyncUnit) -> Boolean,
        sync: suspend () -> List<UnitResult>,
    ): List<UnitResult> {
        if (trigger != SyncTrigger.BEFORE_LAUNCH) {
            attempts.clear()
            return sync()
        }
        var results: List<UnitResult>? = null
        while (results == null) {
            when (val turn = takeTurn(key, localState(filter))) {
                is Turn.Go -> results = sync().also { remember(key, turn.attempt, it) }
                is Turn.Reuse -> results = turn.results
                is Turn.Wait -> delay(turn.millis)
            }
        }
        return results
    }

    /**
     * The content of the save files now, or null if they cannot be read (then nothing is reused). Taken before the
     * sync, so a sync that changes them (a pull) is simply asked again once.
     */
    @Suppress("SwallowedException") // unreadable means "unknown"
    private suspend fun localState(filter: (SyncUnit) -> Boolean): Map<GameKey, String>? =
        withContext(io) {
            try {
                units().filter(filter).associate { unit ->
                    unit.game to if (unit.tree.list().isEmpty()) "" else SaveSetHasher.hash(unit.tree).setHash
                }
            } catch (e: IOException) {
                null
            } catch (e: SecurityException) {
                null
            }
        }

    /** Decides for one request. [Turn.Go] is recorded at once, so a request that is cancelled later still counts. */
    @Synchronized
    private fun takeTurn(
        key: String,
        local: Map<GameKey, String>?,
    ): Turn {
        val last = attempts[key]
        val age = clock() - (last?.at ?: 0L)
        return when {
            last?.clean != null && age < REUSE_MILLIS && local != null && local == last.local -> Turn.Reuse(last.clean)
            last != null && last.clean == null && age < GAP_MILLIS -> Turn.Wait(GAP_MILLIS - age)
            else -> Turn.Go(Attempt(clock(), local).also { attempts[key] = it })
        }
    }

    /** Only if [mine] is still the last attempt: another sync in the meantime knows better. */
    private fun remember(
        key: String,
        mine: Attempt,
        results: List<UnitResult>,
    ) {
        if (results.all { it is UnitResult.Skipped }) {
            attempts.remove(key, mine) // nothing was asked of the remote
        } else {
            attempts.replace(key, mine, Attempt(clock(), mine.local, results.takeIf { it.all(::isClean) }))
        }
    }

    // "Close the game first" is not an answer to give again: closing it changes no file.
    private fun isClean(result: UnitResult) =
        result is UnitResult.Done &&
            result.outcome !is SyncOutcome.Waiting &&
            result.outcome !is SyncOutcome.ReplaceBlocked

    public companion object {
        /** How long a clean answer is given again. */
        public const val REUSE_MILLIS: Long = 60_000

        /** The least time between two syncs when the last one did not end cleanly. */
        public const val GAP_MILLIS: Long = 10_000

        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

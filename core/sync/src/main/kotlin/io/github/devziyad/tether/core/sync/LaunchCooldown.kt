// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * Limits how often "before launch" syncs reach [delegate]. Any app may send the sync-then-launch intent, and on Steam
 * every sync is a logon, which ADR 0007 wants to be rare. Per game (or runner):
 *
 * - a clean answer (in sync, moved, or a conflict to show) is given again for [REUSE_MILLIS] without a new sync;
 * - after a failure, an unfinished remote or a cancelled request, the next sync waits until [GAP_MILLIS] have passed.
 *   The wait is part of the request, so "Try again" still tries again.
 *
 * Every other sync, and resolving a conflict, passes straight through and ends the reuse: other apps cannot cause
 * those. [clock] is in milliseconds and only has to be steady.
 */
public class LaunchCooldown(
    private val delegate: Syncer,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) : Syncer by delegate {
    /** The last request for one key: [clean] is its answer if that can be given again. */
    private class Attempt(
        val at: Long,
        val clean: List<UnitResult>? = null,
    )

    private sealed interface Turn {
        data object Go : Turn

        class Wait(
            val millis: Long,
        ) : Turn

        class Reuse(
            val results: List<UnitResult>,
        ) : Turn
    }

    private val attempts = ConcurrentHashMap<String, Attempt>()

    override suspend fun syncAll(trigger: SyncTrigger): List<UnitResult> =
        limited("all", trigger) { delegate.syncAll(trigger) }

    override suspend fun syncRunner(
        runnerId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> = limited("runner:$runnerId", trigger) { delegate.syncRunner(runnerId, trigger) }

    override suspend fun syncGame(
        game: GameKey,
        trigger: SyncTrigger,
    ): List<UnitResult> = limited("key:$game", trigger) { delegate.syncGame(game, trigger) }

    override suspend fun syncGameId(
        gameId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> = limited("game:$gameId", trigger) { delegate.syncGameId(gameId, trigger) }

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
        sync: suspend () -> List<UnitResult>,
    ): List<UnitResult> {
        if (trigger != SyncTrigger.BEFORE_LAUNCH) {
            attempts.clear()
            return sync()
        }
        var turn = takeTurn(key)
        while (turn is Turn.Wait) {
            delay(turn.millis)
            turn = takeTurn(key)
        }
        return if (turn is Turn.Reuse) turn.results else sync().also { remember(key, it) }
    }

    /** Decides for one request. [Turn.Go] is recorded at once, so a request that is cancelled later still counts. */
    @Synchronized
    private fun takeTurn(key: String): Turn {
        val last = attempts[key]
        val age = clock() - (last?.at ?: 0L)
        return when {
            last?.clean != null && age < REUSE_MILLIS -> Turn.Reuse(last.clean)
            last != null && last.clean == null && age < GAP_MILLIS -> Turn.Wait(GAP_MILLIS - age)
            else -> Turn.Go.also { attempts[key] = Attempt(clock()) }
        }
    }

    private fun remember(
        key: String,
        results: List<UnitResult>,
    ) {
        if (results.all { it is UnitResult.Skipped }) {
            attempts.remove(key) // nothing was asked of the remote
        } else {
            attempts[key] = Attempt(clock(), results.takeIf { all -> all.all(::isClean) })
        }
    }

    private fun isClean(result: UnitResult) = result is UnitResult.Done && result.outcome !is SyncOutcome.Waiting

    public companion object {
        /** How long a clean answer is given again. */
        public const val REUSE_MILLIS: Long = 60_000

        /** The least time between two syncs when the last one did not end cleanly. */
        public const val GAP_MILLIS: Long = 10_000

        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

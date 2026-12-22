// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.core.sync.ReplaceBlock
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.core.sync.UnitResult
import io.github.devziyad.tether.session.ForegroundProbe
import java.util.concurrent.ConcurrentHashMap

/** Whether a game's save on this device may be replaced now (ADR 0008). One for the whole app. */
class SaveGuard(
    private val active: ActiveRunners,
    private val probe: ForegroundProbe,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val closedAt = ConcurrentHashMap<String, Long>()

    /** True while the runner has a play session: nothing of it is synced, in either direction. */
    suspend fun isRunning(runnerId: String): Boolean = active.contains(runnerId) || runnerId in probe.runningRunners()

    /** True if the game is open or paused, or Tether cannot tell and the user did not say that it is closed. */
    suspend fun mayBeOpen(
        gameId: String,
        runnerId: String?,
    ): Boolean = probe.mayBeOpen(runnerId, closedAt[gameId])

    /** As [mayBeOpen], for a game that was closed at [since]: true if its app was seen opening after that. */
    suspend fun openedSince(
        runnerId: String?,
        since: Long,
    ): Boolean = probe.mayBeOpen(runnerId, since)

    /**
     * Runs [action] after the user said that [gameIds] are closed. Their word counts for this action only, and only
     * until the game's app is seen opening again.
     */
    suspend fun <T> closed(
        gameIds: Set<String>,
        action: suspend () -> T,
    ): T {
        val now = clock()
        gameIds.forEach { closedAt[it] = now }
        try {
            return action()
        } finally {
            gameIds.forEach { closedAt.remove(it, now) }
        }
    }
}

/** The games in these results whose newer save waits only for the user to close the game. */
fun List<UnitResult>.toCloseFirst(): List<SyncUnit> =
    filterIsInstance<UnitResult.Done>()
        .filter { (it.outcome as? SyncOutcome.ReplaceBlocked)?.reason == ReplaceBlock.GAME_MAY_BE_OPEN }
        .map { it.unit }
        .distinctBy { it.game.gameId }

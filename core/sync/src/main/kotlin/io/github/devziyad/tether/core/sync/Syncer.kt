// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * What the app's screens, workers and session listener need from sync. [SyncCoordinator] is one remote;
 * [CompositeSyncer] runs several (the WebDAV server and Steam Cloud, ADR 0007).
 */
@Suppress("TooManyFunctions") // the entry points of one facade
public interface Syncer {
    public val conflicts: StateFlow<Map<GameKey, PendingConflict>>
    public val running: StateFlow<Boolean>
    public val finished: StateFlow<Long>

    public suspend fun syncAll(trigger: SyncTrigger): List<UnitResult>

    public suspend fun syncRunner(
        runnerId: String,
        trigger: SyncTrigger,
    ): List<UnitResult>

    public suspend fun syncGame(
        game: GameKey,
        trigger: SyncTrigger,
    ): List<UnitResult>

    public suspend fun syncGameId(
        gameId: String,
        trigger: SyncTrigger,
    ): List<UnitResult>

    public suspend fun preview(runnerId: String): List<SyncUnit>

    public suspend fun resolve(
        game: GameKey,
        resolution: Resolution,
    ): UnitResult?

    /**
     * Drops what is waiting for the user about [gameId] (an open conflict), because the game was removed or its
     * syncing paused. Nothing is resolved, written or deleted anywhere.
     */
    public fun forgetPending(gameId: String)
}

/**
 * Runs the given syncers one after the other, in order. Their conflicts are shown together: if two remotes disagree
 * about one game, the first remote's conflict is shown first and the next one appears after it is resolved, so
 * neither is ever hidden for good. [resolve] goes to the first syncer that has a conflict for that game.
 */
public class CompositeSyncer(
    private val syncers: List<Syncer>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : Syncer {
    override val conflicts: StateFlow<Map<GameKey, PendingConflict>> =
        merged(syncers.map { it.conflicts }, scope, emptyMap()) { maps ->
            buildMap { maps.reversed().forEach { putAll(it) } } // the first syncer wins a game
        }

    override val running: StateFlow<Boolean> =
        merged(syncers.map { it.running }, scope, false) { flags -> flags.any { it } }

    override val finished: StateFlow<Long> = merged(syncers.map { it.finished }, scope, 0L) { counts -> counts.sum() }

    override suspend fun syncAll(trigger: SyncTrigger): List<UnitResult> = syncers.flatMap { it.syncAll(trigger) }

    override suspend fun syncRunner(
        runnerId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> = syncers.flatMap { it.syncRunner(runnerId, trigger) }

    override suspend fun syncGame(
        game: GameKey,
        trigger: SyncTrigger,
    ): List<UnitResult> = syncers.flatMap { it.syncGame(game, trigger) }

    override suspend fun syncGameId(
        gameId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> = syncers.flatMap { it.syncGameId(gameId, trigger) }

    override suspend fun preview(runnerId: String): List<SyncUnit> =
        syncers.flatMap { it.preview(runnerId) }.distinctBy { it.game }

    override suspend fun resolve(
        game: GameKey,
        resolution: Resolution,
    ): UnitResult? = syncers.firstOrNull { game in it.conflicts.value }?.resolve(game, resolution)

    override fun forgetPending(gameId: String): Unit = syncers.forEach { it.forgetPending(gameId) }

    private companion object {
        inline fun <reified T, R> merged(
            flows: List<Flow<T>>,
            scope: CoroutineScope,
            initial: R,
            crossinline transform: (List<T>) -> R,
        ): StateFlow<R> =
            if (flows.isEmpty()) {
                MutableStateFlow(initial)
            } else {
                combine(flows) { transform(it.toList()) }.stateIn(scope, SharingStarted.Eagerly, initial)
            }
    }
}

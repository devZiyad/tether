// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.storage.InMemorySaveTree
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompositeSyncerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val gameA = GameKey("game-a", "fmt")
    private val gameB = GameKey("game-b", "fmt")

    private fun unit(game: GameKey) = SyncUnit(game, "runner", game.gameId, InMemorySaveTree())

    private fun conflict(game: GameKey) =
        PendingConflict(unit(game), Decision.Conflict(emptyList(), ConflictKind.BOTH_CHANGED))

    private class Fake(
        val name: String,
        val calls: MutableList<String>,
    ) : Syncer {
        val conflictMap = MutableStateFlow<Map<GameKey, PendingConflict>>(emptyMap())
        val runningFlag = MutableStateFlow(false)
        val count = MutableStateFlow(0L)
        var resolved: GameKey? = null
        override val conflicts: StateFlow<Map<GameKey, PendingConflict>> = conflictMap
        override val running: StateFlow<Boolean> = runningFlag
        override val finished: StateFlow<Long> = count

        override suspend fun syncAll(trigger: SyncTrigger): List<UnitResult> {
            calls += "$name:all"
            return listOf(UnitResult.Skipped(SyncUnit(GameKey(name, "f"), null, name, InMemorySaveTree()), name))
        }

        override suspend fun syncRunner(
            runnerId: String,
            trigger: SyncTrigger,
        ) = syncAll(trigger)

        override suspend fun syncGame(
            game: GameKey,
            trigger: SyncTrigger,
        ) = syncAll(trigger)

        override suspend fun syncGameId(
            gameId: String,
            trigger: SyncTrigger,
        ) = syncAll(trigger)

        override suspend fun preview(runnerId: String) =
            listOf(SyncUnit(GameKey("shared", "f"), runnerId, name, InMemorySaveTree()))

        override suspend fun resolve(
            game: GameKey,
            resolution: Resolution,
        ): UnitResult? {
            resolved = game
            conflictMap.value = conflictMap.value - game
            return null
        }

        override fun forgetPending(gameId: String) {
            conflictMap.value = conflictMap.value.filterKeys { it.gameId != gameId }
        }
    }

    private val calls = ArrayList<String>()
    private val webdav = Fake("webdav", calls)
    private val steam = Fake("steam", calls)
    private val composite = CompositeSyncer(listOf(webdav, steam), scope)

    @AfterEach
    fun cleanUp() {
        scope.cancel()
    }

    private fun <T> awaitValue(
        flow: StateFlow<T>,
        matches: (T) -> Boolean,
    ): T = runBlocking { withTimeout(5_000) { flow.first(matches) } }

    @Test
    fun `syncing runs each remote in order and returns every result`() {
        val results = runBlocking { composite.syncAll(SyncTrigger.MANUAL) }
        assertEquals(listOf("webdav:all", "steam:all"), calls)
        assertEquals(2, results.size)
    }

    @Test
    fun `forgetting a game drops its open conflicts on every remote and keeps the others`() {
        webdav.conflictMap.value = mapOf(gameA to conflict(gameA), gameB to conflict(gameB))
        steam.conflictMap.value = mapOf(gameA to conflict(gameA))
        awaitValue(composite.conflicts) { it.size == 2 }
        composite.forgetPending("game-a")
        val left = awaitValue(composite.conflicts) { it.size == 1 }
        assertEquals(setOf(gameB), left.keys)
    }

    @Test
    fun `preview lists a game once even if two remotes have something newer`() {
        assertEquals(1, runBlocking { composite.preview("runner") }.size)
    }

    @Test
    fun `conflicts of both remotes are shown and the first remote wins a game they share`() {
        webdav.conflictMap.value = mapOf(gameA to conflict(gameA))
        steam.conflictMap.value = mapOf(gameA to conflict(gameA), gameB to conflict(gameB))
        val shown = awaitValue(composite.conflicts) { it.size == 2 }
        assertTrue(shown.getValue(gameA) === webdav.conflictMap.value.getValue(gameA))
        assertEquals(setOf(gameA, gameB), shown.keys)
    }

    @Test
    fun `resolving goes to the remote that has the conflict and the other one appears afterwards`() {
        webdav.conflictMap.value = mapOf(gameA to conflict(gameA))
        steam.conflictMap.value = mapOf(gameA to conflict(gameA))
        awaitValue(composite.conflicts) { it.containsKey(gameA) }
        runBlocking { composite.resolve(gameA, Resolution.KeepLocal) }
        assertEquals(gameA, webdav.resolved)
        assertNull(steam.resolved)
        // The webdav conflict is gone; the Steam one for the same game is now the one shown, not lost.
        val now =
            awaitValue(composite.conflicts) {
                it[gameA]?.let { c ->
                    c === steam.conflictMap.value[gameA]
                } == true
            }
        assertTrue(now.containsKey(gameA))
        runBlocking { composite.resolve(gameA, Resolution.KeepLocal) }
        assertEquals(gameA, steam.resolved)
        assertNull(runBlocking { composite.resolve(gameB, Resolution.KeepLocal) })
    }

    @Test
    fun `running is true if any remote runs and finished adds the counters`() {
        steam.runningFlag.value = true
        awaitValue(composite.running) { it }
        steam.runningFlag.value = false
        awaitValue(composite.running) { !it }
        webdav.count.value = 2
        steam.count.value = 3
        assertEquals(5L, awaitValue(composite.finished) { it == 5L })
    }
}

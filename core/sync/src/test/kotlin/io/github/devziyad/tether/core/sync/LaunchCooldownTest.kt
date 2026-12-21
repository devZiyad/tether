// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.storage.InMemorySaveTree
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Any app can ask for a "before launch" sync, and on Steam each one is a logon. Virtual time only.
@OptIn(ExperimentalCoroutinesApi::class)
class LaunchCooldownTest {
    private val unit = SyncUnit(GameKey("game-a", "fmt"), "runner", "Game A", InMemorySaveTree())
    private val upToDate = listOf(UnitResult.Done(unit, SyncOutcome.UpToDate))
    private val failed = listOf(UnitResult.Failed(unit, "no network", retryable = true))

    private class Remote(
        var answer: suspend () -> List<UnitResult>,
    ) : Syncer {
        var syncs = 0
        override val conflicts: StateFlow<Map<GameKey, PendingConflict>> = MutableStateFlow(emptyMap())
        override val running: StateFlow<Boolean> = MutableStateFlow(false)
        override val finished: StateFlow<Long> = MutableStateFlow(0L)

        private suspend fun sync(): List<UnitResult> {
            syncs++
            return answer()
        }

        override suspend fun syncAll(trigger: SyncTrigger) = sync()

        override suspend fun syncRunner(
            runnerId: String,
            trigger: SyncTrigger,
        ) = sync()

        override suspend fun syncGame(
            game: GameKey,
            trigger: SyncTrigger,
        ) = sync()

        override suspend fun syncGameId(
            gameId: String,
            trigger: SyncTrigger,
        ) = sync()

        override suspend fun preview(runnerId: String) = emptyList<SyncUnit>()

        override suspend fun resolve(
            game: GameKey,
            resolution: Resolution,
        ): UnitResult? = null

        override fun forgetPending(gameId: String) = Unit
    }

    private fun TestScope.cooldown(remote: Remote) = LaunchCooldown(remote) { currentTime }

    private suspend fun Syncer.launchGame(id: String = "game-a") = syncGameId(id, SyncTrigger.BEFORE_LAUNCH)

    @Test
    fun `repeated launch requests sync once and get the same answer`() =
        runTest {
            val remote = Remote { upToDate }
            val syncer = cooldown(remote)
            repeat(20) { assertEquals(upToDate, syncer.launchGame()) }
            repeat(20) { syncer.syncRunner("runner", SyncTrigger.BEFORE_LAUNCH) }
            assertEquals(2, remote.syncs) // one for the game, one for the runner
        }

    @Test
    fun `a launch a minute later syncs again`() =
        runTest {
            val remote = Remote { upToDate }
            val syncer = cooldown(remote)
            syncer.launchGame()
            advanceTimeBy(LaunchCooldown.REUSE_MILLIS)
            syncer.launchGame()
            assertEquals(2, remote.syncs)
        }

    @Test
    fun `another game is not held back`() =
        runTest {
            val remote = Remote { upToDate }
            val syncer = cooldown(remote)
            syncer.launchGame("game-a")
            syncer.launchGame("game-b")
            assertEquals(2, remote.syncs)
            assertEquals(0L, currentTime)
        }

    @Test
    fun `try again after a failure really tries again, but not at once`() =
        runTest {
            val remote = Remote { failed }
            val syncer = cooldown(remote)
            assertEquals(failed, syncer.launchGame())
            remote.answer = { upToDate }
            assertEquals(upToDate, syncer.launchGame())
            assertEquals(2, remote.syncs)
            assertEquals(LaunchCooldown.GAP_MILLIS, currentTime)
        }

    @Test
    fun `requests that cancel each other do not get around the gap`() =
        runTest {
            val remote = Remote { awaitCancellation() }
            val syncer = cooldown(remote)
            repeat(20) {
                val request = launch { syncer.launchGame() }
                runCurrent()
                request.cancelAndJoin()
            }
            assertEquals(1, remote.syncs)
        }

    @Test
    fun `any other sync is never held back and ends the reuse`() =
        runTest {
            val remote = Remote { upToDate }
            val syncer = cooldown(remote)
            syncer.launchGame()
            repeat(3) { syncer.syncGameId("game-a", SyncTrigger.MANUAL) }
            assertEquals(4, remote.syncs)
            syncer.launchGame()
            assertEquals(5, remote.syncs)
        }

    @Test
    fun `resolving a conflict ends the reuse`() =
        runTest {
            val remote = Remote { upToDate }
            val syncer = cooldown(remote)
            syncer.launchGame()
            syncer.resolve(unit.game, Resolution.KeepLocal)
            syncer.launchGame()
            assertEquals(2, remote.syncs)
        }

    @Test
    fun `a request that reached nothing is not remembered`() =
        runTest {
            val remote = Remote { emptyList() }
            val syncer = cooldown(remote)
            assertTrue(syncer.launchGame().isEmpty())
            remote.answer = { upToDate } // the user switched Steam on in the meantime
            assertEquals(upToDate, syncer.launchGame())
            assertEquals(0L, currentTime)
        }
}

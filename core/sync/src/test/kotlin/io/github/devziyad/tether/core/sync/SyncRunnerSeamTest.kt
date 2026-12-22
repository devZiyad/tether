// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.storage.DirectorySaveTree
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

// The coordinator depends on SyncRunner, not on SyncEngine, so another engine (Steam, ADR 0007) can plug in.
// Synthetic data only.
class SyncRunnerSeamTest {
    private val dirs = ArrayList<Path>()
    private val game = GameKey("example-game", "example-fmt")

    private class RecordingRunner : SyncRunner {
        val calls = ArrayList<String>()
        val newBase = Base("change-7", "example-set-hash")

        override suspend fun sync(target: SyncTarget): SyncResult {
            calls += "sync:${target.game.gameId}"
            return SyncResult(SyncOutcome.UpToDate, newBase)
        }

        override suspend fun preview(target: SyncTarget): Decision {
            calls += "preview:${target.game.gameId}"
            return Decision.Nothing
        }

        override suspend fun resolve(
            target: SyncTarget,
            resolution: Resolution,
        ): SyncResult {
            calls += "resolve:${target.game.gameId}"
            return SyncResult(SyncOutcome.UpToDate, newBase)
        }
    }

    private inner class Ports(
        val runner: SyncRunner,
    ) : SyncPorts {
        val savedBases = HashMap<GameKey, Base?>()
        private val dir = Files.createTempDirectory("tether-seam").also { dirs.add(it) }

        override suspend fun backend(): Backend = InMemoryBackend(InMemoryRemote(), "device-x")

        override fun engine(backend: Backend): SyncRunner = runner

        override suspend fun units() = listOf(SyncUnit(game, "runner-x", "Example", DirectorySaveTree(dir)))

        override suspend fun base(game: GameKey): Base? = savedBases[game]

        override suspend fun saveBase(
            game: GameKey,
            base: Base?,
            at: Long,
            result: String,
        ) {
            savedBases[game] = base
        }

        override suspend fun journal(entry: JournalEntry) = Unit

        override suspend fun isRunning(runnerId: String) = false

        override suspend fun mayBeOpen(unit: SyncUnit) = false

        override suspend fun afterSync(
            unit: SyncUnit,
            outcome: SyncOutcome,
            base: Base?,
        ) = Unit
    }

    @AfterEach
    fun cleanUp() {
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    @Test
    fun `the coordinator syncs through any runner and stores the base the runner returns`() =
        runBlocking {
            val runner = RecordingRunner()
            val ports = Ports(runner)
            val result = SyncCoordinator(ports).syncAll(SyncTrigger.MANUAL).single()
            assertIs<SyncOutcome.UpToDate>((result as UnitResult.Done).outcome)
            assertEquals(listOf("sync:example-game"), runner.calls)
            assertEquals(runner.newBase, ports.savedBases[game])
        }

    @Test
    fun `previews also go through the runner`() =
        runBlocking {
            val runner = RecordingRunner()
            SyncCoordinator(Ports(runner)).preview("runner-x")
            assertEquals(listOf("preview:example-game"), runner.calls)
        }
}

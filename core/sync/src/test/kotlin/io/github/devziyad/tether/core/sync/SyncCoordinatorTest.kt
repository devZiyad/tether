// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.DirectorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// All data is synthetic: made-up game ids, file names and bytes.
class SyncCoordinatorTest {
    private val remote = InMemoryRemote()
    private val dirs = ArrayList<Path>()
    private var now = 1_000L
    private val gameA = GameKey("example-game-a", "example-fmt")
    private val gameB = GameKey("example-game-b", "example-fmt")

    private inner class Device(
        val id: String,
    ) : SyncPorts {
        private val root = Files.createTempDirectory("tether-coord-$id").also { dirs.add(it) }
        private val store = SnapshotStore(root.resolve("snapshots"), id)
        val saves = HashMap<GameKey, Path>()
        val bases = HashMap<GameKey, Base?>()
        val log = ArrayList<JournalEntry>()
        val running = HashSet<String>()
        var failing = false
        var busy = false
        var noServer = false

        fun addGame(
            game: GameKey,
            runner: String = "runner-x",
        ) {
            saves[game] = Files.createDirectories(root.resolve("saves-${game.gameId}"))
            runners[game] = runner
        }

        private val runners = HashMap<GameKey, String>()

        fun write(
            game: GameKey,
            name: String,
            text: String,
        ) {
            Files.write(saves.getValue(game).resolve(name), text.toByteArray())
        }

        fun read(
            game: GameKey,
            name: String,
        ) = String(Files.readAllBytes(saves.getValue(game).resolve(name)))

        val coordinator = SyncCoordinator(this) { now++ }

        val threads = HashSet<String>()

        override suspend fun backend(): Backend? {
            threads += Thread.currentThread().name
            if (noServer) return null
            return if (failing || busy) {
                object : Backend by InMemoryBackend(remote, id) {
                    override suspend fun listHeads(game: GameKey): HeadListing =
                        throw if (busy) BackendBusyException("locked (HTTP 423)") else IOException("offline")
                }
            } else {
                InMemoryBackend(remote, id)
            }
        }

        override fun engine(backend: Backend) = SyncEngine(backend, store) { now++ }

        override suspend fun units() =
            saves
                .map { (game, dir) -> SyncUnit(game, runners[game], game.gameId, DirectorySaveTree(dir)) }
                .sortedBy { it.game.gameId }

        override suspend fun base(game: GameKey) = bases[game]

        override suspend fun saveBase(
            game: GameKey,
            base: Base?,
            at: Long,
            result: String,
        ) {
            bases[game] = base
        }

        override suspend fun journal(entry: JournalEntry) {
            log.add(entry)
        }

        override suspend fun isRunning(runnerId: String) = runnerId in running

        override suspend fun mayBeOpen(unit: SyncUnit) = unit.runner in running

        var batches = 0
        var batchFails = false

        override suspend fun afterBatch(backend: Backend) {
            batches++
            if (batchFails) throw IOException("playtime upload failed")
        }

        /** What `coordinator.running` said each time a sync or a resolution finished a unit. */
        val runningDuringSync = ArrayList<Boolean>()

        override suspend fun afterSync(
            unit: SyncUnit,
            outcome: SyncOutcome,
            base: Base?,
        ) {
            runningDuringSync += coordinator.running.value
        }
    }

    @AfterEach
    fun cleanUp() {
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    private fun device(id: String) = Device(id).also { it.addGame(gameA) }

    @Test
    fun `a push then a pull moves a save between two devices`() =
        runBlocking {
            val one = device("one")
            val two = device("two")
            one.write(gameA, "slot1.sav", "progress-1")
            val pushed = one.coordinator.syncAll(SyncTrigger.SESSION_END).single()
            assertIs<SyncOutcome.Pushed>((pushed as UnitResult.Done).outcome)

            val pulled = two.coordinator.syncAll(SyncTrigger.MANUAL).single()
            assertIs<SyncOutcome.Pulled>((pulled as UnitResult.Done).outcome)
            assertEquals("progress-1", two.read(gameA, "slot1.sav"))
            assertNotNull(two.bases[gameA])
        }

    @Test
    fun `a pushed snapshot says why the sync ran`() =
        runBlocking {
            val expected =
                mapOf(
                    SyncTrigger.SESSION_END to SnapshotReason.SESSION_END,
                    SyncTrigger.MANUAL to SnapshotReason.MANUAL_SYNC,
                    SyncTrigger.PERIODIC to SnapshotReason.AUTO_SYNC,
                    SyncTrigger.NETWORK to SnapshotReason.AUTO_SYNC,
                    SyncTrigger.BEFORE_LAUNCH to SnapshotReason.AUTO_SYNC,
                    SyncTrigger.LAUNCH_CONFIRMED to SnapshotReason.AUTO_SYNC,
                )
            val one = device("one")
            for ((trigger, reason) in expected) {
                val game = GameKey("game-${trigger.name.lowercase()}", "example-fmt") // a game per trigger
                one.addGame(game)
                one.write(game, "slot1.sav", "progress")
                val result = one.coordinator.syncGame(game, trigger).single() as UnitResult.Done
                assertEquals(reason, assertIs<SyncOutcome.Pushed>(result.outcome).snapshot.reason, "trigger $trigger")
            }
        }

    @Test
    fun `running is true while a sync or a resolution may change files, and false after`() =
        runBlocking {
            val one = device("one")
            val two = device("two")
            one.write(gameA, "a.sav", "from-one")
            two.write(gameA, "a.sav", "from-two")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.SESSION_END) // a conflict, held for the user
            assertEquals(listOf(true), two.runningDuringSync)
            assertTrue(!two.coordinator.running.value)
            assertEquals(1L, two.coordinator.finished.value)

            two.coordinator.resolve(gameA, Resolution.KeepRemote(remote.headsOf(gameA).getValue("one")))
            assertEquals(listOf(true, true), two.runningDuringSync, "the resolution writes files, so it counts")
            assertTrue(!two.coordinator.running.value)
            assertEquals(2L, two.coordinator.finished.value, "a resolution counts as a finished batch, too")
        }

    @Test
    fun `a busy server is a retryable failure and changes no head`() =
        runBlocking {
            val one = device("one")
            one.write(gameA, "a.sav", "a")
            one.busy = true
            val failed = one.coordinator.syncAll(SyncTrigger.PERIODIC).single() as UnitResult.Failed
            assertTrue(failed.retryable)
            assertTrue(remote.headsOf(gameA).isEmpty())
            one.busy = false
            assertIs<UnitResult.Done>(one.coordinator.syncAll(SyncTrigger.PERIODIC).single())
        }

    @Test
    fun `a runner that is running is never synced, whoever asked`() =
        runBlocking {
            val one = device("one")
            one.write(gameA, "slot1.sav", "progress-1")
            one.running.add("runner-x")
            val result = one.coordinator.syncAll(SyncTrigger.MANUAL).single()
            assertIs<UnitResult.Skipped>(result)
            assertTrue(remote.headsOf(gameA).isEmpty(), "nothing may be uploaded while the runner runs")
            assertEquals(JournalKind.SKIPPED, one.log.single().kind)

            one.running.clear()
            assertIs<UnitResult.Done>(one.coordinator.syncAll(SyncTrigger.MANUAL).single())
            assertEquals(1, remote.headsOf(gameA).size)
        }

    @Test
    fun `only the games of the finished runner are synced after a session`() =
        runBlocking {
            val one = device("one")
            one.addGame(gameB, runner = "runner-y")
            one.write(gameA, "a.sav", "a")
            one.write(gameB, "b.sav", "b")
            val results = one.coordinator.syncRunner("runner-y", SyncTrigger.SESSION_END)
            assertEquals(listOf(gameB), results.map { it.unit.game })
            assertTrue(remote.headsOf(gameA).isEmpty())
        }

    @Test
    fun `preview reports a newer remote save and writes nothing`() =
        runBlocking {
            val one = device("one")
            val two = device("two")
            one.write(gameA, "slot1.sav", "progress-1")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.MANUAL)
            one.write(gameA, "slot1.sav", "progress-2")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)

            val headsBefore = remote.headsOf(gameA).mapValues { it.value.snapshotId }
            val newer = two.coordinator.preview("runner-x")
            assertEquals(listOf(gameA), newer.map { it.game })
            assertEquals("progress-1", two.read(gameA, "slot1.sav"), "preview must not change local files")
            assertEquals(headsBefore, remote.headsOf(gameA).mapValues { it.value.snapshotId })
        }

    @Test
    fun `a conflict is held for the user and nothing is overwritten`() =
        runBlocking {
            val one = device("one")
            val two = device("two")
            one.write(gameA, "slot1.sav", "base")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.MANUAL)
            one.write(gameA, "slot1.sav", "from-one")
            two.write(gameA, "slot1.sav", "from-two")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)

            val result = two.coordinator.syncAll(SyncTrigger.SESSION_END).single()
            assertIs<SyncOutcome.NeedsResolution>((result as UnitResult.Done).outcome)
            assertEquals("from-two", two.read(gameA, "slot1.sav"))
            assertTrue(gameA in two.coordinator.conflicts.value)

            val resolved = two.coordinator.resolve(gameA, Resolution.KeepLocal)
            assertIs<SyncOutcome.Merged>((resolved as UnitResult.Done).outcome)
            assertTrue(
                two.coordinator.conflicts.value
                    .isEmpty(),
            )
        }

    @Test
    fun `forgetting a game drops its open conflict and changes no file`() =
        runBlocking {
            val one = device("one")
            val two = device("two")
            one.write(gameA, "slot1.sav", "base")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.MANUAL)
            one.write(gameA, "slot1.sav", "from-one")
            two.write(gameA, "slot1.sav", "from-two")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.SESSION_END)
            assertTrue(gameA in two.coordinator.conflicts.value)

            two.coordinator.forgetPending(gameA.gameId)

            assertTrue(
                two.coordinator.conflicts.value
                    .isEmpty(),
            )
            assertEquals("from-two", two.read(gameA, "slot1.sav"))
        }

    @Test
    fun `a network failure on one game does not stop the others and changes no head`() =
        runBlocking {
            val one = device("one")
            one.addGame(gameB)
            one.write(gameA, "a.sav", "a")
            one.write(gameB, "b.sav", "b")
            one.failing = true
            val results = one.coordinator.syncAll(SyncTrigger.NETWORK)
            assertEquals(2, results.size)
            results.forEach { assertTrue((it as UnitResult.Failed).retryable) }
            assertTrue(remote.headsOf(gameA).isEmpty() && remote.headsOf(gameB).isEmpty())
            assertEquals(2, one.log.count { it.kind == JournalKind.ERROR })

            one.failing = false
            assertTrue(one.coordinator.syncAll(SyncTrigger.NETWORK).all { it is UnitResult.Done })
        }

    @Test
    fun `playtime is published once per batch and its failure does not fail the sync`() =
        runBlocking {
            val one = device("one")
            one.write(gameA, "a.sav", "a")
            one.batchFails = true
            val results = one.coordinator.syncAll(SyncTrigger.PERIODIC)
            assertIs<UnitResult.Done>(results.single())
            assertEquals(1, one.batches)
            assertTrue(one.log.any { it.kind == JournalKind.ERROR && "playtime" in it.detail })
        }

    @Test
    fun `sync and resolve never run on the caller's thread`() =
        runBlocking {
            val caller = Thread.currentThread().name
            val one = device("one")
            val two = device("two")
            one.write(gameA, "slot1.sav", "base")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.MANUAL)
            one.write(gameA, "slot1.sav", "from-one")
            two.write(gameA, "slot1.sav", "from-two")
            one.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.syncAll(SyncTrigger.SESSION_END)
            two.coordinator.resolve(gameA, Resolution.KeepRemote(remote.headsOf(gameA).getValue("one")))
            two.coordinator.preview("runner-x")
            assertTrue(caller !in one.threads + two.threads, "ran on $caller: ${one.threads + two.threads}")
        }

    @Test
    fun `without a server nothing happens`() =
        runBlocking {
            val one = device("one")
            one.write(gameA, "a.sav", "a")
            one.noServer = true
            assertTrue(one.coordinator.syncAll(SyncTrigger.MANUAL).isEmpty())
            assertTrue(one.coordinator.preview("runner-x").isEmpty())
        }

    @Test
    fun `an unchanged game is not logged on every run`() =
        runBlocking {
            val one = device("one")
            one.write(gameA, "a.sav", "a")
            one.coordinator.syncAll(SyncTrigger.PERIODIC)
            val before = one.log.size
            one.coordinator.syncAll(SyncTrigger.PERIODIC)
            assertEquals(before, one.log.size)
        }
}

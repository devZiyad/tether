// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What must never happen to a save, whatever goes wrong around a sync. All data is synthetic. */
class SaveSafetyTest {
    @TempDir lateinit var dir: Path
    private val remote = InMemoryRemote()
    private val a = GameKey("example-a", "fmt")
    private val b = GameKey("example-b", "fmt")

    private inner class Device(
        val id: String,
        val trees: Map<GameKey, SaveTree>,
        val wrap: (Backend) -> Backend = { it },
    ) : SyncPorts {
        val store = SnapshotStore(dir.resolve(id), id)
        val bases = HashMap<GameKey, Base?>()
        val log = ArrayList<JournalEntry>()
        val coordinator = SyncCoordinator(this)

        override suspend fun backend(): Backend? = wrap(InMemoryBackend(remote, id))

        override fun engine(backend: Backend) = SyncEngine(backend, store)

        override suspend fun units() = trees.map { (game, tree) -> SyncUnit(game, "runner", game.gameId, tree) }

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
            log += entry
        }

        override suspend fun isRunning(runnerId: String) = running

        var running = false

        /** Answers to "may the game be open", one per question; the last one stays. */
        val open = ArrayDeque(listOf(false))

        override suspend fun mayBeOpen(unit: SyncUnit) = if (open.size > 1) open.removeFirst() else open.first()

        var broken: String? = null

        override suspend fun repair(unit: SyncUnit) = broken

        val told = ArrayList<Head>()

        override suspend fun newerSaveWaiting(
            unit: SyncUnit,
            head: Head,
        ) = (head !in told).also { told += head }

        override suspend fun afterSync(
            unit: SyncUnit,
            outcome: SyncOutcome,
            base: Base?,
        ) = Unit

        fun sync(trigger: SyncTrigger) = runBlocking { coordinator.syncAll(trigger) }
    }

    private fun tree(vararg files: Pair<String, String>) =
        InMemorySaveTree(files.associate { it.first to it.second.toByteArray() })

    private fun SaveTree.text() =
        list().associate { file -> file.path to String(openRead(file.path).use(InputStream::readBytes)) }

    private fun SaveTree.save(text: String) = openWrite("s").use { it.write(text.toByteArray()) }

    private val byUser = listOf(SyncTrigger.MANUAL, SyncTrigger.BEFORE_LAUNCH, SyncTrigger.LAUNCH_CONFIRMED)

    private fun outcomeOf(results: List<UnitResult>) = (results.single() as UnitResult.Done).outcome

    @Test
    fun `background sync never replaces a save on this device`() {
        for (trigger in SyncTrigger.entries - byUser.toSet()) {
            val game = GameKey("example-${trigger.name.lowercase()}", "fmt")
            val oneTree = tree("s" to "v1")
            val one = Device("one-$trigger", mapOf(game to oneTree))
            val twoTree = tree("s" to "v1")
            val two = Device("two-$trigger", mapOf(game to twoTree))
            one.sync(SyncTrigger.SESSION_END)
            two.sync(trigger)
            oneTree.save("v2")
            one.sync(SyncTrigger.SESSION_END)

            repeat(3) {
                val outcome = assertIs<SyncOutcome.ReplaceBlocked>(outcomeOf(two.sync(trigger)))
                assertEquals(ReplaceBlock.BACKGROUND, outcome.reason)
            }
            assertEquals(mapOf("s" to "v1"), twoTree.text(), "$trigger")
            assertEquals(1, two.log.count { it.kind == JournalKind.NEWER_AVAILABLE }, "said once, not every time")

            // The game was only paused: it goes on from v1. That must become a question, not an upload over v2.
            twoTree.save("v1 and more")
            assertIs<SyncOutcome.NeedsResolution>(outcomeOf(two.sync(trigger)))
            assertEquals(mapOf("s" to "v2"), oneTree.text())
        }
    }

    @Test
    fun `a sync the user asked for does not replace a save while the game may still be open`() {
        for (trigger in byUser) {
            val game = GameKey("example-${trigger.name.lowercase()}", "fmt")
            Device("one-$trigger", mapOf(game to tree("s" to "v1"))).sync(SyncTrigger.SESSION_END)
            val twoTree = tree()
            val two = Device("two-$trigger", mapOf(game to twoTree))
            // Open from the start; then closed when asked first, but opened during the download.
            for (answers in listOf(listOf(true), listOf(false, true))) {
                two.open.clear()
                two.open.addAll(answers)
                val outcome = assertIs<SyncOutcome.ReplaceBlocked>(outcomeOf(two.sync(trigger)), "$trigger $answers")
                assertEquals(ReplaceBlock.GAME_MAY_BE_OPEN, outcome.reason)
                assertEquals(emptyMap(), twoTree.text(), "$trigger $answers")
                assertEquals(emptyList(), two.store.pendingRestores())
            }
            two.open.clear()
            two.open.add(false)
            assertIs<SyncOutcome.Pulled>(outcomeOf(two.sync(trigger)))
            assertEquals(mapOf("s" to "v1"), twoTree.text())
        }
    }

    @Test
    fun `the user is only asked when a save would really be replaced`() {
        val mine = tree("s" to "v1")
        val one = Device("one", mapOf(a to mine))
        one.open[0] = true
        assertIs<SyncOutcome.Pushed>(outcomeOf(one.sync(SyncTrigger.MANUAL)))
        assertIs<SyncOutcome.UpToDate>(outcomeOf(one.sync(SyncTrigger.BEFORE_LAUNCH)))
    }

    @Test
    fun `play right after closing the game says that a newer save is waiting`() {
        Device("one", mapOf(a to tree("s" to "v1"))).sync(SyncTrigger.SESSION_END)
        val twoTree = tree()
        val two = Device("two", mapOf(a to twoTree))
        two.running = true // the 20 seconds after it left the screen count, too
        two.open[0] = true
        assertIs<SyncOutcome.ReplaceBlocked>(outcomeOf(two.sync(SyncTrigger.BEFORE_LAUNCH)))
        assertEquals(emptyMap(), twoTree.text())
        two.open[0] = false // "it is closed"
        assertIs<SyncOutcome.Pulled>(outcomeOf(two.sync(SyncTrigger.LAUNCH_CONFIRMED)))
    }

    @Test
    fun `a conflict choice is not applied while the game may be open and the question stays`() {
        val oneTree = tree("s" to "one")
        Device("one", mapOf(a to oneTree)).sync(SyncTrigger.SESSION_END)
        val twoTree = tree("s" to "two")
        val two = Device("two", mapOf(a to twoTree))
        two.sync(SyncTrigger.MANUAL)
        val head =
            two.coordinator.conflicts.value
                .getValue(a)
                .conflict.heads
                .single()
        for (choice in listOf(Resolution.KeepRemote(head), Resolution.KeepBoth(head))) {
            two.open[0] = true
            val before = two.store.list().size
            val result = runBlocking { two.coordinator.resolve(a, choice) }
            assertIs<SyncOutcome.ReplaceBlocked>((result as UnitResult.Done).outcome)
            assertEquals(mapOf("s" to "two"), twoTree.text())
            assertEquals(before, two.store.list().size)
            assertTrue(a in two.coordinator.conflicts.value)
        }
        two.open[0] = false
        val result = runBlocking { two.coordinator.resolve(a, Resolution.KeepBoth(head)) }
        assertEquals(1, assertIs<SyncOutcome.Merged>((result as UnitResult.Done).outcome).pinned.size)
        assertEquals(mapOf("s" to "one"), twoTree.text())
    }

    @Test
    fun `a save that an interrupted restore left behind is not uploaded`() {
        val one = Device("one", mapOf(a to tree("s" to "half")))
        one.broken = "an earlier restore was interrupted"
        for (trigger in SyncTrigger.entries) assertIs<UnitResult.Failed>(one.sync(trigger).single())
        assertTrue(remote.headsOf(a).isEmpty())
    }

    @Test
    fun `a library that cannot be read is written to the log instead of thrown`() {
        val broken =
            object : SyncPorts by Device("one", emptyMap()) {
                val log = ArrayList<JournalEntry>()

                override suspend fun units(): List<SyncUnit> = throw IllegalArgumentException("unreadable")

                override suspend fun journal(entry: JournalEntry) {
                    log += entry
                }
            }
        assertEquals(emptyList(), runBlocking { SyncCoordinator(broken).syncAll(SyncTrigger.SESSION_END) })
        assertEquals(JournalKind.ERROR, broken.log.single().kind)
    }

    /** Fails every write after cutting the file short, as a full or read-only volume does. */
    private class BrokenVolume(
        private val inner: SaveTree,
    ) : SaveTree by inner {
        override fun openWrite(path: String): OutputStream {
            inner.openWrite(path).close()
            throw IOException("No space left on device")
        }
    }

    private class RevokedFolder : SaveTree by InMemorySaveTree() {
        override fun list() = throw SecurityException("Permission Denial")
    }

    @Test
    fun `a save that cannot be written or read is reported and does not stop the other games`() {
        Device("one", mapOf(a to tree("s" to "a"), b to tree("s" to "b"))).sync(SyncTrigger.SESSION_END)
        for ((name, broken) in listOf("full" to BrokenVolume(tree()), "revoked" to RevokedFolder())) {
            val good = tree("s" to "mine")
            val two = Device("two-$name", linkedMapOf(a to broken, b to good))
            val results = two.sync(SyncTrigger.MANUAL)
            assertEquals(2, results.size, name)
            assertIs<UnitResult.Failed>(results.first(), name)
            assertEquals(1, two.log.count { it.kind == JournalKind.ERROR && it.gameId == a.gameId }, name)
        }
    }

    @Test
    fun `a conflict choice that is out of date asks again`() {
        val oneTree = tree("s" to "one-1")
        val one = Device("one", mapOf(a to oneTree))
        val twoTree = tree("s" to "two-1")
        val two = Device("two", mapOf(a to twoTree))
        one.sync(SyncTrigger.SESSION_END)
        two.sync(SyncTrigger.MANUAL)
        val old =
            two.coordinator.conflicts.value
                .getValue(a)
                .conflict.heads
                .single()
        oneTree.save("one-2")
        one.sync(SyncTrigger.SESSION_END)

        val result = runBlocking { two.coordinator.resolve(a, Resolution.KeepRemote(old)) }

        assertIs<SyncOutcome.NeedsResolution>((result as UnitResult.Done).outcome)
        assertEquals(mapOf("s" to "two-1"), twoTree.text())
        assertTrue(a in two.coordinator.conflicts.value)
    }
}

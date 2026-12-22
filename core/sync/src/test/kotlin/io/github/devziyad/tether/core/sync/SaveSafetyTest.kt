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

        override suspend fun isRunning(runnerId: String) = false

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

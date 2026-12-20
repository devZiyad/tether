// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import io.github.devziyad.tether.core.storage.DirectorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncEngine
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncTarget
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * SPEC section 5 acceptance, as far as it can be checked without real devices: two devices, one WebDAV server (an
 * in-process fake that ignores conditional writes, like the maintainer's server), the real engine and the real
 * WebDAV backend. Synthetic saves only.
 */
class TwoDeviceAcceptanceTest {
    private val server = TestWebDavServer(TestWebDavServer.Behaviour.IGNORES_PRECONDITIONS)
    private val game = GameKey("example-game", "example-fmt")
    private val dirs = ArrayList<Path>()
    private var clock = 1_000L

    private inner class Device(
        id: String,
    ) {
        private val root = Files.createTempDirectory("tether-accept-$id").also { dirs.add(it) }
        val saves: Path = Files.createDirectories(root.resolve("saves"))
        private val tree = DirectorySaveTree(saves)
        private val engine =
            SyncEngine(
                WebDavBackend(server.url, "u", "p", id),
                SnapshotStore(root.resolve("snapshots"), id),
            ) { clock++ }
        var base: Base? = null

        fun write(text: String) {
            Files.write(saves.resolve("slot1.sav"), text.toByteArray())
        }

        fun read() = String(Files.readAllBytes(saves.resolve("slot1.sav")))

        fun sync(): SyncOutcome =
            runBlocking { engine.sync(SyncTarget(game, tree, base)) }.also { base = it.base }.outcome

        fun resolve(resolution: Resolution): SyncOutcome =
            runBlocking { engine.resolve(SyncTarget(game, tree, base), resolution) }.also { base = it.base }.outcome
    }

    @AfterEach
    fun cleanUp() {
        server.close()
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    private fun heads() = server.paths().filter { "/heads/" in it && it.endsWith(".json") }.sorted()

    @Test
    fun playOnAExitThenLaunchOnBGivesBTheSaveBeforeTheGameStarts() {
        val a = Device("a")
        val b = Device("b")
        a.write("progress-1")
        assertIs<SyncOutcome.Pushed>(a.sync())
        assertIs<SyncOutcome.Pulled>(b.sync())
        assertEquals("progress-1", b.read())
        assertIs<SyncOutcome.UpToDate>(b.sync())
    }

    @Test
    fun simultaneousEditsMakeAConflictPromptAndResolvingItLeavesOneHead() {
        val a = Device("a")
        val b = Device("b")
        a.write("base")
        a.sync()
        b.sync()
        a.write("from-a")
        b.write("from-b")
        assertIs<SyncOutcome.Pushed>(a.sync())
        assertIs<SyncOutcome.NeedsResolution>(b.sync())
        assertEquals("from-b", b.read(), "nothing is overwritten while the conflict is open")

        assertIs<SyncOutcome.Merged>(b.resolve(Resolution.KeepLocal))
        assertIs<SyncOutcome.Pulled>(a.sync())
        assertEquals("from-b", a.read())
        assertIs<SyncOutcome.UpToDate>(a.sync())
        assertIs<SyncOutcome.UpToDate>(b.sync())
    }

    @Test
    fun anInterruptedPushLeavesTheRemoteHeadsUnchanged() {
        val a = Device("a")
        a.write("progress-1")
        a.sync()
        val before = heads()
        val headBody = server.body(before.single())

        a.write("progress-2")
        server.dropPuts = { true } // the connection dies on every upload
        assertFailsWith<IOException> { a.sync() }
        server.dropPuts = null

        assertEquals(before, heads())
        assertEquals(headBody, server.body(before.single()), "the published head was not touched")
        assertTrue(a.read() == "progress-2", "the local save is untouched")

        assertIs<SyncOutcome.Pushed>(a.sync()) // and the retry succeeds
    }
}

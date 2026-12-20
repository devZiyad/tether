// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.CanonicalHash
import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.BackendBusyException
import io.github.devziyad.tether.core.sync.BackendContract
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Head
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic data only; the server is an in-process fake, never the real one.
class WebDavBackendTest : BackendContract() {
    private val server = TestWebDavServer(TestWebDavServer.Behaviour.IGNORES_PRECONDITIONS)

    private fun backend(
        id: String,
        user: String = "u",
        password: String = "p",
    ) = WebDavBackend(server.url, user, password, id)

    override fun newBackend(deviceId: String): Backend = backend(deviceId)

    @AfterEach
    fun stop() = server.close()

    private val game = GameKey("example-game", "example-fmt")

    @Test
    fun aWrongPasswordIsReportedAsAnAuthErrorWithoutLeakingAnything() {
        val e = assertFailsWith<WebDavAuthException> { runBlocking { backend("a", password = "nope").listGames() } }
        assertTrue("nope" !in e.message.orEmpty() && "127.0.0.1" !in e.message.orEmpty())
    }

    @Test
    fun anUnreachableServerFailsWithAnIoErrorThatNamesNoHost() {
        val dead = TestWebDavServer().also { it.close() }
        val e = assertFailsWith<IOException> { runBlocking { WebDavBackend(dead.url, "u", "p", "a").listGames() } }
        assertTrue("127.0.0.1" !in e.message.orEmpty(), e.message)
    }

    @Test
    fun anUploadWhoseBytesDoNotMatchTheHashStoresNothingUsable() {
        val a = backend("a")
        val sha = CanonicalHash.sha256("expected".toByteArray())
        assertFailsWith<IOException> {
            runBlocking {
                a.putObject(sha, 8) {
                    ByteArrayInputStream(
                        "tampere".toByteArray() + 0,
                    )
                }
            }
        }
        assertTrue(!runBlocking { a.hasObject(sha, 8) })
    }

    @Test
    fun aPartialUploadIsNotCountedAsPresentAndIsReplacedByTheNextPush() {
        val a = backend("a")
        val bytes = "a reasonably long synthetic object body".toByteArray()
        val sha = CanonicalHash.sha256(bytes)
        server.dropPuts = { it.endsWith(sha) }
        server.keepHalf = true
        assertFailsWith<IOException> {
            runBlocking {
                a.putObject(
                    sha,
                    bytes.size.toLong(),
                ) { ByteArrayInputStream(bytes) }
            }
        }
        assertTrue(server.exists("/Tether/v1/objects/$sha"), "the server kept half a file")
        assertTrue(!runBlocking { a.hasObject(sha, bytes.size.toLong()) }, "a half file is not an object")
        server.dropPuts = null
        runBlocking { a.putObject(sha, bytes.size.toLong()) { ByteArrayInputStream(bytes) } }
        assertEquals(bytes.toList(), runBlocking { a.getObject(sha).use { it.readBytes() } }.toList())
    }

    @Test
    fun aManifestWithASnapshotReasonFromANewerVersionStillReads() {
        val a = backend("a")
        runBlocking { a.listGames() }
        val id = "snap-future"
        val json =
            """{"snapshotId":"$id","gameId":"example-game","format":"example-fmt","device":"b","createdAt":1,
               "reason":"SOME_FUTURE_REASON","setHash":"h","files":[],"parents":[]}"""
        server.putFile("/Tether/v1/games/example-game/example-fmt/sets/$id.json", json)
        val manifest = runBlocking { a.getSet(game, id) }
        assertEquals(SnapshotReason.UNKNOWN, manifest?.reason)
    }

    @Test
    fun aTemporaryLockIsRetriedAfterAWaitAndTheWriteThenSucceeds() {
        val waits = listOf(1L, 1L, 1L)
        val a = WebDavBackend(server.url, "u", "p", "a", lockedBackoffMillis = waits)
        runBlocking { a.putOwnHead(game, Head("s1", "h1", "a", 1)) } // creates the folders first
        server.requests.clear()
        server.lockedAnswers.set(2)
        runBlocking { a.putOwnHead(game, Head("s2", "h2", "a", 2)) }
        assertEquals(0, server.lockedAnswers.get())
        assertEquals(listOf("s2"), runBlocking { a.listHeads(game) }.heads.map { it.snapshotId })
        assertEquals(3, server.requests.count { it.startsWith("PUT ") && it.endsWith("/heads/a.json") })
    }

    @Test
    fun aLockThatDoesNotGoAwayFailsAsBusyWithoutChangingAnyHead() {
        val a = WebDavBackend(server.url, "u", "p", "a", lockedBackoffMillis = listOf(1L, 1L))
        runBlocking { a.putOwnHead(game, Head("s1", "h1", "a", 1)) }
        server.lockedAnswers.set(100)
        val e = assertFailsWith<BackendBusyException> { runBlocking { a.putOwnHead(game, Head("s2", "h2", "a", 2)) } }
        assertTrue("423" in e.message.orEmpty() && "127.0.0.1" !in e.message.orEmpty(), e.message)
        assertEquals(3, 100 - server.lockedAnswers.get(), "one try plus two retries, then it gives up")
        server.lockedAnswers.set(0)
        assertEquals(listOf("s1"), runBlocking { a.listHeads(game) }.heads.map { it.snapshotId })
    }

    @Test
    fun aLockedDownloadIsRetriedToo() {
        val a = WebDavBackend(server.url, "u", "p", "a", lockedBackoffMillis = listOf(1L, 1L))
        val bytes = "example".toByteArray()
        val hash = CanonicalHash.sha256(bytes)
        runBlocking { a.putObject(hash, bytes.size.toLong()) { ByteArrayInputStream(bytes) } }
        server.lockedAnswers.set(1)
        assertEquals("example", runBlocking { a.getObject(hash).use { it.readBytes().toString(Charsets.UTF_8) } })
    }

    @Test
    fun anInterruptedHeadWriteLeavesTheOtherDevicesHeadsAlone() {
        val a = backend("a")
        val b = backend("b")
        runBlocking { a.putOwnHead(game, Head("s1", "h1", "a", 1)) }
        server.dropPuts = { it.endsWith("/heads/b.json") }
        assertFailsWith<IOException> { runBlocking { b.putOwnHead(game, Head("s2", "h2", "b", 2)) } }
        server.dropPuts = null
        val heads = runBlocking { a.listHeads(game) }.heads
        assertEquals(listOf("s1"), heads.map { it.snapshotId })
    }

    @Test
    fun headFilesThatAreJunkOrClaimAnotherDeviceAreIgnoredAndReported() {
        val a = backend("a")
        runBlocking { a.putOwnHead(game, Head("s1", "h1", "a", 1)) }
        val dir = "/Tether/v1/games/${game.gameId}/${game.format}/heads"
        server.putFile("$dir/broken.json", "{not json")
        server.putFile("$dir/x.json", """{"snapshotId":"s9","setHash":"h","device":"someone-else","updatedAt":1}""")
        server.putFile("$dir/a.sync-conflict-20260101-abc.json", "{}")
        val listing = runBlocking { a.listHeads(game) }
        assertEquals(listOf("a"), listing.heads.map { it.device })
        assertEquals(setOf("broken.json", "x.json", "a.sync-conflict-20260101-abc.json"), listing.ignored.toSet())
    }

    @Test
    fun aManifestThatIsNotYetCompleteReadsAsNotVisibleYet() {
        val a = backend("a")
        val dir = "/Tether/v1/games/${game.gameId}/${game.format}/sets"
        server.putFile("$dir/s1.json", """{"snapshotId":"s1","setHa""")
        assertNull(runBlocking { a.getSet(game, "s1") })
    }

    @Test
    fun nameThatCouldEscapeTheFolderIsRefused() {
        val a = backend("a")
        assertFailsWith<IllegalArgumentException> { runBlocking { a.getSet(game, "../../etc") } }
        assertFailsWith<IllegalArgumentException> { runBlocking { a.listHeads(GameKey("..", "x")) } }
        assertFailsWith<IllegalArgumentException> { WebDavBackend(server.url, "u", "p", "../evil") }
    }

    @Test
    fun nothingOutsideTheTetherFolderIsEverTouched() {
        val a = backend("a")
        runBlocking {
            a.putOwnHead(game, Head("s1", "h1", "a", 1))
            a.retire("b")
            a.listGames()
        }
        assertTrue(server.paths().all { it == "/" || it.startsWith("/Tether") }, server.paths().toString())
    }

    @Test
    fun listGamesFindsGamesWithHeadsAndSkipsEmptyOnes() {
        val a = backend("a")
        runBlocking { a.putOwnHead(game, Head("s1", "h1", "a", 1)) }
        server.putFile("/Tether/v1/games/empty-game", null)
        assertEquals(listOf(game), runBlocking { a.listGames() })
    }
}

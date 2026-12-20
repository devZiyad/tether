// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.ManifestFile
import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.CanonicalHash
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The behaviour every [Backend] must have (in-memory, WebDAV, a future folder backend). A subclass only says how to
 * create backends that share one store. All data is synthetic.
 */
public abstract class BackendContract {
    /** A new backend for [deviceId]; all backends created by one test instance share the same store. */
    protected abstract fun newBackend(deviceId: String): Backend

    private val game = GameKey("example-game", "example-fmt")

    private fun head(
        device: String,
        snapshot: String,
    ) = Head(snapshotId = snapshot, setHash = "hash-$snapshot", device = device, updatedAt = 1_000)

    private fun manifest(
        id: String,
        parents: List<String> = emptyList(),
    ) = SnapshotManifest(
        snapshotId = id,
        gameId = game.gameId,
        format = game.format,
        device = "a",
        createdAt = 1,
        reason = SnapshotReason.SESSION_END,
        setHash = "hash-$id",
        files = listOf(ManifestFile("save.dat", "0".repeat(64), 3, 1)),
        parents = parents,
    )

    @Test
    public fun anEmptyBackendHasNoGamesAndNoHeads(): Unit =
        runBlocking {
            val b = newBackend("a")
            assertEquals(emptyList(), b.listGames())
            assertEquals(HeadListing(emptyList()), b.listHeads(game))
            assertEquals(emptySet(), b.listRetired())
        }

    @Test
    public fun headsAreVisibleToOtherDevicesAndEachDeviceHasItsOwn(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            a.putOwnHead(game, head("a", "s1"))
            b.putOwnHead(game, head("b", "s2"))
            assertEquals(
                listOf("a", "b"),
                a
                    .listHeads(game)
                    .heads
                    .map { it.device }
                    .sorted(),
            )
            assertEquals(listOf(game), b.listGames())
        }

    @Test
    public fun publishingAgainReplacesOnlyYourOwnHead(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            a.putOwnHead(game, head("a", "s1"))
            b.putOwnHead(game, head("b", "s2"))
            a.putOwnHead(game, head("a", "s3"))
            val heads = b.listHeads(game).heads.associate { it.device to it.snapshotId }
            assertEquals(mapOf("a" to "s3", "b" to "s2"), heads)
        }

    @Test
    public fun aDeviceCannotWriteAnotherDevicesHead(): Unit =
        runBlocking {
            val a = newBackend("a")
            assertFailsWith<IllegalArgumentException> { a.putOwnHead(game, head("b", "s1")) }
            assertEquals(emptyList(), a.listHeads(game).heads)
        }

    @Test
    public fun setsRoundTripAreIdempotentAndMissingOnesAreNullNotErrors(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            assertNull(b.getSet(game, "nope"))
            val m = manifest("s1", parents = listOf("p1", "p2"))
            a.putSet(game, m)
            a.putSet(game, m)
            assertEquals(m, b.getSet(game, "s1"))
            assertEquals(listOf("p1", "p2"), b.getSet(game, "s1")?.parents)
        }

    @Test
    public fun objectsRoundTripAreIdempotentAndMissingOnesFail(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            val bytes = "synthetic save bytes".toByteArray()
            val sha = CanonicalHash.sha256(bytes)
            val size = bytes.size.toLong()
            assertTrue(!b.hasObject(sha, size))
            a.putObject(sha, size) { ByteArrayInputStream(bytes) }
            a.putObject(sha, size) { ByteArrayInputStream(bytes) }
            assertTrue(b.hasObject(sha, size))
            assertTrue(!b.hasObject(sha, size + 1), "a different size means a partial or wrong file")
            assertEquals(bytes.toList(), b.getObject(sha).use { it.readBytes() }.toList())
            assertFailsWith<java.io.FileNotFoundException> { b.getObject(CanonicalHash.sha256("other".toByteArray())) }
        }

    @Test
    public fun anObjectWhoseContentDoesNotMatchItsNameIsRejected(): Unit =
        runBlocking {
            val a = newBackend("a")
            val sha = CanonicalHash.sha256("expected".toByteArray())
            assertFailsWith<IOException> { a.putObject(sha, 7) { ByteArrayInputStream("tampere".toByteArray()) } }
            assertTrue(!a.hasObject(sha, 7))
        }

    @Test
    public fun sessionLogsAreSharedDeviceOwnedAndReplacedNotMerged(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            assertEquals(emptyList(), a.listSessionLogs())
            assertNull(a.getSessionLog("2026-12", "a"))
            a.putOwnSessionLog("2026-12", "one\n")
            b.putOwnSessionLog("2026-12", "two\n")
            a.putOwnSessionLog("2027-01", "three\n")
            assertEquals(
                listOf(SessionLogRef("2026-12", "a"), SessionLogRef("2026-12", "b"), SessionLogRef("2027-01", "a")),
                b.listSessionLogs(),
            )
            assertEquals("one\n", b.getSessionLog("2026-12", "a"))
            a.putOwnSessionLog("2026-12", "one-v2\n") // rewriting replaces, and never touches b's file
            assertEquals("one-v2\n", b.getSessionLog("2026-12", "a"))
            assertEquals("two\n", a.getSessionLog("2026-12", "b"))
        }

    @Test
    public fun sessionLogMonthsAreValidated(): Unit =
        runBlocking {
            val a = newBackend("a")
            assertFailsWith<IllegalArgumentException> { a.putOwnSessionLog("../x", "bad") }
            assertFailsWith<IllegalArgumentException> { a.putOwnSessionLog("2026-13", "bad") }
        }

    @Test
    public fun devicesAndRetirementAreShared(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            a.putOwnDevice(DeviceRecord("a", "Phone", 5))
            b.putOwnDevice(DeviceRecord("b", "Handheld", 6))
            assertEquals(listOf("a", "b"), a.listDevices().map { it.deviceId })
            assertFailsWith<IllegalArgumentException> { a.putOwnDevice(DeviceRecord("b", "Hijack", 9)) }
            a.retire("b")
            a.retire("b") // idempotent
            assertEquals(setOf("b"), b.listRetired())
        }
}

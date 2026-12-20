// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class InMemoryBackendTest : BackendContract() {
    private val remote = InMemoryRemote()

    override fun newBackend(deviceId: String): Backend = InMemoryBackend(remote, deviceId)

    private val game = GameKey("example-game", "example-fmt")

    @Test
    fun hiddenFilesAreNotVisibleYetAndJunkHeadsAreReportedNotUsed(): Unit =
        runBlocking {
            val a = newBackend("a")
            val b = newBackend("b")
            a.putOwnHead(game, Head("s1", "h", "a", 1))
            remote.hideHead(game, "a")
            remote.addJunkHead(game, "a.json.sync-conflict-20260101-000000-ABC.json")
            val listing = b.listHeads(game)
            assertEquals(emptyList(), listing.heads)
            assertEquals(listOf("a.json.sync-conflict-20260101-000000-ABC.json"), listing.ignored)
            remote.hideSet(game, "s9")
            assertNull(b.getSet(game, "s9"))
        }

    @Test
    fun theFaultyBackendFailsOnTheChosenCallAndRecordsWhatWasCalled() {
        val faulty = FaultyBackend(newBackend("a")) { n, _ -> n == 2 }
        runBlocking {
            faulty.listHeads(game)
            assertFailsWith<java.io.IOException> { faulty.listHeads(game) }
        }
        assertEquals(listOf("listHeads", "listHeads"), faulty.log)
    }
}

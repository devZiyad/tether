// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Synthetic ids and times only.
class PlaytimeLogTest {
    private fun rec(
        id: String,
        game: String?,
        start: Long,
        minutes: Long,
        runner: String = "runner-x",
    ) = PlayRecord(id, runner, game, start, start + minutes * 60_000)

    private val dec1 = 1_765_000_000_000L // 2025-12-06 UTC
    private val jan = 1_767_700_000_000L // 2026-01-06 UTC

    @Test
    fun monthIsUtcAndValidated() {
        assertEquals("2025-12", PlaytimeLog.month(dec1))
        assertEquals("2026-01", PlaytimeLog.month(jan))
        assertTrue(PlaytimeLog.isMonth("2026-12"))
        assertFalse(PlaytimeLog.isMonth("2026-13"))
        assertFalse(PlaytimeLog.isMonth("../2026"))
    }

    @Test
    fun logsRoundTripAndBadLinesAreSkipped() {
        val records = listOf(rec("b", "g1", dec1 + 10, 5), rec("a", null, dec1, 3))
        val text = PlaytimeLog.encode(records)
        assertEquals(listOf("a", "b"), PlaytimeLog.decode(text).map { it.id }) // ordered by start time
        val damaged = text + "{not json\n" + "\n" + text.lines().first() + "\n"
        assertEquals(listOf("a", "b"), PlaytimeLog.decode(damaged).map { it.id }, "bad and duplicate lines dropped")
    }

    @Test
    fun publishWritesOneFileOwnedByTheDevicePerMonth() =
        runBlocking<Unit> {
            val remote = InMemoryRemote()
            val a = InMemoryBackend(remote, "a")
            val b = InMemoryBackend(remote, "b")
            PlaytimeLog.publish(a, listOf(rec("1", "g1", dec1, 30), rec("2", "g1", jan, 10)))
            PlaytimeLog.publish(b, listOf(rec("1", "g1", dec1, 20), rec("2", "g2", dec1 + 99, 5)))
            // A second publish by a replaces its own files only.
            PlaytimeLog.publish(
                a,
                listOf(rec("1", "g1", dec1, 30), rec("2", "g1", jan, 10), rec("3", null, jan + 1, 7)),
            )

            val all = PlaytimeLog.load(b)
            assertEquals(listOf("a", "b"), all.keys.sorted())
            assertEquals(3, all.getValue("a").size)
            assertEquals(2, all.getValue("b").size)
        }

    @Test
    fun summaryAddsUpPerGamePerDeviceAndKeepsUnattributedApart() {
        val summary =
            PlaytimeLog.summarize(
                mapOf(
                    "a" to listOf(rec("1", "g1", dec1, 30), rec("2", null, dec1 + 5, 7, runner = "r1")),
                    "b" to listOf(rec("1", "g1", dec1, 20), rec("2", "g2", dec1, 5)),
                ),
            )
        assertEquals(mapOf("g1" to 50 * 60_000L, "g2" to 5 * 60_000L), summary.byGame)
        assertEquals(30 * 60_000L, summary.byDeviceGame.getValue("a").getValue("g1"))
        assertEquals(mapOf("r1" to 7 * 60_000L), summary.unattributedByRunner)
    }
}

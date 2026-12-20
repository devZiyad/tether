// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneOffset

/**
 * One finished play session. [gameId] is null when the session could not be credited to exactly one game
 * (ADR 0006); the time then belongs to the runner only.
 */
@Serializable
public data class PlayRecord(
    /** Unique on the device that wrote it. */
    val id: String,
    val runner: String,
    val gameId: String?,
    val startedAt: Long,
    val endedAt: Long,
) {
    public val millis: Long get() = (endedAt - startedAt).coerceAtLeast(0)
}

/** Playtime added up over devices. All values are milliseconds. */
public data class Playtime(
    /** Per game, all devices together. */
    val byGame: Map<String, Long>,
    /** Per device, then per game. */
    val byDeviceGame: Map<String, Map<String, Long>>,
    /** Sessions credited to no game, per runner, all devices together. */
    val unattributedByRunner: Map<String, Long>,
)

/** The JSON-lines format of a session log, and what is derived from the logs of all devices. */
public object PlaytimeLog {
    private val json = Json { ignoreUnknownKeys = true }
    private val monthPattern = Regex("""\d{4}-(0[1-9]|1[0-2])""")

    public fun isMonth(value: String): Boolean = monthPattern.matches(value)

    /** `yyyy-MM` of [epochMillis] in UTC, so every device files a session under the same month. */
    public fun month(epochMillis: Long): String {
        val date = Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC)
        return "%04d-%02d".format(date.year, date.monthValue)
    }

    public fun encode(records: List<PlayRecord>): String =
        records.sortedWith(compareBy({ it.startedAt }, { it.id })).joinToString("") {
            json.encodeToString(PlayRecord.serializer(), it) + "\n"
        }

    /** Lines that do not parse (half-synced file, foreign content) are skipped. Duplicate ids are dropped. */
    public fun decode(text: String): List<PlayRecord> =
        text
            .lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                try {
                    json.decodeFromString(PlayRecord.serializer(), line)
                } catch (
                    @Suppress("SwallowedException") e: IllegalArgumentException, // includes SerializationException
                ) {
                    null
                }
            }.distinctBy { it.id }
            .toList()

    /** Publishes this device's finished sessions, one rewrite per month that has any. */
    public suspend fun publish(
        backend: SessionLogStore,
        records: List<PlayRecord>,
    ) {
        records.groupBy { month(it.startedAt) }.toSortedMap().forEach { (month, list) ->
            backend.putOwnSessionLog(month, encode(list))
        }
    }

    /** Reads every visible log: device id to all its records. */
    public suspend fun load(backend: SessionLogStore): Map<String, List<PlayRecord>> =
        backend
            .listSessionLogs()
            .mapNotNull { ref -> backend.getSessionLog(ref.month, ref.deviceId)?.let { ref.deviceId to decode(it) } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, lists) -> lists.flatten().distinctBy { it.id } }

    public fun summarize(byDevice: Map<String, List<PlayRecord>>): Playtime {
        val perDeviceGame = HashMap<String, MutableMap<String, Long>>()
        val unattributed = HashMap<String, Long>()
        for ((device, records) in byDevice) {
            for (r in records) {
                val game = r.gameId
                if (game == null) {
                    unattributed.merge(r.runner, r.millis, Long::plus)
                } else {
                    perDeviceGame.getOrPut(device) { HashMap() }.merge(game, r.millis, Long::plus)
                }
            }
        }
        val byGame = HashMap<String, Long>()
        perDeviceGame.values.forEach { games -> games.forEach { (g, ms) -> byGame.merge(g, ms, Long::plus) } }
        return Playtime(byGame, perDeviceGame, unattributed)
    }
}

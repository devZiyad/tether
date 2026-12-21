// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Why Tether stopped using Steam for a while, and for how long. The times are Tether's choice: Steam names none. */
public enum class SteamPauseReason(
    public val durationMillis: Long,
    internal val text: String,
) {
    THROTTLED(HALF_AN_HOUR_MS, "Steam asked Tether to slow down"),
    SESSION_TAKEN(FIVE_MINUTES_MS, "the Steam account was logged on somewhere else"),
}

private const val HALF_AN_HOUR_MS = 30 * 60_000L
private const val FIVE_MINUTES_MS = 5 * 60_000L

/** Tether does not log on to Steam before [untilMillis] (wall clock). */
public data class SteamPause(
    val reason: SteamPauseReason,
    val untilMillis: Long,
) {
    /** Why and until when, in words for the user. */
    public fun describe(zone: ZoneId = ZoneId.systemDefault()): String {
        val until = Instant.ofEpochMilli(untilMillis).atZone(zone)
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(until)
        return "Steam is paused until $time because ${reason.text}."
    }
}

/** Keeps the pause where it survives the app being killed, so restarting Tether does not end it. */
public interface SteamPauseStore {
    /** The last pause saved, also after it has ended. */
    public val pause: Flow<SteamPause?>

    public suspend fun savePause(pause: SteamPause)
}

/** The pause while it lasts, and null from the moment it ends (for a screen that stays open). */
public fun Flow<SteamPause?>.whileItLasts(now: () -> Long = System::currentTimeMillis): Flow<SteamPause?> =
    transformLatest { pause ->
        val left = (pause?.untilMillis ?: 0L) - now()
        if (left > 0) {
            emit(pause)
            delay(left)
        }
        emit(null)
    }

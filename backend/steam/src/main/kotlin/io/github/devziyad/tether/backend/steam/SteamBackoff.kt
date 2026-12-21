// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/**
 * Stops using Steam for a while after Steam throttles Tether or says the session was taken by another client
 * (ADR 0007, section 6: back off at once, never loop). One instance is shared by everything that logs on with the
 * saved sign-in, so a refusal in one place pauses all of it. Kept in memory only: restarting the app ends the pause.
 *
 * Signing in on the Steam screen is not paused: the user does that by hand.
 */
internal class SteamBackoff(
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var pausedUntil = 0L

    /** Runs [logOn], or throws [SteamThrottledException] without running it while the pause lasts. */
    suspend fun <T> guard(logOn: suspend () -> T): T {
        val left = left()
        if (left > 0) {
            val minutes = (left + MINUTE_MS - 1) / MINUTE_MS
            throw SteamThrottledException("Tether paused Steam because Steam refused it; it resumes in $minutes min")
        }
        return try {
            logOn()
        } catch (e: SteamUnavailableException) {
            when (e) {
                is SteamThrottledException -> pause(THROTTLED_MS)
                is SteamSessionTakenException -> pause(SESSION_TAKEN_MS)
            }
            throw e
        }
    }

    @Synchronized
    private fun left(): Long = pausedUntil - now()

    @Synchronized
    private fun pause(millis: Long) {
        pausedUntil = maxOf(pausedUntil, now() + millis)
    }

    companion object {
        const val THROTTLED_MS: Long = 30 * 60_000L
        const val SESSION_TAKEN_MS: Long = 5 * 60_000L
        private const val MINUTE_MS = 60_000L
    }
}

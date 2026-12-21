// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Stops using Steam for a while after Steam throttles Tether or says the session was taken by another client
 * (ADR 0007, section 6: back off at once, never loop). One instance is shared by everything that logs on with the
 * saved sign-in, so a refusal in one place pauses all of it. The pause is kept in [pauses], so killing or restarting
 * the app does not end it, and every refusal says why and until when.
 *
 * Signing in on the Steam screen is not paused: the user does that by hand.
 */
internal class SteamBackoff(
    private val pauses: SteamPauseStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** The pause set by this process. It counts even if it could not be written. */
    private var latest: SteamPause? = null

    /** Runs [logOn], or throws [SteamThrottledException] without running it while the pause lasts. */
    suspend fun <T> guard(logOn: suspend () -> T): T {
        lock.withLock { current() }?.let { throw SteamThrottledException(it.describe()) }
        return try {
            logOn()
        } catch (e: SteamUnavailableException) {
            throw paused(e)
        }
    }

    /** Starts the pause that [refusal] asks for, if any, and returns the exception to throw for it. */
    private suspend fun paused(refusal: SteamUnavailableException): SteamUnavailableException =
        when (refusal) {
            is SteamThrottledException ->
                SteamThrottledException(pause(SteamPauseReason.THROTTLED).describe(), refusal)
            is SteamSessionTakenException ->
                SteamSessionTakenException(pause(SteamPauseReason.SESSION_TAKEN).describe(), refusal)
            else -> refusal
        }

    // Not cancellable: a caller that gives up at this moment must not lose the pause.
    private suspend fun pause(reason: SteamPauseReason): SteamPause =
        withContext(NonCancellable) {
            lock.withLock {
                val next = SteamPause(reason, now() + reason.durationMillis)
                current()?.takeIf { it.untilMillis >= next.untilMillis } ?: next.also { keep(it) }
            }
        }

    /** The pause that holds now, or null. Call with [lock] held. */
    private suspend fun current(): SteamPause? {
        val pause = latest ?: pauses.pause.first() ?: return null
        val left = pause.untilMillis - now()
        return when {
            left <= 0 -> null
            // The device's clock was set back: start the pause again instead of waiting for the old date.
            left > pause.reason.durationMillis ->
                pause.copy(untilMillis = now() + pause.reason.durationMillis).also { keep(it) }
            else -> pause
        }
    }

    @Suppress("SwallowedException") // it still holds until the app stops, see [latest]
    private suspend fun keep(pause: SteamPause) {
        latest = pause
        try {
            pauses.savePause(pause)
        } catch (e: IOException) {
            SteamDiagnostics.note("the pause could not be saved")
        }
    }
}

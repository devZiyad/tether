// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

/** What [SessionSyncListener] asks the app to do that is not sync logic (kept apart so the listener is testable). */
interface SessionEffects {
    /** A retryable failure happened: try again when the network is back. */
    fun retryWhenOnline()

    /** A runner just opened and the server holds a newer save for these games; nothing was changed. */
    fun newerSaveOnServer(
        runnerId: String,
        gameNames: List<String>,
    )

    companion object {
        /** Does nothing; for tests. */
        val None: SessionEffects =
            object : SessionEffects {
                override fun retryWhenOnline() = Unit

                override fun newerSaveOnServer(
                    runnerId: String,
                    gameNames: List<String>,
                ) = Unit
            }
    }
}

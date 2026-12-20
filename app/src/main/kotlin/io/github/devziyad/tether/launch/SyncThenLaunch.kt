// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * The public "sync then launch" contract for frontends (documented in `docs/integration/frontends.md`).
 *
 * Send an intent with [ACTION] to Tether, with either:
 * - [EXTRA_GAME_ID]: a registry game id; Tether syncs that game and starts the runner it is saved by, or
 * - [EXTRA_LAUNCH_INTENT]: the intent the frontend would have used to start the game (an `Intent` extra). Its target
 *   package must be a runner in the registry; Tether syncs that runner's games and then sends the intent.
 *
 * Tether only ever starts packages that the registry lists for a runner.
 */
object SyncThenLaunch {
    const val ACTION = "io.github.devziyad.tether.action.SYNC_THEN_LAUNCH"
    const val EXTRA_GAME_ID = "io.github.devziyad.tether.extra.GAME_ID"
    const val EXTRA_LAUNCH_INTENT = "io.github.devziyad.tether.extra.LAUNCH_INTENT"

    /** The intent the app's own Play button sends (the same contract, addressed to this app). */
    fun forGame(
        context: Context,
        gameId: String,
    ): Intent =
        Intent(ACTION)
            .setComponent(ComponentName(context, LaunchActivity::class.java))
            .putExtra(EXTRA_GAME_ID, gameId)
}

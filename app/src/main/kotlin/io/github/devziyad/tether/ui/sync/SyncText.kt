// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.WaitReason

/** Words for sync results. Each says which remote it happened with, because there can be two (server and Steam). */
internal object SyncText {
    fun outcome(
        outcome: SyncOutcome,
        remote: String,
    ): String =
        when (outcome) {
            SyncOutcome.UpToDate -> "Already in sync with $remote."
            is SyncOutcome.Pushed -> "Saved to $remote."
            is SyncOutcome.Pulled -> "Got the newer save from $remote."
            is SyncOutcome.NeedsResolution -> "The saves differ from $remote: choose which to keep."
            is SyncOutcome.ReplaceBlocked ->
                "There is a newer save on $remote. Nothing was replaced; close the game and sync again to get it."
            is SyncOutcome.Waiting -> waiting(outcome.reason, remote)
            is SyncOutcome.Merged -> "Conflict with $remote resolved."
        }

    private fun waiting(
        reason: WaitReason,
        remote: String,
    ): String =
        when (reason) {
            WaitReason.LOCAL_CHANGED ->
                "The save on this device changed during the sync, so nothing was replaced. Close the game and " +
                    "try again."
            WaitReason.CLOUD_FULL -> "$remote is full; nothing was uploaded."
            else -> "Another device is still uploading to $remote; try again soon."
        }

    fun conflictBanner(remote: String): String = "The saves on this device and $remote differ. Nothing was overwritten."

    /**
     * "Steam Cloud: last checked 5 minutes ago: <result>", or null if that remote was never checked for this game.
     * "Checked", not "synced": the result can be that a newer save is waiting.
     */
    fun statusLine(
        remote: String,
        whenText: String?,
        result: String?,
    ): String? =
        whenText?.let {
            val name = remote.replaceFirstChar { c -> c.uppercase() }
            if (result.isNullOrBlank()) "$name: last checked $it" else "$name: last checked $it: $result"
        }
}

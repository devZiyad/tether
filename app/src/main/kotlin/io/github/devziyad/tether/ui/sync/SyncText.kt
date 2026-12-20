// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import io.github.devziyad.tether.core.sync.SyncOutcome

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
            is SyncOutcome.Waiting -> "Another device is still uploading to $remote; try again soon."
            is SyncOutcome.Merged -> "Conflict with $remote resolved."
        }

    fun conflictBanner(remote: String): String = "The saves on this device and $remote differ. Nothing was overwritten."

    /** "Steam Cloud: last synced 5 minutes ago: <result>", or null if that remote has never synced this game. */
    fun statusLine(
        remote: String,
        whenText: String?,
        result: String?,
    ): String? =
        whenText?.let {
            val name = remote.replaceFirstChar { c -> c.uppercase() }
            if (result.isNullOrBlank()) "$name: last synced $it" else "$name: last synced $it: $result"
        }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/**
 * **TEMPORARY (Stage 2 of the real-Steam trial, ADR 0007 V3/V4). Remove it with the Stage 2 helper once Stages 2 and 3
 * have passed**, when uploading becomes the ordinary, tested path.
 *
 * Until then the adapter's upload is refused unless this gate was armed for exactly one file of exactly one app. The
 * gate is armed by the maintainer's explicit action, is consumed by the first upload it allows (success or failure),
 * and never allows a removal.
 */
public object SteamUploadGate {
    private class Permit(
        val appId: Long,
        val name: String,
    )

    private var permit: Permit? = null

    /** Allows one upload of [root]+[path] to [appId], once. */
    @Synchronized
    public fun armOnce(
        appId: Long,
        root: String,
        path: String,
    ) {
        permit = Permit(appId, root + path)
    }

    /** True if [batch] is the single upload that was armed. Consumes the permit either way. */
    @Synchronized
    internal fun allows(
        appId: Long,
        batch: CloudBatch,
    ): Boolean {
        val armed = permit
        permit = null
        val only = batch.uploads.singleOrNull()
        return armed != null &&
            batch.removals.isEmpty() &&
            only != null &&
            armed.appId == appId &&
            armed.name == only.root + only.path
    }
}

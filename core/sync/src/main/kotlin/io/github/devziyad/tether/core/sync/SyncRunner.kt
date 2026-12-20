// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

/**
 * What the [SyncCoordinator] needs from an engine. [SyncEngine] syncs against a [Backend] with per-device heads
 * (ADR 0005); the Steam engine syncs against a single-state remote (ADR 0007). Both express their remote state as a
 * [Head] and their last agreement as a [Base], so the coordinator, the conflict prompt and the sync log are shared.
 *
 * Network and I/O failures are thrown as [java.io.IOException]. An implementation never writes on [preview].
 */
public interface SyncRunner {
    /** Looks at the remote and local state and does what SPEC section 2 says. */
    public suspend fun sync(target: SyncTarget): SyncResult

    /** What [sync] would do, without doing it. Safe to call while a game is running. */
    public suspend fun preview(target: SyncTarget): Decision

    /** Resolves the current conflict. If it is no longer a conflict the usual sync runs. */
    public suspend fun resolve(
        target: SyncTarget,
        resolution: Resolution,
    ): SyncResult
}

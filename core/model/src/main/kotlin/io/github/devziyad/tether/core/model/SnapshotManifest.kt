// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Why a snapshot was taken. */
public enum class SnapshotReason {
    /** The user pressed "Snapshot now". */
    MANUAL,

    /** Automatic snapshot of the current state taken just before a restore (or a sync pull) overwrote it. */
    PRE_RESTORE,

    /** Taken automatically when a play session ended, so it can be pushed (Phase 2). */
    SESSION_END,

    /** Created by resolving a sync conflict; its parents are every diverged frontier head (ADR 0005). */
    MERGE,

    /** The losing side of a conflict, kept so nothing is lost (for example "keep both"). */
    CONFLICT_COPY,
}

/** One file recorded in a snapshot. [sha256] is lower-case hex and names the blob in the object store. */
@Serializable
public data class ManifestFile(
    val path: String,
    val sha256: String,
    val size: Long,
    val mtime: Long,
)

/**
 * Immutable description of one snapshot (SPEC section 3: `sets/<snapshotId>.json`).
 *
 * @property setHash canonical hash of the whole save set (sorted paths + file SHA-256), see `core:storage`.
 * @property device identifier of the device that created the snapshot.
 * @property sessionId play session this snapshot belongs to; always null until Phase 2.
 * @property parents the synced snapshot(s) this one was made from (ADR 0005). Empty for local-only snapshots and
 * first pushes. The sync graph is built only from this list: no decision uses [createdAt].
 */
@Serializable
public data class SnapshotManifest(
    val snapshotId: String,
    val gameId: String,
    val format: String,
    val device: String,
    val createdAt: Long,
    val runner: String? = null,
    val sessionId: String? = null,
    val reason: SnapshotReason,
    val setHash: String,
    val files: List<ManifestFile>,
    val parents: List<String> = emptyList(),
) {
    public val totalBytes: Long get() = files.sumOf { it.size }

    public fun toJson(): String = JSON.encodeToString(this)

    public companion object {
        private val JSON =
            Json {
                prettyPrint = true
                encodeDefaults = true
            }

        public fun fromJson(text: String): SnapshotManifest = JSON.decodeFromString(text)
    }
}

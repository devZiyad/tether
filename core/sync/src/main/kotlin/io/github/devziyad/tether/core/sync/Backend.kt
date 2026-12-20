// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotManifest
import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.InputStream

/**
 * The server refused the credentials. Any [Backend] reports a refused login with this type (or a subclass) so the UI
 * can say "check your user name and password". The message never contains the address or the credentials.
 */
public open class BackendAuthException(
    message: String,
) : IOException(message)

/**
 * The server says a file is locked or busy (WebDAV: HTTP 423), even after the backend waited and retried a few
 * times. It is temporary: the next sync, after a back-off, normally works. Nothing was changed on the server.
 * The message never contains the address or the credentials.
 */
public class BackendBusyException(
    message: String,
) : IOException(message)

/** One synced save set: a game in one save format (SPEC section 2). */
@Serializable
public data class GameKey(
    val gameId: String,
    val format: String,
)

/**
 * The head a device publishes for one [GameKey] (`heads/<deviceId>.json`). A head is just a pointer into the
 * snapshot graph. [updatedAt] is for display only: no sync decision may read it (ADR 0005).
 */
@Serializable
public data class Head(
    val snapshotId: String,
    val setHash: String,
    val device: String,
    val updatedAt: Long,
    val schema: Int = 1,
)

/**
 * What a backend found when listing the heads of a game.
 *
 * @property heads the heads that could be read, at most one per device.
 * @property ignored names of files that looked like heads but were not usable (a file that did not parse, a
 * Syncthing `.sync-conflict-*` copy, ...). They are reported in the sync log and never treated as heads.
 */
public data class HeadListing(
    val heads: List<Head>,
    val ignored: List<String> = emptyList(),
)

/** `devices/<deviceId>.json`. [lastSeen] is for display only. */
@Serializable
public data class DeviceRecord(
    val deviceId: String,
    val name: String,
    val lastSeen: Long,
)

/**
 * Where synced snapshots live (SPEC section 3, ADR 0005).
 *
 * The contract is deliberately small and needs **no atomic primitive**: no compare-and-set and no locks. Every
 * mutable remote file has exactly one writer (the device that owns it), and everything else is immutable and
 * written once. Any store that can put, get and list files can implement it, a plain folder included.
 *
 * An instance is bound to the id of **this** device and can only write this device's head and device record.
 * Implementations must make "not there yet" observable as `null` / absence rather than an error, because with
 * eventually consistent stores (Syncthing, Nextcloud sync) files can arrive in any order.
 *
 * Network or I/O failures are reported as [java.io.IOException]. A failure never changes any head.
 */
public interface Backend :
    DeviceDirectory,
    SessionLogStore {
    /** The id of this device; the only device whose head and record this instance may write. */
    public val deviceId: String

    /** Every game that has at least one head file. */
    public suspend fun listGames(): List<GameKey>

    /** Heads of all devices for [game], including retired devices' (callers filter with [listRetired]). */
    public suspend fun listHeads(game: GameKey): HeadListing

    /** Publishes this device's head for [game], replacing its previous head. Must be the last step of a push. */
    public suspend fun putOwnHead(
        game: GameKey,
        head: Head,
    )

    /**
     * True only if the object exists **and has [size] bytes**. A file with the right name but the wrong size is a
     * partial upload; it counts as absent so the next push replaces it.
     */
    public suspend fun hasObject(
        sha256: String,
        size: Long,
    ): Boolean

    /** Stores a blob under its SHA-256. Idempotent: writing an existing object again is harmless. */
    public suspend fun putObject(
        sha256: String,
        size: Long,
        open: () -> InputStream,
    )

    /**
     * Opens the blob. Throws [java.io.FileNotFoundException] if it is missing (not yet visible), which callers treat
     * as "pending", and another [java.io.IOException] for real I/O or network failures.
     */
    public suspend fun getObject(sha256: String): InputStream

    /** Stores an immutable set manifest. Idempotent. */
    public suspend fun putSet(
        game: GameKey,
        manifest: SnapshotManifest,
    )

    /** Returns the manifest, or null if it is missing or not readable yet (pending, never an error). */
    public suspend fun getSet(
        game: GameKey,
        snapshotId: String,
    ): SnapshotManifest?
}

/** One play-session log: the sessions that [deviceId] started in [month] (`yyyy-MM`, UTC). */
public data class SessionLogRef(
    val month: String,
    val deviceId: String,
)

/**
 * `sessions/<yyyy-mm>/<deviceId>.jsonl`. Like a head, each file has exactly one writer: a device rewrites **only its
 * own** file for a month, with all its sessions of that month, so there is nothing to merge or conflict on.
 */
public interface SessionLogStore {
    /** Every log that is visible, of every device. */
    public suspend fun listSessionLogs(): List<SessionLogRef>

    /** Replaces this device's log for [month] with [content] (JSON lines, see [PlaytimeLog]). */
    public suspend fun putOwnSessionLog(
        month: String,
        content: String,
    )

    /** The log text, or null if it is missing or not readable yet. */
    public suspend fun getSessionLog(
        month: String,
        deviceId: String,
    ): String?
}

/** The device records and retirement markers of a backend (`devices/`, `retired/`). Part of every [Backend]. */
public interface DeviceDirectory {
    public suspend fun listDevices(): List<DeviceRecord>

    /** Writes this device's own record. A device may only write its own. */
    public suspend fun putOwnDevice(record: DeviceRecord)

    /** Ids of retired devices. */
    public suspend fun listRetired(): Set<String>

    /** Marks [deviceId] as retired (any device may do it; the marker's content is the same for everyone). */
    public suspend fun retire(deviceId: String)
}

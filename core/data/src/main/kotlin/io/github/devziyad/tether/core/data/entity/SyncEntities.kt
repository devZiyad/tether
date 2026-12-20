// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * What this device last agreed on with the remote for one synced save set: the **base** that the sync decision
 * compares against (ADR 0005). Only the engine moves it, after a push, a pull or a resolution succeeded.
 */
@Entity(
    tableName = "sync_state",
    primaryKeys = ["gameId", "format"],
    foreignKeys = [
        ForeignKey(GameEntity::class, ["gameId"], ["gameId"], onDelete = ForeignKey.CASCADE),
    ],
)
public data class SyncStateEntity(
    val gameId: String,
    val format: String,
    val baseSnapshotId: String?,
    val baseSetHash: String?,
    val lastSyncAt: Long?,
    /** A short, user-readable result of the last attempt; never contains URLs or credentials. */
    val lastResult: String?,
)

/** What a sync log line is about. */
public enum class SyncLogKind {
    PUSHED,
    PULLED,
    UP_TO_DATE,
    CONFLICT,
    RESOLVED,
    WAITING,
    SKIPPED,
    NEWER_AVAILABLE,
    ERROR,
}

/**
 * One line of the sync log shown in the app. It outlives games on purpose (no foreign key), so "what happened to
 * the save I deleted" stays answerable. [detail] never contains URLs, user names or passwords.
 */
@Entity(tableName = "sync_log", indices = [Index(value = ["at"])])
public data class SyncLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val gameId: String?,
    val kind: SyncLogKind,
    val detail: String,
)

/**
 * One play session of a runner on this device, from UsageStats foreground detection (ADR 0006). [gameId] is set
 * only if exactly one game's save changed during the session; otherwise it stays null ("unattributed").
 */
@Entity(tableName = "play_session", indices = [Index(value = ["startedAt"]), Index(value = ["gameId"])])
public data class PlaySessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runner: String,
    val packageName: String,
    val gameId: String?,
    val startedAt: Long,
    /** Null while the session is running (or if the app was killed before it could be closed). */
    val endedAt: Long?,
)

/**
 * A device that has registered on the remote, cached for the Settings screen. [retired] mirrors the remote
 * `retired/` marker; [isThisDevice] marks the row for this device.
 */
@Entity(tableName = "device")
public data class DeviceEntity(
    @PrimaryKey val deviceId: String,
    val name: String,
    val lastSeen: Long,
    val retired: Boolean,
    val isThisDevice: Boolean,
)

/**
 * The Steam account Tether is signed in to (ADR 0007). At most one row. It holds no secret: the refresh token and
 * the Steam Guard data live in the Keystore-backed vault, never in this database.
 */
@Entity(tableName = "steam_account")
public data class SteamAccountEntity(
    @PrimaryKey val steamId: Long,
    val accountName: String,
    val linkedAt: Long,
)

/**
 * Steam settings of one game. Both switches are off by default (ADR 0007): [cloudSync] syncs the game's saves with
 * Steam Cloud, [presence] reports "playing" to Steam during sessions. [appId] is the game's Steam app id, from the
 * registry profile or the user.
 */
@Entity(
    tableName = "steam_game",
    foreignKeys = [
        ForeignKey(GameEntity::class, ["gameId"], ["gameId"], onDelete = ForeignKey.CASCADE),
    ],
)
public data class SteamGameEntity(
    @PrimaryKey val gameId: String,
    val appId: Long?,
    val cloudSync: Boolean,
    val presence: Boolean,
    /**
     * For a manually added game: the Steam Cloud path prefix, verbatim as Steam lists it (for example
     * `%WinAppDataLocalLow%Team Cherry/Hollow Knight/`). Null for a game whose registry profile says it.
     */
    val cloudRoot: String? = null,
    /** For a manually added game: the cloud file patterns, one per line (see [manualFiles]). Null if not linked. */
    val cloudFiles: String? = null,
) {
    /** The manual link's patterns, or empty if there is none. */
    public fun manualFiles(): List<String> =
        cloudFiles
            .orEmpty()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}

/**
 * The base of a Steam Cloud sync (SPEC section 2, single-state remotes): the change number and the hash of the file
 * set that this device last agreed on with Steam. Only the Steam engine moves it. Kept apart from `sync_state` because
 * a Steam base has no snapshot id, and one game can have a base for each remote.
 */
@Entity(
    tableName = "steam_sync_state",
    foreignKeys = [
        ForeignKey(GameEntity::class, ["gameId"], ["gameId"], onDelete = ForeignKey.CASCADE),
    ],
)
public data class SteamSyncStateEntity(
    @PrimaryKey val gameId: String,
    val baseChangeNumber: Long?,
    val baseSetHash: String?,
    val lastSyncAt: Long?,
    /** A short, user-readable result of the last attempt; never contains credentials. */
    val lastResult: String?,
)

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.model.SnapshotReason

/** Where a game came from. */
public enum class GameOrigin {
    /** Matched to a registry profile; `gameId` is the registry slug. */
    REGISTRY,

    /** Found on disk or added by hand; `gameId` is `local:<hash>` or `local:<uuid>`. */
    LOCAL,
}

/** How a save location was established. */
public enum class LocationOrigin { REGISTRY_MATCH, AUTO_DETECTED, MANUAL }

/** A folder the user granted through the Storage Access Framework. */
@Entity(tableName = "granted_folder", indices = [Index(value = ["treeUri"], unique = true)])
public data class GrantedFolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val treeUri: String,
    val displayName: String,
    /** What the folder is for: a runner's saves, ROMs, or other (see [FolderBinding]). */
    val binding: FolderBinding,
    val addedAt: Long,
    val lastScanAt: Long? = null,
)

@Entity(tableName = "game")
public data class GameEntity(
    @PrimaryKey val gameId: String,
    val name: String,
    val origin: GameOrigin,
    val createdAt: Long,
    /**
     * Kept out of the library list. Set by "Hide from library" (a registry game, which a rescan would bring back
     * otherwise) and by removing a manual game whose snapshots are kept. A rescan never clears it.
     */
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
    /** Neither the server nor Steam syncs this game while this is set; its files and snapshots are untouched. */
    @ColumnInfo(defaultValue = "0") val syncPaused: Boolean = false,
)

@Entity(
    tableName = "game_identity",
    foreignKeys = [
        ForeignKey(GameEntity::class, ["gameId"], ["gameId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(value = ["gameId", "type", "value"], unique = true),
        Index(value = ["type", "value"]),
    ],
)
public data class GameIdentityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val gameId: String,
    val type: IdentityType,
    val value: String,
)

/**
 * Where one runner keeps one game's saves on this device. [locationKey] identifies the location across
 * rescans (the scanner's stable key, or `manual:<uuid>`); it is unique per folder.
 * The statistics columns are a cache refreshed by scans so the library screen never walks SAF while drawing.
 */
@Entity(
    tableName = "save_location",
    foreignKeys = [
        ForeignKey(GameEntity::class, ["gameId"], ["gameId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(GrantedFolderEntity::class, ["id"], ["folderId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(value = ["folderId", "locationKey"], unique = true),
        Index(value = ["gameId"]),
    ],
)
public data class SaveLocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val gameId: String,
    val folderId: Long,
    val locationKey: String,
    /** Directory relative to the granted folder; empty for the folder itself. */
    val rootPath: String,
    val runner: String,
    val core: String?,
    val format: String,
    /** Globs relative to [rootPath]. */
    val patterns: List<String>,
    val origin: LocationOrigin,
    val totalBytes: Long = 0,
    val fileCount: Int = 0,
    val newestMtime: Long? = null,
    val lastScanAt: Long? = null,
    /** Path of the runner's "may be in use" signal file at the last scan, or null if there was none. */
    val lockPath: String? = null,
    /** True if the runner profile says the lock forbids restoring (otherwise it only warrants a warning). */
    val lockBlocks: Boolean = false,
    /** What the runner profile says the lock means, if it says. */
    val lockMeaning: String? = null,
)

/**
 * Index row for a snapshot. The manifest file under `snapshots/sets/` is the source of truth; this row exists
 * for queries and carries the mutable [pinned] flag. [locationId] becomes null if the location disappears; the
 * snapshot itself is never deleted by that.
 */
@Entity(
    tableName = "snapshot",
    foreignKeys = [
        ForeignKey(GameEntity::class, ["gameId"], ["gameId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(SaveLocationEntity::class, ["id"], ["locationId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index(value = ["gameId", "createdAt"]), Index(value = ["locationId"])],
)
public data class SnapshotEntity(
    @PrimaryKey val snapshotId: String,
    val gameId: String,
    @ColumnInfo(name = "locationId") val locationId: Long?,
    val format: String,
    val createdAt: Long,
    val reason: SnapshotReason,
    val setHash: String,
    val fileCount: Int,
    val totalBytes: Long,
    val pinned: Boolean = false,
)

/** Cached SHA-1 of a ROM file, valid while size and mtime are unchanged. */
@Entity(
    tableName = "rom_hash_cache",
    primaryKeys = ["folderId", "path"],
    foreignKeys = [
        ForeignKey(GrantedFolderEntity::class, ["id"], ["folderId"], onDelete = ForeignKey.CASCADE),
    ],
)
public data class RomHashCacheEntity(
    val folderId: Long,
    val path: String,
    val size: Long,
    val mtime: Long,
    val sha1: String,
)

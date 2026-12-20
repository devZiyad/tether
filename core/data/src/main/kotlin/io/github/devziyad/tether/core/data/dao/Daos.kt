// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameIdentityEntity
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.entity.RomHashCacheEntity
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SnapshotEntity
import kotlinx.coroutines.flow.Flow

/** One row of the library screen. [lastModified] is the newest save file mtime across the game's locations. */
public data class LibraryRow(
    val gameId: String,
    val name: String,
    val totalBytes: Long,
    val lastModified: Long?,
    val locationCount: Int,
    val snapshotCount: Int,
    /** Time played on this device that was credited to this game (other devices' time is on the Game screen). */
    val playtimeMillis: Long = 0,
)

@Dao
public interface FolderDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public suspend fun insert(folder: GrantedFolderEntity): Long

    @Query("SELECT * FROM granted_folder ORDER BY displayName COLLATE NOCASE")
    public fun observeAll(): Flow<List<GrantedFolderEntity>>

    @Query("SELECT * FROM granted_folder ORDER BY id")
    public suspend fun getAll(): List<GrantedFolderEntity>

    @Query("SELECT * FROM granted_folder WHERE id = :id")
    public suspend fun get(id: Long): GrantedFolderEntity?

    @Query("SELECT * FROM granted_folder WHERE treeUri = :treeUri")
    public suspend fun getByUri(treeUri: String): GrantedFolderEntity?

    @Query("UPDATE granted_folder SET lastScanAt = :time WHERE id = :id")
    public suspend fun setLastScan(
        id: Long,
        time: Long,
    )

    @Query("UPDATE granted_folder SET binding = :binding WHERE id = :id")
    public suspend fun setBinding(
        id: Long,
        binding: io.github.devziyad.tether.core.model.FolderBinding,
    )

    @Query("DELETE FROM granted_folder WHERE id = :id")
    public suspend fun delete(id: Long)
}

@Dao
public interface GameDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public suspend fun insertGame(game: GameEntity): Long

    @Update
    public suspend fun updateGame(game: GameEntity)

    @Query("SELECT * FROM game WHERE gameId = :gameId")
    public suspend fun getGame(gameId: String): GameEntity?

    @Query("SELECT * FROM game WHERE gameId = :gameId")
    public fun observeGame(gameId: String): Flow<GameEntity?>

    @Query("DELETE FROM game WHERE gameId = :gameId")
    public suspend fun deleteGame(gameId: String)

    /** Deletes games that have neither a location nor a snapshot (nothing of the user's would be lost). */
    @Query(
        "DELETE FROM game WHERE gameId NOT IN (SELECT gameId FROM save_location) " +
            "AND gameId NOT IN (SELECT gameId FROM snapshot)",
    )
    public suspend fun deleteEmptyGames(): Int

    @Query("DELETE FROM game_identity WHERE gameId = :gameId")
    public suspend fun clearIdentities(gameId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public suspend fun insertIdentities(identities: List<GameIdentityEntity>)

    @Query("SELECT * FROM game_identity WHERE gameId = :gameId ORDER BY type, value")
    public fun observeIdentities(gameId: String): Flow<List<GameIdentityEntity>>

    @Query(
        "SELECT g.gameId AS gameId, g.name AS name, " +
            "COALESCE((SELECT SUM(l.totalBytes) FROM save_location l WHERE l.gameId = g.gameId), 0) AS totalBytes, " +
            "(SELECT MAX(l.newestMtime) FROM save_location l WHERE l.gameId = g.gameId) AS lastModified, " +
            "(SELECT COUNT(*) FROM save_location l WHERE l.gameId = g.gameId) AS locationCount, " +
            "(SELECT COUNT(*) FROM snapshot s WHERE s.gameId = g.gameId) AS snapshotCount, " +
            "COALESCE((SELECT SUM(p.endedAt - p.startedAt) FROM play_session p " +
            "WHERE p.gameId = g.gameId AND p.endedAt IS NOT NULL), 0) AS playtimeMillis " +
            "FROM game g ORDER BY g.name COLLATE NOCASE, g.gameId",
    )
    public fun observeLibrary(): Flow<List<LibraryRow>>
}

@Dao
@Suppress("TooManyFunctions") // one DAO per table; each query is a one-liner
public interface LocationDao {
    @Query("SELECT * FROM save_location WHERE folderId = :folderId")
    public suspend fun locationsInFolder(folderId: Long): List<SaveLocationEntity>

    @Query("SELECT * FROM save_location WHERE id = :id")
    public suspend fun getLocation(id: Long): SaveLocationEntity?

    @Query("SELECT * FROM save_location WHERE gameId = :gameId ORDER BY runner, rootPath")
    public suspend fun locationsFor(gameId: String): List<SaveLocationEntity>

    /** Locations of games that come from the registry: the only ones that are synced (SPEC section 2). */
    @Query(
        "SELECT l.* FROM save_location l JOIN game g ON g.gameId = l.gameId " +
            "WHERE g.origin = 'REGISTRY' ORDER BY l.gameId, l.format, l.id",
    )
    public suspend fun registryLocations(): List<SaveLocationEntity>

    /** Locations of the given games, whatever their origin: for a manual game the user linked to Steam by hand. */
    @Query("SELECT * FROM save_location WHERE gameId IN (:gameIds) ORDER BY gameId, format, id")
    public suspend fun locationsOf(gameIds: List<String>): List<SaveLocationEntity>

    @Query("SELECT * FROM save_location WHERE gameId = :gameId ORDER BY runner, rootPath")
    public fun observeLocations(gameId: String): Flow<List<SaveLocationEntity>>

    @Insert
    public suspend fun insertLocation(location: SaveLocationEntity): Long

    @Update
    public suspend fun updateLocation(location: SaveLocationEntity)

    @Query("DELETE FROM save_location WHERE id = :id")
    public suspend fun deleteLocation(id: Long)

    @Query(
        "UPDATE save_location SET totalBytes = :bytes, fileCount = :count, newestMtime = :newest, " +
            "lastScanAt = :scanAt WHERE id = :id",
    )
    public suspend fun updateStats(
        id: Long,
        bytes: Long,
        count: Int,
        newest: Long?,
        scanAt: Long,
    )

    /** Moves a location (and its snapshots) to another game, e.g. when a registry profile now matches it. */
    @Query("UPDATE save_location SET gameId = :newGameId WHERE id = :locationId")
    public suspend fun reassignLocation(
        locationId: Long,
        newGameId: String,
    )

    @Query("UPDATE snapshot SET gameId = :newGameId WHERE locationId = :locationId")
    public suspend fun reassignSnapshots(
        locationId: Long,
        newGameId: String,
    )
}

@Dao
public interface SnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun insert(snapshot: SnapshotEntity)

    @Query("SELECT * FROM snapshot WHERE gameId = :gameId ORDER BY createdAt DESC, snapshotId DESC")
    public fun observeForGame(gameId: String): Flow<List<SnapshotEntity>>

    @Query("SELECT * FROM snapshot WHERE snapshotId = :id")
    public suspend fun get(id: String): SnapshotEntity?

    @Query("UPDATE snapshot SET pinned = :pinned WHERE snapshotId = :id")
    public suspend fun setPinned(
        id: String,
        pinned: Boolean,
    )

    @Query("SELECT snapshotId FROM snapshot WHERE gameId = :gameId AND pinned = 1")
    public suspend fun pinnedIds(gameId: String): List<String>

    @Query("SELECT snapshotId FROM snapshot WHERE gameId = :gameId")
    public suspend fun idsForGame(gameId: String): List<String>

    @Query("DELETE FROM snapshot WHERE snapshotId IN (:ids)")
    public suspend fun delete(ids: List<String>)
}

@Dao
public interface RomHashDao {
    @Query("SELECT * FROM rom_hash_cache WHERE folderId = :folderId AND path = :path")
    public suspend fun get(
        folderId: Long,
        path: String,
    ): RomHashCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun put(entry: RomHashCacheEntity)
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.github.devziyad.tether.core.data.entity.DeviceEntity
import io.github.devziyad.tether.core.data.entity.PlaySessionEntity
import io.github.devziyad.tether.core.data.entity.SteamAccountEntity
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.data.entity.SteamSyncStateEntity
import io.github.devziyad.tether.core.data.entity.SyncLogEntity
import io.github.devziyad.tether.core.data.entity.SyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
public interface SyncStateDao {
    @Query("SELECT * FROM sync_state WHERE gameId = :gameId AND format = :format")
    public suspend fun get(
        gameId: String,
        format: String,
    ): SyncStateEntity?

    @Query("SELECT * FROM sync_state")
    public fun observeAll(): Flow<List<SyncStateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun upsert(state: SyncStateEntity)

    /** Forgets what this device agreed on with the server for the game (its files or location changed). */
    @Query("DELETE FROM sync_state WHERE gameId = :gameId")
    public suspend fun clear(gameId: String)
}

@Dao
public interface SyncLogDao {
    @Insert
    public suspend fun insert(line: SyncLogEntity): Long

    @Query("SELECT * FROM sync_log ORDER BY at DESC, id DESC LIMIT :limit")
    public fun observeRecent(limit: Int): Flow<List<SyncLogEntity>>

    /** Keeps the newest [keep] lines so the log cannot grow without bound. */
    @Query("DELETE FROM sync_log WHERE id NOT IN (SELECT id FROM sync_log ORDER BY at DESC, id DESC LIMIT :keep)")
    public suspend fun prune(keep: Int)
}

@Dao
public interface PlaySessionDao {
    @Insert
    public suspend fun insert(session: PlaySessionEntity): Long

    @Query("UPDATE play_session SET endedAt = :endedAt, gameId = :gameId WHERE id = :id")
    public suspend fun finish(
        id: Long,
        endedAt: Long,
        gameId: String?,
    )

    /** Credits a finished session to one game (only when exactly one game's save changed; see ADR 0006). */
    @Query("UPDATE play_session SET gameId = :gameId WHERE id = :id")
    public suspend fun attribute(
        id: Long,
        gameId: String,
    )

    /** Sessions that were still open when the app was killed; the tracker closes them on its next start. */
    @Query("SELECT * FROM play_session WHERE endedAt IS NULL")
    public suspend fun open(): List<PlaySessionEntity>

    @Query("SELECT * FROM play_session WHERE endedAt IS NOT NULL ORDER BY startedAt")
    public suspend fun finished(): List<PlaySessionEntity>

    @Query("SELECT * FROM play_session WHERE startedAt >= :since ORDER BY startedAt")
    public suspend fun since(since: Long): List<PlaySessionEntity>

    @Query("SELECT * FROM play_session ORDER BY startedAt DESC LIMIT :limit")
    public fun observeRecent(limit: Int): Flow<List<PlaySessionEntity>>
}

@Dao
public interface DeviceDao {
    @Query("SELECT * FROM device ORDER BY isThisDevice DESC, name COLLATE NOCASE")
    public fun observeAll(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM device")
    public suspend fun getAll(): List<DeviceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun upsertAll(devices: List<DeviceEntity>)

    @Query("DELETE FROM device WHERE deviceId NOT IN (:keep)")
    public suspend fun deleteAllExcept(keep: List<String>)
}

// One DAO for the one Steam account, its games and their sync base: splitting it would only scatter one concern.
@Suppress("TooManyFunctions")
@Dao
public interface SteamDao {
    @Query("SELECT * FROM steam_account LIMIT 1")
    public suspend fun account(): SteamAccountEntity?

    @Query("SELECT * FROM steam_account LIMIT 1")
    public fun observeAccount(): Flow<SteamAccountEntity?>

    /** Replaces the account: there is never more than one. */
    @Query("DELETE FROM steam_account")
    public suspend fun clearAccount()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun putAccount(account: SteamAccountEntity)

    @Query("SELECT * FROM steam_game WHERE gameId = :gameId")
    public suspend fun game(gameId: String): SteamGameEntity?

    @Query("SELECT * FROM steam_game")
    public fun observeGames(): Flow<List<SteamGameEntity>>

    /** The games the user chose to sync with Steam Cloud (off by default, SPEC section 2). */
    @Query("SELECT * FROM steam_game WHERE cloudSync = 1 AND appId IS NOT NULL")
    public suspend fun cloudSyncGames(): List<SteamGameEntity>

    /** Forgets what this device last agreed on with Steam for the game (the link changed, so it no longer applies). */
    @Query("DELETE FROM steam_sync_state WHERE gameId = :gameId")
    public suspend fun clearSyncState(gameId: String)

    /** Every game with a Steam app id, whether or not its cloud switch is on. */
    @Query("SELECT * FROM steam_game WHERE appId IS NOT NULL")
    public suspend fun linkedGames(): List<SteamGameEntity>

    /** The games the user chose to report to Steam while playing (off by default, ADR 0007). */
    @Query("SELECT * FROM steam_game WHERE presence = 1 AND appId IS NOT NULL")
    public suspend fun presenceGames(): List<SteamGameEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun putGame(game: SteamGameEntity)

    /** Forgets the game's Steam settings and link (the game itself and its files are untouched). */
    @Query("DELETE FROM steam_game WHERE gameId = :gameId")
    public suspend fun deleteGame(gameId: String)

    /** Turns the Steam Cloud switch off for the game, keeping its link and presence setting. */
    @Query("UPDATE steam_game SET cloudSync = 0 WHERE gameId = :gameId")
    public suspend fun switchCloudSyncOff(gameId: String)

    @Query("SELECT * FROM steam_sync_state WHERE gameId = :gameId")
    public suspend fun syncState(gameId: String): SteamSyncStateEntity?

    @Query("SELECT * FROM steam_sync_state WHERE gameId = :gameId")
    public fun observeSyncState(gameId: String): Flow<SteamSyncStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public suspend fun putSyncState(state: SteamSyncStateEntity)
}

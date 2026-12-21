// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import io.github.devziyad.tether.core.data.dao.DeviceDao
import io.github.devziyad.tether.core.data.dao.FolderDao
import io.github.devziyad.tether.core.data.dao.GameDao
import io.github.devziyad.tether.core.data.dao.LocationDao
import io.github.devziyad.tether.core.data.dao.PlaySessionDao
import io.github.devziyad.tether.core.data.dao.RomHashDao
import io.github.devziyad.tether.core.data.dao.SnapshotDao
import io.github.devziyad.tether.core.data.dao.SteamDao
import io.github.devziyad.tether.core.data.dao.SyncLogDao
import io.github.devziyad.tether.core.data.dao.SyncStateDao
import io.github.devziyad.tether.core.data.entity.DeviceEntity
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameIdentityEntity
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.entity.PlaySessionEntity
import io.github.devziyad.tether.core.data.entity.RomHashCacheEntity
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SnapshotEntity
import io.github.devziyad.tether.core.data.entity.SteamAccountEntity
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.data.entity.SteamSyncStateEntity
import io.github.devziyad.tether.core.data.entity.SyncLogEntity
import io.github.devziyad.tether.core.data.entity.SyncStateEntity

/**
 * Local database. Version 1 is the Phase 1 baseline (released as v0.2.0); version 2 adds the sync tables
 * (`sync_state`, `sync_log`, `play_session`, `device`) through [MIGRATION_1_2]; version 3 adds the Steam tables
 * (`steam_account`, `steam_game`, `steam_sync_state`) through [MIGRATION_2_3]; version 4 adds the manual Steam Cloud
 * link (`steam_game.cloudRoot`, `cloudFiles`) through [MIGRATION_3_4]; version 5 adds `game.hidden` and
 * `game.syncPaused` through [MIGRATION_4_5]. Foreign keys are enforced by Room.
 */
@Database(
    entities = [
        GrantedFolderEntity::class,
        GameEntity::class,
        GameIdentityEntity::class,
        SaveLocationEntity::class,
        SnapshotEntity::class,
        RomHashCacheEntity::class,
        SyncStateEntity::class,
        SyncLogEntity::class,
        PlaySessionEntity::class,
        DeviceEntity::class,
        SteamAccountEntity::class,
        SteamGameEntity::class,
        SteamSyncStateEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(Converters::class)
public abstract class TetherDatabase : RoomDatabase() {
    public abstract fun folderDao(): FolderDao

    public abstract fun gameDao(): GameDao

    public abstract fun locationDao(): LocationDao

    public abstract fun snapshotDao(): SnapshotDao

    public abstract fun romHashDao(): RomHashDao

    public abstract fun syncStateDao(): SyncStateDao

    public abstract fun syncLogDao(): SyncLogDao

    public abstract fun playSessionDao(): PlaySessionDao

    public abstract fun deviceDao(): DeviceDao

    public abstract fun steamDao(): SteamDao
}

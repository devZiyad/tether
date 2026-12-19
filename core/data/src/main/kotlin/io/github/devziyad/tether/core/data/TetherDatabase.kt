// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import io.github.devziyad.tether.core.data.dao.FolderDao
import io.github.devziyad.tether.core.data.dao.GameDao
import io.github.devziyad.tether.core.data.dao.LocationDao
import io.github.devziyad.tether.core.data.dao.RomHashDao
import io.github.devziyad.tether.core.data.dao.SnapshotDao
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameIdentityEntity
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.entity.RomHashCacheEntity
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SnapshotEntity

/** Local database (Phase 1 baseline, schema version 1). Foreign keys are enforced by Room. */
@Database(
    entities = [
        GrantedFolderEntity::class,
        GameEntity::class,
        GameIdentityEntity::class,
        SaveLocationEntity::class,
        SnapshotEntity::class,
        RomHashCacheEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
public abstract class TetherDatabase : RoomDatabase() {
    public abstract fun folderDao(): FolderDao

    public abstract fun gameDao(): GameDao

    public abstract fun locationDao(): LocationDao

    public abstract fun snapshotDao(): SnapshotDao

    public abstract fun romHashDao(): RomHashDao
}

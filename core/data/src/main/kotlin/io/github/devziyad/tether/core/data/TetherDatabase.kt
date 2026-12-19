// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.Database
import androidx.room.RoomDatabase

/** Local database. Contains only a placeholder entity until Phase 1 defines the real schema. */
@Database(entities = [PlaceholderEntity::class], version = 1, exportSchema = true)
public abstract class TetherDatabase : RoomDatabase()

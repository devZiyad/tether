// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Registers every migration, in order. Build the database with this and never with destructive fallback: the
 * database holds the snapshot index. Append new migrations here.
 */
public fun <T : RoomDatabase> RoomDatabase.Builder<T>.addTetherMigrations(): RoomDatabase.Builder<T> =
    addMigrations(MIGRATION_1_2)

/**
 * Version 1 (v0.2.0) to 2 (Phase 2): adds the sync tables. No existing table or row is touched.
 *
 * The statements are copied from the exported schema (`schemas/.../2.json`); the migration test fails if they
 * ever differ from what Room expects.
 */
public val MIGRATION_1_2: Migration =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `sync_state` (`gameId` TEXT NOT NULL, `format` TEXT NOT NULL, " +
                    "`baseSnapshotId` TEXT, `baseSetHash` TEXT, `lastSyncAt` INTEGER, `lastResult` TEXT, " +
                    "PRIMARY KEY(`gameId`, `format`), FOREIGN KEY(`gameId`) REFERENCES `game`(`gameId`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `sync_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`at` INTEGER NOT NULL, `gameId` TEXT, `kind` TEXT NOT NULL, `detail` TEXT NOT NULL)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_log_at` ON `sync_log` (`at`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `play_session` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`runner` TEXT NOT NULL, `packageName` TEXT NOT NULL, `gameId` TEXT, " +
                    "`startedAt` INTEGER NOT NULL, `endedAt` INTEGER)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_session_startedAt` ON `play_session` (`startedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_session_gameId` ON `play_session` (`gameId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `device` (`deviceId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                    "`lastSeen` INTEGER NOT NULL, `retired` INTEGER NOT NULL, `isThisDevice` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`deviceId`))",
            )
        }
    }

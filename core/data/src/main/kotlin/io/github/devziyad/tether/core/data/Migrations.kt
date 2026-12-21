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
    addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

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

/**
 * Version 2 to 3 (Phase 3): adds the Steam tables (account, per-game switches, Steam sync base). No existing table or
 * row is touched, and every Steam switch starts off because a game has no `steam_game` row (ADR 0007).
 *
 * The statements are copied from the exported schema (`schemas/.../3.json`); the migration test fails if they
 * ever differ from what Room expects.
 */
@Suppress("MagicNumber") // the two version numbers are the migration's identity
public val MIGRATION_2_3: Migration =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `steam_account` (`steamId` INTEGER NOT NULL, " +
                    "`accountName` TEXT NOT NULL, `linkedAt` INTEGER NOT NULL, PRIMARY KEY(`steamId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `steam_game` (`gameId` TEXT NOT NULL, `appId` INTEGER, " +
                    "`cloudSync` INTEGER NOT NULL, `presence` INTEGER NOT NULL, PRIMARY KEY(`gameId`), " +
                    "FOREIGN KEY(`gameId`) REFERENCES `game`(`gameId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `steam_sync_state` (`gameId` TEXT NOT NULL, " +
                    "`baseChangeNumber` INTEGER, `baseSetHash` TEXT, `lastSyncAt` INTEGER, `lastResult` TEXT, " +
                    "PRIMARY KEY(`gameId`), FOREIGN KEY(`gameId`) REFERENCES `game`(`gameId`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

/**
 * Version 3 to 4 (Phase 3): a manually added game can be linked to Steam Cloud by hand. `cloudRoot` is the cloud path
 * prefix and `cloudFiles` the file patterns (one per line) that decide which cloud files belong to the game. Both are
 * null for every existing row, which keeps the game unlinked, so nothing syncs until the user links it.
 *
 * The statements are copied from the exported schema (`schemas/.../4.json`); the migration test fails if they
 * ever differ from what Room expects.
 */
@Suppress("MagicNumber") // the two version numbers are the migration's identity
public val MIGRATION_3_4: Migration =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `steam_game` ADD COLUMN `cloudRoot` TEXT")
            db.execSQL("ALTER TABLE `steam_game` ADD COLUMN `cloudFiles` TEXT")
        }
    }

/**
 * Version 4 to 5 (Phase 3): a game can be hidden from the library and can have syncing paused. Both start off for
 * every existing game, so nothing changes until the user asks.
 *
 * The statements are copied from the exported schema (`schemas/.../5.json`); the migration test fails if they
 * ever differ from what Room expects.
 */
@Suppress("MagicNumber") // the two version numbers are the migration's identity
public val MIGRATION_4_5: Migration =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `game` ADD COLUMN `hidden` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `game` ADD COLUMN `syncPaused` INTEGER NOT NULL DEFAULT 0")
        }
    }

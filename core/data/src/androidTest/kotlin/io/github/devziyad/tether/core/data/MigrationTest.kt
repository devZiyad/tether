// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

// Synthetic rows only. The v1 database is created from the exported schema 1.json, i.e. exactly what v0.2.0 shipped.
class MigrationTest {
    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            TetherDatabase::class.java,
            emptyList(),
            FrameworkSQLiteOpenHelperFactory(),
        )

    private val name = "migration-test"

    @Test
    fun version1DataSurvivesAndTheSyncTablesAppear() {
        helper.createDatabase(name, 1).apply {
            execSQL(
                "INSERT INTO game (gameId, name, origin, createdAt) VALUES ('example-game', 'Example', 'REGISTRY', 5)",
            )
            execSQL(
                "INSERT INTO snapshot (snapshotId, gameId, locationId, format, createdAt, reason, setHash, " +
                    "fileCount, totalBytes, pinned) VALUES ('s1', 'example-game', NULL, 'fmt', 7, 'MANUAL', 'h', 2, 30, 1)",
            )
            close()
        }

        // runMigrationsAndValidate fails if the migrated schema differs from 2.json in any way.
        val db = helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2)

        db.query("SELECT name, origin, createdAt FROM game").use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertEquals("Example", it.getString(0))
            assertEquals("REGISTRY", it.getString(1))
            assertEquals(5L, it.getLong(2))
        }
        db.query("SELECT snapshotId, fileCount, totalBytes, pinned FROM snapshot").use {
            it.moveToFirst()
            assertEquals(listOf("s1", "2", "30", "1"), (0..3).map { i -> it.getString(i) })
        }
        for (table in listOf("sync_state", "sync_log", "play_session", "device")) {
            db.query("SELECT COUNT(*) FROM $table").use {
                it.moveToFirst()
                assertEquals(0, it.getInt(0), table)
            }
        }
    }

    @Test
    fun deletingAGameDropsItsSyncStateButNotItsLogLines() {
        helper.createDatabase(name, 1).apply {
            execSQL(
                "INSERT INTO game (gameId, name, origin, createdAt) VALUES ('example-game', 'Example', 'REGISTRY', 5)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2)
        db.execSQL("PRAGMA foreign_keys = ON")
        db.execSQL("INSERT INTO sync_state (gameId, format) VALUES ('example-game', 'fmt')")
        db.execSQL("INSERT INTO sync_log (at, gameId, kind, detail) VALUES (1, 'example-game', 'PUSHED', 'ok')")
        db.execSQL("DELETE FROM game WHERE gameId = 'example-game'")
        db.query("SELECT COUNT(*) FROM sync_state").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM sync_log").use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
    }

    @Test
    fun version2DataSurvivesAndTheSteamTablesAppearEmpty() {
        helper.createDatabase(name, 2).apply {
            execSQL(
                "INSERT INTO game (gameId, name, origin, createdAt) VALUES ('example-game', 'Example', 'REGISTRY', 5)",
            )
            execSQL("INSERT INTO sync_state (gameId, format, baseSnapshotId) VALUES ('example-game', 'fmt', 's1')")
            close()
        }

        // Fails if the migrated schema differs from 3.json in any way.
        val db = helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3)

        db.query("SELECT baseSnapshotId FROM sync_state").use {
            it.moveToFirst()
            assertEquals("s1", it.getString(0))
        }
        for (table in listOf("steam_account", "steam_game", "steam_sync_state")) {
            db.query("SELECT COUNT(*) FROM $table").use {
                it.moveToFirst()
                assertEquals(0, it.getInt(0), table)
            }
        }
    }

    @Test
    fun aGameWithoutASteamRowHasEverySteamSwitchOffAndDeletingTheGameDropsItsSteamRows() {
        helper.createDatabase(name, 2).apply {
            execSQL(
                "INSERT INTO game (gameId, name, origin, createdAt) VALUES ('example-game', 'Example', 'REGISTRY', 5)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3)
        db.execSQL("PRAGMA foreign_keys = ON")
        db.query("SELECT COUNT(*) FROM steam_game WHERE gameId = 'example-game'").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
        db.execSQL("INSERT INTO steam_game (gameId, appId, cloudSync, presence) VALUES ('example-game', 1, 1, 0)")
        db.execSQL("INSERT INTO steam_sync_state (gameId, baseChangeNumber) VALUES ('example-game', 7)")
        db.execSQL("DELETE FROM game WHERE gameId = 'example-game'")
        for (table in listOf("steam_game", "steam_sync_state")) {
            db.query("SELECT COUNT(*) FROM $table").use {
                it.moveToFirst()
                assertEquals(0, it.getInt(0), table)
            }
        }
    }

    @Test
    fun version3SteamRowsSurviveAndGetNoManualLink() {
        helper.createDatabase(name, 3).apply {
            execSQL(
                "INSERT INTO game (gameId, name, origin, createdAt) VALUES ('example-game', 'Example', 'REGISTRY', 5)",
            )
            execSQL("INSERT INTO steam_game (gameId, appId, cloudSync, presence) VALUES ('example-game', 11, 1, 0)")
            close()
        }

        // Fails if the migrated schema differs from 4.json in any way.
        val db = helper.runMigrationsAndValidate(name, 4, true, MIGRATION_3_4)

        db.query("SELECT appId, cloudSync, presence, cloudRoot, cloudFiles FROM steam_game").use {
            it.moveToFirst()
            assertEquals(11, it.getInt(0))
            assertEquals(1, it.getInt(1))
            assertEquals(0, it.getInt(2))
            kotlin.test.assertTrue(it.isNull(3), "an existing row stays unlinked")
            kotlin.test.assertTrue(it.isNull(4), "an existing row stays unlinked")
        }
    }

    @Test
    fun version4GamesStayVisibleAndSyncedAfterTheMigration() {
        helper.createDatabase(name, 4).apply {
            execSQL(
                "INSERT INTO game (gameId, name, origin, createdAt) VALUES ('example-game', 'Example', 'REGISTRY', 5)",
            )
            close()
        }

        // Fails if the migrated schema differs from 5.json in any way.
        val db = helper.runMigrationsAndValidate(name, 5, true, MIGRATION_4_5)

        db.query("SELECT name, hidden, syncPaused FROM game").use {
            it.moveToFirst()
            assertEquals("Example", it.getString(0))
            assertEquals(0, it.getInt(1), "an existing game is not hidden")
            assertEquals(0, it.getInt(2), "an existing game is not paused")
        }
    }

    @Test
    fun aManualLinkRoundTripsThroughTheMigratedDatabase() {
        helper.createDatabase(name, 1).close()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db =
            androidx.room.Room
                .databaseBuilder(context, TetherDatabase::class.java, name)
                .addTetherMigrations()
                .allowMainThreadQueries()
                .build()
        try {
            kotlinx.coroutines.runBlocking {
                db.gameDao().insertGame(
                    io.github.devziyad.tether.core.data.entity
                        .GameEntity(
                            "local:example",
                            "Example",
                            io.github.devziyad.tether.core.data.entity.GameOrigin.LOCAL,
                            1,
                        ),
                )
                db.steamDao().putGame(
                    io.github.devziyad.tether.core.data.entity.SteamGameEntity(
                        "local:example",
                        99,
                        false,
                        false,
                        "%ExampleRoot%Example Studio/Example Game/",
                        "user?.dat\nsave*.bin",
                    ),
                )
                val saved = db.steamDao().game("local:example")
                assertEquals("%ExampleRoot%Example Studio/Example Game/", saved?.cloudRoot)
                assertEquals(listOf("user?.dat", "save*.bin"), saved?.manualFiles())
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun theMigratedDatabaseOpensThroughRoomAndTheNewDaosWork() {
        helper.createDatabase(name, 1).close()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db =
            androidx.room.Room
                .databaseBuilder(context, TetherDatabase::class.java, name)
                .addTetherMigrations()
                .allowMainThreadQueries()
                .build()
        try {
            kotlinx.coroutines.runBlocking {
                val id =
                    db.playSessionDao().insert(
                        io.github.devziyad.tether.core.data.entity
                            .PlaySessionEntity(
                                runner = "r",
                                packageName = "p",
                                gameId = null,
                                startedAt = 1,
                                endedAt = null,
                            ),
                    )
                assertEquals(1, db.playSessionDao().open().size)
                db.playSessionDao().finish(id, 9, null)
                assertEquals(0, db.playSessionDao().open().size)

                // Version 1 went through both migrations; the Steam DAO works and holds one account at most.
                val steam = db.steamDao()
                steam.putAccount(
                    io.github.devziyad.tether.core.data.entity
                        .SteamAccountEntity(steamId = 1, accountName = "example-account", linkedAt = 3),
                )
                assertEquals("example-account", steam.account()?.accountName)
                steam.clearAccount()
                assertEquals(null, steam.account())
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}

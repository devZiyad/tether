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
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}

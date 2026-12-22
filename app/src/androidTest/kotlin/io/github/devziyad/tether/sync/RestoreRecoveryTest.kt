// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.FilteredSaveTree
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.scan.FolderAccess
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A restore that is cut off in the middle of its renames, as if the app had been killed. Synthetic files only. */
@RunWith(AndroidJUnit4::class)
class RestoreRecoveryTest {
    /** Not an Exception: nothing in the app may catch it and tidy up, just as after a kill. */
    private class Killed : Error("killed")

    private class DyingTree(
        private val tree: SaveTree,
        private var renamesLeft: Int,
    ) : SaveTree by tree {
        override fun rename(
            from: String,
            to: String,
        ) {
            if (renamesLeft-- == 0) throw Killed()
            tree.rename(from, to)
        }
    }

    private val saved = mapOf("a.sav" to "current-a", "b.sav" to "current-b", "notes.txt" to "not a save")
    private val tree = InMemorySaveTree(saved.mapValues { it.value.toByteArray() })
    private var accessible = true
    private val access =
        object : FolderAccess {
            override fun isAccessible(folder: GrantedFolderEntity) = accessible

            override fun volumePath(folder: GrantedFolderEntity): String? = null

            override fun list(folder: GrantedFolderEntity): List<SaveFile> = tree.list()

            override fun openRead(
                folder: GrantedFolderEntity,
                path: String,
            ): InputStream = tree.openRead(path)

            override fun tree(
                folder: GrantedFolderEntity,
                rootPath: String,
            ): SaveTree = tree
        }

    private lateinit var db: TetherDatabase
    private lateinit var dir: File
    private lateinit var fake: FakeGuard
    private lateinit var store: SnapshotStore

    @Before
    fun setUp() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            dir = File(context.cacheDir, "recovery-test").also { it.deleteRecursively() }
            fake = FakeGuard(dir)
            store = SnapshotStore(File(dir, "snapshots").toPath(), "device-1")
            db.gameDao().insertGame(GameEntity(GAME, "Example Game", GameOrigin.LOCAL, 1))
            val folder =
                db.folderDao().insert(GrantedFolderEntity(0, "content://example/tree", "Saves", FolderBinding.Other, 1))
            db.locationDao().insertLocation(
                SaveLocationEntity(
                    gameId = GAME,
                    folderId = folder,
                    locationKey = "example",
                    rootPath = "",
                    runner = FakeGuard.RUNNER,
                    core = null,
                    format = "fmt",
                    patterns = listOf("*.sav"),
                    origin = LocationOrigin.MANUAL,
                ),
            )
            val old = InMemorySaveTree(mapOf("a.sav" to "old-a".toByteArray(), "b.sav" to "old-b".toByteArray()))
            val target = store.create(old, GAME, "fmt", SnapshotReason.MANUAL)
            val location = db.locationDao().locationsFor(GAME).single()
            assertFailsWith<Killed> {
                val filtered = FilteredSaveTree(tree, listOf("*.sav"))
                val place = location.place()
                RestoreEngine(store).restoreIf(target.snapshotId, DyingTree(filtered, 3), place.runner, place) { true }
            }
            assertNotEquals(saved, content(), "the save is now half old and half new")
        }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun content() = tree.snapshot().mapValues { it.value.decodeToString() }

    /** As after a restart: nothing of the previous process is left but the files and the database. */
    private fun recovery() = RestoreRecovery(db, store, SnapshotService(db, store), access, fake.guard, Mutex())

    @Test
    fun theNextStartPutsThePreviousSaveBack() =
        runBlocking<Unit> {
            val recovery = recovery()
            recovery.repairAll()
            assertEquals(saved, content())
            assertEquals(emptyMap(), recovery.broken.value)
            assertEquals(emptyList(), store.pendingRestores())
            assertEquals(2, db.snapshotDao().idsForGame(GAME).size, "both snapshots are in the history")
        }

    @Test
    fun aGameOpenedSinceIsLeftAloneAndNotSyncedUntilTheUserAsks() =
        runBlocking<Unit> {
            fake.opened()
            val before = content()
            val recovery = recovery()
            recovery.repairAll()
            assertEquals(before, content())
            assertNotNull(recovery.broken.value[GAME])
            assertNotNull(recovery.repair(GAME), "a sync asks this first and stops")

            assertNull(recovery.repairByHand(GAME))
            assertEquals(saved, content())
            assertNull(recovery.repair(GAME))
            assertEquals(emptyMap(), recovery.broken.value)
        }

    @Test
    fun withoutTheFolderItStaysBlockedAndIsRepairedOnceTheFolderIsBack() =
        runBlocking<Unit> {
            accessible = false
            val recovery = recovery()
            recovery.repairAll()
            assertNotNull(recovery.broken.value[GAME])
            accessible = true
            assertNull(recovery.repair(GAME))
            assertEquals(saved, content())
        }

    private companion object {
        const val GAME = "example-game"
    }
}

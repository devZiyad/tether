// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteRecursively
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
@RunWith(AndroidJUnit4::class)
class SnapshotServiceTest {
    private lateinit var db: TetherDatabase
    private lateinit var dir: Path
    private lateinit var service: SnapshotService
    private lateinit var store: SnapshotStore
    private lateinit var gameId: String
    private var locId = 0L
    private var seq = 0

    @Before
    fun setUp() =
        runBlocking<Unit> {
            db = inMemoryDb()
            dir = Files.createTempDirectory("tether-svc")
            store = SnapshotStore(dir, "dev", clock = { 10_000L + seq }, newId = { "snap-${seq++}" })
            service = SnapshotService(db, store, keepLast = 3)
            val folderId = FolderRepository(db).add("content://t", "F", FolderBinding.Other)
            val library = LibraryRepository(db)
            library.applyScan(folderId, listOf(unmatched("G")))
            gameId =
                library
                    .observeLibrary()
                    .first()
                    .single()
                    .gameId
            locId =
                library
                    .observeLocations(gameId)
                    .first()
                    .single()
                    .id
        }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun tree(text: String) = InMemorySaveTree(mapOf("G.srm" to text.toByteArray()))

    @Test
    fun snapshotNowIsIndexedAndRestorable() =
        runBlocking<Unit> {
            val tree = tree("v1")
            val m = service.snapshotNow(gameId, locId, "fmt", "retroarch", tree)
            val rows = service.observe(gameId).first()
            assertEquals(listOf(m.snapshotId), rows.map { it.snapshotId })
            assertEquals(SnapshotReason.MANUAL, rows.single().reason)
            assertEquals(locId, rows.single().locationId)

            tree.openWrite("G.srm").use { it.write("changed".toByteArray()) }
            val place = SavePlace(1, "", listOf("*.srm"), "retroarch")
            val answers = ArrayDeque(listOf(true, false, true, true)) // the game is opened during the first restore
            assertNull(service.restore(m.snapshotId, locId, place, tree) { answers.removeFirst() })
            assertContentEquals("changed".toByteArray(), tree.snapshot()["G.srm"])
            val result = service.restore(m.snapshotId, locId, place, tree) { answers.removeFirst() }

            assertContentEquals("v1".toByteArray(), tree.snapshot()["G.srm"])
            assertEquals(m.setHash, result?.restoredSetHash)
            val history = service.observe(gameId).first()
            assertEquals(3, history.size)
            assertEquals(SnapshotReason.PRE_RESTORE, history.first().reason) // newest first
        }

    @Test
    fun aCopyKeptFromAConflictIsPinnedBeforeOldSnapshotsAreRemoved() =
        runBlocking<Unit> {
            val copy = store.create(tree("mine"), gameId, "fmt", SnapshotReason.CONFLICT_COPY)
            repeat(3) { store.create(tree("later $it"), gameId, "fmt", SnapshotReason.MERGE) }

            service.indexNew(gameId, locId, listOf(copy.snapshotId))
            repeat(5) { service.snapshotNow(gameId, locId, "fmt", null, tree("v$it")) }

            assertTrue(
                service
                    .observe(gameId)
                    .first()
                    .single { it.snapshotId == copy.snapshotId }
                    .pinned,
            )
            assertEquals(emptyList(), store.verify(copy))
        }

    @Test
    fun retentionKeepsNewestAndPinnedAndTrimsTheIndex() =
        runBlocking<Unit> {
            val first = service.snapshotNow(gameId, locId, "fmt", null, tree("v0"))
            service.setPinned(first.snapshotId, true)
            repeat(5) { service.snapshotNow(gameId, locId, "fmt", null, tree("v${it + 1}")) }

            val ids = service.observe(gameId).first().map { it.snapshotId }
            assertEquals(4, ids.size) // newest 3 + the pinned oldest
            assertTrue(first.snapshotId in ids)
            assertEquals(ids.toSet(), db.snapshotDao().idsForGame(gameId).toSet())
        }
}

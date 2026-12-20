// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.game

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.ManualGame
import io.github.devziyad.tether.core.data.repo.RomHashRepository
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

// Synthetic data only: made-up game and bytes.
@RunWith(AndroidJUnit4::class)
class GameViewModelTest {
    private class TreeAccess(
        val tree: InMemorySaveTree,
    ) : FolderAccess {
        override fun isAccessible(folder: GrantedFolderEntity) = true

        override fun volumePath(folder: GrantedFolderEntity) = "Documents/synthetic"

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
    private lateinit var tree: InMemorySaveTree
    private lateinit var viewModel: GameViewModel
    private lateinit var library: LibraryRepository

    private val original = ByteArray(5000) { (it * 7).toByte() }

    @Before
    fun setUp() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            dir = File(context.cacheDir, "game-vm-test").also { it.deleteRecursively() }
            tree = InMemorySaveTree(mapOf("slot1.sav" to original, "notes.txt" to "not a save".toByteArray()))
            val folders = FolderRepository(db)
            library = LibraryRepository(db)
            val access = TreeAccess(tree)
            val folderId = folders.add("content://tree/synthetic", "Synthetic", FolderBinding.Other)
            val gameId =
                library.addManualGame(
                    folderId,
                    ManualGame(
                        "Synthetic Game",
                        "",
                        listOf("*.sav"),
                        "fmt",
                        "synthetic-runner",
                        LocationStats(5000, 1, 0),
                    ),
                    "key-1",
                )
            val registry =
                RegistryRepository(
                    File(dir, "registry").toPath(),
                    { """{"schemaVersion":1,"version":"t","games":[]}""".byteInputStream() },
                    { _, _, _ -> FetchResult.Failed("offline") },
                )
            val scanner = ScanOrchestrator(folders, library, RomHashRepository(db), access, RegistryManager(registry))
            val service = SnapshotService(db, SnapshotStore(File(dir, "snaps").toPath(), "test-device"))
            viewModel =
                GameViewModel(SavedStateHandle(mapOf("gameId" to gameId)), library, folders, service, access, scanner)
        }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private suspend fun awaitIdle() {
        withTimeout(TIMEOUT_MS) {
            delay(POLL_MS) // let the launched action start
            while (viewModel.busy.value) delay(POLL_MS)
        }
    }

    /** `history` only updates while collected (as the screen does), so wait for it by collecting. */
    private suspend fun historyWith(count: Int) =
        withTimeout(TIMEOUT_MS) { viewModel.history.first { it.size == count } }

    @Test
    fun snapshotModifyRestoreIsByteExactAndLeavesOtherFilesAlone() =
        runBlocking<Unit> {
            val location = library.observeLocations(viewModel.gameId).first().single()

            viewModel.snapshotNow(location)
            awaitIdle()
            val first = historyWith(1).single()
            tree.openWrite("slot1.sav").use { it.write(ByteArray(9000) { 1 }) }
            tree.openWrite("extra.sav").use { it.write(byteArrayOf(1, 2, 3)) }

            viewModel.restore(first, lockConfirmed = false)
            awaitIdle()

            assertContentEquals(original, tree.snapshot().getValue("slot1.sav"))
            assertNull(tree.snapshot()["extra.sav"], "files outside the snapshot but inside the patterns are removed")
            assertContentEquals("not a save".toByteArray(), tree.snapshot().getValue("notes.txt"))
            // A restore leaves a pre-restore snapshot behind, so it can be undone.
            historyWith(2)
        }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 100L
    }
}

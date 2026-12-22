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
import io.github.devziyad.tether.core.data.repo.GameAdmin
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.ManualGame
import io.github.devziyad.tether.core.data.repo.RomHashRepository
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.data.repo.SnapshotsOnRemove
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.JournalEntry
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncEngine
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncPorts
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import io.github.devziyad.tether.sync.FakeGuard
import io.github.devziyad.tether.sync.RestoreRecovery
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic data only: made-up game and bytes.
@RunWith(AndroidJUnit4::class)
class GameViewModelTest {
    /** Set to make the storage app fail when the save files are listed. */
    private var failure: Exception? = null

    private inner class TreeAccess(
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
        ): SaveTree =
            object : SaveTree by tree {
                override fun list(): List<SaveFile> = failure?.let { throw it } ?: tree.list()
            }
    }

    /** No server is set up, so a sync batch does nothing but report that it ran, which is all the screen watches. */
    private class NoServerPorts : SyncPorts {
        override suspend fun backend(): Backend? = null

        override fun engine(backend: Backend): SyncEngine = error("not used without a server")

        override suspend fun units(): List<SyncUnit> = emptyList()

        override suspend fun base(game: GameKey): Base? = null

        override suspend fun saveBase(
            game: GameKey,
            base: Base?,
            at: Long,
            result: String,
        ) = Unit

        override suspend fun journal(entry: JournalEntry) = Unit

        override suspend fun isRunning(runnerId: String) = false

        override suspend fun mayBeOpen(unit: SyncUnit) = false

        override suspend fun afterSync(
            unit: SyncUnit,
            outcome: SyncOutcome,
            base: Base?,
        ) = Unit
    }

    private val coordinator = SyncCoordinator(NoServerPorts())

    private lateinit var db: TetherDatabase
    private lateinit var dir: File
    private lateinit var tree: InMemorySaveTree
    private lateinit var fake: FakeGuard
    private lateinit var viewModel: GameViewModel
    private lateinit var library: LibraryRepository

    private val original = ByteArray(5000) { (it * 7).toByte() }

    @Before
    fun setUp() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            dir = File(context.cacheDir, "game-vm-test").also { it.deleteRecursively() }
            fake = FakeGuard(dir)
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
            val store = SnapshotStore(File(dir, "snaps").toPath(), "test-device")
            val service = SnapshotService(db, store)
            viewModel =
                GameViewModel(
                    SavedStateHandle(mapOf("gameId" to gameId)),
                    library,
                    folders,
                    service,
                    access,
                    scanner,
                    GameAdmin(db, store),
                    coordinator,
                    fake.guard,
                    RestoreRecovery(db, store, service, access, fake.guard, Mutex()),
                )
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

    @Test
    fun aRestoreAsksFirstIfTheGameMayBeOpenAndOnlyIfSomethingWouldBeReplaced() =
        runBlocking<Unit> {
            val location = library.observeLocations(viewModel.gameId).first().single()
            viewModel.snapshotNow(location)
            awaitIdle()
            val snapshot = historyWith(1).single()
            fake.opened()

            viewModel.restore(snapshot, lockConfirmed = false)
            awaitIdle()
            assertNull(viewModel.toClose.value, "the save is the same as the snapshot: nothing to ask")

            tree.openWrite("slot1.sav").use { it.write(ByteArray(9000) { 1 }) }
            viewModel.restore(snapshot, lockConfirmed = false)
            awaitIdle()
            assertEquals(1, viewModel.toClose.value?.size)
            assertEquals(9000, tree.snapshot().getValue("slot1.sav").size, "nothing was replaced")
            historyWith(1)

            viewModel.gameIsClosed()
            awaitIdle()
            assertNull(viewModel.toClose.value)
            assertContentEquals(original, tree.snapshot().getValue("slot1.sav"))
        }

    @Test
    fun aSnapshotOfAFolderThatIsGoneSaysSoInsteadOfCrashing() =
        runBlocking<Unit> {
            val location = library.observeLocations(viewModel.gameId).first().single()
            for (problem in listOf(FileNotFoundException("example"), SecurityException("example"))) {
                failure = problem
                val said = async(start = CoroutineStart.UNDISPATCHED) { viewModel.messages.first() }
                viewModel.snapshotNow(location)
                val text = withTimeout(TIMEOUT_MS) { said.await() }
                assertTrue(text.startsWith("No snapshot was made."), text)
                awaitIdle()
            }
            assertEquals(emptyList(), db.snapshotDao().idsForGame(viewModel.gameId))
        }

    @Test
    fun theFileListIsReadAgainWhenASyncFinishes() =
        runBlocking<Unit> {
            // `locations` only has a value while it is collected, as the screen does.
            val screen = launch { viewModel.locations.collect { } }
            withTimeout(TIMEOUT_MS) { viewModel.locations.first { it.isNotEmpty() } }
            viewModel.refreshFiles()
            withTimeout(TIMEOUT_MS) {
                viewModel.files.first { f ->
                    f.values.any {
                        it.files.map { file -> file.path } ==
                            listOf("slot1.sav")
                    }
                }
            }

            // A pull writes save files without changing the game's locations; the screen has to notice by itself.
            tree.openWrite("pulled.sav").use { it.write(byteArrayOf(9)) }
            coordinator.syncAll(SyncTrigger.MANUAL)

            withTimeout(TIMEOUT_MS) {
                viewModel.files.first { f -> f.values.any { loc -> loc.files.any { it.path == "pulled.sav" } } }
            }
            screen.cancel()
        }

    @Test
    fun aHandAddedGameIsRecognisedAsManualSoItCanBeEditedAndRemoved() =
        runBlocking<Unit> {
            val screen = launch { viewModel.manual.collect { } }
            withTimeout(TIMEOUT_MS) { viewModel.manual.first { it } }
            screen.cancel()
        }

    @Test
    fun hidingTheGameLeavesTheLibraryWithoutTouchingAnyFile() =
        runBlocking<Unit> {
            val before = tree.snapshot().mapValues { it.value.toList() }
            val left = launch { viewModel.left.first() }

            viewModel.hide()

            withTimeout(TIMEOUT_MS) { left.join() }
            assertEquals(emptyList(), library.observeLibrary().first())
            assertEquals(before, tree.snapshot().mapValues { it.value.toList() })
        }

    @Test
    fun pausingAndResumingOnlyFlipsTheFlag() =
        runBlocking<Unit> {
            val before = tree.snapshot().mapValues { it.value.toList() }
            viewModel.setSyncPaused(true)
            withTimeout(TIMEOUT_MS) { library.observeGame(viewModel.gameId).first { it?.syncPaused == true } }
            assertEquals(1, library.observeLibrary().first().size)
            viewModel.setSyncPaused(false)
            withTimeout(TIMEOUT_MS) { library.observeGame(viewModel.gameId).first { it?.syncPaused == false } }
            assertEquals(before, tree.snapshot().mapValues { it.value.toList() })
        }

    @Test
    fun removingTheGameDeletesNoSaveFileAndClosesTheScreen() =
        runBlocking<Unit> {
            val location = library.observeLocations(viewModel.gameId).first().single()
            viewModel.snapshotNow(location)
            awaitIdle()
            historyWith(1)
            val before = tree.snapshot().mapValues { it.value.toList() }
            val left = launch { viewModel.left.first() }

            viewModel.remove(SnapshotsOnRemove.KEEP)

            withTimeout(TIMEOUT_MS) { left.join() }
            assertEquals(emptyList(), library.observeLibrary().first())
            assertEquals(emptyList(), library.observeLocations(viewModel.gameId).first())
            assertEquals(before, tree.snapshot().mapValues { it.value.toList() })
            // The kept snapshot is still indexed under the removed game.
            assertEquals(1, db.snapshotDao().idsForGame(viewModel.gameId).size)
        }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 100L
    }
}

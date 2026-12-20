// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.addgame

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.RomHashRepository
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// Synthetic data only.
@RunWith(AndroidJUnit4::class)
class AddGameViewModelTest {
    private class Access(
        val files: List<SaveFile>,
    ) : FolderAccess {
        override fun isAccessible(folder: GrantedFolderEntity) = true

        override fun volumePath(folder: GrantedFolderEntity) = "Documents/synthetic"

        override fun list(folder: GrantedFolderEntity) = files

        override fun openRead(
            folder: GrantedFolderEntity,
            path: String,
        ): InputStream = error("not needed")

        override fun tree(
            folder: GrantedFolderEntity,
            rootPath: String,
        ): SaveTree = InMemorySaveTree()
    }

    private lateinit var db: TetherDatabase
    private lateinit var dir: File
    private lateinit var library: LibraryRepository
    private lateinit var folder: GrantedFolderEntity
    private lateinit var viewModel: AddGameViewModel

    @Before
    fun setUp() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            dir = File(context.cacheDir, "add-game-test").also { it.deleteRecursively() }
            val folders = FolderRepository(db)
            library = LibraryRepository(db)
            val id = folders.add("content://tree/synthetic", "Synthetic", FolderBinding.Other)
            folder = checkNotNull(folders.get(id))
            val access =
                Access(listOf(SaveFile("slots/a.sav", 100, 1), SaveFile("slots/b.sav", 50, 2), SaveFile("x.txt", 1, 3)))
            val registry =
                RegistryRepository(
                    File(dir, "registry").toPath(),
                    { """{"schemaVersion":1,"version":"t","games":[]}""".byteInputStream() },
                    { _, _, _ -> FetchResult.Failed("offline") },
                )
            val scanner = ScanOrchestrator(folders, library, RomHashRepository(db), access, RegistryManager(registry))
            viewModel = AddGameViewModel(folders, library, access, scanner)
        }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private suspend fun outcome() = withTimeout(TIMEOUT_MS) { viewModel.outcome.first { it != null } }

    @Test
    fun rejectsBlankNameMissingFolderAndPatternsThatMatchNothing() =
        runBlocking<Unit> {
            viewModel.add(" ", folder, "", "**")
            assertIs<AddOutcome.Invalid>(outcome())
            viewModel.clearOutcome()

            viewModel.add("Game", null, "", "**")
            assertIs<AddOutcome.Invalid>(outcome())
            viewModel.clearOutcome()

            viewModel.add("Game", folder, "slots", "*.nope")
            assertTrue("No files match" in assertIs<AddOutcome.Invalid>(outcome()).message)
            assertEquals(0, library.observeLibrary().first().size)
        }

    @Test
    fun addsAGameWithTheMatchingFilesAsItsLocation() =
        runBlocking<Unit> {
            viewModel.add("My Synthetic Game", folder, "/slots/", "*.sav")

            val added = assertIs<AddOutcome.Added>(outcome())
            val row = library.observeLibrary().first().single()
            assertEquals(added.gameId, row.gameId)
            assertEquals("My Synthetic Game", row.name)
            assertEquals(150, row.totalBytes)
        }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}

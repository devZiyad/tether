// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.scan

import androidx.room.Room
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Runs the registry that ships inside the app (real runner and game profiles) against a synthetic listing that has
 * the layout of a Peanuts Native "Saves folder". File contents and sizes are made up; no real saves are involved.
 */
@RunWith(AndroidJUnit4::class)
class BundledRegistryScanTest {
    private class ListingAccess(
        val files: List<SaveFile>,
    ) : FolderAccess {
        override fun isAccessible(folder: GrantedFolderEntity) = true

        override fun volumePath(folder: GrantedFolderEntity) = "Penuts/Saves"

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
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context(), TetherDatabase::class.java).allowMainThreadQueries().build()
        cacheDir = File(context().cacheDir, "bundled-scan-test").also { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        db.close()
        cacheDir.deleteRecursively()
    }

    private fun context() =
        androidx.test.platform.app.InstrumentationRegistry
            .getInstrumentation()
            .targetContext

    private fun f(
        path: String,
        size: Long = 100,
    ) = SaveFile(path, size, 5)

    @Test
    fun theBundledPeanutsProfileFindsBothGamesAndKeepsWorkCopiesOut() =
        runBlocking<Unit> {
            val mk8 = "0100152000022000"
            val hk = "0100633007D48000"
            val listing =
                listOf(
                    f("$mk8/userdata.dat", 1000),
                    f("$mk8.work/userdata.dat", 1000),
                    f("$mk8.lock", 0),
                    // _device/ and _device.work/ exist but are empty: they contribute no files at all.
                    f("$hk/user1.dat", 200),
                    f("$hk/shared.dat", 50),
                    f("$hk.work/user1.dat", 200),
                    f("$hk.work/shared.dat", 50),
                    f("$hk.lock", 0),
                )
            val folders = FolderRepository(db)
            val library = LibraryRepository(db)
            folders.add("content://tree/penuts", "Saves", FolderBinding.Runner("peanuts-native"))
            val registry =
                RegistryRepository(
                    cacheDir.toPath(),
                    { context().assets.open("registry.json") },
                    { _, _, _ -> FetchResult.Failed("offline") },
                )
            val scanner =
                ScanOrchestrator(
                    folders,
                    library,
                    RomHashRepository(db),
                    ListingAccess(listing),
                    RegistryManager(registry),
                )

            val result = scanner.scanAll().single()

            assertNull(result.error)
            val rows = library.observeLibrary().first()
            assertEquals(listOf("Hollow Knight", "Mario Kart 8 Deluxe"), rows.map { it.name })
            assertEquals(listOf(250L, 1000L), rows.map { it.totalBytes }) // committed files only
            val locations = rows.associate { it.name to library.observeLocations(it.gameId).first().single() }
            val knight = locations.getValue("Hollow Knight")
            assertEquals(listOf("$hk/**"), knight.patterns)
            assertEquals("peanuts-native", knight.format)
            assertEquals("$hk.lock", knight.lockPath)
            assertEquals(false, knight.lockBlocks)
            assertNull(knight.lockMeaning) // the profile documents no meaning: nothing is invented
        }

    @Test
    fun anEmptyDeviceAreaGainsAPatternOnlyOnceItHasFiles() =
        runBlocking<Unit> {
            val mk8 = "0100152000022000"
            val folders = FolderRepository(db)
            val library = LibraryRepository(db)
            folders.add("content://tree/penuts", "Saves", FolderBinding.Runner("peanuts-native"))
            val registry =
                RegistryRepository(
                    cacheDir.toPath(),
                    { context().assets.open("registry.json") },
                    { _, _, _ -> FetchResult.Failed("offline") },
                )

            fun scanner(files: List<SaveFile>) =
                ScanOrchestrator(
                    folders,
                    library,
                    RomHashRepository(db),
                    ListingAccess(files),
                    RegistryManager(registry),
                )

            scanner(listOf(f("$mk8/userdata.dat"))).scanAll()
            val game =
                library
                    .observeLibrary()
                    .first()
                    .single()
                    .gameId
            assertEquals(
                listOf("$mk8/**"),
                library
                    .observeLocations(game)
                    .first()
                    .single()
                    .patterns,
            )

            scanner(listOf(f("$mk8/userdata.dat"), f("${mk8}_device/dev.dat"))).scanAll()
            assertEquals(
                listOf("$mk8/**", "${mk8}_device/**").sorted(),
                library
                    .observeLocations(game)
                    .first()
                    .single()
                    .patterns
                    .sorted(),
            )
        }
}

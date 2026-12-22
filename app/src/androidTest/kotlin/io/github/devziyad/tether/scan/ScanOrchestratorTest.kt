// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.scan

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.GameAdmin
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.RomHashRepository
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.registry.scan.RomHash
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.data.RegistryManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Fully synthetic: fake ROM bytes, fake title IDs, fake game names. No real saves or hashes.
@RunWith(AndroidJUnit4::class)
class ScanOrchestratorTest {
    private class FakeAccess : FolderAccess {
        val files = HashMap<Long, List<SaveFile>>()
        val contents = HashMap<String, ByteArray>()
        val revoked = HashSet<Long>()
        val reads = ArrayList<String>()
        val paths = HashMap<Long, String>()

        override fun isAccessible(folder: GrantedFolderEntity) = folder.id !in revoked

        override fun volumePath(folder: GrantedFolderEntity) = paths[folder.id]

        override fun list(folder: GrantedFolderEntity) = files[folder.id] ?: error("unreadable")

        override fun openRead(
            folder: GrantedFolderEntity,
            path: String,
        ): InputStream {
            reads += "${folder.id}/$path"
            return ByteArrayInputStream(contents.getValue("${folder.id}/$path"))
        }

        override fun tree(
            folder: GrantedFolderEntity,
            rootPath: String,
        ): SaveTree = InMemorySaveTree()
    }

    private companion object {
        // Synthetic runner profiles: one folder per title ID with a lock file, one named after the ROM.
        const val TITLE_RUNNER =
            """{"runnerId":"title-runner","name":"Title runner","unit":{"key":"{id|lower}","name":"Switch title {id|lower}",
            "identity":[{"type":"switchTitleId","value":"{id}"}]},
            "rules":[{"match":"^(?<id>[0-9a-f]{16})\\.work/","as":"ignore"},
            {"match":"^(?<id>[0-9a-f]{16})\\.lock${'$'}","as":"lock","effect":"warn"},
            {"match":"^(?<id>[0-9a-f]{16})/","as":"save","include":"{id}/**"}]}"""
        const val ROM_RUNNER =
            """{"runnerId":"rom-runner","name":"ROM runner","needs":["roms"],"unit":{"key":"{dir}{base}","name":"{base}",
            "identity":[{"type":"romSha1","romWithBasename":"{base}"}]},
            "rules":[{"match":"(?i)\\.state\\d*${'$'}","as":"ignore"},
            {"match":"^(?<dir>[^/]+/)?(?<base>[^/]+?)(\\.[^./]*)?${'$'}","as":"save"}]}"""
    }

    private lateinit var db: TetherDatabase
    private lateinit var folders: FolderRepository
    private lateinit var library: LibraryRepository
    private lateinit var access: FakeAccess
    private lateinit var scanner: ScanOrchestrator
    private lateinit var cacheDir: File
    private var restoring = emptySet<Long>()
    private val romBytes = "synthetic rom bytes".toByteArray()
    private val romSha1 = RomHash.sha1(ByteArrayInputStream(romBytes))
    private val titleKnown = "0123456789abcdef"

    @Before
    fun setUp() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            folders = FolderRepository(db)
            library = LibraryRepository(db)
            access = FakeAccess()
            cacheDir = File(context.cacheDir, "scan-test-registry").also { it.deleteRecursively() }
            val registryDoc =
                """{"schemaVersion":1,"version":"t","runners":[$TITLE_RUNNER,$ROM_RUNNER],"games":[
                  {"gameId":"ra-game","name":"RA Game (synthetic)","identities":{"romSha1":["$romSha1"]},
                   "locations":[{"runner":"rom-runner","format":"fmt-ra","files":["*.srm"]}]},
                  {"gameId":"switch-game","name":"Switch Game (synthetic)","identities":{"switchTitleId":"$titleKnown"},
                   "locations":[{"runner":"title-runner","format":"fmt-sw","files":["**"]}]}]}"""
            val repo =
                RegistryRepository(
                    cacheDir.toPath(),
                    { registryDoc.byteInputStream() },
                    { _, _, _ -> FetchResult.Failed("offline") },
                )
            scanner =
                ScanOrchestrator(folders, library, RomHashRepository(db), access, RegistryManager(repo)) { restoring }
        }

    @After
    fun tearDown() {
        db.close()
        cacheDir.deleteRecursively()
    }

    private fun f(vararg paths: String) = paths.map { SaveFile(it, 10, 5) }

    private suspend fun addFolder(
        name: String,
        binding: FolderBinding,
        files: List<SaveFile>,
    ): Long {
        val id = folders.add("content://tree/$name", name, binding)
        access.files[id] = files
        return id
    }

    @Test
    fun retroArchSavesAreMatchedThroughRomHashAndOthersStayLocal() =
        runBlocking<Unit> {
            val saves =
                addFolder("saves", FolderBinding.Runner("rom-runner"), f("Known.srm", "Known.state", "Mystery.srm"))
            val roms = addFolder("roms", FolderBinding.Roms, f("Known.bin", "Other.bin"))
            access.contents["$roms/Known.bin"] = romBytes

            val results = scanner.scanAll()

            assertEquals(listOf(null), results.map { it.error })
            assertEquals(2, results.single().games)
            assertEquals(1, results.single().matched)
            val rows = library.observeLibrary().first()
            assertEquals(listOf("Mystery", "RA Game (synthetic)"), rows.map { it.name })
            assertEquals("ra-game", rows.last().gameId)
            assertEquals(10, rows.last().totalBytes) // Known.srm only; the .state file is not a save
            assertEquals(5, rows.last().lastModified)
            assertEquals(listOf("$roms/Known.bin"), access.reads) // only the ROM with a matching save was read
            assertNotNull(folders.get(saves)?.lastScanAt)
        }

    @Test
    fun romHashesAreCachedAcrossScans() =
        runBlocking<Unit> {
            addFolder("saves", FolderBinding.Runner("rom-runner"), f("Known.srm"))
            val roms = addFolder("roms", FolderBinding.Roms, f("Known.bin"))
            access.contents["$roms/Known.bin"] = romBytes
            scanner.scanAll()
            scanner.scanAll()
            assertEquals(1, access.reads.size)
            assertEquals(1, library.observeLibrary().first().size)
        }

    @Test
    fun peanutsTitleFoldersMatchByTitleId() =
        runBlocking<Unit> {
            addFolder(
                "peanuts",
                FolderBinding.Runner("title-runner"),
                f("$titleKnown/slot.bin", "fedcba9876543210/x.bin", "readme.txt"),
            )
            scanner.scanAll()
            val rows = library.observeLibrary().first()
            assertEquals(listOf("Switch Game (synthetic)", "Switch title fedcba9876543210"), rows.map { it.name })
        }

    @Test
    fun aGameIsNotLostWhileItsFilesAreRenamedByARestore() =
        runBlocking<Unit> {
            val id = addFolder("peanuts", FolderBinding.Runner("title-runner"), f("$titleKnown/slot.bin"))
            scanner.scanAll()
            restoring = setOf(id)
            access.files[id] = emptyList()
            assertNotNull(scanner.scanAll().single().error)
            assertEquals(1, library.observeLibrary().first().size)
        }

    @Test
    fun revokedOrUnreadableFoldersAreReportedAndNeverEmptied() =
        runBlocking<Unit> {
            val id = addFolder("peanuts", FolderBinding.Runner("title-runner"), f("$titleKnown/slot.bin"))
            scanner.scanAll()
            assertEquals(1, library.observeLibrary().first().size)

            access.revoked += id
            val revoked = scanner.scanAll().single()
            assertTrue("revoked" in revoked.error.orEmpty())

            access.revoked.clear()
            access.files.remove(id) // listing now throws
            val unreadable = scanner.scanAll().single()
            assertNotNull(unreadable.error)
            assertEquals(1, library.observeLibrary().first().size, "locations survive unreadable scans")
        }

    @Test
    fun savesDeletedOnDiskDisappearFromTheLibraryOnRescan() =
        runBlocking<Unit> {
            val id = addFolder("saves", FolderBinding.Runner("rom-runner"), f("A.srm", "B.srm"))
            scanner.scanAll()
            access.files[id] = f("A.srm")
            scanner.scanAll()
            assertEquals(listOf("A"), library.observeLibrary().first().map { it.name })
        }

    private fun admin(): GameAdmin {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "scan-test-store")
        dir.deleteRecursively()
        return GameAdmin(db, SnapshotStore(File(dir, "snaps").toPath(), "test-device"))
    }

    @Test
    fun aHiddenGameStaysHiddenThroughRescansAndWhenItsFilesChange() =
        runBlocking<Unit> {
            val id = addFolder("peanuts", FolderBinding.Runner("title-runner"), f("$titleKnown/slot.bin"))
            scanner.scanAll()
            assertEquals(listOf("switch-game"), library.observeLibrary().first().map { it.gameId })

            admin().setHidden("switch-game", true)
            assertEquals(emptyList(), library.observeLibrary().first())

            scanner.scanAll()
            access.files[id] = f("$titleKnown/slot.bin", "$titleKnown/slot2.bin") // the save changed on disk
            scanner.scanAll()
            assertEquals(emptyList(), library.observeLibrary().first(), "a rescan must not bring it back")
            assertNotNull(db.gameDao().getGame("switch-game"), "hidden is not removed")

            admin().setHidden("switch-game", false)
            assertEquals(listOf("switch-game"), library.observeLibrary().first().map { it.gameId })
        }

    @Test
    fun aHiddenGameWhoseFilesVanishedIsNotDeletedByTheRescan() =
        runBlocking<Unit> {
            val id = addFolder("peanuts", FolderBinding.Runner("title-runner"), f("$titleKnown/slot.bin"))
            scanner.scanAll()
            admin().setHidden("switch-game", true)

            access.files[id] = emptyList()
            scanner.scanAll()

            assertNotNull(db.gameDao().getGame("switch-game"), "the choice to hide survives empty scans")
        }

    @Test
    fun aPausedGameKeepsItsLocationsButIsLeftOutOfEverySyncUnit() =
        runBlocking<Unit> {
            addFolder("peanuts", FolderBinding.Runner("title-runner"), f("$titleKnown/slot.bin"))
            scanner.scanAll()
            assertEquals(
                listOf("switch-game"),
                db
                    .locationDao()
                    .registryLocations()
                    .map { it.gameId }
                    .distinct(),
            )

            admin().setSyncPaused("switch-game", true)
            scanner.scanAll() // a rescan must not resume it

            assertEquals(emptyList(), db.locationDao().registryLocations())
            assertEquals(emptyList(), db.locationDao().locationsOf(listOf("switch-game")))
            assertEquals(listOf("switch-game"), library.observeLibrary().first().map { it.gameId }, "still shown")
        }

    @Test
    fun otherFoldersMatchRegistryHintsAndPathsWithoutHintsStayUnmatched() =
        runBlocking<Unit> {
            val hintDoc =
                """{"schemaVersion":1,"version":"t","games":[{"gameId":"port","name":"Port (synthetic)","identities":{},
                "locations":[{"runner":"com.example.port","format":"fmt-p","hint":"Android/media/com.example.port/save/","files":["*.sav"]}]}]}"""
            val repo =
                RegistryRepository(
                    cacheDir.toPath(),
                    { hintDoc.byteInputStream() },
                    { _, _, _ -> FetchResult.Failed("offline") },
                )
            scanner = ScanOrchestrator(folders, library, RomHashRepository(db), access, RegistryManager(repo))
            val id = addFolder("port", FolderBinding.Other, f("slot.sav"))
            access.paths[id] = "Android/media/com.example.port/save"
            val other = addFolder("elsewhere", FolderBinding.Other, f("x.sav"))
            access.paths[other] = "Documents/misc"

            scanner.scanAll()

            val rows = library.observeLibrary().first()
            assertEquals(listOf("Port (synthetic)"), rows.map { it.name })
            assertNull(rows.firstOrNull { it.name == "x" })
        }

    @Test
    fun saveSetTotalsCoverTheRunnersIncludeGlobAndLockFilesAreRecorded() =
        runBlocking<Unit> {
            addFolder(
                "titles",
                FolderBinding.Runner("title-runner"),
                f("$titleKnown/a.bin", "$titleKnown/sub/b.bin", "$titleKnown.work/a.bin", "$titleKnown.lock"),
            )
            scanner.scanAll()

            val row = library.observeLibrary().first().single()
            assertEquals(20, row.totalBytes) // the two files in <id>/, not the work copy or the lock file
            val location = library.observeLocations(row.gameId).first().single()
            assertEquals("$titleKnown.lock", location.lockPath)
            assertEquals(false, location.lockBlocks)

            // The lock goes away: the next scan clears the flag.
            access.files[access.files.keys.single()] = f("$titleKnown/a.bin")
            scanner.scanAll()
            assertNull(
                library
                    .observeLocations(row.gameId)
                    .first()
                    .single()
                    .lockPath,
            )
        }

    @Test
    fun aFolderWhoseRunnerIsNotInTheRegistryIsAnErrorAndKeepsItsGames() =
        runBlocking<Unit> {
            val id = addFolder("titles", FolderBinding.Runner("title-runner"), f("$titleKnown/a.bin"))
            scanner.scanAll()
            assertEquals(1, library.observeLibrary().first().size)

            folders.add("content://tree/titles", "titles", FolderBinding.Runner("vanished-runner"))
            val result = scanner.scanAll().single()

            assertTrue("not in the registry" in result.error.orEmpty())
            assertEquals(1, library.observeLibrary().first().size, "games survive a missing runner profile")
            assertNotNull(folders.get(id))
        }
}

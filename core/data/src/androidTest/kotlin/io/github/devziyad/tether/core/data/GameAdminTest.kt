// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.data.entity.SteamSyncStateEntity
import io.github.devziyad.tether.core.data.entity.SyncStateEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.GameAdmin
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.ManualGame
import io.github.devziyad.tether.core.data.repo.ManualGameEdit
import io.github.devziyad.tether.core.data.repo.SnapshotsOnRemove
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.registry.scan.LocationStats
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
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic data only. `saves` stands for the user's real save folder: whatever the admin does, it must not change.
@OptIn(ExperimentalPathApi::class)
@RunWith(AndroidJUnit4::class)
class GameAdminTest {
    private lateinit var db: TetherDatabase
    private lateinit var store: SnapshotStore
    private lateinit var admin: GameAdmin
    private lateinit var library: LibraryRepository
    private lateinit var folders: FolderRepository
    private lateinit var storeDir: Path
    private lateinit var saves: Path
    private var folderId = 0L
    private var seq = 0

    @Before
    fun setUp() =
        runBlocking<Unit> {
            db = inMemoryDb()
            storeDir = Files.createTempDirectory("tether-admin-store")
            saves = Files.createTempDirectory("tether-admin-saves")
            saves.resolve("user1.dat").writeBytes(byteArrayOf(1, 2, 3))
            saves.resolve("other.dat").writeBytes(byteArrayOf(9))
            store = SnapshotStore(storeDir, "dev", clock = { 10_000L + seq }, newId = { "snap-${seq++}" })
            admin = GameAdmin(db, store)
            library = LibraryRepository(db)
            folders = FolderRepository(db)
            folderId = folders.add("content://tree/one", "Saves", FolderBinding.Other)
        }

    @After
    fun tearDown() {
        db.close()
        storeDir.deleteRecursively()
        saves.deleteRecursively()
    }

    private fun savesListing(): Map<String, List<Byte>> =
        saves.walk().filter { it.isRegularFile() }.associate { it.name to it.readBytes().toList() }

    private suspend fun manualGame(
        name: String = "PC port",
        key: String = "k1",
    ): String {
        val game = ManualGame(name, "sub", listOf("user?.dat"), "unknown", "manual", LocationStats(3, 1, 5))
        return library.addManualGame(folderId, game, key)
    }

    private fun snapshotOf(gameId: String) =
        store.create(
            InMemorySaveTree(mapOf("user1.dat" to byteArrayOf(1))),
            gameId,
            "unknown",
            SnapshotReason.MANUAL,
            null,
        )

    private suspend fun indexed(gameId: String) {
        val m = snapshotOf(gameId)
        db.snapshotDao().insert(
            io.github.devziyad.tether.core.data.entity.SnapshotEntity(
                m.snapshotId,
                gameId,
                null,
                m.format,
                m.createdAt,
                m.reason,
                m.setHash,
                m.files.size,
                m.totalBytes,
            ),
        )
    }

    private suspend fun linkToSteam(gameId: String) {
        db.steamDao().putGame(SteamGameEntity(gameId, 367520, cloudSync = true, presence = false, "root/", "user?.dat"))
        db.steamDao().putSyncState(SteamSyncStateEntity(gameId, 3, "hash", 9, "ok"))
        db.syncStateDao().upsert(SyncStateEntity(gameId, "unknown", "s1", "h1", 9, "ok"))
    }

    @Test
    fun aHiddenGameLeavesTheLibraryAndStaysHiddenAfterAnotherScan() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(matched("Beta", "beta"), unmatched("Alpha")))
            admin.setHidden("beta", true)
            assertEquals(listOf("Alpha"), library.observeLibrary().first().map { it.name })

            library.applyScan(folderId, listOf(matched("Beta", "beta"), unmatched("Alpha")))
            assertEquals(listOf("Alpha"), library.observeLibrary().first().map { it.name })
            // Even if the scan stops seeing it, the choice is not forgotten.
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            library.applyScan(folderId, listOf(matched("Beta", "beta"), unmatched("Alpha")))
            assertEquals(listOf("Alpha"), library.observeLibrary().first().map { it.name })
            assertEquals(listOf("beta"), admin.observeManaged().first().map { it.gameId })

            admin.setHidden("beta", false)
            assertEquals(listOf("Alpha", "Profile beta"), library.observeLibrary().first().map { it.name })
            assertTrue(admin.observeManaged().first().isEmpty())
        }

    @Test
    fun aPausedGameHasNoSyncLocationsAndResumesWhenAsked() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(matched("Beta", "beta")))
            assertEquals(1, db.locationDao().registryLocations().size)
            admin.setSyncPaused("beta", true)
            assertTrue(db.locationDao().registryLocations().isEmpty())
            assertTrue(db.locationDao().locationsOf(listOf("beta")).isEmpty())
            // Paused is not hidden: the game is still in the library, with its files and snapshots.
            assertEquals(1, library.observeLibrary().first().size)
            admin.setSyncPaused("beta", false)
            assertEquals(1, db.locationDao().registryLocations().size)
        }

    @Test
    fun removingAManualGameKeepsItsSnapshotsAndNeverTouchesTheSaveFiles() =
        runBlocking<Unit> {
            val id = manualGame()
            indexed(id)
            linkToSteam(id)
            val before = savesListing()

            assertNull(admin.removeManual(id, SnapshotsOnRemove.KEEP))

            assertEquals(before, savesListing())
            assertTrue(library.observeLibrary().first().isEmpty())
            assertTrue(db.locationDao().locationsFor(id).isEmpty())
            assertNull(db.steamDao().game(id))
            assertNull(db.steamDao().syncState(id))
            assertNull(db.syncStateDao().get(id, "unknown"))
            assertTrue(db.locationDao().locationsOf(listOf(id)).isEmpty())
            assertEquals(1, store.list(id).size)
            assertEquals(1, db.snapshotDao().idsForGame(id).size)
            val managed = admin.observeManaged().first().single()
            assertTrue(managed.hidden && managed.locationCount == 0 && managed.snapshotCount == 1)
            // A rescan does not bring it back.
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            assertEquals(listOf("Alpha"), library.observeLibrary().first().map { it.name })
        }

    @Test
    fun removingAManualGameWithNoSnapshotsLeavesNothingBehind() =
        runBlocking<Unit> {
            val id = manualGame()
            assertNull(admin.removeManual(id, SnapshotsOnRemove.KEEP))
            assertNull(db.gameDao().getGame(id))
            assertTrue(admin.observeManaged().first().isEmpty())
        }

    @Test
    fun removingAManualGameCanDiscardItsSnapshotsToo() =
        runBlocking<Unit> {
            val id = manualGame()
            indexed(id)
            val before = savesListing()

            assertNull(admin.removeManual(id, SnapshotsOnRemove.DISCARD))

            assertEquals(before, savesListing())
            assertNull(db.gameDao().getGame(id))
            assertTrue(store.list(id).isEmpty())
            assertTrue(admin.observeManaged().first().isEmpty())
        }

    @Test
    fun onlyAHandAddedGameCanBeRemoved() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(matched("Beta", "beta"), unmatched("Alpha")))
            val alpha =
                library
                    .observeLibrary()
                    .first()
                    .first { it.name == "Alpha" }
                    .gameId
            for (id in listOf("beta", alpha, "missing")) {
                assertNotNull(admin.removeManual(id, SnapshotsOnRemove.DISCARD))
            }
            assertEquals(2, library.observeLibrary().first().size)
            assertEquals(1, db.locationDao().locationsFor("beta").size)
            assertEquals(1, db.locationDao().locationsFor(alpha).size)
        }

    @Test
    fun forgetDeletesARemovedGamesKeptSnapshotsButNotAGameThatStillHasALocation() =
        runBlocking<Unit> {
            val live = manualGame("Live", "live")
            assertNotNull(admin.forget(live))
            assertNotNull(db.gameDao().getGame(live))

            val gone = manualGame("Gone", "gone")
            indexed(gone)
            admin.removeManual(gone, SnapshotsOnRemove.KEEP)
            assertNull(admin.forget(gone))
            assertNull(db.gameDao().getGame(gone))
            assertTrue(store.list(gone).isEmpty())
        }

    @Test
    fun renamingKeepsTheSyncBaseButMovingForgetsItAndSwitchesSteamOff() =
        runBlocking<Unit> {
            val id = manualGame()
            linkToSteam(id)
            val before = savesListing()
            val stats = LocationStats(10, 2, 8)

            assertNull(admin.editManual(id, ManualGameEdit("Renamed", folderId, "sub", listOf("user?.dat"), stats)))
            assertEquals("Renamed", db.gameDao().getGame(id)?.name)
            assertNotNull(db.steamDao().syncState(id))
            assertTrue(db.steamDao().game(id)?.cloudSync == true)

            assertNull(admin.editManual(id, ManualGameEdit("Renamed", folderId, "other", listOf("*.dat"), stats)))
            val location = db.locationDao().locationsFor(id).single()
            assertEquals("other", location.rootPath)
            assertEquals(listOf("*.dat"), location.patterns)
            assertEquals(2, location.fileCount)
            assertNull(db.steamDao().syncState(id))
            assertNull(db.syncStateDao().get(id, "unknown"))
            val steam = assertNotNull(db.steamDao().game(id))
            assertFalse(steam.cloudSync)
            assertEquals(367520L, steam.appId)
            assertEquals("root/", steam.cloudRoot)
            assertEquals(before, savesListing())
        }

    @Test
    fun savingADifferentSteamLinkForgetsTheBaseAndSwitchesSyncAndPresenceOff() =
        runBlocking<Unit> {
            val id = manualGame()
            linkToSteam(id) // sync on, a base saved
            db.steamDao().putGame(SteamGameEntity(id, 367520, cloudSync = true, presence = true, "root/", "user?.dat"))
            val other = manualGame("Other game", "k2")
            linkToSteam(other)
            val before = savesListing()

            admin.relinkSteam(id, 12345L, "new/root/", listOf("slot?.sav", "extra.dat"))

            val steam = assertNotNull(db.steamDao().game(id))
            assertEquals(12345L, steam.appId)
            assertEquals("new/root/", steam.cloudRoot)
            assertEquals("slot?.sav\nextra.dat", steam.cloudFiles)
            assertFalse(steam.cloudSync, "the user turns sync on again, on purpose")
            assertFalse(steam.presence)
            assertNull(db.steamDao().syncState(id), "the old base no longer describes the new remote")
            // Another game's link and base are untouched, and so are the files on the device.
            assertTrue(db.steamDao().game(other)?.cloudSync == true)
            assertNotNull(db.steamDao().syncState(other))
            assertEquals(before, savesListing())
        }

    @Test
    fun anEditThatMatchesNothingOrIsIncompleteChangesNothing() =
        runBlocking<Unit> {
            val id = manualGame()
            val none = LocationStats(0, 0, null)
            val some = LocationStats(1, 1, 1)
            assertNotNull(admin.editManual(id, ManualGameEdit("X", folderId, "nowhere", listOf("*.dat"), none)))
            assertNotNull(admin.editManual(id, ManualGameEdit(" ", folderId, "sub", listOf("*.dat"), some)))
            assertNotNull(admin.editManual(id, ManualGameEdit("X", folderId, "sub", emptyList(), some)))
            assertEquals("PC port", db.gameDao().getGame(id)?.name)
            assertEquals(
                "sub",
                db
                    .locationDao()
                    .locationsFor(id)
                    .single()
                    .rootPath,
            )
        }

    @Test
    fun renamingAndRebindingAFolderChangesOnlyItsRecord() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            folders.rename(folderId, "  Handheld saves ")
            folders.rebind(folderId, FolderBinding.Roms)
            val folder = assertNotNull(folders.get(folderId))
            assertEquals("Handheld saves", folder.displayName)
            assertEquals(FolderBinding.Roms, folder.binding)
            assertEquals(1, db.locationDao().locationsInFolder(folderId).size)
            folders.rename(folderId, "   ")
            assertEquals("Handheld saves", folders.get(folderId)?.displayName)
        }
}

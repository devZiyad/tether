// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SnapshotEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.ManualGame
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.registry.scan.LocationStats
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class LibraryRepositoryTest {
    private lateinit var db: TetherDatabase
    private lateinit var folders: FolderRepository
    private lateinit var library: LibraryRepository
    private var folderId = 0L
    private var now = 1_000L

    @Before
    fun setUp() =
        runBlocking<Unit> {
            db = inMemoryDb()
            folders = FolderRepository(db) { now }
            library = LibraryRepository(db) { now++ }
            folderId = folders.add("content://tree/one", "Saves", FolderBinding.Runner("example-runner"))
        }

    @After
    fun tearDown() = db.close()

    private suspend fun snapshot(
        id: String,
        gameId: String,
        locationId: Long?,
    ) = db.snapshotDao().insert(
        SnapshotEntity(id, gameId, locationId, "f", now++, SnapshotReason.MANUAL, "h", 1, 1),
    )

    @Test
    fun scanCreatesGamesLocationsAndIsIdempotent() =
        runBlocking<Unit> {
            val scan = listOf(unmatched("Alpha"), matched("Beta", "beta"))
            val first = library.applyScan(folderId, scan)
            assertEquals(2, first.locationsAdded)
            val second = library.applyScan(folderId, scan)
            assertEquals(0, second.locationsAdded)
            assertEquals(2, second.locationsUpdated)

            val rows = library.observeLibrary().first()
            assertEquals(listOf("Alpha", "Profile beta"), rows.map { it.name })
            assertEquals(100, rows.first().totalBytes)
            assertEquals(7, rows.last().lastModified)
            val alphaId = rows.first().gameId
            assertTrue(alphaId.startsWith("local:"))
            assertEquals(GameOrigin.LOCAL, db.gameDao().getGame(alphaId)?.origin)
            assertEquals(GameOrigin.REGISTRY, db.gameDao().getGame("beta")?.origin)
            assertEquals(1, library.observeIdentities("beta").first().size)
            assertNotNull(folders.get(folderId)?.lastScanAt)
        }

    @Test
    fun localGameIdIsStableAcrossRescans() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            val id1 =
                library
                    .observeLibrary()
                    .first()
                    .single()
                    .gameId
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            assertEquals(
                id1,
                library
                    .observeLibrary()
                    .first()
                    .single()
                    .gameId,
            )
        }

    @Test
    fun locationThatLaterMatchesTheRegistryMovesWithItsSnapshots() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            val localId =
                library
                    .observeLibrary()
                    .first()
                    .single()
                    .gameId
            val locId =
                library
                    .observeLocations(localId)
                    .first()
                    .single()
                    .id
            snapshot("s1", localId, locId)

            library.applyScan(folderId, listOf(matched("Alpha", "alpha")))

            val rows = library.observeLibrary().first()
            assertEquals(listOf("alpha"), rows.map { it.gameId }) // the empty local game is gone
            assertEquals(1, rows.single().snapshotCount)
            assertEquals("alpha", db.snapshotDao().get("s1")?.gameId)
            assertEquals(
                locId,
                library
                    .observeLocations("alpha")
                    .first()
                    .single()
                    .id,
            )
        }

    @Test
    fun vanishedLocationsAreRemovedButTheirSnapshotsSurvive() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(unmatched("Alpha"), unmatched("Beta")))
            val alpha = library.observeLibrary().first().first()
            val locId =
                library
                    .observeLocations(alpha.gameId)
                    .first()
                    .single()
                    .id
            snapshot("s1", alpha.gameId, locId)

            val result = library.applyScan(folderId, listOf(unmatched("Beta")))

            assertEquals(1, result.locationsRemoved)
            assertEquals(0, result.gamesRemoved) // Alpha keeps a snapshot, so the game stays
            val kept = db.snapshotDao().get("s1")
            assertNotNull(kept)
            assertNull(kept.locationId)
            assertEquals(2, library.observeLibrary().first().size)
        }

    @Test
    fun gamesWithoutLocationsOrSnapshotsAreDeleted() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            val result = library.applyScan(folderId, emptyList())
            assertEquals(1, result.gamesRemoved)
            assertEquals(0, library.observeLibrary().first().size)
        }

    @Test
    fun removingAFolderKeepsGamesThatHaveSnapshots() =
        runBlocking<Unit> {
            library.applyScan(folderId, listOf(unmatched("Alpha"), unmatched("Beta")))
            val alpha = library.observeLibrary().first().first()
            snapshot(
                "s1",
                alpha.gameId,
                library
                    .observeLocations(alpha.gameId)
                    .first()
                    .single()
                    .id,
            )

            folders.remove(folderId)

            assertEquals(listOf(alpha.gameId), library.observeLibrary().first().map { it.gameId })
            assertNull(db.snapshotDao().get("s1")?.locationId)
            assertEquals(emptyList(), folders.getAll())
        }

    @Test
    fun manualLocationsSurviveScansAndGetStatsRefreshed() =
        runBlocking<Unit> {
            val id =
                library.addManualGame(
                    folderId,
                    ManualGame("My game", "dir", listOf("*.sav"), "fmt", "com.x", LocationStats(5, 1, 3)),
                    "k1",
                )
            library.applyScan(folderId, emptyList())
            val loc = library.manualLocationsIn(folderId).single()
            assertEquals(LocationOrigin.MANUAL, loc.origin)
            library.updateStats(loc.id, LocationStats(50, 2, 9))
            assertEquals(
                50,
                library
                    .observeLibrary()
                    .first()
                    .single { it.gameId == id }
                    .totalBytes,
            )
        }

    @Test
    fun addingTheSameFolderTwiceReturnsTheSameFolder() =
        runBlocking<Unit> {
            val again = folders.add("content://tree/one", "Renamed", FolderBinding.Other)
            assertEquals(folderId, again)
            assertEquals(FolderBinding.Other, folders.get(folderId)?.binding)
            assertEquals(1, folders.getAll().size)
        }

    @Test
    fun identicalLocationKeysInDifferentFoldersDoNotCollide() =
        runBlocking<Unit> {
            val other = folders.add("content://tree/two", "Other", FolderBinding.Runner("example-runner"))
            library.applyScan(folderId, listOf(unmatched("Alpha")))
            library.applyScan(other, listOf(unmatched("Alpha")))
            assertEquals(2, library.observeLibrary().first().size) // separate local games per folder
        }
}

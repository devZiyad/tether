// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.backend.steam.CloudMapping
import io.github.devziyad.tether.backend.steam.NearMatch
import io.github.devziyad.tether.backend.steam.NearMatches
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.scan.FolderAccess
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull

// Synthetic game, folder and file names only.
@RunWith(AndroidJUnit4::class)
class UnfilteredFileNamesTest {
    private lateinit var db: TetherDatabase
    private val revoked = HashSet<Long>()
    private val content =
        mapOf(
            "user1.dat" to ByteArray(4),
            "user1 (1).dat" to ByteArray(4),
            "notes.txt" to ByteArray(1),
        )

    private val access =
        object : FolderAccess {
            override fun isAccessible(folder: GrantedFolderEntity) = folder.id !in revoked

            override fun volumePath(folder: GrantedFolderEntity): String? = null

            override fun list(folder: GrantedFolderEntity): List<SaveFile> = error("not used")

            override fun openRead(
                folder: GrantedFolderEntity,
                path: String,
            ): InputStream = error("not used")

            override fun tree(
                folder: GrantedFolderEntity,
                rootPath: String,
            ): SaveTree = InMemorySaveTree(content)
        }

    private var folderId = 0L

    @Before
    fun setUp() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            db.gameDao().insertGame(GameEntity("example-game", "Example Game", GameOrigin.LOCAL, 1))
            folderId =
                db.folderDao().insert(GrantedFolderEntity(0, "content://example/tree", "Bridge", FolderBinding.Roms, 1))
            db.locationDao().insertLocation(
                SaveLocationEntity(
                    gameId = "example-game",
                    folderId = folderId,
                    locationKey = "bridge",
                    rootPath = "",
                    runner = "example-runner",
                    core = null,
                    format = "steam-example",
                    patterns = listOf("user?.dat"),
                    origin = LocationOrigin.MANUAL,
                ),
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun listsEveryFileEvenThoseTheLocationPatternsHide() =
        runBlocking {
            val names = UnfilteredFileNames(db, access).of(GameKey("example-game", "steam-example"))
            assertEquals(listOf("notes.txt", "user1 (1).dat", "user1.dat"), names?.sorted())
        }

    @Test
    fun feedingTheListToTheDetectorFindsTheRenamedSaveOnly() =
        runBlocking {
            val names = UnfilteredFileNames(db, access).of(GameKey("example-game", "steam-example")).orEmpty()
            val found = NearMatches.find(names, CloudMapping("%Example%Studio/Game/", listOf("user?.dat")))
            assertEquals(listOf(NearMatch("user1 (1).dat", "user1.dat")), found)
        }

    @Test
    fun aFolderThatIsNoLongerGrantedGivesNull() =
        runBlocking {
            revoked += folderId
            assertNull(UnfilteredFileNames(db, access).of(GameKey("example-game", "steam-example")))
        }

    @Test
    fun aLocationInAnotherFormatIsNotUsed() =
        runBlocking {
            assertNull(UnfilteredFileNames(db, access).of(GameKey("example-game", "other-format")))
        }
}

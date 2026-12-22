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
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.scan.FolderAccess
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream
import kotlin.test.assertTrue

// Synthetic games only.
@RunWith(AndroidJUnit4::class)
class NothingSyncedTest {
    private lateinit var db: TetherDatabase
    private var accessible = true
    private var server = true
    private var steam = false

    private val access =
        object : FolderAccess {
            override fun isAccessible(folder: GrantedFolderEntity) = accessible

            override fun volumePath(folder: GrantedFolderEntity): String? = null

            override fun list(folder: GrantedFolderEntity): List<SaveFile> = error("not used")

            override fun openRead(
                folder: GrantedFolderEntity,
                path: String,
            ): InputStream = error("not used")

            override fun tree(
                folder: GrantedFolderEntity,
                rootPath: String,
            ): SaveTree = error("not used")
        }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun addGame(
        id: String,
        origin: GameOrigin,
    ) {
        db.gameDao().insertGame(GameEntity(id, id, origin, 1))
        val folder =
            db.folderDao().insert(GrantedFolderEntity(0, "content://example/$id", "Saves", FolderBinding.Other, 1))
        db.locationDao().insertLocation(
            SaveLocationEntity(
                gameId = id,
                folderId = folder,
                locationKey = id,
                rootPath = "",
                runner = "example-runner",
                core = null,
                format = "fmt",
                patterns = listOf("*.sav"),
                origin = LocationOrigin.MANUAL,
            ),
        )
    }

    private fun says(
        text: String,
        gameId: String,
    ) {
        val reason = runBlocking { NothingSynced(db, access, { server }, { steam }).reasonFor(gameId) }
        assertTrue(text in reason, "expected \"$text\" in: $reason")
    }

    @Test
    fun theMessageNamesTheRealReason() =
        runBlocking<Unit> {
            addGame("listed", GameOrigin.REGISTRY)
            addGame("by-hand", GameOrigin.LOCAL)

            says("Sync log", "listed") // everything is set up, so the sync itself failed
            says("not in Tether's game list", "by-hand")
            db.steamDao().putGame(SteamGameEntity("by-hand", 1, true, false, "%Example%/", "*.sav"))
            says("signed in to Steam", "by-hand")

            server = false
            says("no server", "listed")
            accessible = false
            says("no access", "listed")
            db.gameDao().setSyncPaused("listed", true)
            says("paused", "listed")
        }
}

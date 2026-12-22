// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.backend.steam.NearMatch
import io.github.devziyad.tether.backend.steam.SteamAuthPort
import io.github.devziyad.tether.backend.steam.SteamCloudPort
import io.github.devziyad.tether.backend.steam.SteamOwnership
import io.github.devziyad.tether.backend.steam.SteamPresencePort
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.scan.FolderAccess
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import javax.crypto.KeyGenerator
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The real [SteamSyncPorts.nearMatches] over the real [AppSyncPorts] and an in-memory database, with only the folder
 * and Steam faked: a manually linked game's folder holds a save the file picker renamed. Synthetic names only.
 */
@RunWith(AndroidJUnit4::class)
class SteamSyncPortsNearMatchTest {
    private lateinit var db: TetherDatabase
    private lateinit var dir: File
    private lateinit var ports: SteamSyncPorts
    private var files = mapOf("user1.dat" to ByteArray(4), "user1 (1).dat" to ByteArray(4), "notes.txt" to ByteArray(1))

    private val access =
        object : FolderAccess {
            override fun isAccessible(folder: GrantedFolderEntity) = true

            override fun volumePath(folder: GrantedFolderEntity): String? = null

            override fun list(folder: GrantedFolderEntity): List<SaveFile> = error("not used")

            override fun openRead(
                folder: GrantedFolderEntity,
                path: String,
            ): InputStream = error("not used")

            override fun tree(
                folder: GrantedFolderEntity,
                rootPath: String,
            ): SaveTree = InMemorySaveTree(files)
        }

    /** Nobody is signed in: every Steam call answers "not available", which `nearMatches` must not need. */
    private val noSteam =
        object : SteamServices {
            override val auth: SteamAuthPort get() = error("not used")

            override suspend fun cloud(): SteamCloudPort? = null

            override suspend fun ownership(): SteamOwnership? = null

            override suspend fun presence(): SteamPresencePort? = null
        }

    @Before
    fun setUp() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
            dir = File(context.cacheDir, "near-match-test").also { it.deleteRecursively() }
            val store = SnapshotStore(File(dir, "snapshots").toPath(), "device-1")
            val registry =
                RegistryManager(
                    RegistryRepository(
                        File(dir, "registry").toPath(),
                        { """{"schemaVersion":1,"version":"t","games":[]}""".byteInputStream() },
                        { _, _, _ -> FetchResult.Failed("offline") },
                    ),
                )
            val guard = FakeGuard(dir).guard
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val app =
                AppSyncPorts(
                    db,
                    access,
                    store,
                    SnapshotService(db, store),
                    SyncSettingsStore(context, SecretCipher { key }) { "device-1" },
                    BackendFactory(),
                    guard,
                    RestoreRecovery(db, store, SnapshotService(db, store), access, guard, Mutex()),
                    WaitingSaves(context, { _, _ -> error("not used") }, { error("not used") }),
                )
            ports = SteamSyncPorts(app, db, store, registry, noSteam)
            db.gameDao().insertGame(GameEntity("example-game", "Example Game", GameOrigin.LOCAL, 1))
            val folder =
                db.folderDao().insert(GrantedFolderEntity(0, "content://example/tree", "Bridge", FolderBinding.Roms, 1))
            db.locationDao().insertLocation(
                SaveLocationEntity(
                    gameId = "example-game",
                    folderId = folder,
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
        dir.deleteRecursively()
    }

    private suspend fun link() =
        db.steamDao().putGame(
            SteamGameEntity("example-game", 12345, false, false, "%Example%Studio/Game/", "user?.dat"),
        )

    @Test
    fun aLinkedGameWithARenamedSaveIsReported() =
        runBlocking {
            link()
            assertEquals(listOf(NearMatch("user1 (1).dat", "user1.dat")), ports.nearMatches("example-game"))
        }

    @Test
    fun aLinkedGameWithOnlyProperNamesHasNone() =
        runBlocking {
            link()
            files = mapOf("user1.dat" to ByteArray(4), "notes.txt" to ByteArray(1))
            assertTrue(ports.nearMatches("example-game").isEmpty())
        }

    @Test
    fun aGameThatIsNotLinkedToSteamHasNone() =
        runBlocking {
            assertTrue(ports.nearMatches("example-game").isEmpty())
        }
}

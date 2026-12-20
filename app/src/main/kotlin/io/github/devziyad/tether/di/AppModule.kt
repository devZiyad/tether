// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.di

import android.content.ContentResolver
import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.addTetherMigrations
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.RomHashRepository
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.registry.OkHttpRegistryFetcher
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.saf.SafFolders
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.data.AppSettings
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.DeviceId
import io.github.devziyad.tether.data.KeystoreKey
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.SafFolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun database(
        @ApplicationContext context: Context,
    ): TetherDatabase =
        Room
            .databaseBuilder(context, TetherDatabase::class.java, "tether.db")
            .addTetherMigrations() // never destructive: the database holds the snapshot index
            .build()

    @Provides
    @Singleton
    fun folderRepository(db: TetherDatabase) = FolderRepository(db)

    @Provides
    @Singleton
    fun libraryRepository(db: TetherDatabase) = LibraryRepository(db)

    @Provides
    @Singleton
    fun romHashRepository(db: TetherDatabase) = RomHashRepository(db)

    @Provides
    @Singleton
    fun snapshotStore(
        @ApplicationContext context: Context,
    ) = SnapshotStore(File(context.filesDir, "snapshots").toPath(), DeviceId.get(context))

    @Provides
    @Singleton
    fun snapshotService(
        db: TetherDatabase,
        store: SnapshotStore,
    ) = SnapshotService(db, store)

    @Provides
    @Singleton
    fun registryManager(
        @ApplicationContext context: Context,
    ) = RegistryManager(
        RegistryRepository(
            cacheDir = File(context.filesDir, "registry").toPath(),
            bundled = { context.assets.open("registry.json") },
            fetcher = OkHttpRegistryFetcher(),
        ),
    )

    @Provides
    @Singleton
    fun scanOrchestrator(
        folders: FolderRepository,
        library: LibraryRepository,
        romHashes: RomHashRepository,
        access: FolderAccess,
        registry: RegistryManager,
    ) = ScanOrchestrator(folders, library, romHashes, access, registry)

    @Provides
    @Singleton
    fun settings(
        @ApplicationContext context: Context,
    ) = AppSettings(context)

    @Provides
    @Singleton
    fun syncSettingsStore(
        @ApplicationContext context: Context,
    ) = SyncSettingsStore(context, SecretCipher { KeystoreKey.get() }) { DeviceId.get(context) }

    @Provides
    @Singleton
    fun backendFactory() = BackendFactory()

    @Provides
    fun contentResolver(
        @ApplicationContext context: Context,
    ): ContentResolver = context.contentResolver

    @Provides
    @Singleton
    fun safFolders(resolver: ContentResolver) = SafFolders(resolver)

    @Provides
    @Singleton
    fun folderAccess(
        resolver: ContentResolver,
        folders: SafFolders,
    ): FolderAccess = SafFolderAccess(resolver, folders)
}

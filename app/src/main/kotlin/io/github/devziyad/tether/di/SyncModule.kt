// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.devziyad.tether.backend.steam.JavaSteamServices
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.session.SessionListener
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.CompositeSyncer
import io.github.devziyad.tether.core.sync.LaunchCooldown
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.DeviceId
import io.github.devziyad.tether.data.KeystoreKey
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.data.SteamVault
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.launch.LaunchPlanner
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.sync.ActiveRunners
import io.github.devziyad.tether.sync.AppSyncPorts
import io.github.devziyad.tether.sync.ConflictDetails
import io.github.devziyad.tether.sync.NewerSaveNotifier
import io.github.devziyad.tether.sync.NothingSynced
import io.github.devziyad.tether.sync.PlayRequests
import io.github.devziyad.tether.sync.RestoreRecovery
import io.github.devziyad.tether.sync.SaveGuard
import io.github.devziyad.tether.sync.SessionEffects
import io.github.devziyad.tether.sync.SessionPresence
import io.github.devziyad.tether.sync.SessionSyncListener
import io.github.devziyad.tether.sync.SteamSessionPresence
import io.github.devziyad.tether.sync.SteamSyncPorts
import io.github.devziyad.tether.sync.SyncWorker
import io.github.devziyad.tether.sync.WaitingSaves
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import javax.inject.Singleton

/** Wiring for sync and session detection (Phase 2). */
@Module
@InstallIn(SingletonComponent::class)
object SyncModule {
    @Provides
    @Singleton
    fun syncSettingsStore(
        @ApplicationContext context: Context,
    ) = SyncSettingsStore(context, SecretCipher { KeystoreKey.get() }) { DeviceId.get(context) }

    @Provides
    @Singleton
    fun backendFactory() = BackendFactory()

    @Provides
    @Singleton
    fun activeRunners() = ActiveRunners()

    @Provides
    @Singleton
    @Suppress("LongParameterList") // plain wiring
    fun syncPorts(
        db: TetherDatabase,
        access: FolderAccess,
        store: SnapshotStore,
        snapshots: SnapshotService,
        settings: SyncSettingsStore,
        factory: BackendFactory,
        guard: SaveGuard,
        recovery: RestoreRecovery,
        notifier: NewerSaveNotifier,
        @ApplicationContext context: Context,
    ): AppSyncPorts {
        val waiting =
            WaitingSaves(context, { id, name -> notifier.show(id, name, gameIsOpen = false) }, notifier::cancel)
        return AppSyncPorts(db, access, store, snapshots, settings, factory, guard, recovery, waiting)
    }

    @Provides
    fun nothingSynced(
        db: TetherDatabase,
        access: FolderAccess,
        settings: SyncSettingsStore,
        vault: SteamVault,
    ) = NothingSynced(db, access, { settings.load() != null }, { vault.load() != null })

    @Provides
    fun conflictDetails(ports: AppSyncPorts) = ConflictDetails(ports)

    @Provides
    fun launchPlanner(
        @ApplicationContext context: Context,
        db: TetherDatabase,
        registry: RegistryManager,
    ) = LaunchPlanner(context, db, registry)

    @Provides
    @Singleton
    fun steamVault(
        @ApplicationContext context: Context,
        db: TetherDatabase,
    ) = SteamVault(context, SecretCipher { KeystoreKey.get() }, db.steamDao())

    /**
     * The JavaSteam adapter. It connects to Steam only when the user signs in on the Steam screen, or when a game the
     * user switched on for Steam syncs or reports presence; with nobody signed in every call returns null.
     */
    @Provides
    @Singleton
    fun steamServices(vault: SteamVault): SteamServices = JavaSteamServices(vault, vault)

    @Provides
    @Singleton
    fun steamSyncPorts(
        app: AppSyncPorts,
        db: TetherDatabase,
        store: SnapshotStore,
        registry: RegistryManager,
        services: SteamServices,
    ) = SteamSyncPorts(app, db, store, registry, services)

    /**
     * One coordinator per remote: the WebDAV server first, then Steam Cloud for the games switched on for it. Only
     * Steam has the launch cool-down: there every sync is a logon, and other apps can ask for "before launch" syncs.
     */
    @Provides
    @Singleton
    fun syncer(
        ports: AppSyncPorts,
        steam: SteamSyncPorts,
        lock: Mutex,
    ): Syncer =
        CompositeSyncer(
            listOf(SyncCoordinator(ports, lock), LaunchCooldown(SyncCoordinator(steam, lock), steam::units)),
        )

    // A Hilt provider: each parameter is one injected dependency, there is nothing to group.
    @Suppress("LongParameterList")
    @Provides
    @Singleton
    fun sessionListener(
        @ApplicationContext context: Context,
        ports: AppSyncPorts,
        coordinator: Syncer,
        active: ActiveRunners,
        db: TetherDatabase,
        presence: SessionPresence,
        notifier: NewerSaveNotifier,
    ): SessionListener =
        SessionSyncListener(
            ports::hashes,
            coordinator,
            active,
            db,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            object : SessionEffects {
                override fun retryWhenOnline() = SyncWorker.retryWhenOnline(context)

                override fun newerSaveOnServer(games: List<SyncUnit>) =
                    games.forEach { notifier.show(it.game.gameId, it.name, gameIsOpen = true) }
            },
            presence,
        )

    @Provides
    @Singleton
    fun playRequests() = PlayRequests()

    @Provides
    @Singleton
    fun sessionPresence(
        services: SteamServices,
        db: TetherDatabase,
        ports: AppSyncPorts,
        requests: PlayRequests,
    ): SessionPresence =
        SteamSessionPresence(
            services,
            db,
            { runnerId ->
                ports
                    .units()
                    .filter { it.runner == runnerId }
                    .map { it.game.gameId }
                    .toSet()
            },
            requests,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
}

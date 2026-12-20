// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.session.SessionListener
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.DeviceId
import io.github.devziyad.tether.data.KeystoreKey
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.launch.LaunchPlanner
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.session.ForegroundProbe
import io.github.devziyad.tether.session.UsageStatsSource
import io.github.devziyad.tether.sync.ActiveRunners
import io.github.devziyad.tether.sync.AppSyncPorts
import io.github.devziyad.tether.sync.ConflictDetails
import io.github.devziyad.tether.sync.NewerSaveNotifier
import io.github.devziyad.tether.sync.SessionSyncListener
import io.github.devziyad.tether.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    fun foregroundProbe(
        @ApplicationContext context: Context,
        registry: RegistryManager,
    ) = ForegroundProbe(registry, { packages -> UsageStatsSource(context, packages) })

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
        active: ActiveRunners,
        probe: ForegroundProbe,
    ) = AppSyncPorts(db, access, store, snapshots, settings, factory, active, probe)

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
    fun syncCoordinator(ports: AppSyncPorts) = SyncCoordinator(ports)

    @Provides
    @Singleton
    fun sessionListener(
        @ApplicationContext context: Context,
        ports: AppSyncPorts,
        coordinator: SyncCoordinator,
        active: ActiveRunners,
        db: TetherDatabase,
    ): SessionListener =
        SessionSyncListener(
            ports::hashes,
            coordinator,
            active,
            db,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            NewerSaveNotifier(context) { SyncWorker.retryWhenOnline(context) },
        )
}

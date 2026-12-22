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
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.session.ForegroundProbe
import io.github.devziyad.tether.session.UsageStatsSource
import io.github.devziyad.tether.sync.ActiveRunners
import io.github.devziyad.tether.sync.NewerSaveNotifier
import io.github.devziyad.tether.sync.RestoreRecovery
import io.github.devziyad.tether.sync.SaveGuard
import kotlinx.coroutines.sync.Mutex
import javax.inject.Singleton

/** What decides whether a save on this device may be replaced, and repairs an interrupted restore (ADR 0008). */
@Module
@InstallIn(SingletonComponent::class)
object SaveSafetyModule {
    /** Held by everything that writes save files: both sync coordinators, restores and repairs. */
    @Provides
    @Singleton
    fun saveLock() = Mutex()

    @Provides
    @Singleton
    fun foregroundProbe(
        @ApplicationContext context: Context,
        registry: RegistryManager,
    ) = ForegroundProbe(registry, { packages -> UsageStatsSource(context, packages) })

    @Provides
    @Singleton
    fun saveGuard(
        active: ActiveRunners,
        probe: ForegroundProbe,
    ) = SaveGuard(active, probe)

    @Provides
    @Singleton
    @Suppress("LongParameterList") // plain wiring
    fun restoreRecovery(
        db: TetherDatabase,
        store: SnapshotStore,
        snapshots: SnapshotService,
        access: FolderAccess,
        guard: SaveGuard,
        lock: Mutex,
    ) = RestoreRecovery(db, store, snapshots, access, guard, lock)

    @Provides
    fun newerSaveNotifier(
        @ApplicationContext context: Context,
    ) = NewerSaveNotifier(context)
}

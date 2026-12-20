// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.devziyad.tether.core.session.SessionListener
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.DeviceId
import io.github.devziyad.tether.data.KeystoreKey
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.session.NoOpSessionListener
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
    fun sessionListener(): SessionListener = NoOpSessionListener
}

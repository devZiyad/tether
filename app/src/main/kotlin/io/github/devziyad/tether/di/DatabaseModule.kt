// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.devziyad.tether.core.data.TetherDatabase
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): TetherDatabase = Room.databaseBuilder(context, TetherDatabase::class.java, "tether.db").build()
}

// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

/** User-visible settings (DataStore). */
class AppSettings(
    private val context: Context,
) {
    private val gridKey = booleanPreferencesKey("library_grid")
    private val registryUrlKey = stringPreferencesKey("registry_url")

    private val sessionKey = booleanPreferencesKey("session_detection")

    val libraryGrid: Flow<Boolean> = context.dataStore.data.map { it[gridKey] ?: false }

    /** Whether the user turned on play-session detection (it also needs usage access). Off by default. */
    val sessionDetection: Flow<Boolean> = context.dataStore.data.map { it[sessionKey] ?: false }

    suspend fun setSessionDetection(on: Boolean) {
        context.dataStore.edit { it[sessionKey] = on }
    }

    val registryUrl: Flow<String> = context.dataStore.data.map { it[registryUrlKey] ?: DEFAULT_REGISTRY_URL }

    suspend fun setLibraryGrid(grid: Boolean) {
        context.dataStore.edit { it[gridKey] = grid }
    }

    suspend fun setRegistryUrl(url: String) {
        context.dataStore.edit { it[registryUrlKey] = url.trim() }
    }

    companion object {
        /** Latest release artifact of the community registry repo (exists once the registry publishes a release). */
        const val DEFAULT_REGISTRY_URL =
            "https://github.com/devZiyad/tether-registry/releases/latest/download/registry.json"
    }
}

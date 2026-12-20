// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.backend.steam.SteamAccess
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.sync.SteamSyncPorts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/** What the game page shows about Steam. Absent when the registry has no `steamCloud` profile for the game. */
data class GameSteamUi(
    val appId: Long,
    /** Steam Cloud sync is switched on for this game (off by default). */
    val enabled: Boolean,
    /** Reporting "playing" to Steam during sessions is switched on for this game (off by default). */
    val presence: Boolean,
    /** How the signed-in account can use the game, or null if unknown (not signed in, or Steam not reachable). */
    val access: SteamAccess?,
)

@HiltViewModel
class GameSteamViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        private val db: TetherDatabase,
        private val registry: RegistryManager,
        private val ports: SteamSyncPorts,
        private val services: SteamServices,
    ) : ViewModel() {
        private val gameId: String = checkNotNull(savedState["gameId"])
        private val profile = MutableStateFlow<io.github.devziyad.tether.core.registry.SteamCloud?>(null)
        private val access = MutableStateFlow<SteamAccess?>(null)
        private val _message = MutableStateFlow<String?>(null)
        private val _cloudFiles = MutableStateFlow<List<String>?>(null)
        private val _busy = MutableStateFlow(false)

        val ui: StateFlow<GameSteamUi?> =
            combine(
                profile,
                db.steamDao().observeGames().map { list ->
                    list.firstOrNull { it.gameId == gameId }
                },
                access,
            ) {
                cloud,
                saved,
                access,
                ->
                cloud?.let { GameSteamUi(it.appId, saved?.cloudSync == true, saved?.presence == true, access) }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        val message: StateFlow<String?> = _message.asStateFlow()

        /** The game's files in Steam Cloud, filled by [loadCloudFiles] for the removal dialog. */
        val cloudFiles: StateFlow<List<String>?> = _cloudFiles.asStateFlow()
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        init {
            viewModelScope.launch {
                val cloud =
                    registry
                        .current()
                        .catalog
                        .byGameId(gameId)
                        ?.steamCloud
                profile.value = cloud
                if (cloud !=
                    null
                ) {
                    access.value = runCatching { services.ownership()?.accessTo(cloud.appId) }.getOrNull()
                }
            }
        }

        fun dismissMessage() {
            _message.value = null
        }

        /** Presence is only ever switched on for a game the account owns (borrowed ones wait for V9, ADR 0007). */
        fun setPresence(on: Boolean) {
            val cloud = profile.value ?: return
            if (on && access.value != SteamAccess.OWNED) return
            viewModelScope.launch {
                val saved = db.steamDao().game(gameId)
                db.steamDao().putGame(SteamGameEntity(gameId, cloud.appId, saved?.cloudSync ?: false, on))
            }
        }

        fun setEnabled(on: Boolean) {
            val cloud = profile.value ?: return
            viewModelScope.launch {
                db.steamDao().putGame(
                    SteamGameEntity(
                        gameId,
                        cloud.appId,
                        on,
                        db.steamDao().game(gameId)?.presence ?: false,
                    ),
                )
            }
        }

        fun loadCloudFiles() {
            val cloud = profile.value ?: return
            viewModelScope.launch {
                _busy.value = true
                try {
                    val files = ports.cloudFiles(GameKey(gameId, cloud.format))
                    if (files == null) _message.value = "Steam Cloud could not be read. Sign in to Steam and try again."
                    _cloudFiles.value = files
                } catch (e: IOException) {
                    _message.value = e.message ?: "Steam Cloud could not be reached."
                } finally {
                    _busy.value = false
                }
            }
        }

        fun closeRemoval() {
            _cloudFiles.value = null
        }

        /** Removes [paths] from Steam Cloud. The caller has shown the confirmation dialog. */
        fun remove(paths: Set<String>) {
            val cloud = profile.value ?: return
            viewModelScope.launch {
                _busy.value = true
                _cloudFiles.value = null
                _message.value =
                    try {
                        val result = ports.deleteFromCloud(GameKey(gameId, cloud.format), paths)
                        when {
                            result == null -> "Not signed in to Steam."
                            result.blocked != null -> "Nothing was removed: Steam changed or is busy. Try again soon."
                            else -> "Removed ${result.deleted.size} file(s). A copy was kept in History."
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        e.message ?: "Steam Cloud could not be reached."
                    } catch (e: IllegalArgumentException) {
                        e.message ?: "Those files are not in Steam Cloud any more."
                    } finally {
                        _busy.value = false
                    }
            }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }

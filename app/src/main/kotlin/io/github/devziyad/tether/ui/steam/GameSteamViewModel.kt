// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.backend.steam.LinkCheck
import io.github.devziyad.tether.backend.steam.SteamAccess
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.SteamGameEntity
import io.github.devziyad.tether.core.registry.GameRequest
import io.github.devziyad.tether.core.registry.SteamCloud
import io.github.devziyad.tether.core.registry.SteamMatch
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

/**
 * What the game page shows about Steam: a game with a registry profile, a manual game that is linked by hand, or a
 * manual game that can be linked. Absent for a game that has none of these.
 */
data class GameSteamUi(
    /** The linked Steam app id, or null while a manual game is not linked yet. */
    val appId: Long?,
    /** Steam Cloud sync is switched on for this game (off by default). */
    val enabled: Boolean,
    /** Reporting "playing" to Steam during sessions is switched on for this game (off by default). */
    val presence: Boolean,
    /** How the signed-in account can use the game, or null if unknown (not signed in, or Steam not reachable). */
    val access: SteamAccess?,
    /** True if the link was entered by hand (a manual game) and so can be edited or removed here. */
    val manual: Boolean,
    /** The manual link's cloud folder and file patterns (one per line), as saved. */
    val root: String? = null,
    val files: String? = null,
    /** Why the ownership read failed, if it did (shown instead of a silent empty badge). */
    val accessProblem: String? = null,
)

/** The result of looking at Steam with the entered link: what it would sync and what it would never touch. */
data class LinkPreview(
    val appId: Long,
    val root: String,
    val patterns: List<String>,
    val check: LinkCheck,
    val access: SteamAccess?,
    val accessProblem: String? = null,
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
        private val profile = MutableStateFlow<SteamCloud?>(null)
        private val isManual = MutableStateFlow(false)
        private val access = MutableStateFlow<SteamAccess?>(null)
        private val accessProblem = MutableStateFlow<String?>(null)
        private val _message = MutableStateFlow<String?>(null)
        private val _cloudFiles = MutableStateFlow<List<String>?>(null)
        private val _busy = MutableStateFlow(false)
        private val _matches = MutableStateFlow<List<SteamMatch>>(emptyList())
        private val _request = MutableStateFlow<GameRequest?>(null)
        private val _preview = MutableStateFlow<LinkPreview?>(null)

        val ui: StateFlow<GameSteamUi?> =
            combine(
                profile,
                isManual,
                db.steamDao().observeGames().map { list -> list.firstOrNull { it.gameId == gameId } },
                access,
                accessProblem,
            ) { cloud, manual, saved, access, problem ->
                when {
                    cloud != null ->
                        GameSteamUi(
                            cloud.appId,
                            saved?.cloudSync == true,
                            saved?.presence == true,
                            access,
                            false,
                            accessProblem = problem,
                        )
                    manual ->
                        GameSteamUi(
                            appId = saved?.appId?.takeIf { saved.cloudRoot != null },
                            enabled = saved?.cloudSync == true,
                            presence = saved?.presence == true,
                            access = access,
                            manual = true,
                            root = saved?.cloudRoot,
                            files = saved?.cloudFiles,
                            accessProblem = problem,
                        )
                    else -> null
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        val message: StateFlow<String?> = _message.asStateFlow()

        /** The game's files in Steam Cloud, filled by [loadCloudFiles] for the removal dialog. */
        val cloudFiles: StateFlow<List<String>?> = _cloudFiles.asStateFlow()
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        /** What the link being typed would do, or null until "Preview" ran for exactly these values. */
        val preview: StateFlow<LinkPreview?> = _preview.asStateFlow()

        init {
            viewModelScope.launch {
                val cloud =
                    registry
                        .current()
                        .catalog
                        .byGameId(gameId)
                        ?.steamCloud
                profile.value = cloud
                isManual.value = cloud == null && db.gameDao().getGame(gameId)?.origin == GameOrigin.LOCAL
                val appId =
                    cloud?.appId ?: db
                        .steamDao()
                        .game(gameId)
                        ?.takeIf { it.cloudRoot != null }
                        ?.appId
                if (appId != null) access.value = accessTo(appId)
            }
        }

        /**
         * How the signed-in account can use the game, or null. A failed read is not hidden: its reason is kept in
         * [accessProblem] and shown where the badge would be. Not signed in is not a failure and says nothing.
         */
        @Suppress("TooGenericExceptionCaught") // any failure means "unknown", and the reason is shown
        private suspend fun accessTo(appId: Long): SteamAccess? =
            try {
                services.ownership()?.accessTo(appId).also { accessProblem.value = null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                accessProblem.value = e.message ?: e.javaClass.simpleName
                null
            }

        /** Registry games with a Steam mapping whose name matches [query], for the link form's name search. */
        val matches: StateFlow<List<SteamMatch>> get() = _matches.asStateFlow()

        /** The open request for the Steam app id being typed, if the registry lists one. */
        val request: StateFlow<GameRequest?> get() = _request.asStateFlow()

        fun search(query: String) {
            viewModelScope.launch { _matches.value = registry.current().catalog.searchSteam(query) }
        }

        /** Looks up an open request for the typed app id, so the form can say "already requested". */
        fun lookupRequest(appIdText: String) {
            val id = appIdText.trim().toLongOrNull()
            viewModelScope.launch { _request.value = id?.let { registry.current().catalog.requestFor(it) } }
        }

        fun dismissMessage() {
            _message.value = null
        }

        /** Forget the preview: the user changed what they typed, so it no longer describes it. */
        fun clearPreview() {
            _preview.value = null
        }

        /**
         * Looks at Steam Cloud for the entered link (read only) and shows what it would sync and what it would never
         * touch. Needs a Steam sign-in.
         */
        fun previewLink(
            appIdText: String,
            rootText: String,
            patternsText: String,
        ) {
            val appId = appIdText.trim().toLongOrNull()
            if (appId == null || appId <= 0) {
                _message.value = "Enter the Steam app id (a number, for example 367520)."
                return
            }
            val root = rootText.trim()
            val patterns = patternsOf(patternsText)
            viewModelScope.launch {
                _busy.value = true
                _preview.value = null
                try {
                    val check = ports.previewLink(appId, root, patterns)
                    if (check == null) {
                        _message.value = "Sign in to Steam first (Sync, then Steam account)."
                    } else {
                        val owned = accessTo(appId)
                        _preview.value = LinkPreview(appId, root, patterns, check, owned, accessProblem.value)
                    }
                } catch (e: IOException) {
                    _message.value = e.message ?: "Steam Cloud could not be reached."
                } finally {
                    _busy.value = false
                }
            }
        }

        /** Saves the previewed link. Both switches stay off: the user turns sync on separately. */
        fun saveLink() {
            val shown = _preview.value ?: return
            if (!shown.check.canSave) return
            viewModelScope.launch {
                val dao = db.steamDao()
                // A different remote means the old base no longer describes it.
                dao.clearSyncState(gameId)
                dao.putGame(
                    SteamGameEntity(
                        gameId,
                        shown.appId,
                        cloudSync = false,
                        presence = false,
                        cloudRoot = shown.root,
                        cloudFiles = shown.patterns.joinToString("\n"),
                    ),
                )
                access.value = shown.access
                _preview.value = null
                _message.value = "Linked to Steam app ${shown.appId}. Sync with Steam Cloud is still off."
            }
        }

        /** Removes the manual link. Nothing is deleted from Steam Cloud or from this device. */
        fun unlink() {
            viewModelScope.launch {
                val dao = db.steamDao()
                dao.clearSyncState(gameId)
                dao.putGame(SteamGameEntity(gameId, null, cloudSync = false, presence = false))
                access.value = null
                _message.value = "Unlinked from Steam. Nothing was deleted."
            }
        }

        /** Presence is only ever switched on for a game the account owns (borrowed ones wait for V9, ADR 0007). */
        fun setPresence(on: Boolean) {
            if (on && access.value != SteamAccess.OWNED) return
            viewModelScope.launch {
                val saved = db.steamDao().game(gameId)
                val appId = saved?.appId ?: profile.value?.appId ?: return@launch
                db.steamDao().putGame(
                    SteamGameEntity(gameId, appId, saved?.cloudSync ?: false, on, saved?.cloudRoot, saved?.cloudFiles),
                )
            }
        }

        fun setEnabled(on: Boolean) {
            viewModelScope.launch {
                val saved = db.steamDao().game(gameId)
                val appId = saved?.appId ?: profile.value?.appId ?: return@launch
                db.steamDao().putGame(
                    SteamGameEntity(gameId, appId, on, saved?.presence ?: false, saved?.cloudRoot, saved?.cloudFiles),
                )
            }
        }

        fun loadCloudFiles() {
            viewModelScope.launch {
                _busy.value = true
                try {
                    val key = ports.keyOf(gameId)
                    val files = key?.let { ports.cloudFiles(it) }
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
            viewModelScope.launch {
                _busy.value = true
                _cloudFiles.value = null
                _message.value =
                    try {
                        val key = ports.keyOf(gameId)
                        val result = key?.let { ports.deleteFromCloud(it, paths) }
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

        private fun patternsOf(text: String): List<String> =
            text.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
